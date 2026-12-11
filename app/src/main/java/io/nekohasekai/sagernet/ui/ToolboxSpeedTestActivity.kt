package io.nekohasekai.sagernet.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.icu.text.Transliterator
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.location.LocationManagerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

class ToolboxSpeedTestActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        private const val HISTORY_KEY = "toolbox_speedtest_history"
        private const val DIRECT_SERVER_KEY = "toolbox_speedtest_direct_server"
        private const val PROXY_SERVER_KEY = "toolbox_speedtest_proxy_server"
        private const val LEGACY_DIRECT_CITY_KEY = "toolbox_speedtest_direct_city"
        private const val LOCATION_ASKED_KEY = "toolbox_speedtest_location_asked"
        private const val PENDING_DIRECT_START = "pending_direct_speedtest_start"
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
        private val UPLOAD_COLOR = Color.parseColor("#7C4DFF")
        private val STOP_RED = Color.parseColor("#D93025")
        private val DONE_GREEN = Color.parseColor("#1E8E3E")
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
    private var metadataJob: Job? = null
    private var serverPicker: BottomSheetDialog? = null
    private var offlineStartDialog: androidx.appcompat.app.AlertDialog? = null
    private var nextServer: SpeedTestServerModel? = null
    private var nextServerResolvedAt = 0L
    private var runPinned = false
    private var closing = false
    private val mainlandNetwork: Boolean get() {
        val phone = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val country = runCatching { phone?.networkCountryIso }.getOrNull().orEmpty().ifBlank {
            runCatching { phone?.simCountryIso }.getOrNull().orEmpty()
        }
        val locale = Locale.getDefault()
        return country.ifBlank { locale.country }.equals("CN", ignoreCase = true) ||
            (country.isBlank() && locale.country.isBlank() && locale.language == "zh" && locale.script == "Hans")
    }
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
    private var directStartAfterPermission: Boolean? = null
    private val requestSpeedLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val allowOfflineDirect = directStartAfterPermission
        directStartAfterPermission = null
        if (!closing && allowOfflineDirect != null) startSpeedTest(allowOfflineDirect)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxSpeedtestBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val regionPreference = DataStore.profileCacheStore.getString(DIRECT_REGION_KEY)
        directRegion = DirectRegion.entries.firstOrNull { it.name == regionPreference } ?: DirectRegion.AUTO
        if (DataStore.profileCacheStore.getString(LEGACY_DIRECT_CITY_KEY) != null) {
            DataStore.profileCacheStore.remove(LEGACY_DIRECT_CITY_KEY)
        }
        directStartAfterPermission = savedInstanceState?.takeIf { it.containsKey(PENDING_DIRECT_START) }
            ?.getBoolean(PENDING_DIRECT_START)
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
        binding.speedGaugeView.setState(null, getString(R.string.toolbox_speed_ready), "Mbps", primaryColor(), isSpinning = false, showNeedlePointer = false)

        binding.speedNodeRow.setOnClickListener {
            if (!running && !cancelling) showRouteDialog()
        }
        binding.speedRuleRow.setOnClickListener {
            if (!running && !cancelling) showRouteDialog()
        }
        binding.speedServerRow.setOnClickListener {
            if (!running && effectiveProvider(usesProxy()) == "speedtest") {
                showServerPickerDialog()
            }
        }
        binding.speedSourceBadge.setOnClickListener {
            if (!running) showSourceDialog()
        }
        binding.speedStartBtn.setOnClickListener {
            if (running) stopSpeedTest() else startSpeedTest()
        }
        binding.speedCopyResult.setOnClickListener { copyResult() }

        connection.connect(this, this)
        probeTargetMetadata()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        directStartAfterPermission?.let { outState.putBoolean(PENDING_DIRECT_START, it) }
    }

    private fun primaryColor(): Int = getColorAttr(com.google.android.material.R.attr.colorPrimary)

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
        binding.speedSourceBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 28),
            dp2px(10).toFloat(),
        )
        binding.speedSourceBadge.setTextColor(ToolboxUiHelper.resolveReadableAccentTextColor(this, primary))

        binding.dlIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        binding.dlIconImg.imageTintList = ColorStateList.valueOf(primary)
        binding.ulIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(UPLOAD_COLOR, 28))
        binding.ulIconImg.imageTintList = ColorStateList.valueOf(UPLOAD_COLOR)
        binding.latIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 24))
        binding.latIconImg.imageTintList = ColorStateList.valueOf(primary)
        binding.jitIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(textPrimary, 18))
        binding.jitIconImg.imageTintList = ColorStateList.valueOf(getColorAttr(android.R.attr.textColorSecondary))

        binding.legendDlDot.background = ToolboxUiHelper.makeCircleDrawable(primary)
        binding.legendUlDot.background = ToolboxUiHelper.makeCircleDrawable(UPLOAD_COLOR)
    }

    private fun updateTileHighlights(phase: String) {
        val primary = primaryColor()
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val idleFill = ColorUtils.setAlphaComponent(textPri, 10)
        val radius = dp2px(14).toFloat()

        fun tileBg(fill: Int, strokeColor: Int? = null): GradientDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(fill)
            if (strokeColor != null) {
                setStroke(dp2px(1.5f.toInt()).coerceAtLeast(3), ColorUtils.setAlphaComponent(strokeColor, 140))
            }
        }

        binding.tileDownload.background = if (phase == "download") {
            tileBg(ColorUtils.setAlphaComponent(primary, 22), primary)
        } else {
            tileBg(idleFill)
        }
        binding.tileUpload.background = if (phase == "upload") {
            tileBg(ColorUtils.setAlphaComponent(UPLOAD_COLOR, 22), UPLOAD_COLOR)
        } else {
            tileBg(idleFill)
        }
        binding.tileLatency.background = if (phase == "latency") {
            tileBg(ColorUtils.setAlphaComponent(primary, 22), primary)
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

    private fun mainlandDirect(useProxy: Boolean): Boolean = !useProxy && when (directRegion) {
        DirectRegion.AUTO -> mainlandNetwork
        DirectRegion.MAINLAND -> true
        DirectRegion.GLOBAL -> false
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
    ): JSONObject = JSONObject().apply {
        put("provider", effectiveProvider(useProxy))
        put("direct", !useProxy)
        put("streams", streams)
        put("duration", duration)
        put("protocol", protocol)
        put("use-system-dns", useSystemDns)
        if (requestId != null) put("request-id", requestId)
        if (mainlandDirect(useProxy)) {
            put("server-country", "CN")
        }
        server?.let {
            put("server", JSONObject().apply {
                put("host", server.host)
                put("city", server.name)
                put("country", server.cc)
                put("sponsor", server.sponsor)
                server.distanceKm?.let { put("distance", it) }
            })
        }
    }

    private fun hasSpeedLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun currentSpeedLocation(): Location? {
        if (!hasSpeedLocationPermission()) return null
        val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val provider = runCatching {
            listOf("fused", LocationManager.NETWORK_PROVIDER).firstOrNull {
                it in manager.allProviders && manager.isProviderEnabled(it)
            }
        }.getOrNull() ?: return null
        return withTimeoutOrNull(2_500L) {
            suspendCancellableCoroutine { continuation ->
                val signal = androidx.core.os.CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                try {
                    LocationManagerCompat.getCurrentLocation(
                        manager, provider, signal, ContextCompat.getMainExecutor(this@ToolboxSpeedTestActivity),
                    ) { continuation.resume(it) }
                } catch (_: IllegalArgumentException) {
                    continuation.resume(null)
                } catch (_: SecurityException) {
                    continuation.resume(null)
                }
            }
        }
    }

    private suspend fun speedLocationAddress(location: Location): Address? {
        if (Build.VERSION.SDK_INT < 33 || !Geocoder.isPresent()) return null
        return withTimeoutOrNull(1_200L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    Geocoder(this@ToolboxSpeedTestActivity, Locale.ENGLISH).getFromLocation(
                        location.latitude, location.longitude, 1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                continuation.resume(addresses.firstOrNull())
                            }
                            override fun onError(errorMessage: String?) {
                                continuation.resume(null)
                            }
                        },
                    )
                } catch (_: IllegalArgumentException) {
                    continuation.resume(null)
                } catch (_: SecurityException) {
                    continuation.resume(null)
                }
            }
        }
    }

    private suspend fun addCurrentSpeedLocation(params: JSONObject, region: DirectRegion) {
        if (!params.optBoolean("direct") || params.optString("provider") != "speedtest" || params.has("server")) return
        val location = currentSpeedLocation() ?: return
        val address = if (region == DirectRegion.AUTO || params.optString("search").isBlank()) {
            speedLocationAddress(location)
        } else {
            null
        }
        params.put("origin", JSONObject().apply {
            put("latitude", location.latitude)
            put("longitude", location.longitude)
            put("city", address?.locality ?: address?.subAdminArea)
            put("region", address?.adminArea)
        })
        if (region == DirectRegion.AUTO) {
            val country = address?.countryCode
            if ("CN".equals(country, ignoreCase = true)) params.put("server-country", "CN")
            else if (!country.isNullOrBlank()) params.remove("server-country")
        }
    }

    private fun directorySearchAlias(search: String): String? {
        val city = search.trim().removeSuffix("市")
        val hasHan = city.any { it in '\u3400'..'\u9fff' }
        if (Build.VERSION.SDK_INT < 29 || !hasHan) return null
        return runCatching {
            Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC")
                .transliterate(city).replace(" ", "")
        }.getOrNull()?.takeIf { it != search && it.isNotBlank() }
    }

    private fun updateServerControl() {
        val canPickServer = (wantDirect || usesProxy()) && effectiveProvider(usesProxy()) == "speedtest"
        binding.speedServerChevron.isVisible = canPickServer
        binding.speedServerRow.isEnabled = canPickServer && !running && !cancelling
        binding.speedServerRow.isClickable = canPickServer && !running && !cancelling
        binding.speedServerRow.isFocusable = canPickServer && !running && !cancelling
        binding.speedServerRow.alpha = if (canPickServer && running) 0.5f else 1f
    }

    private fun refreshInfoCard() {
        if (running) return
        val svc = connection.service
        val connected = ToolboxUiHelper.isServiceConnected(svc)
        val profileName = if (connected && !wantDirect) {
            ProfileManager.getProfile(DataStore.selectedProxy)?.displayName().orEmpty()
        } else {
            ""
        }
        binding.speedNodeText.text = when {
            wantDirect -> getString(R.string.direct)
            !connected -> getString(R.string.toolbox_speed_follow_offline)
            profileName.isNotBlank() -> profileName
            else -> getString(R.string.proxy)
        }
        binding.speedRuleText.text = when {
            wantDirect -> getString(R.string.toolbox_direct_bypass_vpn)
            connected -> getString(R.string.toolbox_nat_route_follow)
            else -> getString(R.string.toolbox_speed_follow_offline)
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
        metadataJob?.cancel()
        metadataRequest?.cancel()
        metadataRequest = null
        val mySeq = ++probeSeq
        nextServer = null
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

        val params = speedTestParams(useProxy, requestId = request.id)
        val region = directRegion
        metadataJob = lifecycleScope.launch {
            addCurrentSpeedLocation(params, region)
            val paramsJson = params.toString()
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
            if (parsed != null && parsed.provider == "speedtest" && parsed.error.isBlank() && parsed.serverHost.isNotBlank()) {
                nextServer = SpeedTestServerModel(
                    parsed.serverHost, parsed.serverCity, parsed.serverCountry, parsed.serverSponsor,
                    0.0, parsed.serverDistanceKm,
                )
                nextServerResolvedAt = SystemClock.elapsedRealtime()
            }
            probedServerText = when {
                formatted.isNotBlank() && !useProxy && (parsed?.serverDistanceKm ?: 0.0) >= 500.0 ->
                    getString(R.string.toolbox_speed_distant_candidate, formatted)
                formatted.isNotBlank() -> getString(R.string.toolbox_speed_automatic_value, formatted)
                parsed?.error == "no-mainland-server" -> getString(R.string.toolbox_speed_mainland_unavailable)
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
            "upload" -> 2
            "done" -> 3
            else -> -1
        }
        steps.forEachIndexed { idx, (_, pair) ->
            val (dot, label) = pair
            when {
                activeIndex > idx -> {
                    dot.background = ToolboxUiHelper.makeCircleDrawable(DONE_GREEN)
                    label.setTextColor(DONE_GREEN)
                    label.setTypeface(null, Typeface.NORMAL)
                }
                activeIndex == idx -> {
                    val c = if (idx == 2) UPLOAD_COLOR else primary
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

    private fun showRouteDialog() {
        val followLabel = if (ToolboxUiHelper.isServiceConnected(connection.service)) {
            getString(R.string.toolbox_nat_route_follow)
        } else {
            getString(R.string.toolbox_speed_follow_offline)
        }
        val choices = arrayOf(followLabel, getString(R.string.toolbox_direct_bypass_vpn))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_speed_rule_label)
            .setSingleChoiceItems(choices, if (wantDirect) 1 else 0) { dialog, index ->
                wantDirect = index == 1
                DataStore.profileCacheStore.putString(ROUTE_KEY, wantDirect.toString())
                probedServerText = null
                probeTargetMetadata()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openSpeedtestCn() {
        val page = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.speedtest.cn/"))
        runCatching { startActivity(page) }.onFailure {
            Toast.makeText(this, R.string.toolbox_speed_web_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSourceDialog() {
        val useProxy = usesProxy()
        val mainland = mainlandDirect(useProxy)
        val preferred = sourcePreference(useProxy)
        val common = if (mainland) listOf("auto", "speedtest") else listOf("auto", "speedtest", "cloudflare")
        val choices = common.map {
            if (it == "auto") getString(R.string.toolbox_speed_region_auto) else providerDisplayName(it)
        }.plus(getString(R.string.toolbox_speed_more_sources)).toTypedArray()
        val checked = when {
            preferred in common -> common.indexOf(preferred)
            preferred == "apple" && !mainland -> common.size
            else -> 0
        }

        fun select(source: String) {
            if (useProxy) proxySource = source else directSource = source
            DataStore.profileCacheStore.putString(if (useProxy) PROXY_SOURCE_KEY else DIRECT_SOURCE_KEY, source)
            probedServerText = null
            probeTargetMetadata()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_speed_source_title)
            .setSingleChoiceItems(choices, checked) { dialog, index ->
                dialog.dismiss()
                if (index < common.size) {
                    select(common[index])
                } else {
                    val extra = if (mainland) listOf(getString(R.string.toolbox_speed_apple_region_required))
                        else listOf(getString(R.string.toolbox_speed_apple_auto))
                    val advanced = extra + getString(R.string.toolbox_speed_web_source)
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.toolbox_speed_more_sources)
                        .setItems(advanced.toTypedArray()) { _, selected ->
                            when {
                                selected == 1 -> openSpeedtestCn()
                                mainland -> showSettingsSheet()
                                else -> select("apple")
                            }
                        }
                        .setNegativeButton(R.string.toolbox_speed_back_sources) { _, _ -> showSourceDialog() }
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSettingsSheet() {
        var region = directRegion
        var streamCount = streams
        var seconds = duration
        var transport = protocol
        var systemDns = useSystemDns
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad + dp2px(8))
        }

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
            }.also { root.addView(it) }

        fun buildSegmentedRow(labels: List<String>, selectedIdx: Int, onSelect: (Int) -> Unit) {
            val track = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                background = ToolboxUiHelper.makeSegmentedTrackDrawable(this@ToolboxSpeedTestActivity)
                setPadding(dp2px(3), dp2px(3), dp2px(3), dp2px(3))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(54))
            }
            val views = labels.map { label ->
                TextView(this).apply {
                    text = label
                    textSize = 13f
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                }
            }
            views.forEachIndexed { idx, v ->
                v.setOnClickListener {
                    ToolboxUiHelper.stylePresetRow(views, idx, this@ToolboxSpeedTestActivity)
                    onSelect(idx)
                }
                track.addView(v)
            }
            ToolboxUiHelper.stylePresetRow(views, selectedIdx.coerceIn(0, views.lastIndex), this)
            root.addView(track)
        }

        addSectionTitle(R.string.toolbox_speed_direct_region)
        buildSegmentedRow(DirectRegion.entries.map { getString(it.label) }, region.ordinal) { index ->
            region = DirectRegion.entries[index]
        }

        root.addView(TextView(this).apply {
            setText(R.string.toolbox_speed_location_help)
            setTextColor(textSec)
            textSize = 12f
            setPadding(0, dp2px(6), 0, 0)
        })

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

        root.addView(SwitchMaterial(this).apply {
            setText(R.string.toolbox_speed_sys_dns)
            isChecked = systemDns
            minHeight = dp2px(48)
            setOnCheckedChangeListener { _, checked -> systemDns = checked }
        })

        val scroll = ScrollView(this).apply { addView(root) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_speed_settings_title)
            .setView(scroll)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.toolbox_speed_apply) { _, _ ->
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
                probedServerText = null
                probeTargetMetadata()
            }
            .show()
    }

    private fun showServerPickerDialog() {
        if (serverPicker?.isShowing == true) return
        val pickerSvc = connection.service
        val useProxy = usesProxy(pickerSvc)
        if (!wantDirect && (!useProxy || pickerSvc == null)) return
        val dialog = BottomSheetDialog(this)
        val primary = primaryColor()
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(18)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            TextView(this).apply {
                text = "${getString(R.string.toolbox_speed_pick_server)} (${providerDisplayName("speedtest")})"
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPri)
            },
        )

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
            background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 24))
            contentDescription = getString(R.string.toolbox_speed_search_server)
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

        val listLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp2px(8), 0, dp2px(8))
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(340))
            addView(listLayout)
        }
        container.addView(scroll)
        container.addView(MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(R.string.toolbox_speed_close)
            minHeight = dp2px(48)
            setOnClickListener { dialog.dismiss() }
        })

        var allServers: List<SpeedTestServerModel> = emptyList()
        var completedQuery: String? = null
        var isFetching = true
        var fetchSeq = 0
        var listStatus = "ok"
        var listRequest: DirectoryRequest? = null
        var listJob: Job? = null
        var searchDelay: Job? = null
        lateinit var fetchServers: (String) -> Unit

        fun renderList(filter: String) {
            listLayout.removeAllViews()
            val selected = activeServer(useProxy)
            val autoSelected = selected == null
            val autoRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp2px(48)
                val bgColor = if (autoSelected) ColorUtils.setAlphaComponent(primary, 24) else Color.TRANSPARENT
                background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                setPadding(dp2px(12), dp2px(11), dp2px(12), dp2px(11))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp2px(4)
                }
                addView(
                    TextView(this@ToolboxSpeedTestActivity).apply {
                        setText(R.string.toolbox_speed_server_auto)
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(if (autoSelected) primary else textPri)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
                if (autoSelected) {
                    addView(
                        ImageView(this@ToolboxSpeedTestActivity).apply {
                            setImageResource(R.drawable.ic_baseline_check_24)
                            imageTintList = ColorStateList.valueOf(primary)
                            layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
                        },
                    )
                }
                setOnClickListener {
                    if (useProxy != usesProxy()) {
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    pinServer(useProxy, null)
                    probedServerText = null
                    refreshInfoCard()
                    probeTargetMetadata()
                    dialog.dismiss()
                }
            }
            listLayout.addView(autoRow)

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
                val isSelected = selected?.host == srv.host
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp2px(48)
                    val bgColor = if (isSelected) ColorUtils.setAlphaComponent(primary, 24) else Color.TRANSPARENT
                    background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp2px(4)
                    }
                }
                val flag = ToolboxModels.countryCodeToFlag(srv.cc)
                val titleText = listOf(flag, srv.name.ifBlank { srv.cc }).filter { it.isNotBlank() }.joinToString(" ")
                val latLabel = when {
                    srv.ready == false -> getString(R.string.toolbox_speed_server_probe_failed)
                    srv.latency > 0 -> "${"%.0f".format(srv.latency)} ms"
                    else -> ""
                }
                val distanceLabel = srv.distanceKm?.let { getString(R.string.toolbox_speed_distance, it) }.orEmpty()
                val subText = listOf(srv.sponsor.ifBlank { srv.host }, distanceLabel, latLabel)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp2px(8)
                    }
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            text = titleText.ifBlank { srv.host }
                            textSize = 14f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(if (isSelected) primary else textPri)
                        },
                    )
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            text = subText
                            textSize = 12f
                            setTextColor(textSec)
                        },
                    )
                }
                row.addView(infoCol)
                if (isSelected) {
                    row.addView(
                        ImageView(this@ToolboxSpeedTestActivity).apply {
                            setImageResource(R.drawable.ic_baseline_check_24)
                            imageTintList = ColorStateList.valueOf(primary)
                            layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
                        },
                    )
                }
                if (srv.ready != false) row.setOnClickListener {
                    if (useProxy != usesProxy()) {
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    pinServer(useProxy, srv)
                    probedServerText = null
                    refreshInfoCard()
                    dialog.dismiss()
                }
                listLayout.addView(row)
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
                                else -> R.string.toolbox_speed_server_empty
                            })
                            textSize = 13f
                            minimumHeight = dp2px(48)
                            gravity = Gravity.CENTER
                            setTextColor(textSec)
                        },
                    )
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            setText(R.string.retry)
                            textSize = 13f
                            setTypeface(null, Typeface.BOLD)
                            setTextColor(primary)
                            background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(16).toFloat())
                            setPadding(dp2px(18), dp2px(8), dp2px(18), dp2px(8))
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = dp2px(10)
                            }
                            setOnClickListener {
                                fetchServers(searchInput.text?.toString().orEmpty())
                            }
                        },
                    )
                }
                listLayout.addView(emptyBox)
            }
        }

        fetchServers = { query ->
            searchDelay?.cancel()
            searchDelay = null
            listJob?.cancel()
            listRequest?.cancel()
            val request = DirectoryRequest(pickerSvc?.takeIf { useProxy })
            listRequest = request
            val seq = ++fetchSeq
            directorySummary.isVisible = false
            isFetching = true
            progress.isVisible = true
            renderList(query)

            val search = query.trim()
            val region = directRegion
            val params = speedTestParams(useProxy, server = null, requestId = request.id).apply {
                put("search", search)
                put("with-status", true)
            }

            listJob = lifecycleScope.launch(Dispatchers.IO) {
                directorySearchAlias(search)?.let { params.put("search-alias", it) }
                addCurrentSpeedLocation(params, region)
                val paramsJson = params.toString()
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
                        val regionLabel = if (params.optString("server-country") == "CN") {
                            getString(R.string.toolbox_speed_region_mainland)
                        } else getString(R.string.toolbox_speed_region_global)
                        directorySummary.text = getString(
                            R.string.toolbox_speed_directory_count, regionLabel,
                            response?.optInt("count", parsed.size) ?: parsed.size,
                            response?.optInt("usable", parsed.size) ?: parsed.size,
                        )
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
                listJob?.cancel()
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
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                fetchServers(searchInput.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        searchSubmitBtn.setOnClickListener {
            fetchServers(searchInput.text?.toString().orEmpty())
        }

        dialog.setContentView(container)
        dialog.setOnDismissListener {
            searchDelay?.cancel()
            listJob?.cancel()
            listRequest?.cancel()
            listRequest = null
            fetchSeq++
            if (serverPicker == dialog) serverPicker = null
        }
        serverPicker = dialog
        dialog.show()
        fetchServers("")
    }

    private fun showHistorySheet() {
        val dialog = BottomSheetDialog(this)
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(18)
        val items = ToolboxModels.parseSpeedTestHistory(DataStore.profileCacheStore.getString(HISTORY_KEY).orEmpty())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(this@ToolboxSpeedTestActivity).apply {
                    setText(R.string.toolbox_speed_history_title)
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPri)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                MaterialButton(this@ToolboxSpeedTestActivity, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                    setText(R.string.toolbox_speed_history_clear)
                    isAllCaps = false
                    isEnabled = items.isNotEmpty() && !running
                    setOnClickListener {
                        MaterialAlertDialogBuilder(this@ToolboxSpeedTestActivity)
                            .setTitle(R.string.toolbox_speed_clear_history_prompt)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.toolbox_speed_history_clear) { _, _ ->
                                DataStore.profileCacheStore.putString(HISTORY_KEY, "[]")
                                dialog.dismiss()
                            }
                            .show()
                    }
                },
            )
        }
        root.addView(header)

        if (items.isEmpty()) {
            root.addView(
                TextView(this).apply {
                    setText(R.string.toolbox_speed_history_empty)
                    textSize = 14f
                    setTextColor(textSec)
                    gravity = Gravity.CENTER
                    setPadding(0, dp2px(28), 0, dp2px(28))
                },
            )
        } else {
            val listLayout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val df = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            val tileFill = ColorUtils.setAlphaComponent(textPri, 10)
            for (item in items) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = ToolboxUiHelper.makePillDrawable(tileFill, dp2px(12).toFloat())
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp2px(8)
                    }
                }
                val routeDesc = if (item.direct) getString(R.string.direct) else item.outbound.ifBlank { getString(R.string.proxy) }
                card.addView(
                    TextView(this).apply {
                        text = "${providerDisplayName(item.provider)} · $routeDesc · ${item.serverLabel.ifBlank { item.exitIp }} · ${df.format(Date(item.timestamp))}"
                        textSize = 12f
                        setTextColor(textSec)
                    },
                )
                card.addView(
                    TextView(this).apply {
                        val proto = if (item.protocol.isNotBlank()) " · ${protocolDisplayName(item.protocol)}" else ""
                        text = "↓ ${"%.1f".format(item.download)} Mbps · ↑ ${"%.1f".format(item.upload)} Mbps · ${"%.0f".format(item.latency)} ms$proto"
                        textSize = 13.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(textPri)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp2px(3)
                        }
                    },
                )
                listLayout.addView(card)
            }
            root.addView(
                ScrollView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(340))
                    addView(listLayout)
                },
            )
        }

        dialog.setContentView(root)
        dialog.show()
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

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        val primary = primaryColor()
        ToolboxUiHelper.styleActionButton(
            binding.speedStartBtn,
            isRunning = isRunning,
            idleBgColor = primary,
            idleText = getString(R.string.toolbox_speed_start_cta),
            stopText = "■ ${getString(R.string.toolbox_stop)}",
        )
        val unlocked = !isRunning && !cancelling
        val controlsAlpha = if (unlocked) 1f else 0.5f
        binding.speedNodeRow.isEnabled = unlocked
        binding.speedNodeRow.isClickable = unlocked
        binding.speedNodeRow.alpha = controlsAlpha
        binding.speedRuleRow.isEnabled = unlocked
        binding.speedRuleRow.isClickable = unlocked
        binding.speedRuleRow.alpha = controlsAlpha
        binding.speedSourceBadge.isEnabled = unlocked
        binding.speedSourceBadge.isClickable = unlocked
        binding.speedSourceBadge.alpha = controlsAlpha
        updateServerControl()
        invalidateOptionsMenu()
        binding.speedStartBtn.isEnabled = !cancelling
    }

    private fun startSpeedTest(allowOfflineDirect: Boolean = false) {
        if (running || cancelling) return
        val svc = connection.service
        val useProxyInBg = usesProxy(svc)
        if (!wantDirect && !useProxyInBg && !allowOfflineDirect) {
            if (offlineStartDialog?.isShowing == true) return
            offlineStartDialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.toolbox_speed_follow_offline)
                .setMessage(R.string.toolbox_speed_confirm_direct)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.toolbox_speed_direct_once) { _, _ -> startSpeedTest(allowOfflineDirect = true) }
                .show()
            return
        }
        if (useProxyInBg && svc == null) {
            showRunFailure(R.string.toolbox_speed_route_lost)
            return
        }
        val pinned = activeServer(useProxyInBg)
        if (!useProxyInBg && pinned == null && effectiveProvider(false) == "speedtest" &&
            !hasSpeedLocationPermission() && !DataStore.profileCacheStore.getBoolean(LOCATION_ASKED_KEY, false)
        ) {
            DataStore.profileCacheStore.putBoolean(LOCATION_ASKED_KEY, true)
            directStartAfterPermission = allowOfflineDirect
            requestSpeedLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            return
        }
        if (directStartAfterPermission != null) return
        val freshCandidate = nextServer?.takeIf {
            useProxyInBg && SystemClock.elapsedRealtime() - nextServerResolvedAt < 45_000 &&
                effectiveProvider(useProxyInBg) == "speedtest"
        }
        val params = speedTestParams(useProxyInBg, server = pinned ?: freshCandidate)
        val region = directRegion
        runPinned = pinned != null
        if (!useProxyInBg) {
            binding.speedNodeText.setText(R.string.direct)
            binding.speedRuleText.setText(R.string.toolbox_direct_bypass_vpn)
            if (pinned == null && params.optString("provider") == "speedtest") {
                binding.speedServerText.setText(R.string.toolbox_speed_probing)
            }
        }
        binding.speedSourceBadge.text = providerDisplayName(effectiveProvider(useProxyInBg))
        runProxyService = svc?.takeIf { useProxyInBg }
        val primary = primaryColor()

        activeJob?.cancel()
        val mySeq = ++runSeq
        probeSeq++
        metadataJob?.cancel()
        metadataRequest?.cancel()
        metadataRequest = null
        probingMetadata = false

        lastState = null
        binding.speedCopyResult.isVisible = false
        historyRecordedForRun = false
        updateStepperUi("connecting")
        updateTileHighlights("latency")
        binding.speedGaugeView.setState(0.0, getString(R.string.toolbox_speed_phase_connecting), "Mbps", primary, isSpinning = true, showNeedlePointer = false)
        binding.speedPhaseNotice.isVisible = false
        binding.metricDownload.text = "— Mbps"
        binding.metricDownloadSub.isVisible = false
        binding.metricUpload.text = "— Mbps"
        binding.metricUploadSub.isVisible = false
        binding.metricIdleLatency.text = "— ms"
        binding.metricLoadedLatency.isVisible = false
        binding.metricJitter.text = "— ms"
        binding.speedBytesSummary.isVisible = false
        binding.speedDualChart.setSeries(emptyList(), emptyList(), primary, UPLOAD_COLOR)
        setRunningUi(true)

        val deadline = SystemClock.elapsedRealtime() + (duration * 2L + 50L) * 1000L

        activeJob = runOnDefaultDispatcher {
            addCurrentSpeedLocation(params, region)
            if (!isActive) return@runOnDefaultDispatcher
            val paramsJson = params.toString()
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
                    missing = if (snapshot == null || snapshot.serial == 0L) missing + 1 else 0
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
                    if (snapshot != null && snapshot.serial != 0L) {
                        onMainDispatcher {
                            if (canApplyRun(mySeq)) applyState(snapshot)
                        }
                        if (snapshot.phase == "done" || snapshot.error.isNotBlank()) break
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
                    if (finalState != null) applyState(finalState)
                    else showRunFailure(R.string.toolbox_error_network)
                }
            }
        }
    }

    private fun canApplyRun(seq: Int): Boolean = !isFinishing && !isDestroyed && running && seq == runSeq

    private fun leaveSpeedTest() {
        if (!running && !cancelling) {
            finish()
        } else if (running) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.toolbox_speed_exit_running)
                .setNegativeButton(R.string.toolbox_speed_continue, null)
                .setPositiveButton(R.string.toolbox_speed_stop_and_exit) { _, _ -> stopSpeedTest(exit = true) }
                .show()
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
        binding.speedGaugeView.setState(
            null,
            getString(R.string.toolbox_speed_stopped),
            "Mbps",
            primaryColor(),
            isSpinning = false,
            showNeedlePointer = false,
        )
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
        binding.speedGaugeView.setState(null, getString(R.string.error_title), "Mbps", STOP_RED, isSpinning = false, showNeedlePointer = false)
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
        val report = if (state != null && state.error.isBlank()) {
            ToolboxModels.formatSpeedTestReport(state.copy(exitIp = ""))
        } else {
            listOf(
                getString(R.string.toolbox_speed_test),
                binding.speedRuleText.text,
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
        if (!state.direct && state.outbound.isNotBlank() && state.outbound != "DIRECT") {
            binding.speedNodeText.text = state.outbound
        }

        updateStepperUi(state.phase)
        updateTileHighlights(state.phase)
        val phaseLabel = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_speed_phase_connecting)
            "latency" -> getString(R.string.toolbox_speed_phase_latency)
            "download" -> getString(R.string.toolbox_speed_phase_download)
            "upload" -> getString(R.string.toolbox_speed_phase_upload)
            else -> getString(R.string.toolbox_completed)
        }

        if (state.error.isNotBlank()) {
            if (state.error == "cancelled") {
                binding.speedGaugeView.setState(null, getString(R.string.toolbox_speed_stopped), "Mbps", primary, isSpinning = false, showNeedlePointer = false)
                binding.speedPhaseNotice.setText(R.string.toolbox_speed_partial_result)
                binding.speedPhaseNotice.isVisible = true
                updateStepperUi("")
                updateTileHighlights("")
                setRunningUi(false)
            } else {
                showRunFailure(when (state.error) {
                    "ratelimited" -> R.string.toolbox_speed_error_ratelimited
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
                binding.speedGaugeView.setState(0.0, phaseLabel, "Mbps", primary, isSpinning = true, showNeedlePointer = false)
            }
            "download" -> {
                binding.speedGaugeView.setState(state.speed, phaseLabel, "↓ Mbps", primary, isSpinning = false, showNeedlePointer = true)
            }
            "upload" -> {
                binding.speedGaugeView.setState(state.speed, phaseLabel, "↑ Mbps", UPLOAD_COLOR, isSpinning = false, showNeedlePointer = true)
            }
            else -> {
                val finalGauge = if (state.download > 0) state.download else maxOf(state.download, state.upload)
                binding.speedGaugeView.setState(finalGauge, phaseLabel, "Mbps", primary, isSpinning = false, showNeedlePointer = true)
            }
        }

        if (state.fallback) {
            val fallbackRes = if (state.protocol == "h2") R.string.toolbox_speed_fallback_h2 else R.string.toolbox_speed_fallback_h1
            binding.speedPhaseNotice.setText(fallbackRes)
            binding.speedPhaseNotice.isVisible = true
        } else {
            binding.speedPhaseNotice.isVisible = false
        }

        val dlCurve = if (state.downloadSamples.isNotEmpty()) state.downloadSamples else if (state.phase == "download") state.samples else emptyList()
        val ulCurve = if (state.uploadSamples.isNotEmpty()) state.uploadSamples else if (state.phase == "upload") state.samples else emptyList()
        binding.speedDualChart.setSeries(dlCurve, ulCurve, primary, UPLOAD_COLOR)

        val liveDl = if (state.phase == "download") state.speed else state.download
        val liveUl = if (state.phase == "upload") state.speed else state.upload

        binding.metricDownload.text = if (liveDl > 0) "${"%.1f".format(liveDl)} Mbps" else "— Mbps"
        if (state.downloadLatency >= 0) {
            binding.metricDownloadSub.text = getString(R.string.toolbox_speed_loaded_latency_value, state.downloadLatency)
            binding.metricDownloadSub.isVisible = true
        }
        binding.metricUpload.text = if (liveUl > 0) "${"%.1f".format(liveUl)} Mbps" else "— Mbps"
        if (state.uploadLatency >= 0) {
            binding.metricUploadSub.text = getString(R.string.toolbox_speed_loaded_latency_value, state.uploadLatency)
            binding.metricUploadSub.isVisible = true
        }
        binding.metricIdleLatency.text = if (state.latency >= 0) "${"%.1f".format(state.latency)} ms" else "— ms"
        if (state.rpm > 0) {
            binding.metricLoadedLatency.text = getString(R.string.toolbox_speed_responsiveness, state.rpm)
            binding.metricLoadedLatency.isVisible = true
        }
        binding.metricJitter.text = if (state.jitter >= 0 && state.latency >= 0) "${"%.1f".format(state.jitter)} ms" else "— ms"
        if (state.bytes >= 10_240L) {
            binding.speedBytesSummary.text = getString(R.string.toolbox_speed_data_used, ToolboxModels.formatBytes(state.bytes))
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
            binding.speedCopyResult.setText(R.string.toolbox_speed_copy_result)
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

    override fun onDestroy() {
        closing = true
        offlineStartDialog?.dismiss()
        serverPicker?.dismiss()
        metadataJob?.cancel()
        metadataRequest?.cancel()
        metadataRequest = null
        val shouldCancel = running
        val service = runProxyService
        runSeq++
        running = false
        activeJob?.cancel()
        activeJob = null
        if (shouldCancel) runOnDefaultDispatcher { cancelRun(service) }
        connection.disconnect(this)
        super.onDestroy()
    }
}
