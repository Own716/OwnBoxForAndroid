package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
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
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ToolboxSpeedTestActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        private const val HISTORY_KEY = "toolbox_speedtest_history"
        private const val DIRECT_REGION_KEY = "toolbox_speedtest_direct_region"
        private const val MAX_HISTORY_ITEMS = 50
        private const val MENU_SOURCE = 101
        private const val MENU_HISTORY = 102
        private const val MENU_SETTINGS = 103
        private const val MENU_COPY = 104
        private val UPLOAD_COLOR = Color.parseColor("#7C4DFF")
        private val STOP_RED = Color.parseColor("#D93025")
        private val DONE_GREEN = Color.parseColor("#1E8E3E")
    }

    private enum class DirectRegion(val label: Int) {
        AUTO(R.string.toolbox_speed_region_auto),
        MAINLAND(R.string.toolbox_speed_region_mainland),
        GLOBAL(R.string.toolbox_speed_region_global),
    }

    private lateinit var binding: LayoutToolboxSpeedtestBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var historyRecordedForRun = false
    private var wantDirect = false
    private var directRegion = DirectRegion.AUTO
    private val mainlandNetwork by lazy {
        val phone = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val country = runCatching { phone?.networkCountryIso }.getOrNull().orEmpty().ifBlank {
            runCatching { phone?.simCountryIso }.getOrNull().orEmpty()
        }
        val locale = Locale.getDefault()
        country.ifBlank { locale.country }.equals("CN", ignoreCase = true) ||
            (country.isBlank() && locale.country.isBlank() && locale.language == "zh" && locale.script == "Hans")
    }
    private var provider = "cloudflare"
    private var protocol = "h1"
    private var streams = 8
    private var duration = 10
    private var useSystemDns = false
    private var selectedServer: SpeedTestServerModel? = null
    private var probedServerText: String? = null
    private var probeSeq = 0
    private var runSeq = 0
    private var activeJob: Job? = null
    private var probingMetadata = false
    private var lastState: SpeedTestStateModel? = null
    private var copyMenuItem: MenuItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxSpeedtestBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val regionPreference = DataStore.profileCacheStore.getString(DIRECT_REGION_KEY)
        directRegion = DirectRegion.entries.firstOrNull { it.name == regionPreference } ?: DirectRegion.AUTO

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_speed_test)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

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
            if (!running) {
                wantDirect = !wantDirect
                probedServerText = null
                refreshInfoCard()
                probeTargetMetadata()
            }
        }
        binding.speedRuleRow.setOnClickListener {
            if (!running) showSettingsSheet()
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

        connection.connect(this, this)
        probeTargetMetadata()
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
        copyMenuItem = menu.add(0, MENU_COPY, 3, R.string.toolbox_copy)
            .setIcon(R.drawable.ic_content_copy)
            .apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                isVisible = (lastState != null)
            }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(MENU_SOURCE)?.isEnabled = !running
        menu.findItem(MENU_SETTINGS)?.isEnabled = !running
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_SOURCE -> {
                if (!running) showSourceDialog()
                true
            }
            MENU_HISTORY -> {
                showHistorySheet()
                true
            }
            MENU_SETTINGS -> {
                if (!running) showSettingsSheet()
                true
            }
            MENU_COPY -> {
                val state = lastState ?: return true
                val report = ToolboxModels.formatSpeedTestReport(state)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("SpeedTest", report))
                Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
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
        binding.speedSourceBadge.setTextColor(primary)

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
        "apple" -> "Apple"
        "speedtest" -> "Speedtest"
        else -> "Cloudflare"
    }

    private fun protocolDisplayName(proto: String): String = when (proto) {
        "h3" -> "HTTP/3"
        "h2" -> "HTTP/2"
        else -> "TCP"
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

    private fun effectiveProvider(useProxy: Boolean): String = if (useProxy) provider else "speedtest"

    private fun activeServer(useProxy: Boolean): SpeedTestServerModel? = selectedServer?.takeIf {
        effectiveProvider(useProxy) == "speedtest" && (!mainlandDirect(useProxy) || it.cc.equals("CN", ignoreCase = true))
    }

    private fun speedTestParams(useProxy: Boolean): String = JSONObject().apply {
        put("provider", effectiveProvider(useProxy))
        put("direct", !useProxy)
        put("streams", streams)
        put("duration", duration)
        put("protocol", protocol)
        put("use-system-dns", useSystemDns)
        if (mainlandDirect(useProxy)) put("server-country", "CN")
        activeServer(useProxy)?.let { server ->
            put("server", JSONObject().apply {
                put("host", server.host)
                put("city", server.name)
                put("country", server.cc)
                put("sponsor", server.sponsor)
            })
        }
    }.toString()

    private fun updateServerControl() {
        val canPickServer = effectiveProvider(usesProxy()) == "speedtest"
        binding.speedServerChevron.isVisible = canPickServer
        binding.speedServerRow.isEnabled = canPickServer && !running
        binding.speedServerRow.isClickable = canPickServer && !running
        binding.speedServerRow.isFocusable = canPickServer && !running
        binding.speedServerRow.alpha = if (canPickServer && running) 0.5f else 1f
    }

    private fun refreshInfoCard() {
        val svc = connection.service
        val connected = ToolboxUiHelper.isServiceConnected(svc)
        val profileName = ProfileManager.getProfile(DataStore.selectedProxy)?.displayName().orEmpty()
        binding.speedNodeText.text = when {
            wantDirect || !connected -> getString(R.string.direct)
            profileName.isNotBlank() -> profileName
            else -> getString(R.string.proxy)
        }
        binding.speedRuleText.text = when {
            wantDirect -> getString(R.string.toolbox_direct_bypass_vpn)
            connected -> getString(R.string.toolbox_nat_route_follow)
            else -> getString(R.string.toolbox_nat_route_disconnected)
        }
        val useProxy = usesProxy(svc)
        val server = activeServer(useProxy)
        binding.speedServerText.text = when {
            server != null -> {
                val flag = ToolboxModels.countryCodeToFlag(server.cc)
                val info = listOf(server.cc, server.name, server.sponsor).filter { it.isNotBlank() }.joinToString(" · ")
                listOf(flag, info).filter { it.isNotBlank() }.joinToString(" ").ifBlank { server.host }
            }
            !probedServerText.isNullOrBlank() -> probedServerText!!
            probingMetadata -> getString(R.string.toolbox_speed_probing)
            else -> getString(if (mainlandDirect(useProxy)) R.string.toolbox_speed_region_mainland else R.string.toolbox_speed_server_auto)
        }
        updateServerControl()

        binding.speedSourceBadge.text = providerDisplayName(effectiveProvider(useProxy))
        val streamText = if (streams <= 1) getString(R.string.toolbox_speed_single_thread) else "${streams}x"
        val dnsTag = if (useSystemDns) " · System DNS" else ""
        val dirDuration = getString(R.string.toolbox_speed_duration_per_dir, duration)
        binding.speedConfigBadge.text = "${protocolDisplayName(protocol)} · $streamText · $dirDuration$dnsTag"
    }

    private fun probeTargetMetadata() {
        if (running) return
        val svc = connection.service
        val useProxy = usesProxy(svc)
        val mySeq = ++probeSeq
        probingMetadata = true
        refreshInfoCard()

        val paramsJson = speedTestParams(useProxy)

        runOnDefaultDispatcher {
            val raw = runCatching {
                if (useProxy) svc!!.probeActiveToolboxSpeedTestJson(paramsJson)
                else Libcore.probeToolboxSpeedTest(paramsJson)
            }.getOrDefault("")
            val parsed = ToolboxModels.parseSpeedTestState(raw)
            val formatted = formatServerDisplay(parsed)
            onMainDispatcher {
                if (isFinishing || isDestroyed || mySeq != probeSeq) return@onMainDispatcher
                probingMetadata = false
                probedServerText = formatted.takeIf { it.isNotBlank() }
                    ?: if (parsed?.error == "no-mainland-server") getString(R.string.toolbox_speed_mainland_unavailable) else null
                if (parsed != null && !running && !parsed.direct && parsed.outbound.isNotBlank() && parsed.outbound != "DIRECT") {
                    binding.speedNodeText.text = parsed.outbound
                }
                refreshInfoCard()
            }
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

    private fun showSourceDialog() {
        if (!usesProxy()) {
            showSettingsSheet()
            return
        }
        val keys = arrayOf("cloudflare", "apple", "speedtest")
        val labels = arrayOf("Cloudflare", "Apple CDN", "Speedtest")
        val checked = keys.indexOf(provider).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_speed_source_title)
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                val picked = keys[which]
                if (picked != provider) {
                    provider = picked
                    selectedServer = null
                    probedServerText = null
                    refreshInfoCard()
                    probeTargetMetadata()
                }
                dlg.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val primary = primaryColor()
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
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
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(38))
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
                    refreshInfoCard()
                }
                track.addView(v)
            }
            ToolboxUiHelper.stylePresetRow(views, selectedIdx.coerceIn(0, views.lastIndex), this)
            root.addView(track)
        }

        root.addView(
            TextView(this).apply {
                setText(R.string.toolbox_speed_settings_title)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPri)
            },
        )

        addSectionTitle(R.string.toolbox_speed_rule_label)
        var updateServerSection = {}
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_nat_route_follow), getString(R.string.toolbox_direct_bypass_vpn)),
            if (wantDirect) 1 else 0,
        ) { idx ->
            wantDirect = (idx == 1)
            probedServerText = null
            probeTargetMetadata()
            updateServerSection()
        }

        addSectionTitle(R.string.toolbox_speed_direct_region)
        buildSegmentedRow(DirectRegion.entries.map { getString(it.label) }, directRegion.ordinal) { index ->
            directRegion = DirectRegion.entries[index]
            DataStore.profileCacheStore.putString(DIRECT_REGION_KEY, directRegion.name)
            probedServerText = null
            probeTargetMetadata()
            updateServerSection()
        }

        run {
            val serverTitle = addSectionTitle(R.string.toolbox_speed_server_label)
            val serverLabel = TextView(this).apply {
                textSize = 14f
                setTextColor(textPri)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val serverRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPri, 12), dp2px(12).toFloat())
                setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
                addView(serverLabel)
                addView(
                    TextView(this@ToolboxSpeedTestActivity).apply {
                        text = "›"
                        textSize = 18f
                        setTextColor(primary)
                    },
                )
                setOnClickListener {
                    dialog.dismiss()
                    showServerPickerDialog()
                }
            }
            root.addView(serverRow)
            updateServerSection = {
                val useProxy = usesProxy()
                val visible = effectiveProvider(useProxy) == "speedtest"
                serverTitle.isVisible = visible
                serverRow.isVisible = visible
                serverLabel.text = activeServer(useProxy)?.let {
                    listOf(it.sponsor, it.name).filter(String::isNotBlank).joinToString(" · ")
                } ?: getString(R.string.toolbox_speed_server_auto)
            }
            updateServerSection()
        }

        addSectionTitle(R.string.toolbox_speed_conn_mode)
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_speed_single_thread), getString(R.string.toolbox_speed_multi_thread)),
            if (streams <= 1) 0 else 1,
        ) { idx ->
            streams = if (idx == 0) 1 else 8
        }

        addSectionTitle(R.string.toolbox_duration_label)
        val durVals = listOf(5, 10, 15, 20)
        buildSegmentedRow(
            durVals.map { "${it}s" },
            durVals.indexOf(duration).takeIf { it >= 0 } ?: 1,
        ) { idx ->
            duration = durVals[idx]
        }

        addSectionTitle(R.string.toolbox_speed_protocol)
        val protos = listOf("h1", "h2", "h3")
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_speed_proto_h1), "HTTP/2", "HTTP/3"),
            protos.indexOf(protocol).coerceAtLeast(0),
        ) { idx ->
            protocol = protos[idx]
        }

        val dnsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp2px(16)
            }
            addView(
                TextView(this@ToolboxSpeedTestActivity).apply {
                    setText(R.string.toolbox_speed_sys_dns)
                    textSize = 14.5f
                    setTextColor(textPri)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(
                SwitchMaterial(this@ToolboxSpeedTestActivity).apply {
                    isChecked = useSystemDns
                    setOnCheckedChangeListener { _, checked ->
                        useSystemDns = checked
                        refreshInfoCard()
                    }
                },
            )
        }
        root.addView(dnsRow)

        val scroll = ScrollView(this).apply { addView(root) }
        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun showServerPickerDialog() {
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
            layoutParams = LinearLayout.LayoutParams(dp2px(34), dp2px(34))
        }
        searchBar.addView(searchInput)
        searchBar.addView(searchSubmitBtn)
        container.addView(searchBar)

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

        var allServers: List<SpeedTestServerModel> = emptyList()
        var completedQuery: String? = null
        var isFetching = true
        var fetchSeq = 0
        lateinit var fetchServers: (String) -> Unit

        fun renderList(filter: String) {
            listLayout.removeAllViews()
            val useProxy = usesProxy()
            val selected = activeServer(useProxy)
            val autoSelected = selected == null
            val autoRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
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
                    selectedServer = null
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
                    val bgColor = if (isSelected) ColorUtils.setAlphaComponent(primary, 24) else Color.TRANSPARENT
                    background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp2px(4)
                    }
                }
                val flag = ToolboxModels.countryCodeToFlag(srv.cc)
                val titleText = listOf(flag, srv.name.ifBlank { srv.cc }).filter { it.isNotBlank() }.joinToString(" ")
                val latLabel = if (srv.latency > 0) "${"%.0f".format(srv.latency)} ms" else ""
                val subText = listOf(srv.sponsor.ifBlank { srv.host }, latLabel).filter { it.isNotBlank() }.joinToString(" · ")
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
                row.setOnClickListener {
                    selectedServer = srv
                    probedServerText = null
                    provider = "speedtest"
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
                            setText(if (mainlandDirect(useProxy)) R.string.toolbox_speed_mainland_unavailable else R.string.toolbox_speed_server_empty)
                            textSize = 13f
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
            val seq = ++fetchSeq
            isFetching = true
            progress.isVisible = true
            renderList(query)

            val svc = connection.service
            val useProxy = usesProxy(svc)
            val paramsJson = JSONObject().apply {
                put("provider", "speedtest")
                put("search", query.trim())
                put("direct", !useProxy)
                put("use-system-dns", useSystemDns)
                if (mainlandDirect(useProxy)) put("server-country", "CN")
            }.toString()

            runOnDefaultDispatcher {
                val raw = runCatching {
                    if (useProxy) svc!!.listActiveToolboxSpeedTestServersJson(paramsJson)
                    else Libcore.listToolboxSpeedTestServers(paramsJson)
                }.getOrDefault("")
                val parsed = ToolboxModels.parseSpeedTestServers(raw)
                onMainDispatcher {
                    if (!dialog.isShowing || seq != fetchSeq) return@onMainDispatcher
                    isFetching = false
                    progress.isVisible = false
                    allServers = parsed
                    completedQuery = query.trim().lowercase(Locale.ROOT)
                    renderList(searchInput.text?.toString().orEmpty())
                }
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (allServers.isNotEmpty()) {
                    renderList(s?.toString().orEmpty())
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
        dialog.show()
        fetchServers("")
    }

    private fun showHistorySheet() {
        val dialog = BottomSheetDialog(this)
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(18)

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
                    setOnClickListener {
                        DataStore.profileCacheStore.putString(HISTORY_KEY, "[]")
                        dialog.dismiss()
                    }
                },
            )
        }
        root.addView(header)

        val items = ToolboxModels.parseSpeedTestHistory(DataStore.profileCacheStore.getString(HISTORY_KEY).orEmpty())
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
        val controlsAlpha = if (isRunning) 0.5f else 1f
        binding.speedNodeRow.isEnabled = !isRunning
        binding.speedNodeRow.isClickable = !isRunning
        binding.speedNodeRow.alpha = controlsAlpha
        binding.speedRuleRow.isEnabled = !isRunning
        binding.speedRuleRow.isClickable = !isRunning
        binding.speedRuleRow.alpha = controlsAlpha
        binding.speedSourceBadge.isEnabled = !isRunning
        binding.speedSourceBadge.isClickable = !isRunning
        binding.speedSourceBadge.alpha = controlsAlpha
        updateServerControl()
        invalidateOptionsMenu()
        copyMenuItem?.isVisible = (lastState != null)
    }

    private fun startSpeedTest() {
        val svc = connection.service
        val useProxyInBg = usesProxy(svc)
        val primary = primaryColor()

        activeJob?.cancel()
        val mySeq = ++runSeq
        probeSeq++
        probingMetadata = false

        lastState = null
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

        val paramsJson = speedTestParams(useProxyInBg)

        activeJob = runOnDefaultDispatcher {
            if (useProxyInBg) {
                val started = runCatching { svc!!.startActiveToolboxSpeedTest(paramsJson) }.getOrDefault(false)
                if (!started) {
                    onMainDispatcher {
                        if (!isFinishing && !isDestroyed && mySeq == runSeq) {
                            binding.speedGaugeView.setState(null, getString(R.string.error_title), "Mbps", primary, isSpinning = false, showNeedlePointer = false)
                            binding.speedPhaseNotice.setText(R.string.error_title)
                            binding.speedPhaseNotice.isVisible = true
                            setRunningUi(false)
                        }
                    }
                    return@runOnDefaultDispatcher
                }
                while (running && mySeq == runSeq) {
                    val snapJson = runCatching { svc!!.getActiveToolboxSpeedTestJson() }.getOrDefault("{}")
                    val snap = ToolboxModels.parseSpeedTestState(snapJson)
                    onMainDispatcher {
                        if (!isFinishing && !isDestroyed && running && mySeq == runSeq && snap != null) {
                            applyState(snap)
                        }
                    }
                    if (snap?.phase == "done") break
                    delay(200)
                }
                onMainDispatcher {
                    if (!isFinishing && !isDestroyed && mySeq == runSeq) setRunningUi(false)
                }
            } else {
                val cb = ToolboxCallback { stateJson ->
                    if (stateJson.isNullOrBlank() || !running || mySeq != runSeq) return@ToolboxCallback
                    val parsed = ToolboxModels.parseSpeedTestState(stateJson) ?: return@ToolboxCallback
                    runOnMainDispatcher {
                        if (!isFinishing && !isDestroyed && running && mySeq == runSeq) applyState(parsed)
                    }
                }
                val finalJson = Libcore.startToolboxSpeedTest(paramsJson, cb)
                val finalState = ToolboxModels.parseSpeedTestState(finalJson)
                onMainDispatcher {
                    if (isFinishing || isDestroyed || mySeq != runSeq) return@onMainDispatcher
                    if (finalState != null) applyState(finalState)
                    setRunningUi(false)
                }
            }
        }
    }

    private fun stopSpeedTest() {
        runSeq++
        running = false
        activeJob?.cancel()
        activeJob = null
        Libcore.cancelToolboxSpeedTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveToolboxSpeedTest() }
        }
        binding.speedGaugeView.setState(
            null,
            getString(R.string.toolbox_speed_ready),
            "Mbps",
            primaryColor(),
            isSpinning = false,
            showNeedlePointer = false,
        )
        binding.speedPhaseNotice.isVisible = false
        updateStepperUi("")
        updateTileHighlights("")
        setRunningUi(false)
    }

    private fun applyState(state: SpeedTestStateModel) {
        lastState = state
        copyMenuItem?.isVisible = true
        val primary = primaryColor()

        val srvText = formatServerDisplay(state)
        if (srvText.isNotBlank()) {
            probedServerText = srvText
            binding.speedServerText.text = srvText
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
                binding.speedGaugeView.setState(
                    null,
                    getString(R.string.toolbox_speed_ready),
                    "Mbps",
                    primary,
                    isSpinning = false,
                    showNeedlePointer = false,
                )
                binding.speedPhaseNotice.isVisible = false
            } else {
                binding.speedGaugeView.setState(
                    null,
                    getString(R.string.error_title),
                    "Mbps",
                    STOP_RED,
                    isSpinning = false,
                    showNeedlePointer = false,
                )
                binding.speedPhaseNotice.text = when (state.error) {
                    "ratelimited" -> getString(R.string.toolbox_speed_error_ratelimited)
                    "blocked" -> getString(R.string.toolbox_speed_error_blocked)
                    "no-mainland-server" -> getString(R.string.toolbox_speed_mainland_unavailable)
                    else -> getString(R.string.toolbox_error_network)
                }
                binding.speedPhaseNotice.isVisible = true
            }
            updateStepperUi("")
            updateTileHighlights("")
            setRunningUi(false)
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
            binding.metricDownloadSub.text = "Loaded ${"%.0f".format(state.downloadLatency)} ms"
            binding.metricDownloadSub.isVisible = true
        }
        binding.metricUpload.text = if (liveUl > 0) "${"%.1f".format(liveUl)} Mbps" else "— Mbps"
        if (state.uploadLatency >= 0) {
            binding.metricUploadSub.text = "Loaded ${"%.0f".format(state.uploadLatency)} ms"
            binding.metricUploadSub.isVisible = true
        }
        binding.metricIdleLatency.text = if (state.latency >= 0) "${"%.1f".format(state.latency)} ms" else "— ms"
        if (state.rpm > 0) {
            binding.metricLoadedLatency.text = "RPM ${state.rpm}"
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
            setRunningUi(false)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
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

    override fun onDestroy() {
        runSeq++
        running = false
        activeJob?.cancel()
        activeJob = null
        Libcore.cancelToolboxSpeedTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveToolboxSpeedTest() }
        }
        connection.disconnect(this)
        super.onDestroy()
    }
}
