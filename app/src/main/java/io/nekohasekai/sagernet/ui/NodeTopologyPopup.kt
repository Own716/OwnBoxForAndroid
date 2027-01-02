// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.text.format.DateFormat
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.AppCompatButton
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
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
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.unwrapIPV6Host
import io.nekohasekai.sagernet.ktx.wrapIPV6Host
import io.nekohasekai.sagernet.utils.ConnectionIpGeo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.NodeTopology
import io.nekohasekai.sagernet.utils.NodeTopology.Kind
import io.nekohasekai.sagernet.utils.NodeTopology.Origin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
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
    private data class Configuration(
        val name: String,
        val hops: List<DisplayHop>,
        val supportsProbe: Boolean,
        val entry: ConfiguredEntry?,
    )
    private data class Address(val ip: String, val port: Int = 0) {
        fun label(masked: Boolean = false): String {
            val ipv6 = ip.contains(':')
            val value = if (!masked) ip else if (ipv6) "••••:••••" else "•••.•••.•••.•••"
            return when {
                port <= 0 -> value
                ipv6 -> "[$value]:$port"
                else -> "$value:$port"
            }
        }
    }
    private data class MeasuredExit(val address: Address, val entry: Address?, val time: Long, val isolated: Boolean)
    private data class ResultRow(val label: TextView, val values: LinearLayout)
    private data class ResultValue(val address: String?, val geo: ConnectionIpGeo? = null, val status: String? = null)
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

    private suspend fun probeIsolatedExit(profileId: Long, requestId: String): String {
        try {
            val profile = SagerDatabase.proxyDao.getById(profileId) ?: return "unavailable"
            val built = buildConfig(profile, forTest = true)
            val tag = built.profileTagMap[profileId]?.takeIf {
                it.isNotBlank() && it !in setOf("proxy", "direct", "block", "bypass")
            } ?: return "unavailable"
            val options = JSONObject(built.config)
            // A temporary probe must not start listeners, external plugins, or shared services.
            if (built.externalIndex.any { it.chain.isNotEmpty() } ||
                (options.optJSONArray("inbounds")?.length() ?: 0) > 0 ||
                (options.optJSONArray("services")?.length() ?: 0) > 0 ||
                (options.optJSONObject("experimental")?.length() ?: 0) > 0
            ) return "unavailable"

            currentCoroutineContext().ensureActive()
            val isolated = Libcore.newTestSingBoxInstance(built.config, LocalResolverImpl)
            try {
                isolated.start()
                currentCoroutineContext().ensureActive()
                return isolated.probeTopologyExitJSON(tag, requestId)
            } finally {
                runCatching { isolated.close() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return "failed"
        }
    }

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
            setPadding(dp(18), 0, dp(18), dp(8))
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
        val surface = if (darkSurface) ColorUtils.blendARGB(appSurface, Color.WHITE, 0.10f) else appSurface
        val primaryText = MaterialColors.getColor(body, com.google.android.material.R.attr.colorOnSurface)
        val secondaryText = ColorUtils.compositeColors(ColorUtils.setAlphaComponent(primaryText, 185), surface)
        val panelTint = ColorUtils.blendARGB(surface, primaryText, if (darkSurface) 0.08f else 0.065f)
        val accentText = if (ColorUtils.calculateContrast(accent, panelTint) >= 4.5) accent else primaryText

        fun heading(label: Int) = TextView(activity).apply {
            setText(label)
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(12), 0, dp(6))
            ViewCompat.setAccessibilityHeading(this, true)
        }
        fun section(parent: LinearLayout) = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply { setColor(panelTint); cornerRadius = dp(16).toFloat() }
            parent.addView(this)
        }
        fun paragraph(container: LinearLayout, label: Int, size: Float = 13f) = TextView(activity).apply {
            if (label != 0) setText(label)
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setLineSpacing(dp(1).toFloat(), 1f)
            container.addView(this)
        }
        val progressRow = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3), 0, dp(9))
            body.addView(this)
        }
        ProgressBar(activity, null, android.R.attr.progressBarStyleSmall).apply {
            progressRow.addView(this, LinearLayout.LayoutParams(dp(16), dp(16)).apply { marginEnd = dp(8) })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val progressText = paragraph(progressRow, R.string.node_topology_loading, 12f).apply {
            ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
        }

        val results = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            body.addView(this)
        }
        fun resultRow(label: Int, divider: Boolean = true): ResultRow {
            if (divider) {
                results.addView(View(activity).apply {
                    setBackgroundColor(ColorUtils.setAlphaComponent(primaryText, 22))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            }
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(8))
                results.addView(this)
            }
            val heading = paragraph(row, label, 12f).apply {
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(accentText)
            }
            val values = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(23)
                row.addView(this)
            }
            return ResultRow(heading, values)
        }

        val deviceRow = resultRow(R.string.node_topology_device_exit_title, divider = false)
        val entryRow = resultRow(R.string.node_topology_entry)
        val exitRow = resultRow(R.string.node_topology_node_exit)
        val nodeName = paragraph(body, 0, 13f).apply {
            setTextColor(secondaryText)
            setPadding(0, dp(4), 0, dp(4))
            isVisible = false
        }

        val detailsToggle = AppCompatButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(R.string.node_topology_details)
            setTextColor(accentText)
            isAllCaps = false
            minHeight = dp(48)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPaddingRelative(0, 0, 0, 0)
            compoundDrawablePadding = dp(8)
            body.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val details = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isVisible = false
            body.addView(this)
        }
        details.addView(heading(R.string.node_topology_configured))
        val configuredCard = section(details)
        paragraph(configuredCard, R.string.node_topology_loading)
        paragraph(details, R.string.node_topology_hidden_note, 12f).apply { setPadding(0, dp(7), 0, 0) }
        details.addView(heading(R.string.node_topology_observed))
        val observed = paragraph(section(details), R.string.node_topology_loading)

        fun updateDetails() {
            detailsToggle.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, if (details.isVisible) R.drawable.ic_baseline_expand_less_24 else R.drawable.ic_baseline_expand_more_24, 0,
            )
            ViewCompat.setStateDescription(detailsToggle, activity.getString(
                if (details.isVisible) R.string.details_expanded else R.string.details_collapsed,
            ))
        }
        detailsToggle.setOnClickListener {
            details.isVisible = !details.isVisible
            if (details.isVisible) observed.setText(R.string.node_topology_loading)
            updateDetails()
        }
        updateDetails()
        val copy = AppCompatButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(R.string.node_topology_copy_masked)
            setTextColor(accentText)
            isAllCaps = false
            minimumHeight = dp(48)
        }
        var configuration: Configuration? = null
        var configurationLoaded = false
        var exit: MeasuredExit? = null
        var deviceIp: Address? = null
        var deviceTime = 0L
        var candidates: List<Address> = emptyList()
        var geo: Map<String, ConnectionIpGeo> = emptyMap()
        var exitStatus = R.string.node_topology_loading
        var nodePending = true
        var devicePending = true
        var geoPending = false
        var queryJob: Job? = null
        var cancelNative: (() -> Unit)? = null

        fun probeState() = state().copy(monitored = false)
        var lastProbeState: ConnectionState? = null
        fun timeText(millis: Long) = DateFormat.getTimeFormat(activity).format(Date(millis))
        val renderedRows = mutableMapOf<ResultRow, List<ResultValue>>()
        fun display(row: ResultRow, values: List<ResultValue>) {
            if (renderedRows.put(row, values) == values) return
            row.values.removeAllViews()
            values.forEachIndexed { index, value ->
                value.address?.let { address ->
                    paragraph(row.values, 0, 15f).apply {
                        text = address
                        setTextColor(primaryText)
                        setTypeface(Typeface.MONOSPACE, Typeface.NORMAL)
                        breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
                        setPadding(0, dp(if (index == 0) 2 else 7), 0, 0)
                    }
                }
                val info = value.geo
                val description = buildList {
                    info?.location?.takeIf(String::isNotBlank)?.let {
                        add(activity.getString(R.string.node_topology_location, it))
                    }
                    val network = listOfNotNull(info?.org, info?.asn).filter(String::isNotBlank).joinToString(" · ")
                    if (network.isNotBlank()) add(activity.getString(R.string.node_topology_operator, network))
                    if (value.status != null) add(value.status)
                }
                if (description.isNotEmpty()) {
                    paragraph(row.values, 0, 12f).apply {
                        text = description.joinToString("\n")
                        setPadding(0, dp(2), 0, 0)
                    }
                }
            }
        }
        fun renderResults() {
            val measured = exit
            val peer = measured?.entry
            val configured = configuration?.entry
            val local = deviceIp
            val working = !configurationLoaded || queryJob != null
            progressRow.isVisible = working
            progressText.setText(if (geoPending) R.string.node_topology_locating else R.string.node_topology_querying)
            entryRow.label.setText(when {
                peer != null -> R.string.node_topology_first_hop
                candidates.isNotEmpty() && configured?.host?.isIpAddress() != true -> R.string.node_topology_dns_candidates
                configured != null -> R.string.node_topology_entry
                else -> R.string.node_topology_entry_label
            })
            display(entryRow, when {
                peer != null -> listOf(ResultValue(peer.label(), geo[peer.ip]))
                candidates.isNotEmpty() -> candidates.map { ResultValue(it.label(), geo[it.ip]) }
                configured != null -> listOf(ResultValue(
                    "${configured.host.wrapIPV6Host()}:${configured.port}",
                    status = if (nodePending) activity.getString(R.string.node_topology_loading) else null,
                ))
                else -> listOf(ResultValue(null, status = activity.getString(
                    if (nodePending) R.string.node_topology_loading else R.string.node_topology_entry_unknown,
                )))
            })
            val exitSource = when {
                measured == null -> activity.getString(exitStatus)
                measured.isolated -> activity.getString(R.string.node_topology_isolated_time, timeText(measured.time))
                else -> activity.getString(R.string.node_topology_measured_time, timeText(measured.time))
            }
            display(exitRow, listOf(ResultValue(measured?.address?.label(), measured?.address?.let { geo[it.ip] }, exitSource)))
            display(deviceRow, listOf(ResultValue(
                local?.label(), local?.let { geo[it.ip] }, status = if (local != null) {
                    activity.getString(R.string.node_topology_measured_time, timeText(deviceTime))
                } else activity.getString(
                    if (devicePending) R.string.node_topology_loading else R.string.node_topology_device_unavailable,
                ),
            )))
            copy.isEnabled = measured != null || local != null || candidates.isNotEmpty()
        }

        fun cancelQuery() {
            cancelNative?.invoke()
            cancelNative = null
            val currentJob = queryJob
            queryJob = null
            currentJob?.cancel()
        }

        fun startLookup() {
            if (!configurationLoaded || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
            val start = probeState()
            if (start == lastProbeState) return
            cancelQuery()
            lastProbeState = start
            exit = null
            deviceIp = null
            candidates = emptyList()
            geo = emptyMap()
            nodePending = true
            devicePending = true
            geoPending = false
            val config = configuration
            val service = start.binder
            val liveService = service?.takeIf { start.connected && start.selected == profileId && start.current == profileId }
            val probeExit = config?.supportsProbe == true
            exitStatus = if (probeExit) R.string.node_topology_loading else R.string.node_topology_exit_no_exact_route
            val exitRequest = UUID.randomUUID().toString()
            val dnsRequest = UUID.randomUUID().toString()
            val deviceRequest = UUID.randomUUID().toString()
            cancelNative = {
                if (probeExit) {
                    if (liveService != null) runCatching { liveService.cancelToolboxRequest(exitRequest) }
                    else runCatching { Libcore.cancelToolboxRequest(exitRequest) }
                }
                runCatching { Libcore.cancelToolboxRequest(dnsRequest) }
                runCatching { Libcore.cancelToolboxRequest(deviceRequest) }
            }
            queryJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    coroutineScope {
                        launch device@{
                            val ip = withContext(Dispatchers.IO) {
                                runCatching { Libcore.probeTopologyDeviceIP(deviceRequest) }.getOrDefault("")
                            }
                            if (probeState() != start) return@device
                            deviceIp = ip.takeIf(String::isIpAddress)?.let { Address(it) }
                            deviceTime = System.currentTimeMillis()
                            devicePending = false
                            renderResults()
                        }
                        launch node@{
                            if (probeExit) {
                                val answer = withContext(Dispatchers.IO) {
                                    if (liveService != null) {
                                        runCatching { liveService.probeNodeTopologyJson(profileId, exitRequest) }.getOrDefault("failed")
                                    } else {
                                        probeIsolatedExit(profileId, exitRequest)
                                    }
                                }
                                if (probeState() != start) return@node
                                val result = runCatching { JSONObject(answer) }.getOrNull()
                                val address = result?.optString("ip").orEmpty().takeIf(String::isIpAddress)?.let { Address(it) }
                                val entryIp = result?.optString("entry-ip").orEmpty().takeIf(String::isIpAddress)
                                val port = result?.optInt("entry-port") ?: 0
                                val peer = entryIp?.let { Address(it, port) }
                                exit = address?.let { MeasuredExit(it, peer, System.currentTimeMillis(), isolated = liveService == null) }
                                exitStatus = when (answer) {
                                    "inactive" -> R.string.node_topology_exit_connect_first
                                    "unavailable" -> R.string.node_topology_exit_no_exact_route
                                    "busy" -> R.string.node_topology_exit_busy
                                    else -> R.string.node_topology_exit_failed
                                }
                                renderResults()
                            }
                            val configured = config?.entry
                            if (exit?.entry == null && configured != null) {
                                val addresses = withContext(Dispatchers.IO) {
                                    if (configured.host.isIpAddress()) listOf(configured.host) else runCatching {
                                        val array = JSONArray(Libcore.resolveTopologyEntryCandidates(dnsRequest, configured.host))
                                        List(array.length()) { array.optString(it) }.filter(String::isIpAddress).distinct()
                                    }.getOrDefault(emptyList())
                                }
                                if (probeState() != start) return@node
                                candidates = addresses.map { Address(it, configured.port) }
                            }
                            nodePending = false
                            renderResults()
                        }
                    }
                    if (probeState() != start) return@launch
                    val entryAddresses = exit?.entry?.let(::listOf) ?: candidates
                    val addresses = (entryAddresses + listOfNotNull(exit?.address, deviceIp)).map { it.ip }.distinct()
                    if (addresses.isNotEmpty()) {
                        geoPending = true
                        renderResults()
                        val found = coroutineScope {
                            val permits = Semaphore(3)
                            addresses.map { ip ->
                                async {
                                    permits.withPermit { LandingIpManager.lookupIpGeo(ip, allowDirectLookup = !start.connected)?.let { ip to it } }
                                }
                            }.awaitAll().filterNotNull().toMap()
                        }
                        if (probeState() == start) geo = found
                    }
                } finally {
                    if (queryJob === coroutineContext[Job]) {
                        cancelNative = null
                        queryJob = null
                        geoPending = false
                        renderResults()
                    }
                }
            }
            renderResults()
            queryJob?.start()
        }

        copy.setOnClickListener {
            val summary = buildList {
                add(activity.getString(R.string.node_topology_title))
                exit?.entry?.let { add(activity.getString(R.string.node_topology_entry_measured, it.label(masked = true))) }
                exit?.let {
                    add(activity.getString(R.string.node_topology_exit_measured, it.address.label(masked = true), timeText(it.time)))
                }
                deviceIp?.let {
                    add(activity.getString(R.string.node_topology_device_exit_value, it.label(masked = true), timeText(deviceTime)))
                }
                if (configuration?.entry?.host?.isIpAddress() == true) {
                    candidates.singleOrNull()?.let {
                        add(activity.getString(R.string.node_topology_entry_configured, it.label(masked = true)))
                    }
                } else if (candidates.isNotEmpty()) {
                    add(activity.getString(
                        R.string.node_topology_entry_candidates, candidates.joinToString("\n") { it.label(masked = true) },
                    ))
                }
            }.joinToString("\n")
            val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.node_topology_title), summary))
        }
        renderResults()
        val strategyLabels = linkedMapOf<Long, MutableList<TextView>>()

        // A modal surface inside the current window. No nested platform popup/dialog window.
        val overlay = FrameLayout(activity).apply {
            tag = OVERLAY_TAG
            setBackgroundColor(if (darkSurface) 0x99000000.toInt() else 0x59000000)
            setPadding(dp(24), dp(12), dp(24), dp(12))
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fun close() {
            host.removeView(overlay)
        }
        overlay.setOnClickListener { close() }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(6))
            addView(TextView(activity).apply {
                setText(R.string.node_topology_title)
                textSize = 20f
                setTextColor(primaryText)
                setTypeface(typeface, Typeface.BOLD)
                ViewCompat.setAccessibilityHeading(this, true)
            })
        }
        val confirm = AppCompatButton(activity, null, android.R.attr.borderlessButtonStyle).apply {
            setText(android.R.string.ok)
            setTextColor(accentText)
            isAllCaps = false
            minimumHeight = dp(48)
            setOnClickListener { close() }
        }
        val footer = LinearLayout(activity).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(9), 0, dp(9), dp(5))
            addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(confirm, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val sheet = object : LinearLayout(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(dp(332), View.MeasureSpec.getSize(widthMeasureSpec))
                val height = minOf(dp(680), (View.MeasureSpec.getSize(heightMeasureSpec) * 0.90f).toInt())
                val exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
                val unconstrained = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                header.measure(exactWidth, unconstrained)
                footer.measure(exactWidth, unconstrained)
                scrollHeightLimit = (height - header.measuredHeight - footer.measuredHeight - dp(1)).coerceAtLeast(0)
                super.onMeasure(exactWidth, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusableInTouchMode = true
            background = GradientDrawable().apply {
                setColor(surface)
                cornerRadius = dp(22).toFloat()
            }
            elevation = dp(12).toFloat()
            addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(View(activity).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(primaryText, 26))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ViewCompat.setAccessibilityPaneTitle(sheet, activity.getString(R.string.node_topology_title))
        overlay.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(left = bars.left + dp(24), top = bars.top + dp(12), right = bars.right + dp(24), bottom = bars.bottom + dp(12))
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
                    Configuration(root.requireBean().name?.trim().orEmpty().ifBlank { unnamed }, preview, supported, configured)
                }.getOrNull()
            }
            configuration = result
            configurationLoaded = true
            nodeName.text = result?.let { activity.getString(R.string.node_topology_profile, it.name) }
            nodeName.isVisible = result != null
            val configuredHops = result?.hops
            configuredCard.removeAllViews()
            if (configuredHops == null) {
                paragraph(configuredCard, R.string.node_topology_config_unavailable)
            } else configuredHops.forEach { hop ->
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dp(2), 0, dp(2))
                }
                val rail = object : View(activity) {
                    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val x = width / 2f
                        val y = dp(10).toFloat()
                        val first = hop === configuredHops.first()
                        val last = hop === configuredHops.last()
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
            startLookup()
            renderResults()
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
                        lastPayload = null
                        lastParsed = null
                        startLookup()
                    }
                    if (!details.isVisible) {
                        lastConnectionState = null
                        delay(500)
                        continue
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
                                fun routeName(id: Long): String = if (id <= 0) unavailable else names.getOrPut(id) {
                                    val p = SagerDatabase.proxyDao.getById(id)
                                    if (p == null) unavailable
                                    else p.topologyName().ifBlank { unnamed }
                                }
                                val routes = root.getJSONArray("rows")
                                val rows = (0 until routes.length()).mapNotNull { i ->
                                    val row = routes.optJSONObject(i) ?: return@mapNotNull null
                                    val ids = row.optJSONArray("ids") ?: return@mapNotNull null
                                    val count = row.optInt("count")
                                    if (count <= 0) return@mapNotNull null
                                    val named = (0 until ids.length()).map { j -> routeName(ids.optLong(j, 0L)) }
                                    named.ifEmpty { listOf(unavailable) }.joinToString(" · ") to count
                                }
                                val groups = root.optJSONObject("strategies")
                                val strategies = strategyIds.asSequence().mapNotNull strategy@{ id ->
                                    val g = groups?.optJSONObject(id.toString()) ?: return@strategy null
                                    val members = g.getJSONArray("members")
                                    val membersText = (0 until members.length()).mapNotNull member@{ i ->
                                        val m = members.optJSONObject(i) ?: return@member null
                                        val member = routeName(m.optLong("id"))
                                        if (member == unavailable) return@member null
                                        activity.getString(R.string.node_topology_route_count, member, m.optInt("count"))
                                    }
                                    val unknown = g.optInt("unknown")
                                    val chosen = routeName(g.optLong("chosen"))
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
                    val current = state()
                    if (details.isVisible && current == start && (lastDisplay != live || lastConnectionState != start ||
                            observed.text == activity.getString(R.string.node_topology_loading))) {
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
                            live.total == 0 -> activity.getString(R.string.node_topology_no_connection)
                            else -> buildString {
                                appendLine(activity.getString(R.string.node_topology_active_total, live.total))
                                appendLine(activity.getString(R.string.node_topology_observed_note))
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
                    } else if (current != start) {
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
