package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.WindowCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.databinding.LayoutToolboxSpeedtestBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.SpeedTestHistoryItem
import io.nekohasekai.sagernet.utils.SpeedTestServerModel
import io.nekohasekai.sagernet.utils.SpeedTestStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong

class ToolboxSpeedTestActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        private const val HISTORY_KEY = "toolbox_speedtest_history"
        private const val DIRECT_SERVER_KEY = "toolbox_speedtest_direct_server"
        private const val PROXY_SERVER_KEY = "toolbox_speedtest_proxy_server"
        private const val DIRECT_REGION_KEY = "toolbox_speedtest_direct_region"
        private const val DIRECT_SOURCE_KEY = "toolbox_speedtest_direct_source"
        private const val PROXY_SOURCE_KEY = "toolbox_speedtest_proxy_source"
        private const val ROUTE_KEY = "toolbox_speedtest_bypass"
        private const val SETTINGS_KEY = "toolbox_speedtest_advanced_settings"
        private const val MAX_MISSING_SNAPSHOTS = 10
        private val proxyStartLock = Any()
        private const val MAX_HISTORY_ITEMS = 50
        private const val MENU_SOURCE = 101
        private const val MENU_HISTORY = 102
        private const val MENU_SETTINGS = 103
    }

    private enum class DirectRegion(val label: Int) {
        AUTO(R.string.toolbox_speed_region_auto),
        MAINLAND(R.string.toolbox_speed_region_mainland),
        GLOBAL(R.string.toolbox_speed_region_global),
    }

    private data class DirectoryRequest(val service: ISagerNetService?, val id: String = UUID.randomUUID().toString()) {
        fun cancel() {
            val binder = service
            if (binder == null) Libcore.cancelToolboxRequest(id)
            else runCatching { binder.cancelToolboxRequest(id) }
        }
    }

    private lateinit var binding: LayoutToolboxSpeedtestBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var historyRecordedForRun = false
    private var wantDirect = false
    private var directRegion = DirectRegion.AUTO
    private var metadataRequest: DirectoryRequest? = null
    private var serverPicker: BottomSheetDialog? = null
    private var offlineStartDialog: androidx.appcompat.app.AlertDialog? = null
    private var exitDialog: androidx.appcompat.app.AlertDialog? = null
    private var runPinned = false
    private var runWasDirect = false
    private var closing = false
    private var directSource = "auto"
    private var proxySource = "auto"
    private var protocol = "h1"
    private var streams = 8
    private var duration = 10
    private var useSystemDns = false
    private val selectedServers = mutableMapOf<Boolean, SpeedTestServerModel>()
    private var probedServerText: String? = null
    private var probeSeq = 0
    private var runSeq = 0
    private var activeJob: Job? = null
    private var probingMetadata = false
    private var lastState: SpeedTestStateModel? = null
    private var cancelling = false
    private var runProxyService: ISagerNetService? = null
    private var speedNotificationRunId: String? = null
    private var lastNotificationPhase: String? = null
    private var lastNotificationUpdate = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxSpeedtestBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val regionPreference = DataStore.profileCacheStore.getString(DIRECT_REGION_KEY)
        directRegion = DirectRegion.entries.firstOrNull { it.name == regionPreference } ?: DirectRegion.AUTO
        for (useProxy in listOf(false, true)) {
            val stored = DataStore.profileCacheStore.getString(serverPreferenceKey(useProxy)).orEmpty()
            ToolboxModels.parseSpeedTestServers("[$stored]").firstOrNull()?.let { selectedServers[useProxy] = it }
        }
        directSource = storedSource(DIRECT_SOURCE_KEY)
        proxySource = storedSource(PROXY_SOURCE_KEY)
        wantDirect = DataStore.profileCacheStore.getString(ROUTE_KEY) == "true"
        runCatching { JSONObject(DataStore.profileCacheStore.getString(SETTINGS_KEY).orEmpty()) }.getOrNull()?.let { settings ->
            streams = settings.optInt("streams", 8).takeIf { it == 1 || it == 8 } ?: 8
            duration = settings.optInt("duration", 10).takeIf { it in listOf(5, 10, 15, 20) } ?: 10
            protocol = settings.optString("protocol", "h1").takeIf { it in listOf("h1", "h2", "h3") } ?: "h1"
            useSystemDns = settings.optBoolean("use-system-dns")
        }

        findViewById<View>(R.id.appbar).setBackgroundColor(getColor(R.color.md3_background))
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_speed_test)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { leaveSpeedTest() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leaveSpeedTest()
        })

        ViewCompat.setOnApplyWindowInsetsListener(binding.speedScrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(12))
            insets
        }

        setupVisualStyles()
        refreshInfoCard()
        updateStepperUi("")
        updateTileHighlights("")
        setRunningUi(false)
        showReadyGauge()

        binding.speedRuleRow.setOnClickListener {
            if (running || cancelling) return@setOnClickListener
            wantDirect = !wantDirect
            DataStore.profileCacheStore.putString(ROUTE_KEY, wantDirect.toString())
            resetDisplayedResult()
            probeTargetMetadata()
        }
        binding.speedServerRow.setOnClickListener {
            if (!running && !cancelling && effectiveProvider(usesProxy()) == "speedtest") {
                showServerPickerDialog()
            }
        }
        binding.speedSourceBadge.setOnClickListener {
            if (!running && !cancelling) showSourceDialog()
        }
        binding.speedStartBtn.setOnClickListener {
            if (running) stopSpeedTest() else startSpeedTest()
        }
        binding.speedCopyResult.setOnClickListener { copyResult() }

        connection.connect(this, this)
        probeTargetMetadata()
    }

    private fun primaryColor(): Int = getColor(R.color.speed_accent)
    private val uploadColor get() = getColor(R.color.speed_upload)
    private val stopColor get() = getColor(R.color.speed_error)
    private val doneColor get() = getColor(R.color.speed_success)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SOURCE, 0, R.string.toolbox_speed_source_title)
            .setIcon(R.drawable.ic_baseline_speed_24)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, MENU_HISTORY, 1, R.string.toolbox_speed_history_title)
            .setIcon(R.drawable.ic_baseline_history_24)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, MENU_SETTINGS, 2, R.string.toolbox_speed_settings_title)
            .setIcon(R.drawable.ic_baseline_tune_24)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(MENU_SOURCE)?.isEnabled = !running && !cancelling
        menu.findItem(MENU_SETTINGS)?.isEnabled = !running && !cancelling
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_SOURCE -> {
                if (!running && !cancelling) showSourceDialog()
                true
            }
            MENU_HISTORY -> {
                showHistorySheet()
                true
            }
            MENU_SETTINGS -> {
                if (!running && !cancelling) showSettingsSheet()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupVisualStyles() {
        val primary = primaryColor()
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        binding.speedSourceBadge.background = rippleSurface(surfaceFill(primary, 20), 14)
        binding.speedSourceBadge.setTextColor(primary)
        binding.speedStartBtn.stateListAnimator = null
        binding.speedProgress.setIndicatorColor(primary)
        binding.speedProgress.trackColor = surfaceFill(primary, 26)
        binding.speedPhaseNotice.background = ToolboxUiHelper.makePillDrawable(surfaceFill(primary, 18), dp2px(12).toFloat())

        binding.dlIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        binding.dlIconImg.imageTintList = ColorStateList.valueOf(primary)
        binding.ulIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(uploadColor, 28))
        binding.ulIconImg.imageTintList = ColorStateList.valueOf(uploadColor)
        binding.latIconBg.background = ToolboxUiHelper.makeCircleDrawable(surfaceFill(primary, 24))
        binding.latIconImg.imageTintList = ColorStateList.valueOf(primary)
        binding.jitIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(textPrimary, 18))
        binding.jitIconImg.imageTintList = ColorStateList.valueOf(getColorAttr(android.R.attr.textColorSecondary))

        binding.legendDlDot.background = ToolboxUiHelper.makeCircleDrawable(primary)
        binding.legendUlDot.background = ToolboxUiHelper.makeCircleDrawable(uploadColor)
    }

    private fun setGauge(
        mbps: Double?,
        status: CharSequence,
        unit: String = "Mbps",
        color: Int = primaryColor(),
        spinning: Boolean = false,
    ) {
        binding.speedGaugeView.setReading(mbps, unit, color, spinning)
        if (binding.speedGaugeStatus.text != status) binding.speedGaugeStatus.text = status
        binding.speedGaugeStatus.setTextColor(if (mbps != null || spinning || color == stopColor) color
        else getColorAttr(android.R.attr.textColorSecondary))
        binding.speedGaugeView.contentDescription = mbps?.takeIf { it.isFinite() && it >= 0 }?.let {
            "${"%.1f".format(it)} $unit"
        }
        binding.speedGaugeView.importantForAccessibility = if (mbps != null) View.IMPORTANT_FOR_ACCESSIBILITY_YES
        else View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun surfaceFill(color: Int, alpha: Int): Int =
        ColorUtils.compositeColors(ColorUtils.setAlphaComponent(color, alpha), getColor(R.color.md3_surface))

    private fun rippleSurface(fill: Int, radius: Int): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(primaryColor(), 34)),
        ToolboxUiHelper.makePillDrawable(fill, dp2px(radius).toFloat()),
        null,
    )

    private fun updateTileHighlights(phase: String) {
        val primary = primaryColor()
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val idleFill = surfaceFill(textPri, 11)
        val radius = dp2px(14).toFloat()

        fun tileBg(fill: Int, strokeColor: Int? = null): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            if (strokeColor != null) {
                setStroke(dp2px(1), ColorUtils.setAlphaComponent(strokeColor, 140))
            }
        }

        binding.tileDownload.background = if (phase == "download") {
            tileBg(surfaceFill(primary, 19), primary)
        } else {
            tileBg(idleFill)
        }
        binding.tileUpload.background = if (phase == "upload") {
            tileBg(surfaceFill(uploadColor, 19), uploadColor)
        } else {
            tileBg(idleFill)
        }
        binding.tileLatency.background = if (phase == "latency") {
            tileBg(surfaceFill(primary, 19), primary)
        } else {
            tileBg(idleFill)
        }
        binding.tileJitter.background = tileBg(idleFill)
    }

    private fun providerDisplayName(p: String): String = when (p) {
        "apple" -> "Apple CDN"
        "speedtest" -> "Ookla Speedtest"
        else -> "Cloudflare"
    }

    private fun protocolDisplayName(proto: String): String = when (proto) {
        "h3" -> "HTTP/3 (QUIC)"
        "h2" -> "HTTP/2 (TCP)"
        else -> "HTTP/1.1 (TCP)"
    }

    private fun formatServerDisplay(state: SpeedTestStateModel?): String {
        if (state == null) return ""
        val flag = ToolboxModels.countryCodeToFlag(state.serverCountry)
        val text = listOf(state.serverCountry, state.serverColo, state.serverCity, state.serverSponsor)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")
        return listOf(flag, text).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun usesProxy(svc: ISagerNetService? = connection.service): Boolean =
        !wantDirect && ToolboxUiHelper.isServiceConnected(svc)

    private fun mainlandDirect(useProxy: Boolean): Boolean = !useProxy && directRegion == DirectRegion.MAINLAND

    private fun directoryCountry(useProxy: Boolean): String? = if (useProxy) null else when (directRegion) {
        DirectRegion.AUTO -> "auto"
        DirectRegion.MAINLAND -> "CN"
        DirectRegion.GLOBAL -> null
    }

    private fun storedSource(key: String): String =
        DataStore.profileCacheStore.getString(key)
            ?.takeIf { it in setOf("auto", "speedtest", "cloudflare", "apple") } ?: "auto"

    private fun serverPreferenceKey(useProxy: Boolean): String = if (useProxy) PROXY_SERVER_KEY else DIRECT_SERVER_KEY

    private fun pinServer(useProxy: Boolean, server: SpeedTestServerModel?) {
        val key = serverPreferenceKey(useProxy)
        if (server == null) {
            selectedServers.remove(useProxy)
            DataStore.profileCacheStore.putString(key, null)
        } else {
            selectedServers[useProxy] = server
            DataStore.profileCacheStore.putString(key, JSONObject().apply {
                put("host", server.host)
                put("name", server.name)
                put("cc", server.cc)
                put("sponsor", server.sponsor)
                server.distanceKm?.let { put("distance", it) }
            }.toString())
        }
    }

    private fun sourcePreference(useProxy: Boolean): String = if (useProxy) proxySource else directSource

    private fun effectiveProvider(useProxy: Boolean): String = when {
        mainlandDirect(useProxy) -> "speedtest"
        sourcePreference(useProxy) != "auto" -> sourcePreference(useProxy)
        useProxy -> "cloudflare"
        else -> "speedtest"
    }

    private fun activeServer(useProxy: Boolean): SpeedTestServerModel? = selectedServers[useProxy]?.takeIf {
        effectiveProvider(useProxy) == "speedtest" && (!mainlandDirect(useProxy) || it.cc.equals("CN", ignoreCase = true))
    }

    private fun speedTestParams(
        useProxy: Boolean,
        server: SpeedTestServerModel? = activeServer(useProxy),
        requestId: String? = null,
    ): String = JSONObject().apply {
        put("provider", effectiveProvider(useProxy))
        put("direct", !useProxy)
        put("streams", streams)
        put("duration", duration)
        put("protocol", protocol)
        put("use-system-dns", useSystemDns)
        if (requestId != null) put("request-id", requestId)
        directoryCountry(useProxy)?.let { put("server-country", it) }
        server?.let {
            put("server", JSONObject().apply {
                put("host", server.host)
                put("city", server.name)
                put("country", server.cc)
                put("sponsor", server.sponsor)
                server.distanceKm?.let { put("distance", it) }
            })
        }
    }.toString()

    private fun updateServerControl() {
        val useProxy = usesProxy()
        val canPickServer = (wantDirect || useProxy) && effectiveProvider(useProxy) == "speedtest"
        val available = canPickServer && !running && !cancelling
        binding.speedServerChevron.visibility = if (canPickServer) View.VISIBLE else View.INVISIBLE
        binding.speedServerRow.isEnabled = available
        binding.speedServerRow.isClickable = available
        binding.speedServerRow.isFocusable = available
        binding.speedServerRow.alpha = if (canPickServer && !available) 0.5f else 1f
    }

    private fun renderRouteStatus() {
        binding.speedRuleText.setText(if (wantDirect) R.string.toolbox_direct_bypass_vpn else R.string.toolbox_nat_route_follow)
        binding.speedRuleText.setTextColor(primaryColor())
        binding.speedRuleRow.contentDescription = getString(R.string.toolbox_speed_route_switch, binding.speedRuleText.text)
    }

    private fun showReadyGauge(connected: Boolean = ToolboxUiHelper.isServiceConnected(connection.service)) {
        setGauge(null, getString(if (wantDirect || connected) R.string.toolbox_speed_ready else R.string.ui_wait_connection))
    }

    private fun refreshInfoCard() {
        if (running || cancelling) return
        val svc = connection.service
        val connected = ToolboxUiHelper.isServiceConnected(svc)
        renderRouteStatus()
        if (lastState != null) return
        showReadyGauge(connected)
        val profileName = if (connected && !wantDirect) {
            ProfileManager.getProfile(DataStore.currentProfile)?.displayName().orEmpty()
        } else {
            ""
        }
        binding.speedNodeText.text = when {
            wantDirect -> getString(R.string.direct)
            !connected -> getString(R.string.toolbox_speed_proxy_disconnected)
            profileName.isNotBlank() -> profileName
            else -> getString(R.string.proxy)
        }

        val useProxy = usesProxy(svc)
        val server = activeServer(useProxy)
        binding.speedServerText.text = when {
            !wantDirect && !connected -> getString(R.string.toolbox_speed_selection_waiting)
            server != null -> {
                val flag = ToolboxModels.countryCodeToFlag(server.cc)
                val info = listOf(server.cc, server.name, server.sponsor).filter { it.isNotBlank() }.joinToString(" · ")
                val label = listOf(flag, info).filter { it.isNotBlank() }.joinToString(" ").ifBlank { server.host }
                getString(R.string.toolbox_speed_server_pinned, label)
            }
            !probedServerText.isNullOrBlank() -> probedServerText!!
            probingMetadata -> getString(R.string.toolbox_speed_probing)
            else -> getString(if (mainlandDirect(useProxy)) R.string.toolbox_speed_region_mainland else R.string.toolbox_speed_server_auto)
        }
        updateServerControl()

        val actualSource = providerDisplayName(effectiveProvider(useProxy))
        binding.speedSourceBadge.text = if (sourcePreference(useProxy) == "auto") {
            getString(R.string.toolbox_speed_automatic_value, actualSource)
        } else {
            actualSource
        }
        binding.speedSourceBadge.contentDescription = getString(R.string.toolbox_speed_change_source, binding.speedSourceBadge.text)
        val streamText = if (streams <= 1) getString(R.string.toolbox_speed_single_thread) else "${streams}x"
        val dnsTag = if (useSystemDns) " · ${getString(R.string.toolbox_speed_sys_dns)}" else ""
        val dirDuration = getString(R.string.toolbox_speed_duration_per_dir, duration)
        binding.speedConfigBadge.text = "${protocolDisplayName(protocol)} · $streamText · $dirDuration$dnsTag"
    }

    private fun probeTargetMetadata() {
        if (closing || running || cancelling) return
        metadataRequest?.cancel()
        metadataRequest = null
        val mySeq = ++probeSeq
        probedServerText = null
        probingMetadata = false

        val svc = connection.service
        val useProxy = usesProxy(svc)
        if ((!wantDirect && !useProxy) || (useProxy && svc == null) || activeServer(useProxy) != null) {
            refreshInfoCard()
            return
        }
        val request = DirectoryRequest(svc?.takeIf { useProxy })
        metadataRequest = request
        probingMetadata = true
        refreshInfoCard()

        val paramsJson = speedTestParams(useProxy, requestId = request.id)
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    if (request.service != null) request.service.probeActiveToolboxSpeedTestJson(paramsJson)
                    else Libcore.probeToolboxSpeedTest(paramsJson)
                }.getOrDefault("")
            }
            if (isFinishing || isDestroyed || mySeq != probeSeq) return@launch
            metadataRequest = null
            probingMetadata = false
            val parsed = ToolboxModels.parseSpeedTestState(raw)
            val formatted = formatServerDisplay(parsed)
            probedServerText = when {
                parsed?.error == "no-mainland-server" -> getString(R.string.toolbox_speed_mainland_unavailable)
                parsed?.error == "route-lost" -> getString(R.string.toolbox_speed_route_lost)
                parsed == null || parsed.error.isNotBlank() -> getString(R.string.toolbox_speed_auto_unavailable)
                formatted.isNotBlank() && !useProxy && (parsed?.serverDistanceKm ?: 0.0) >= 500.0 ->
                    getString(R.string.toolbox_speed_distant_candidate, formatted)
                formatted.isNotBlank() -> getString(R.string.toolbox_speed_automatic_value, formatted)
                else -> null
            }
            refreshInfoCard()
        }
    }

    private fun updateStepperUi(phase: String) {
        val primary = primaryColor()
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val mutedDot = ColorUtils.setAlphaComponent(textSec, 80)

        val steps = listOf(
            "latency" to (binding.stepLatencyDot to binding.stepLatencyLabel),
            "download" to (binding.stepDownloadDot to binding.stepDownloadLabel),
            "upload" to (binding.stepUploadDot to binding.stepUploadLabel),
        )
        val activeIndex = when (phase) {
            "connecting", "latency" -> 0
            "download" -> 1
            "upload", "partial" -> 2
            "done" -> 3
            else -> -1
        }
        steps.forEachIndexed { idx, (_, pair) ->
            val (dot, label) = pair
            when {
                activeIndex > idx -> {
                    dot.background = ToolboxUiHelper.makeCircleDrawable(doneColor)
                    label.setTextColor(doneColor)
                    label.setTypeface(null, Typeface.NORMAL)
                }
                activeIndex == idx -> {
                    val c = when {
                        phase == "partial" -> getColorAttr(com.google.android.material.R.attr.colorError)
                        idx == 2 -> uploadColor
                        else -> primary
                    }
                    dot.background = ToolboxUiHelper.makeCircleDrawable(c)
                    label.setTextColor(c)
                    label.setTypeface(null, Typeface.BOLD)
                }
                else -> {
                    dot.background = ToolboxUiHelper.makeCircleDrawable(mutedDot)
                    label.setTextColor(textSec)
                    label.setTypeface(null, Typeface.NORMAL)
                }
            }
        }
    }

    private fun openSpeedtestCn() {
        val page = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.speedtest.cn/"))
        runCatching { startActivity(page) }.onFailure {
            Toast.makeText(this, R.string.toolbox_speed_web_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun speedConfirmation(icon: Int): MaterialAlertDialogBuilder =
        MaterialAlertDialogBuilder(this, R.style.ThemeOverlay_OwnBox_Speed_Dialog).setIcon(icon)

    private fun speedSheet(title: CharSequence, subtitle: CharSequence? = null): SpeedSheet {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_OwnBox_Speed_Sheet)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(18), dp2px(9), dp2px(18), dp2px(10))
            isFocusableInTouchMode = true
        }
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        root.addView(View(this).apply {
            background = ToolboxUiHelper.makePillDrawable(surfaceFill(secondary, 65), dp2px(2).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp2px(34), dp2px(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp2px(6), 0, dp2px(4))
        }
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(TextView(this).apply {
            text = title
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(primaryText)
            ViewCompat.setAccessibilityHeading(this, true)
        })
        subtitle?.let {
            labels.addView(TextView(this).apply {
                text = it
                textSize = 13f
                setTextColor(secondary)
            })
        }
        header.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_dialog_close)
            imageTintList = ColorStateList.valueOf(secondary)
            contentDescription = getString(R.string.toolbox_speed_close)
            background = rippleSurface(surfaceFill(secondary, 12), 22)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(dp2px(48), dp2px(48)).apply { marginStart = dp2px(12) })
        root.addView(header)

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp2px(10))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp2px(6), 0, dp2px(6))
        }
        scroll.addView(content)
        val footer = LinearLayout(this).apply {
            gravity = Gravity.END
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp2px(6), 0, 0)
            isVisible = false
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            view.updatePadding(bottom = dp2px(10) + bottom)
            insets
        }
        dialog.setContentView(root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.maxWidth = dp2px(540)
        dialog.behavior.maxHeight = dp2px((resources.configuration.screenHeightDp * 0.92f).toInt())
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            dialog.window?.setDimAmount(0.44f)
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.apply {
                backgroundTintList = null
                background = GradientDrawable().apply {
                    val radius = dp2px(28).toFloat()
                    cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
                    setColor(getColor(R.color.md3_surface))
                }
            }
        }
        return SpeedSheet(dialog, root, scroll, content, footer)
    }

    private inner class SpeedSheet(
        val dialog: BottomSheetDialog,
        val root: LinearLayout,
        private val scroll: ScrollView,
        val content: LinearLayout,
        val footer: LinearLayout,
    ) {
        fun show(useFixedListHeight: Boolean = false) {
            val height = if (useFixedListHeight) {
                dp2px((resources.configuration.screenHeightDp * 0.55f).toInt().coerceIn(130, 440))
            } else {
                ViewGroup.LayoutParams.WRAP_CONTENT
            }
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height).apply {
                if (useFixedListHeight) weight = 1f
            })
            root.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            dialog.show()
            root.requestFocus()
        }
    }

    private fun speedChoice(
        title: CharSequence,
        detail: CharSequence,
        icon: Int,
        selected: Boolean = false,
        enabled: Boolean = true,
        action: (() -> Unit)? = null,
    ): View {
        val primary = primaryColor()
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val fill = surfaceFill(if (selected) primary else secondary, if (selected) 26 else 12)
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp2px(60)
            setPadding(dp2px(12), dp2px(9), dp2px(12), dp2px(9))
            background = if (action != null && enabled) rippleSurface(fill, 16)
            else ToolboxUiHelper.makePillDrawable(fill, dp2px(16).toFloat())
            isSelected = selected
            isEnabled = enabled
            if (action != null && enabled) {
                isFocusable = true
                setOnClickListener { action() }
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp2px(7)
            }
            addView(ImageView(this@ToolboxSpeedTestActivity).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(if (selected) primary else secondary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp2px(21), dp2px(21)).apply { marginEnd = dp2px(12) })
            val labels = LinearLayout(this@ToolboxSpeedTestActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@ToolboxSpeedTestActivity).apply {
                    text = title
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (selected) primary else getColorAttr(android.R.attr.textColorPrimary))
                })
                if (detail.isNotBlank()) addView(TextView(this@ToolboxSpeedTestActivity).apply {
                    text = detail
                    textSize = 12f
                    setTextColor(secondary)
                    setPadding(0, dp2px(2), 0, 0)
                })
            }
            addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) addView(ImageView(this@ToolboxSpeedTestActivity).apply {
                setImageResource(R.drawable.ic_baseline_check_24)
                imageTintList = ColorStateList.valueOf(primary)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp2px(20), dp2px(20)).apply { marginStart = dp2px(8) })
        }
    }

    private fun showSourceDialog() {
        val useProxy = usesProxy()
        val mainland = mainlandDirect(useProxy)
        val preferred = sourcePreference(useProxy)
        val choices = if (mainland) listOf("auto", "speedtest") else listOf("auto", "speedtest", "cloudflare", "apple")
        val selected = preferred.takeIf { it in choices } ?: "auto"
        val sheet = speedSheet(
            getString(R.string.toolbox_speed_source_title),
            getString(when {
                wantDirect -> R.string.toolbox_direct_bypass_vpn
                useProxy -> R.string.toolbox_nat_route_follow
                else -> R.string.toolbox_speed_follow_offline
            }),
        )
        choices.forEach { source ->
            val (description, icon) = when (source) {
                "speedtest" -> R.string.toolbox_speed_source_ookla to R.drawable.ic_baseline_speed_24
                "cloudflare" -> R.string.toolbox_speed_source_cloudflare to R.drawable.ic_file_cloud_queue
                "apple" -> R.string.toolbox_speed_source_apple to R.drawable.ic_baseline_dns_24
                else -> R.string.toolbox_speed_source_adaptive to R.drawable.solar_bolt_circle_linear
            }
            sheet.content.addView(speedChoice(
                title = if (source == "auto") getString(R.string.toolbox_speed_region_auto) else providerDisplayName(source),
                detail = getString(description),
                icon = icon,
                selected = source == selected,
            ) {
                if (useProxy == usesProxy()) {
                    if (useProxy) proxySource = source else directSource = source
                    DataStore.profileCacheStore.putString(if (useProxy) PROXY_SOURCE_KEY else DIRECT_SOURCE_KEY, source)
                    resetDisplayedResult()
                    probeTargetMetadata()
                }
                sheet.dialog.dismiss()
            })
        }
        sheet.content.addView(speedChoice(
            getString(R.string.toolbox_speed_open_web),
            getString(R.string.toolbox_speed_source_browser),
            R.drawable.ic_baseline_north_east_24,
        ) {
            sheet.dialog.dismiss()
            openSpeedtestCn()
        })
        sheet.show()
    }

    private fun showSettingsSheet() {
        var region = directRegion
        var streamCount = streams
        var seconds = duration
        var transport = protocol
        var systemDns = useSystemDns
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val sheet = speedSheet(getString(R.string.toolbox_speed_settings_title))
        val root = sheet.content
        val sections = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(sections)
        var group = sections

        fun addSectionTitle(resId: Int): TextView =
            TextView(this).apply {
                setText(resId)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textSec)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp2px(14); bottomMargin = dp2px(8) }
            }.also { group.addView(it) }

        fun buildSegmentedRow(labels: List<String>, selectedIdx: Int, onSelect: (Int) -> Unit) {
            val track = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = ToolboxUiHelper.makePillDrawable(surfaceFill(textSec, 15), dp2px(15).toFloat())
                setPadding(dp2px(3), dp2px(3), dp2px(3), dp2px(3))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            val views = labels.map { label ->
                TextView(this).apply {
                    text = label
                    textSize = 13f
                    gravity = Gravity.CENTER
                    minHeight = dp2px(46)
                    setPadding(0, dp2px(4), 0, dp2px(4))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
            }
            views.forEachIndexed { idx, v ->
                v.setOnClickListener {
                    styleSpeedOptions(views, idx)
                    onSelect(idx)
                }
                track.addView(v)
            }
            styleSpeedOptions(views, selectedIdx.coerceIn(0, views.lastIndex))
            group.addView(track)
        }

        fun addGroup(title: Int): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(12), dp2px(8), dp2px(12), dp2px(12))
            background = ToolboxUiHelper.makePillDrawable(surfaceFill(textSec, 8), dp2px(18).toFloat())
            sections.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp2px(10)
            })
            addView(TextView(this@ToolboxSpeedTestActivity).apply {
                setText(title)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(getColorAttr(android.R.attr.textColorPrimary))
                ViewCompat.setAccessibilityHeading(this, true)
            })
        }

        group = addGroup(R.string.toolbox_speed_settings_direct)
        addSectionTitle(R.string.toolbox_speed_direct_region)
        buildSegmentedRow(DirectRegion.entries.map { getString(it.label) }, region.ordinal) { index ->
            region = DirectRegion.entries[index]
        }
        group.addView(TextView(this).apply {
            setText(R.string.toolbox_speed_auto_location_help)
            setTextColor(textSec)
            textSize = 12f
            setPadding(0, dp2px(6), 0, 0)
        })

        group = addGroup(R.string.toolbox_speed_settings_transfer)
        addSectionTitle(R.string.toolbox_speed_conn_mode)
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_speed_single_thread), getString(R.string.toolbox_speed_multi_thread)),
            if (streamCount <= 1) 0 else 1,
        ) { idx ->
            streamCount = if (idx == 0) 1 else 8
        }

        addSectionTitle(R.string.toolbox_duration_label)
        val durVals = listOf(5, 10, 15, 20)
        buildSegmentedRow(
            durVals.map { "${it}s" },
            durVals.indexOf(seconds).takeIf { it >= 0 } ?: 1,
        ) { idx ->
            seconds = durVals[idx]
        }

        addSectionTitle(R.string.toolbox_speed_protocol)
        val protos = listOf("h1", "h2", "h3")
        buildSegmentedRow(
            protos.map(::protocolDisplayName),
            protos.indexOf(transport).coerceAtLeast(0),
        ) { idx ->
            transport = protos[idx]
        }

        group.addView(TextView(this).apply {
            setText(R.string.toolbox_speed_protocol_help)
            setTextColor(textSec)
            textSize = 12f
            setPadding(0, dp2px(6), 0, dp2px(4))
        })

        group.addView(SwitchMaterial(this).apply {
            setText(R.string.toolbox_speed_sys_dns)
            isChecked = systemDns
            minHeight = dp2px(48)
            setOnCheckedChangeListener { _, checked -> systemDns = checked }
        })

        sheet.footer.isVisible = true
        sheet.footer.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(android.R.string.cancel)
            isAllCaps = false
            minHeight = dp2px(48)
            setOnClickListener { sheet.dialog.dismiss() }
        })
        sheet.footer.addView(MaterialButton(this).apply {
            setText(R.string.toolbox_speed_apply)
            isAllCaps = false
            minHeight = dp2px(48)
            cornerRadius = dp2px(22)
            backgroundTintList = ColorStateList.valueOf(primaryColor())
            setTextColor(ToolboxUiHelper.resolveHighContrastForeground(primaryColor()))
            setOnClickListener {
                if (directRegion != region) pinServer(false, null)
                directRegion = region
                streams = streamCount
                duration = seconds
                protocol = transport
                useSystemDns = systemDns
                DataStore.profileCacheStore.putString(DIRECT_REGION_KEY, directRegion.name)
                val settings = JSONObject()
                    .put("streams", streams)
                    .put("duration", duration)
                    .put("protocol", protocol)
                    .put("use-system-dns", useSystemDns)
                DataStore.profileCacheStore.putString(SETTINGS_KEY, settings.toString())
                resetDisplayedResult()
                probeTargetMetadata()
                sheet.dialog.dismiss()
            }
        })
        sheet.show(useFixedListHeight = true)
    }

    private fun styleSpeedOptions(options: List<TextView>, selected: Int) {
        val primary = primaryColor()
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        options.forEachIndexed { index, option ->
            val active = index == selected
            option.isSelected = active
            val selectedFill = surfaceFill(primary, if (androidx.core.graphics.ColorUtils.calculateLuminance(secondary) > 0.5) 52 else 27)
            option.setTextColor(if (active) io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(this, primary, selectedFill) else secondary)
            option.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            option.background = rippleSurface(
                if (active) selectedFill else Color.TRANSPARENT, 12,
            )
        }
    }

    private fun showServerPickerDialog() {
        if (serverPicker?.isShowing == true) return
        val pickerSvc = connection.service
        val useProxy = usesProxy(pickerSvc)
        if (!wantDirect && (!useProxy || pickerSvc == null)) return
        val sheet = speedSheet(getString(R.string.toolbox_speed_pick_server), providerDisplayName("speedtest"))
        val dialog = sheet.dialog
        val container = sheet.root
        val listLayout = sheet.content
        val primary = primaryColor()
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPri, 12), dp2px(14).toFloat())
            setPadding(dp2px(12), dp2px(4), dp2px(6), dp2px(4))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp2px(12)
            }
        }
        searchBar.addView(
            ImageView(this).apply {
                setImageResource(R.drawable.ic_baseline_search_24)
                imageTintList = ColorStateList.valueOf(textSec)
                layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18)).apply { marginEnd = dp2px(8) }
            },
        )
        val searchInput = EditText(this).apply {
            setHint(R.string.toolbox_speed_search_server)
            textSize = 14f
            background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            isSingleLine = true
            maxLines = 1
            setPadding(0, dp2px(8), dp2px(8), dp2px(8))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val searchSubmitBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_baseline_arrow_forward_24)
            imageTintList = ColorStateList.valueOf(primary)
            background = rippleSurface(surfaceFill(primary, 24), 24)
            contentDescription = getString(R.string.toolbox_speed_search_action)
            setPadding(dp2px(7), dp2px(7), dp2px(7), dp2px(7))
            layoutParams = LinearLayout.LayoutParams(dp2px(48), dp2px(48))
        }
        searchBar.addView(searchInput)
        searchBar.addView(searchSubmitBtn)
        container.addView(searchBar)
        val directorySummary = TextView(this).apply {
            textSize = 12f
            setTextColor(textSec)
            setPadding(0, dp2px(8), 0, 0)
            isVisible = false
        }
        container.addView(directorySummary)

        val progress = ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp2px(28), dp2px(28)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp2px(16)
            }
        }
        container.addView(progress)

        var allServers: List<SpeedTestServerModel> = emptyList()
        var completedQuery: String? = null
        var isFetching = true
        var fetchSeq = 0
        var listStatus = "ok"
        var listRequest: DirectoryRequest? = null
        var searchDelay: Job? = null
        lateinit var fetchServers: (String) -> Unit

        fun renderList(filter: String) {
            listLayout.removeAllViews()
            val selected = activeServer(useProxy)
            val autoSelected = selected == null
            listLayout.addView(speedChoice(
                getString(R.string.toolbox_speed_server_auto),
                getString(R.string.toolbox_speed_server_auto_detail),
                R.drawable.ic_baseline_speed_24,
                selected = autoSelected,
            ) {
                if (useProxy == usesProxy()) {
                    pinServer(useProxy, null)
                    resetDisplayedResult()
                    probeTargetMetadata()
                }
                dialog.dismiss()
            })
            val q = filter.trim().lowercase(Locale.ROOT)
            val filtered = if (q.isEmpty() || q == completedQuery) {
                allServers
            } else {
                allServers.filter {
                    it.name.lowercase(Locale.ROOT).contains(q) ||
                        it.sponsor.lowercase(Locale.ROOT).contains(q) ||
                        it.cc.lowercase(Locale.ROOT).contains(q) ||
                        it.host.lowercase(Locale.ROOT).contains(q)
                }
            }
            for (srv in filtered) {
                val flag = ToolboxModels.countryCodeToFlag(srv.cc)
                val titleText = listOf(flag, srv.name.ifBlank { srv.cc }).filter { it.isNotBlank() }.joinToString(" ")
                val latLabel = when {
                    srv.ready == false -> getString(R.string.toolbox_speed_server_probe_failed)
                    srv.latency > 0 -> "${"%.0f".format(srv.latency)} ms"
                    else -> ""
                }
                val distanceLabel = srv.distanceKm?.let {
                    getString(
                        if (listStatus == "nearby") R.string.toolbox_speed_search_distance
                        else R.string.toolbox_speed_distance,
                        it,
                    )
                }.orEmpty()
                val subText = listOf(srv.sponsor.ifBlank { srv.host }, distanceLabel, latLabel)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                listLayout.addView(speedChoice(
                    title = titleText.ifBlank { srv.host },
                    detail = subText,
                    icon = R.drawable.ic_baseline_dns_24,
                    selected = selected?.host == srv.host,
                    enabled = srv.ready != false,
                ) {
                    if (useProxy == usesProxy()) {
                        pinServer(useProxy, srv)
                        resetDisplayedResult()
                        probeTargetMetadata()
                    }
                    dialog.dismiss()
                })
            }
            if (!isFetching && filtered.isEmpty()) {
                val emptyBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp2px(12), dp2px(22), dp2px(12), dp2px(12))
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            setText(when (listStatus) {
                                "timeout" -> R.string.toolbox_speed_directory_timeout
                                "unavailable" -> R.string.toolbox_speed_directory_unavailable
                                "unreachable" -> R.string.toolbox_speed_directory_unreachable
                                "no-mainland" -> R.string.toolbox_speed_mainland_unavailable
                                "route-lost" -> R.string.toolbox_speed_route_lost
                                else -> if (q.isNotEmpty()) R.string.toolbox_speed_search_empty else R.string.toolbox_speed_server_empty
                            })
                            textSize = 13f
                            minimumHeight = dp2px(48)
                            gravity = Gravity.CENTER
                            setTextColor(textSec)
                        },
                    )
                    if (listStatus != "ok" || q.isEmpty()) {
                        addView(MaterialButton(this@ToolboxSpeedTestActivity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                            setText(R.string.retry)
                            isAllCaps = false
                            minHeight = dp2px(48)
                            setTextColor(primary)
                            setOnClickListener { fetchServers(searchInput.text?.toString().orEmpty()) }
                        })
                    }
                }
                listLayout.addView(emptyBox)
                if (!useProxy) {
                    listLayout.addView(speedChoice(
                        getString(R.string.toolbox_speed_open_web),
                        getString(R.string.toolbox_speed_search_web_detail),
                        R.drawable.ic_baseline_north_east_24,
                    ) {
                        dialog.dismiss()
                        openSpeedtestCn()
                    })
                }
            }
        }

        fetchServers = { query ->
            searchDelay?.cancel()
            searchDelay = null
            listRequest?.cancel()
            val request = DirectoryRequest(pickerSvc?.takeIf { useProxy })
            listRequest = request
            val seq = ++fetchSeq
            directorySummary.isVisible = false
            isFetching = true
            progress.isVisible = true
            renderList(query)

            val paramsJson = JSONObject().apply {
                put("provider", "speedtest")
                put("search", query.trim())
                put("direct", !useProxy)
                put("with-status", true)
                put("request-id", request.id)
                put("use-system-dns", useSystemDns)
                directoryCountry(useProxy)?.let { put("server-country", it) }
            }.toString()

            lifecycleScope.launch(Dispatchers.IO) {
                val raw = runCatching {
                    if (request.service != null) request.service.listActiveToolboxSpeedTestServersJson(paramsJson)
                    else Libcore.listToolboxSpeedTestServers(paramsJson)
                }.getOrDefault("")
                val response = runCatching { JSONObject(raw) }.getOrNull()
                val parsed = ToolboxModels.parseSpeedTestServers(response?.optJSONArray("servers")?.toString().orEmpty())
                val status = response?.optString("status", "unavailable") ?: "unavailable"
                onMainDispatcher {
                    if (!dialog.isShowing || seq != fetchSeq) return@onMainDispatcher
                    if (useProxy != usesProxy()) {
                        dialog.dismiss()
                        return@onMainDispatcher
                    }
                    listRequest = null
                    isFetching = false
                    progress.isVisible = false
                    if (parsed.isNotEmpty()) {
                        val regionLabel = getString(when {
                            mainlandDirect(useProxy) -> R.string.toolbox_speed_region_mainland
                            !useProxy && directRegion == DirectRegion.AUTO -> R.string.toolbox_speed_region_auto
                            else -> R.string.toolbox_speed_region_global
                        })
                        val count = response?.optInt("count", parsed.size) ?: parsed.size
                        val usable = response?.optInt("usable", parsed.size) ?: parsed.size
                        directorySummary.text = if (status == "nearby") {
                            getString(R.string.toolbox_speed_search_nearby, query.trim(), usable)
                        } else {
                            getString(R.string.toolbox_speed_directory_count, regionLabel, count, usable)
                        }
                        directorySummary.isVisible = true
                    }
                    allServers = parsed
                    listStatus = status
                    completedQuery = query.trim().lowercase(Locale.ROOT)
                    renderList(searchInput.text?.toString().orEmpty())
                }
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString().orEmpty()
                listRequest?.cancel()
                listRequest = null
                fetchSeq++
                directorySummary.isVisible = false
                isFetching = true
                progress.isVisible = true
                renderList(query)
                searchDelay?.cancel()
                searchDelay = runOnMainDispatcher {
                    delay(400)
                    searchDelay = null
                    if (dialog.isShowing) fetchServers(query)
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        fun submitSearch() {
            dialog.window?.let { WindowCompat.getInsetsController(it, searchInput).hide(WindowInsetsCompat.Type.ime()) }
            fetchServers(searchInput.text?.toString().orEmpty())
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                submitSearch()
                true
            } else {
                false
            }
        }
        searchSubmitBtn.setOnClickListener { submitSearch() }

        dialog.setOnDismissListener {
            searchDelay?.cancel()
            listRequest?.cancel()
            listRequest = null
            fetchSeq++
            if (serverPicker == dialog) serverPicker = null
        }
        serverPicker = dialog
        sheet.show(useFixedListHeight = true)
        fetchServers("")
    }

    private fun showHistorySheet() {
        val items = ToolboxModels.parseSpeedTestHistory(DataStore.profileCacheStore.getString(HISTORY_KEY).orEmpty())
        val sheet = speedSheet(
            getString(R.string.toolbox_speed_history_title),
            if (items.isEmpty()) null else getString(R.string.toolbox_speed_history_count, items.size),
        )
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)

        if (items.isEmpty()) {
            sheet.content.addView(speedChoice(
                getString(R.string.toolbox_speed_history_empty),
                getString(R.string.toolbox_speed_history_empty_detail),
                R.drawable.ic_baseline_history_24,
            ))
        } else {
            val dateFormat = android.text.format.DateFormat.getMediumDateFormat(this)
            val timeFormat = android.text.format.DateFormat.getTimeFormat(this)
            for (item in items) {
                val date = Date(item.timestamp)
                val route = if (item.direct) getString(R.string.direct) else item.outbound.ifBlank { getString(R.string.proxy) }
                val server = item.serverLabel.ifBlank { item.exitIp }
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ToolboxUiHelper.makePillDrawable(surfaceFill(secondary, 12), dp2px(16).toFloat())
                    setPadding(dp2px(12), dp2px(11), dp2px(12), dp2px(11))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp2px(8)
                    }
                }
                card.addView(TextView(this).apply {
                    text = listOf(server, providerDisplayName(item.provider)).distinct()
                        .filter { it.isNotBlank() }.joinToString(" · ")
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(primaryText)
                })
                card.addView(TextView(this).apply {
                    text = listOf(
                        "${dateFormat.format(date)} ${timeFormat.format(date)}",
                        route,
                        protocolDisplayName(item.protocol).takeIf { item.protocol.isNotBlank() }.orEmpty(),
                    ).filter { it.isNotBlank() }.joinToString(" · ")
                    textSize = 12f
                    setTextColor(secondary)
                    setPadding(0, dp2px(3), 0, 0)
                })
                card.addView(TextView(this).apply {
                    text = "↓ ${"%.1f".format(item.download)} Mbps   ↑ ${"%.1f".format(item.upload)} Mbps   ${"%.0f".format(item.latency)} ms"
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(primaryColor())
                    setPadding(0, dp2px(9), 0, 0)
                })
                sheet.content.addView(card)
            }
            sheet.footer.isVisible = true
            sheet.footer.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                setText(R.string.toolbox_speed_history_clear)
                isAllCaps = false
                minHeight = dp2px(48)
                setTextColor(getColorAttr(com.google.android.material.R.attr.colorError))
                isEnabled = !running
                setOnClickListener {
                    speedConfirmation(R.drawable.ic_baseline_delete_24)
                        .setTitle(R.string.toolbox_speed_clear_history_prompt)
                        .setMessage(R.string.toolbox_speed_clear_history_body)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.toolbox_speed_history_clear) { _, _ ->
                            DataStore.profileCacheStore.putString(HISTORY_KEY, "[]")
                            sheet.dialog.dismiss()
                        }
                        .show()
                }
            })
        }
        sheet.show(useFixedListHeight = items.size > 3)
    }

    private fun saveHistoryIfDone(state: SpeedTestStateModel) {
        if (historyRecordedForRun || state.phase != "done" || state.error.isNotBlank()) return
        historyRecordedForRun = true
        val existing = ToolboxModels.parseSpeedTestHistory(DataStore.profileCacheStore.getString(HISTORY_KEY).orEmpty())
        val srvLabel = formatServerDisplay(state).ifBlank { state.serverHost }
        val entry = SpeedTestHistoryItem(
            timestamp = System.currentTimeMillis(),
            provider = state.provider.ifBlank { effectiveProvider(!state.direct) },
            direct = state.direct,
            outbound = state.outbound,
            serverLabel = srvLabel,
            exitIp = state.exitIp,
            protocol = state.protocol.ifBlank { protocol },
            download = state.download,
            upload = state.upload,
            latency = state.latency,
            jitter = state.jitter,
            bytes = state.bytes,
        )
        val updated = (listOf(entry) + existing).take(MAX_HISTORY_ITEMS)
        DataStore.profileCacheStore.putString(HISTORY_KEY, ToolboxModels.serializeSpeedTestHistory(updated))
    }

    private fun resetDisplayedResult() {
        lastState = null
        binding.speedCopyResult.isVisible = false
        binding.speedPhaseNotice.isVisible = false
        binding.metricDownload.text = "— Mbps"
        binding.metricDownloadSub.isVisible = false
        binding.metricUpload.text = "— Mbps"
        binding.metricUploadSub.isVisible = false
        binding.metricIdleLatency.text = "— ms"
        binding.metricLoadedLatency.isVisible = false
        binding.metricJitter.text = "— ms"
        binding.speedBytesSummary.isVisible = false
        binding.speedDualChart.setSeries(emptyList(), emptyList(), primaryColor(), uploadColor)
        binding.speedChartCard.isVisible = false
        binding.speedProgress.setProgressCompat(0, false)
        binding.speedStartBtn.setText(R.string.toolbox_speed_start_cta)
        showReadyGauge()
        updateStepperUi("")
        updateTileHighlights("")
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        binding.speedProgress.isVisible = isRunning
        if (!isRunning) {
            clearNotificationSpeed()
            renderRouteStatus()
        }
        val primary = primaryColor()
        val retry = binding.speedCopyResult.isVisible && lastState?.phase == "done"
        ToolboxUiHelper.styleActionButton(
            binding.speedStartBtn,
            isRunning = isRunning || cancelling,
            idleBgColor = surfaceFill(primary, 34),
            idleText = getString(if (retry) R.string.toolbox_speed_retest else R.string.toolbox_speed_start_cta),
            stopText = getString(if (cancelling) R.string.toolbox_speed_stopping else R.string.toolbox_stop),
            runningBgColor = surfaceFill(stopColor, 34),
            idleForeground = primary,
            runningForeground = stopColor,
        )
        binding.speedStartBtn.setIconResource(
            if (isRunning || cancelling) R.drawable.ic_notification_stop else R.drawable.ic_baseline_play_arrow_24,
        )
        binding.speedStartBtn.isEnabled = !cancelling
        val unlocked = !isRunning && !cancelling
        val controlsAlpha = if (unlocked) 1f else 0.5f
        binding.speedRuleRow.isEnabled = unlocked
        binding.speedRuleRow.isClickable = unlocked
        binding.speedRuleRow.alpha = controlsAlpha
        binding.speedSourceBadge.isEnabled = unlocked
        binding.speedSourceBadge.isClickable = unlocked
        binding.speedSourceBadge.alpha = controlsAlpha
        updateServerControl()
        invalidateOptionsMenu()
    }

    private fun startSpeedTest(allowOfflineDirect: Boolean = false) {
        if (running || cancelling) return
        val svc = connection.service
        val useProxyInBg = !allowOfflineDirect && usesProxy(svc)
        if (!wantDirect && !useProxyInBg && !allowOfflineDirect) {
            if (offlineStartDialog?.isShowing == true) return
            offlineStartDialog = speedConfirmation(R.drawable.ic_baseline_info_24)
                .setTitle(R.string.toolbox_speed_follow_offline)
                .setMessage(R.string.toolbox_speed_confirm_direct)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.toolbox_speed_direct_once) { _, _ -> startSpeedTest(allowOfflineDirect = true) }
                .create().also { dialog ->
                    dialog.setOnDismissListener { if (offlineStartDialog === dialog) offlineStartDialog = null }
                    dialog.show()
                }
            return
        }
        if (useProxyInBg && svc == null) {
            showRunFailure(R.string.toolbox_speed_route_lost)
            return
        }
        val requestId = UUID.randomUUID().toString()
        speedNotificationRunId = requestId
        lastNotificationPhase = null
        val paramsJson = speedTestParams(useProxyInBg, requestId = requestId)
        runPinned = activeServer(useProxyInBg) != null
        runWasDirect = !useProxyInBg
        resetDisplayedResult()
        if (useProxyInBg) {
            binding.speedNodeText.text = ProfileManager.getProfile(DataStore.currentProfile)
                ?.displayName().orEmpty().ifBlank { getString(R.string.proxy) }
        }
        if (!useProxyInBg) {
            binding.speedNodeText.setText(R.string.direct)
        }
        binding.speedSourceBadge.text = providerDisplayName(effectiveProvider(useProxyInBg))
        binding.speedServerText.setText(R.string.toolbox_speed_probing)
        runProxyService = svc?.takeIf { useProxyInBg }
        activeJob?.cancel()
        val mySeq = ++runSeq
        probeSeq++
        metadataRequest?.cancel()
        metadataRequest = null
        probingMetadata = false

        historyRecordedForRun = false
        updateStepperUi("connecting")
        updateTileHighlights("latency")
        setGauge(null, getString(R.string.toolbox_speed_phase_connecting), spinning = true)
        binding.speedPhaseNotice.isVisible = false
        setRunningUi(true)

        val deadline = SystemClock.elapsedRealtime() + (duration * 2L + 50L) * 1000L

        activeJob = runOnDefaultDispatcher {
            if (useProxyInBg) {
                val service = checkNotNull(svc)
                val started = synchronized(proxyStartLock) {
                    isActive && runCatching { service.startActiveToolboxSpeedTest(paramsJson) }.getOrDefault(false)
                }
                if (!started) {
                    onMainDispatcher {
                        if (canApplyRun(mySeq)) showRunFailure(R.string.toolbox_speed_route_lost)
                    }
                    return@runOnDefaultDispatcher
                }
                var missing = 0
                while (isActive) {
                    val snapshot = runCatching {
                        ToolboxModels.parseSpeedTestState(service.getActiveToolboxSpeedTestJson())
                    }.getOrNull()
                    val current = snapshot?.takeIf { it.requestId == requestId && it.serial != 0L }
                    missing = if (current == null) missing + 1 else 0
                    if (missing >= MAX_MISSING_SNAPSHOTS || SystemClock.elapsedRealtime() >= deadline) {
                        runCatching { service.cancelActiveToolboxSpeedTest() }
                        onMainDispatcher {
                            if (canApplyRun(mySeq)) {
                                val reason = if (missing >= MAX_MISSING_SNAPSHOTS) {
                                    R.string.toolbox_speed_route_lost
                                } else {
                                    R.string.toolbox_speed_run_timeout
                                }
                                showRunFailure(reason)
                            }
                        }
                        break
                    }
                    if (current != null) {
                        onMainDispatcher {
                            if (canApplyRun(mySeq)) applyState(current)
                        }
                        if (current.phase == "done" || current.error.isNotBlank()) break
                    }
                    delay(200)
                }
            } else {
                val cb = ToolboxCallback { raw ->
                    val parsed = ToolboxModels.parseSpeedTestState(raw.orEmpty()) ?: return@ToolboxCallback
                    if (parsed.phase != "done") {
                        runOnMainDispatcher { if (canApplyRun(mySeq)) applyState(parsed) }
                    }
                }
                val finalState = runCatching {
                    ToolboxModels.parseSpeedTestState(Libcore.startToolboxSpeedTest(paramsJson, cb))
                }.getOrNull()
                onMainDispatcher {
                    if (!canApplyRun(mySeq)) return@onMainDispatcher
                    if (finalState != null && finalState.requestId == requestId) applyState(finalState)
                    else showRunFailure(R.string.toolbox_error_network)
                }
            }
        }
    }

    private fun canApplyRun(seq: Int): Boolean = !isFinishing && !isDestroyed && running && seq == runSeq

    private fun leaveSpeedTest() {
        if (!running && !cancelling) {
            finish()
        } else if (running && exitDialog?.isShowing != true) {
            exitDialog = speedConfirmation(R.drawable.ic_baseline_speed_24)
                .setTitle(R.string.toolbox_speed_exit_running)
                .setMessage(R.string.toolbox_speed_exit_message)
                .setNegativeButton(R.string.toolbox_speed_continue, null)
                .setPositiveButton(R.string.toolbox_speed_stop_and_exit) { _, _ ->
                    if (running) stopSpeedTest(exit = true) else finish()
                }
                .create().also { dialog ->
                    dialog.setOnDismissListener { if (exitDialog === dialog) exitDialog = null }
                    dialog.show()
                }
        }
    }

    private fun stopSpeedTest(exit: Boolean = false) {
        if (!running) return
        cancelling = true
        runSeq++
        val job = activeJob
        val service = runProxyService
        activeJob = null
        runProxyService = null
        job?.cancel()
        lastState = null
        binding.speedCopyResult.isVisible = false
        setGauge(null, getString(R.string.toolbox_speed_stopped))
        binding.speedPhaseNotice.setText(R.string.toolbox_speed_partial_result)
        binding.speedPhaseNotice.isVisible = true
        updateStepperUi("")
        updateTileHighlights("")
        setRunningUi(false)
        runOnDefaultDispatcher {
            cancelRun(service)
            if (service == null && job != null && withTimeoutOrNull(250) { job.join() } == null) {
                // The scheduled JNI call may have entered after the first cancellation.
                cancelRun(null)
            }
            job?.join()
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                cancelling = false
                if (exit) finish() else setRunningUi(false)
            }
        }
    }

    private fun cancelRun(service: ISagerNetService?) {
        if (service == null) {
            Libcore.cancelToolboxSpeedTest()
        } else {
            synchronized(proxyStartLock) {
                runCatching { service.cancelActiveToolboxSpeedTest() }
            }
        }
    }

    private fun showRunFailure(reason: Int) {
        lastState = null
        setGauge(null, getString(R.string.error_title), color = stopColor)
        binding.speedPhaseNotice.setText(reason)
        binding.speedPhaseNotice.isVisible = true
        binding.speedCopyResult.setText(R.string.toolbox_speed_copy_diagnostics)
        binding.speedCopyResult.isVisible = true
        updateStepperUi("")
        updateTileHighlights("")
        setRunningUi(false)
    }

    private fun copyResult() {
        val state = lastState
        val report = if (state != null && (state.error.isBlank() || state.error == "upload-incomplete")) {
            val readings = ToolboxModels.formatSpeedTestReport(state.copy(exitIp = ""))
            if (state.error.isBlank()) readings else readings + "\n" + getString(R.string.toolbox_speed_upload_incomplete)
        } else {
            listOf(
                getString(R.string.toolbox_speed_test),
                if (runWasDirect) getString(R.string.toolbox_direct_bypass_vpn) else getString(R.string.toolbox_nat_route_follow),
                binding.speedSourceBadge.text,
                binding.speedConfigBadge.text,
                binding.speedPhaseNotice.text,
            ).joinToString("\n")
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.toolbox_speed_test), report))
        Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
    }

    private fun applyState(state: SpeedTestStateModel) {
        lastState = state
        updateNotificationSpeed(state)
        val primary = primaryColor()

        val srvText = formatServerDisplay(state)
        if (srvText.isNotBlank()) {
            probedServerText = srvText
            binding.speedServerText.text = when {
                runPinned -> getString(R.string.toolbox_speed_server_pinned, srvText)
                state.direct && (state.serverDistanceKm ?: 0.0) >= 500.0 ->
                    getString(R.string.toolbox_speed_distant_candidate, srvText)
                else -> getString(R.string.toolbox_speed_automatic_value, srvText)
            }
        }
        updateStepperUi(if (state.error == "upload-incomplete") "partial" else state.phase)
        updateTileHighlights(state.phase)
        val phaseLabel = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_speed_phase_connecting)
            "latency" -> getString(R.string.toolbox_speed_phase_latency)
            "download" -> getString(R.string.toolbox_speed_phase_download)
            "upload" -> getString(R.string.toolbox_speed_phase_upload)
            "done" -> getString(if (state.error == "upload-incomplete") R.string.toolbox_speed_partial else R.string.toolbox_completed)
            else -> getString(R.string.toolbox_speed_phase_connecting)
        }

        val partialUpload = state.error == "upload-incomplete"
        if (state.error.isNotBlank() && !partialUpload) {
            if (state.error == "cancelled") {
                setGauge(null, getString(R.string.toolbox_speed_stopped))
                binding.speedPhaseNotice.setText(R.string.toolbox_speed_partial_result)
                binding.speedPhaseNotice.isVisible = true
                updateStepperUi("")
                updateTileHighlights("")
                setRunningUi(false)
            } else {
                showRunFailure(when (state.error) {
                    "ratelimited" -> R.string.toolbox_speed_error_ratelimited
                    "route-lost" -> R.string.toolbox_speed_route_lost
                    "blocked" -> R.string.toolbox_speed_error_blocked
                    "timeout" -> R.string.toolbox_speed_run_timeout
                    "no-mainland-server" -> R.string.toolbox_speed_mainland_unavailable
                    else -> R.string.toolbox_error_network
                })
            }
            return
        }
        when (state.phase) {
            "connecting", "latency" -> {
                setGauge(null, phaseLabel, spinning = true)
            }
            "download" -> {
                setGauge(state.speed, phaseLabel, "↓ Mbps", primary)
            }
            "upload" -> {
                setGauge(state.speed, phaseLabel, "↑ Mbps", uploadColor)
            }
            else -> {
                val finalGauge = if (state.download > 0) state.download else maxOf(state.download, state.upload)
                setGauge(finalGauge, phaseLabel, color = if (partialUpload) stopColor else doneColor)
            }
        }

        if (partialUpload) {
            binding.speedPhaseNotice.setText(R.string.toolbox_speed_upload_incomplete)
            binding.speedPhaseNotice.isVisible = true
        } else if (state.fallback) {
            val fallbackRes = if (state.protocol == "h2") R.string.toolbox_speed_fallback_h2 else R.string.toolbox_speed_fallback_h1
            binding.speedPhaseNotice.setText(fallbackRes)
            binding.speedPhaseNotice.isVisible = true
        } else {
            binding.speedPhaseNotice.isVisible = false
        }

        val dlCurve = if (state.downloadSamples.isNotEmpty()) state.downloadSamples else if (state.phase == "download") state.samples else emptyList()
        val ulCurve = if (state.uploadSamples.isNotEmpty()) state.uploadSamples else if (state.phase == "upload") state.samples else emptyList()
        binding.speedDualChart.setSeries(dlCurve, ulCurve, primary, uploadColor)
        binding.speedChartCard.isVisible = dlCurve.isNotEmpty() || ulCurve.isNotEmpty() || state.bytes >= 10_240L
        binding.speedProgress.setProgressCompat((state.progress.coerceIn(0.0, 1.0) * 1000).toInt(), true)
        binding.speedProgress.setIndicatorColor(if (state.phase == "upload") uploadColor else primary)

        val liveDl = if (state.phase == "download") state.speed else state.download
        val liveUl = if (state.phase == "upload") state.speed else state.upload

        binding.metricDownload.text = if (liveDl > 0) "${"%.1f".format(liveDl)} Mbps" else "— Mbps"
        if (state.downloadLatency >= 0) {
            binding.metricDownloadSub.text = getString(R.string.toolbox_speed_loaded_latency_value, state.downloadLatency)
        }
        binding.metricDownloadSub.isVisible = state.downloadLatency >= 0
        binding.metricUpload.text = if (liveUl > 0) "${"%.1f".format(liveUl)} Mbps" else "— Mbps"
        if (state.uploadLatency >= 0) {
            binding.metricUploadSub.text = getString(R.string.toolbox_speed_loaded_latency_value, state.uploadLatency)
        }
        binding.metricUploadSub.isVisible = state.uploadLatency >= 0
        binding.metricIdleLatency.text = if (state.latency >= 0) "${"%.1f".format(state.latency)} ms" else "— ms"
        if (state.rpm > 0) {
            binding.metricLoadedLatency.text = getString(R.string.toolbox_speed_responsiveness, state.rpm)
        }
        binding.metricLoadedLatency.isVisible = state.rpm > 0
        binding.metricJitter.text = if (state.jitter >= 0 && state.latency >= 0) "${"%.1f".format(state.jitter)} ms" else "— ms"
        if (state.bytes >= 10_240L) {
            val dataUsed = getString(R.string.toolbox_speed_data_used, ToolboxModels.formatBytes(state.bytes))
            binding.speedBytesSummary.text = if (state.phase == "done" && state.downloadPeak > 0) {
                val up = if (state.uploadPeak > 0) "%.1f".format(state.uploadPeak) else "—"
                getString(R.string.toolbox_speed_peaks, state.downloadPeak, up) + "\n" + dataUsed
            } else dataUsed
            binding.speedBytesSummary.isVisible = true
        } else {
            binding.speedBytesSummary.isVisible = false
        }

        if (state.phase == "done") {
            updateTileHighlights("")
            saveHistoryIfDone(state)
            binding.speedConfigBadge.text = getString(
                R.string.toolbox_speed_actual_protocol,
                providerDisplayName(state.provider),
                protocolDisplayName(state.protocol),
            )
            binding.speedCopyResult.setText(if (partialUpload) R.string.toolbox_speed_copy_diagnostics else R.string.toolbox_speed_copy_result)
            binding.speedCopyResult.isVisible = true
            setRunningUi(false)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        if (!wantDirect) serverPicker?.dismiss()
        probedServerText = null
        refreshInfoCard()
        if (state == BaseService.State.Connected || state == BaseService.State.Stopped) {
            probeTargetMetadata()
        }
    }

    override fun onServiceConnected(service: ISagerNetService) {
        refreshInfoCard()
        probeTargetMetadata()
    }

    override fun onServiceDisconnected() {
        if (!wantDirect) serverPicker?.dismiss()
        probedServerText = null
        probeTargetMetadata()
    }

    private fun updateNotificationSpeed(state: SpeedTestStateModel) {
        val requestId = speedNotificationRunId ?: return
        if (state.requestId != requestId || state.error.isNotBlank()) return
        val upload = state.phase == "upload"
        if (!upload && state.phase != "download") return
        val interval = DataStore.speedInterval
        if (interval <= 0) return
        val service = connection.service ?: return
        val now = SystemClock.elapsedRealtime()
        if (state.phase == lastNotificationPhase && now - lastNotificationUpdate < interval) return
        val rate = if (state.speed.isFinite() && state.speed > 0) (state.speed * 125_000).roundToLong() else 0L
        runCatching {
            service.updateToolboxSpeedNotification(requestId, runWasDirect, if (upload) rate else 0L, if (upload) 0L else rate)
        }.onSuccess {
            lastNotificationPhase = state.phase
            lastNotificationUpdate = now
        }
    }

    private fun clearNotificationSpeed() {
        val requestId = speedNotificationRunId ?: return
        speedNotificationRunId = null
        runCatching { connection.service?.clearToolboxSpeedNotification(requestId) }
    }

    override fun onDestroy() {
        closing = true
        offlineStartDialog?.dismiss()
        exitDialog?.dismiss()
        serverPicker?.dismiss()
        metadataRequest?.cancel()
        metadataRequest = null
        val shouldCancel = running
        val service = runProxyService
        runSeq++
        running = false
        clearNotificationSpeed()
        activeJob?.cancel()
        activeJob = null
        if (shouldCancel) runOnDefaultDispatcher { cancelRun(service) }
        connection.disconnect(this)
        super.onDestroy()
    }
}
