package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatButton
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.view.children
import androidx.core.widget.NestedScrollView
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.unwrapIPV6Host
import io.nekohasekai.sagernet.ktx.wrapIPV6Host
import io.nekohasekai.sagernet.utils.ConnectionIpGeo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.NodeTopology
import io.nekohasekai.sagernet.utils.NodeTopology.Kind
import io.nekohasekai.sagernet.utils.NodeTopology.Origin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.UUID
import kotlin.math.roundToInt

internal object NodeTopologyPopup {
    private const val OVERLAY_TAG = "ownbox:node-topology-popup"

    private fun ProxyEntity.topologyNode() = NodeTopology.Node(
        id = id,
        kind = when (type) {
            ProxyEntity.TYPE_CHAIN -> Kind.CHAIN
            ProxyEntity.TYPE_BALANCER -> Kind.STRATEGY
            ProxyEntity.TYPE_CONFIG, ProxyEntity.TYPE_NEKO -> Kind.OPAQUE
            else -> Kind.ENDPOINT
        },
        children = chainBean?.proxies.orEmpty(),
    )

    private fun ProxyEntity.topologyName(): String {
        val bean = requireBean()
        return NodeTopology.safeName(displayName(), bean.serverAddress)
    }

    private data class DisplayHop(val role: String, val detail: String?, val strategyId: Long? = null)
    private data class ConfiguredEntry(val host: String, val port: Int)
    private data class Configuration(val hops: List<DisplayHop>, val supportsProbe: Boolean, val entry: ConfiguredEntry?)
    private data class Address(val ip: String, val port: Int = 0) {
        fun label(showIp: Boolean): String {
            val ipv6 = ip.contains(':')
            val visible = if (showIp) ip else if (ipv6) "••••:••••" else "•••.•••.•••.•••"
            val endpoint = when {
                port <= 0 -> visible
                ipv6 -> "[$visible]:$port"
                else -> "$visible:$port"
            }
            return "$endpoint · ${if (ipv6) "IPv6" else "IPv4"}"
        }
    }
    private data class MeasuredExit(val address: Address, val entry: Address?, val time: Long)
    private data class LiveDisplay(
        val rows: List<Pair<String, Int>>,
        val total: Int,
        val hasTrafficData: Boolean,
        val strategies: Map<Long, String>,
    )

    private data class ConnectionState(
        val binder: ISagerNetService?,
        val selected: Long,
        val current: Long,
        val connected: Boolean,
        val monitored: Boolean,
    )

    fun show(activity: MainActivity, profileId: Long) {
        if (profileId <= 0 || activity.isFinishing || activity.isDestroyed) return
        val host = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        if (host.findViewWithTag<View>(OVERLAY_TAG) != null) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        fun state() = ConnectionState(
            activity.connection.service, DataStore.selectedProxy, DataStore.currentProfile,
            DataStore.serviceState.connected, DataStore.enableConnectionsMonitor,
        )
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), 0, dp(15), dp(8))
        }
        var scrollHeightLimit = Int.MAX_VALUE
        val scroll = object : NestedScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    scrollHeightLimit
                } else minOf(scrollHeightLimit, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val accent = MaterialColors.getColor(body, com.google.android.material.R.attr.colorPrimary)
        val appSurface = MaterialColors.getColor(body, com.google.android.material.R.attr.colorSurface)
        val darkSurface = ColorUtils.calculateLuminance(appSurface) < 0.25
        // Pure-black themes need their own raised modal surface, not another black layer.
        val surface = if (darkSurface) Color.rgb(38, 44, 55) else appSurface
        val border = if (darkSurface) Color.rgb(111, 128, 150)
            else ColorUtils.setAlphaComponent(Color.BLACK, 35)
        val primaryText = MaterialColors.getColor(body, com.google.android.material.R.attr.colorOnSurface)
        val secondaryText = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(primaryText, 185), surface)
        val panelTint = ColorUtils.blendARGB(surface, primaryText, if (darkSurface) 0.08f else 0.065f)
        val accentText = if (ColorUtils.calculateContrast(accent, panelTint) >= 4.5) accent else primaryText

        fun heading(label: Int) = TextView(activity).apply {
            setText(label)
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(3))
            ViewCompat.setAccessibilityHeading(this, true)
            body.addView(this)
        }
        fun section() = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = GradientDrawable().apply { setColor(panelTint); cornerRadius = dp(12).toFloat() }
            body.addView(this)
        }
        fun paragraph(container: LinearLayout, label: Int, size: Float = 13f) = TextView(activity).apply {
            if (label != 0) setText(label)
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setLineSpacing(dp(1).toFloat(), 1f)
            container.addView(this)
        }
        heading(R.string.node_topology_configured)
        val configuredCard = section()
        paragraph(configuredCard, R.string.node_topology_loading)
        paragraph(body, R.string.node_topology_hidden_note, 11f).apply { setPadding(0, dp(4), 0, 0) }
        heading(R.string.node_topology_observed)
        val observed = paragraph(section(), R.string.node_topology_loading)
        heading(R.string.node_topology_public_exit)
        val exitCard = section()
        val entryResult = paragraph(exitCard, R.string.node_topology_entry_unknown)
        val exitResult = paragraph(exitCard, R.string.node_topology_exit_connect_first)
        val deviceResult = paragraph(exitCard, R.string.node_topology_device_exit_idle)
        val statusText = paragraph(exitCard, 0, 11f)
        val actions = section()
        fun action(label: Int) = AppCompatButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            setTextColor(accentText)
            isAllCaps = false
            minimumHeight = dp(48)
            actions.addView(this, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val probe = action(R.string.node_topology_exit_test)
        val deviceProbe = action(R.string.node_topology_device_exit_test)
        val geoProbe = action(R.string.node_topology_geo_query)
        val cancel = action(android.R.string.cancel)
        val reveal = action(R.string.node_topology_reveal_addresses)
        val copy = action(R.string.node_topology_copy_masked)
        var supportsSpecificProbe: Boolean? = null
        var configuredEntry: ConfiguredEntry? = null
        var exit: MeasuredExit? = null
        var deviceIp: Address? = null
        var deviceTime = 0L
        var candidates: List<Address> = emptyList()
        var geo: Map<String, ConnectionIpGeo> = emptyMap()
        var showAddresses = false
        var status = 0
        var queryJob: Job? = null
        var cancelNative: (() -> Unit)? = null

        fun probeState() = state().copy(monitored = false)
        fun probeAllowed(s: ConnectionState) = supportsSpecificProbe == true &&
            s.connected && s.binder != null && s.selected == profileId && s.current == profileId
        var lastProbeState = probeState()
        fun timeText(millis: Long) = DateFormat.getTimeFormat(activity).format(Date(millis))
        fun addressLabel(address: Address, show: Boolean): String {
            val info = geo[address.ip]
            val details = if (info == null || info.isPrivate) "" else
                listOf(info.location, info.org, info.asn).filter { it.isNotBlank() }.joinToString(" · ") +
                    "\n" + activity.getString(R.string.node_topology_geo_source, info.source, timeText(info.queryTimestamp))
            return listOf(address.label(show), details).filter(String::isNotBlank).joinToString("\n")
        }

        fun renderResults(current: ConnectionState = probeState()) {
            val measured = exit
            val measuredEntry = measured?.entry
            val configured = configuredEntry
            entryResult.text = when {
                measuredEntry != null -> activity.getString(R.string.node_topology_entry_measured, addressLabel(measuredEntry, showAddresses))
                candidates.isNotEmpty() -> activity.getString(
                    R.string.node_topology_entry_candidates, candidates.joinToString("\n") { it.label(showAddresses) },
                )
                configured != null -> activity.getString(R.string.node_topology_entry_configured,
                    if (showAddresses) "${configured.host.wrapIPV6Host()}:${configured.port}" else "••••:${configured.port}")
                else -> activity.getString(R.string.node_topology_entry_unknown)
            }
            exitResult.text = if (measured != null) {
                activity.getString(R.string.node_topology_exit_measured, addressLabel(measured.address, showAddresses), timeText(measured.time))
            } else activity.getString(when {
                !current.connected -> R.string.node_topology_exit_connect_first
                supportsSpecificProbe == null -> R.string.node_topology_loading
                supportsSpecificProbe == false -> R.string.node_topology_exit_no_exact_route
                probeAllowed(current) -> R.string.node_topology_exit_ready
                else -> R.string.node_topology_exit_connect_first
            })
            deviceResult.text = deviceIp?.let {
                activity.getString(R.string.node_topology_device_exit_value, addressLabel(it, showAddresses), timeText(deviceTime))
            } ?: activity.getString(R.string.node_topology_device_exit_idle)

            val idle = queryJob == null
            val hasAddresses = measured != null || deviceIp != null || configured != null
            probe.visibility = if (probeAllowed(current)) View.VISIBLE else View.GONE
            probe.isEnabled = idle
            deviceProbe.isEnabled = idle
            geoProbe.visibility = if (measured != null || deviceIp != null) View.VISIBLE else View.GONE
            geoProbe.isEnabled = idle
            cancel.visibility = if (idle) View.GONE else View.VISIBLE
            reveal.visibility = if (hasAddresses) View.VISIBLE else View.GONE
            reveal.setText(if (showAddresses) R.string.node_topology_hide_addresses else R.string.node_topology_reveal_addresses)
            copy.visibility = if (hasAddresses) View.VISIBLE else View.GONE
            statusText.visibility = if (status == 0) View.GONE else View.VISIBLE
            if (status != 0) statusText.setText(status)
        }

        fun cancelQuery(message: Int = 0) {
            cancelNative?.invoke()
            cancelNative = null
            val currentJob = queryJob
            queryJob = null
            currentJob?.cancel()
            status = message
        }

        fun query(start: ConnectionState, cancelCall: (() -> Unit)? = null, block: suspend () -> Unit) {
            if (queryJob != null) return
            cancelNative = cancelCall
            status = R.string.node_topology_exit_running
            queryJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    block()
                } finally {
                    if (queryJob === coroutineContext[Job]) {
                        cancelNative = null
                        queryJob = null
                        if (probeState() == start) renderResults(start)
                    }
                }
            }
            renderResults(start)
            queryJob?.start()
        }

        probe.setOnClickListener {
            val start = probeState()
            val service = start.binder ?: return@setOnClickListener
            if (!probeAllowed(start)) return@setOnClickListener
            val id = UUID.randomUUID().toString()
            val dnsId = UUID.randomUUID().toString()
            query(start, {
                runCatching { service.cancelToolboxRequest(id) }
                Libcore.cancelToolboxRequest(dnsId)
            }) {
                val answer = withContext(Dispatchers.IO) {
                    runCatching { service.probeNodeTopologyJson(profileId, id) }.getOrDefault("failed")
                }
                if (probeState() != start) return@query
                val result = runCatching { JSONObject(answer) }.getOrNull()
                val exitIp = result?.optString("ip").orEmpty()
                val entryIp = result?.optString("entry-ip").orEmpty()
                val peer = entryIp.takeIf(String::isIpAddress)?.let { Address(it, result?.optInt("entry-port") ?: 0) }
                exit = exitIp.takeIf(String::isIpAddress)?.let { MeasuredExit(Address(it), peer, System.currentTimeMillis()) }
                candidates = emptyList()
                status = if (exit != null) 0 else when (answer) {
                    "inactive" -> R.string.node_topology_exit_connect_first
                    "unavailable" -> R.string.node_topology_exit_no_exact_route
                    "busy" -> R.string.node_topology_exit_busy
                    else -> R.string.node_topology_exit_failed
                }
                val configured = configuredEntry ?: return@query
                if (peer == null && exit != null) {
                    val candidateIps = withContext(Dispatchers.IO) {
                        if (configured.host.isIpAddress()) listOf(configured.host) else runCatching {
                            val values = JSONArray(Libcore.resolveTopologyEntryCandidates(dnsId, configured.host))
                            List(values.length()) { values.optString(it) }.filter(String::isIpAddress).distinct()
                        }.getOrDefault(emptyList())
                    }
                    if (probeState() == start) candidates = candidateIps.map { Address(it, configured.port) }
                }
            }
        }
        deviceProbe.setOnClickListener {
            val start = probeState()
            val id = UUID.randomUUID().toString()
            query(start, { Libcore.cancelToolboxRequest(id) }) {
                val ip = withContext(Dispatchers.IO) { runCatching { Libcore.probeTopologyDeviceIP(id) }.getOrDefault("") }
                if (probeState() != start) return@query
                deviceIp = ip.takeIf(String::isIpAddress)?.let { Address(it) }
                deviceTime = System.currentTimeMillis()
                status = if (deviceIp == null) R.string.node_topology_exit_failed else 0
            }
        }
        geoProbe.setOnClickListener {
            val start = probeState()
            val addresses = listOfNotNull(exit?.entry, exit?.address, deviceIp).map { it.ip }.distinct()
            query(start) {
                val results = addresses.mapNotNull { ip -> LandingIpManager.lookupIpGeo(ip)?.let { ip to it } }.toMap()
                if (probeState() != start) return@query
                geo = results
                status = if (results.size < addresses.size) R.string.node_topology_geo_incomplete else 0
            }
        }
        cancel.setOnClickListener {
            cancelQuery(R.string.toolbox_cancelled)
            renderResults()
        }
        reveal.setOnClickListener {
            showAddresses = !showAddresses
            renderResults()
        }
        copy.setOnClickListener {
            val summary = buildList {
                add(activity.getString(R.string.node_topology_title))
                exit?.entry?.let { add(activity.getString(R.string.node_topology_entry_measured, it.label(false))) }
                exit?.let { add(activity.getString(R.string.node_topology_exit_measured, it.address.label(false), timeText(it.time))) }
                deviceIp?.let { add(activity.getString(R.string.node_topology_device_exit_value, it.label(false), timeText(deviceTime))) }
                if (candidates.isNotEmpty()) add(activity.getString(
                    R.string.node_topology_entry_candidates, candidates.joinToString("\n") { it.label(false) },
                ))
                if (size == 1) add(activity.getString(R.string.node_topology_entry_unknown))
            }.joinToString("\n")
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.node_topology_title), summary))
            status = R.string.copied_to_clipboard
            renderResults()
        }
        renderResults()
        val strategyLabels = linkedMapOf<Long, MutableList<TextView>>()

        // A modal surface inside the current window. No nested platform popup/dialog window.
        val overlay = FrameLayout(activity).apply {
            tag = OVERLAY_TAG
            setBackgroundColor(if (darkSurface) 0x99000000.toInt() else 0x59000000)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun close() {
            host.removeView(overlay)
        }
        overlay.setOnClickListener { close() }

        val title = TextView(activity).apply {
            setText(R.string.node_topology_title)
            textSize = 18f
            setTextColor(primaryText)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val confirm = AppCompatButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(android.R.string.ok)
            setTextColor(accentText)
            isAllCaps = false
            setOnClickListener { close() }
        }
        val corner = dp(18).toFloat()
        val maxDialogHeight = minOf(
            dp(448),
            ((host.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels) * 0.64f).toInt(),
        )
        val dialogWidth = minOf(
            dp(300),
            ((host.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels) * 0.72f).toInt(),
        )
        val sheet = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(dialogWidth, View.MeasureSpec.getSize(widthMeasureSpec))
                val heightLimit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxDialogHeight
                } else minOf(maxDialogHeight, View.MeasureSpec.getSize(heightMeasureSpec))
                super.onMeasure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST),
                )
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(surface)
                cornerRadius = corner
                setStroke(dp(1), border)
            }
            elevation = dp(12).toFloat()
            addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
            val footerHeight = dp(48)
            scrollHeightLimit = (maxDialogHeight - dp(48) - footerHeight - dp(1)).coerceAtLeast(dp(40))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(activity).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(primaryText, 30))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            addView(confirm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, footerHeight))
        }
        ViewCompat.setAccessibilityPaneTitle(sheet, activity.getString(R.string.node_topology_title))
        overlay.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(left = bars.left + dp(18), top = bars.top + dp(12), right = bars.right + dp(18), bottom = bars.bottom + dp(12))
            insets
        }

        val backgroundViews = host.children.associateWith { it.importantForAccessibility }
        val previousFocus = activity.currentFocus
        val back = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        }
        overlay.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                cancelQuery()
                scope.cancel()
                back.remove()
                backgroundViews.forEach { (child, importance) -> child.importantForAccessibility = importance }
                previousFocus?.takeIf { it.isAttachedToWindow }?.requestFocus()
            }
        })
        backgroundViews.keys.forEach { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        host.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.onBackPressedDispatcher.addCallback(activity, back)
        ViewCompat.requestApplyInsets(overlay)
        sheet.requestFocus()

        val unnamed = activity.getString(R.string.node_topology_unnamed)
        val unavailable = activity.getString(R.string.node_topology_unmapped)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching<Configuration?> {
                    val root = SagerDatabase.proxyDao.getById(profileId) ?: return@runCatching null
                    val group = SagerDatabase.groupDao.getById(root.groupId)
                    val strategy = root.type == ProxyEntity.TYPE_BALANCER
                    val front = if (strategy) root.balancerBean?.frontProxy else group?.frontProxy
                    val landing = if (strategy) root.balancerBean?.landingProxy else group?.landingProxy
                    val nodes = mutableMapOf<Long, ProxyEntity?>(root.id to root)
                    val hops = NodeTopology.configured(root.topologyNode(), front ?: 0L, landing ?: 0L) { id ->
                        nodes.getOrPut(id) { SagerDatabase.proxyDao.getById(id) }?.topologyNode()
                    }
                    val supported = root.type !in setOf(ProxyEntity.TYPE_BALANCER, ProxyEntity.TYPE_CONFIG, ProxyEntity.TYPE_NEKO)
                    val preview = buildList<DisplayHop> {
                        add(DisplayHop(activity.getString(R.string.node_topology_device), null))
                        hops.forEachIndexed { index, hop ->
                            val title = when (hop.origin) {
                                Origin.GROUP_FRONT -> if (strategy) R.string.node_topology_strategy_front else R.string.node_topology_front
                                Origin.GROUP_LANDING -> if (strategy) R.string.node_topology_strategy_landing else R.string.node_topology_landing
                                Origin.MISSING -> R.string.node_topology_missing
                                Origin.CYCLE -> R.string.node_topology_cycle
                                Origin.TRUNCATED -> R.string.node_topology_truncated
                                Origin.CONFIGURED -> when {
                                    hop.kind == Kind.STRATEGY -> R.string.node_topology_strategy
                                    hop.kind == Kind.OPAQUE -> R.string.node_topology_opaque
                                    hops.size == 1 -> R.string.node_topology_single
                                    index == 0 -> R.string.node_topology_entry
                                    index == hops.lastIndex -> R.string.node_topology_terminal
                                    else -> R.string.node_topology_relay
                                }
                            }
                            val name = hop.id?.let { nodes[it]?.topologyName()?.ifBlank { unnamed } }
                            val role = activity.getString(title)
                            val detail = if (name != null) {
                                val qualifier = when {
                                    hop.kind == Kind.STRATEGY && hop.origin != Origin.CONFIGURED ->
                                        activity.getString(R.string.node_topology_strategy)
                                    hop.kind == Kind.OPAQUE && hop.origin != Origin.CONFIGURED ->
                                        activity.getString(R.string.node_topology_opaque)
                                    else -> ""
                                }
                                if (qualifier.isEmpty()) name else "$name ($qualifier)"
                            } else if (hop.origin == Origin.GROUP_FRONT || hop.origin == Origin.GROUP_LANDING) {
                                activity.getString(R.string.node_topology_missing)
                            } else null
                            if (hop.kind == Kind.STRATEGY && hop.id != null) {
                                add(DisplayHop(role, activity.getString(R.string.node_topology_strategy_unavailable), hop.id))
                            } else {
                                add(DisplayHop(role, detail))
                            }
                        }
                    }
                    val first = hops.firstOrNull()?.takeIf { it.kind == Kind.ENDPOINT }?.id?.let(nodes::get)
                    val configured = first?.requireBean()?.let {
                        val host = it.serverAddress.orEmpty().unwrapIPV6Host().trim()
                        val port = it.serverPort ?: 0
                        if (host.isNotEmpty() && port in 1..65535) ConfiguredEntry(host, port) else null
                    }
                    Configuration(preview, supported, configured)
                }.getOrNull()
            }
            val configuration = result?.hops
            supportsSpecificProbe = result?.supportsProbe ?: false
            configuredEntry = result?.entry
            renderResults()
            configuredCard.removeAllViews()
            if (configuration == null) {
                paragraph(configuredCard, R.string.node_topology_config_unavailable)
            } else configuration.forEach { hop ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(2), 0, dp(2))
                }
                val rail = object : View(activity) {
                    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val x = width / 2f
                        val y = dp(10).toFloat()
                        val first = hop === configuration.first()
                        val last = hop === configuration.last()
                        paint.color = ColorUtils.blendARGB(surface, accentText, 0.30f)
                        paint.strokeWidth = dp(2).toFloat()
                        if (!first) canvas.drawLine(x, 0f, x, y, paint)
                        if (!last) canvas.drawLine(x, y, x, height + dp(4).toFloat(), paint)
                        paint.color = accentText
                        canvas.drawCircle(x, y, dp(if (first || last) 4 else 3).toFloat(), paint)
                    }
                }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                row.setPadding(0, 0, 0, 0)
                row.addView(rail, LinearLayout.LayoutParams(dp(19), ViewGroup.LayoutParams.MATCH_PARENT))
                val labels = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(2), 0, dp(5)) }
                row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                paragraph(labels, 0, if (hop.detail == null) 13f else 11f).apply {
                    text = hop.role
                    setTextColor(if (hop.detail == null) primaryText else accentText)
                }
                hop.detail?.let {
                    paragraph(labels, 0, 14f).apply {
                        text = it
                        setTextColor(primaryText)
                        setTypeface(typeface, Typeface.BOLD)
                        hop.strategyId?.let { id -> strategyLabels.getOrPut(id) { mutableListOf() }.add(this) }
                    }
                }
                configuredCard.addView(row)
            }
        }
        scope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                observed.setText(R.string.node_topology_loading)
                var lastDisplay: LiveDisplay? = null
                var lastConnectionState: ConnectionState? = null
                var lastPayload: String? = null
                var lastParsed: LiveDisplay? = null
                var lastParseAt = 0L
                while (isActive) {
                    val start = state()
                    val forProbe = start.copy(monitored = false)
                    if (forProbe != lastProbeState) {
                        lastProbeState = forProbe
                        cancelQuery()
                        exit = null
                        candidates = emptyList()
                        geo = emptyMap()
                        showAddresses = false
                        lastPayload = null
                        lastParsed = null
                        renderResults(forProbe)
                    }
                    val strategyIds = strategyLabels.keys.take(6).toLongArray()
                    val binder = start.binder
                    val live = if (start.connected && binder != null && (start.monitored || strategyIds.isNotEmpty())) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val payload = binder.getNodeTopologyConnectionsJson(profileId, strategyIds)
                                if (payload.isBlank()) return@runCatching null
                                if (payload == lastPayload && android.os.SystemClock.elapsedRealtime() - lastParseAt < 15_000) {
                                    return@runCatching lastParsed
                                }
                                val root = JSONObject(payload)
                                val names = mutableMapOf<Long, String>()
                                fun memberName(id: Long): String = if (id <= 0) unavailable else names.getOrPut(id) {
                                    val p = SagerDatabase.proxyDao.getById(id)
                                    if (p == null || p.type == ProxyEntity.TYPE_BALANCER) unavailable
                                    else p.topologyName().ifBlank { unnamed }
                                }
                                val routes = root.getJSONArray("rows")
                                val rows = (0 until routes.length()).mapNotNull { i ->
                                    val row = routes.optJSONObject(i) ?: return@mapNotNull null
                                    val ids = row.optJSONArray("ids") ?: return@mapNotNull null
                                    val count = row.optInt("count")
                                    if (count <= 0) return@mapNotNull null
                                    val named = (0 until ids.length()).map { j -> memberName(ids.optLong(j, 0L)) }
                                    named.ifEmpty { listOf(unavailable) }.joinToString(" · ") to count
                                }
                                val groups = root.optJSONObject("strategies")
                                val strategies = strategyIds.asSequence().mapNotNull strategy@{ id ->
                                    val g = groups?.optJSONObject(id.toString()) ?: return@strategy null
                                    val members = g.getJSONArray("members")
                                    val membersText = (0 until members.length()).mapNotNull member@{ i ->
                                        val m = members.optJSONObject(i) ?: return@member null
                                        val member = memberName(m.optLong("id"))
                                        if (member == unavailable) return@member null
                                        activity.getString(R.string.node_topology_route_count, member, m.optInt("count"))
                                    }
                                    val unknown = g.optInt("unknown")
                                    val chosen = memberName(g.optLong("chosen"))
                                    id to when {
                                        membersText.isNotEmpty() -> (membersText + if (unknown > 0) {
                                            listOf(activity.getString(R.string.node_topology_strategy_unknown_count, unknown))
                                        } else emptyList()).joinToString("\n")
                                        chosen != unavailable -> buildString {
                                            append(activity.getString(R.string.node_topology_strategy_selected, chosen))
                                            if (unknown > 0) {
                                                appendLine()
                                                append(activity.getString(R.string.node_topology_strategy_unknown_count, unknown))
                                            }
                                        }
                                        unknown > 0 -> activity.getString(R.string.node_topology_strategy_unknown_count, unknown)
                                        g.optBoolean("multi") -> activity.getString(R.string.node_topology_strategy_multi)
                                        else -> activity.getString(R.string.node_topology_strategy_unavailable)
                                    }
                                }.toMap()
                                LiveDisplay(rows, root.getInt("total"), root.getBoolean("hasTrafficData"), strategies).also {
                                    lastPayload = payload
                                    lastParsed = it
                                    lastParseAt = android.os.SystemClock.elapsedRealtime()
                                }
                            }.getOrNull()
                        }
                    } else null
                    if (state() == start && (lastDisplay != live || lastConnectionState != start)) {
                        lastDisplay = live
                        lastConnectionState = start
                        strategyLabels.forEach { (id, views) ->
                            val text = live?.strategies?.get(id) ?: activity.getString(
                                if (!start.connected) R.string.node_topology_not_connected
                                else R.string.node_topology_strategy_unavailable
                            )
                            views.forEach { if (it.text.toString() != text) it.text = text }
                        }
                        observed.text = when {
                            !start.connected -> activity.getString(R.string.node_topology_not_connected)
                            !start.monitored -> activity.getString(R.string.node_topology_monitor_off)
                            live == null || !live.hasTrafficData -> activity.getString(R.string.node_topology_read_unavailable)
                            live.rows.isEmpty() -> activity.getString(R.string.node_topology_no_connection)
                            else -> buildString {
                                appendLine(activity.getString(
                                    R.string.node_topology_observed_note,
                                    DateFormat.getTimeFormat(activity).format(Date()),
                                ))
                                live.rows.forEachIndexed { index, (name, count) ->
                                    if (index > 0) appendLine()
                                    append(activity.getString(R.string.node_topology_route_count, name, count))
                                }
                                val omitted = live.total - live.rows.sumOf { it.second }
                                if (omitted > 0) {
                                    appendLine()
                                    append(activity.getString(R.string.node_topology_routes_omitted, omitted))
                                }
                            }
                        }
                    } else if (state() != start) {
                        lastConnectionState = null
                        observed.setText(R.string.node_topology_loading)
                        strategyLabels.values.flatten().forEach { it.setText(R.string.node_topology_loading) }
                    }
                    delay(2000)
                }
            }
        }
    }
}
