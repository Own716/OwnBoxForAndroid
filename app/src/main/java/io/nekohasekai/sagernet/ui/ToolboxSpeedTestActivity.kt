package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.EditText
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
        private const val MAX_HISTORY_ITEMS = 50
        private const val MENU_SOURCE = 101
        private const val MENU_HISTORY = 102
        private const val MENU_SETTINGS = 103
        private const val MENU_COPY = 104
    }

    private lateinit var binding: LayoutToolboxSpeedtestBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var historyRecordedForRun = false
    private var wantDirect = false
    private var provider = "cloudflare"
    private var protocol = "h2"
    private var streams = 8
    private var duration = 8
    private var useSystemDns = false
    private var selectedServer: SpeedTestServerModel? = null
    private var lastState: SpeedTestStateModel? = null
    private var copyMenuItem: MenuItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxSpeedtestBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
        binding.speedGaugeView.setState(null, getString(R.string.toolbox_speed_ready), "Mbps", getColorAttr(com.google.android.material.R.attr.colorPrimary))

        binding.speedServerRow.setOnClickListener {
            if (!running) showServerPickerDialog()
        }
        binding.speedSourceBadge.setOnClickListener {
            if (!running) showSourceDialog()
        }
        binding.speedStartBtn.setOnClickListener {
            if (running) stopSpeedTest() else startSpeedTest()
        }

        connection.connect(this, this)
    }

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
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        binding.speedSourceBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 28),
            dp2px(10).toFloat(),
        )
        binding.speedSourceBadge.setTextColor(primary)
    }

    private fun providerDisplayName(p: String): String = when (p) {
        "apple" -> "Apple"
        "speedtest" -> "Ookla"
        else -> "Cloudflare"
    }

    private fun protocolDisplayName(proto: String): String = when (proto) {
        "h3" -> "HTTP/3"
        "h1" -> "HTTP/1.1"
        else -> "HTTP/2"
    }

    private fun refreshInfoCard() {
        val svc = connection.service
        val connected = ToolboxUiHelper.isServiceConnected(svc)
        val profileName = ProfileManager.getProfile(DataStore.selectedProxy)?.displayName().orEmpty()
        binding.speedNodeText.text = when {
            connected && profileName.isNotBlank() -> profileName
            connected -> getString(R.string.proxy)
            else -> getString(R.string.toolbox_nat_route_disconnected)
        }
        binding.speedRuleText.text = when {
            wantDirect -> getString(R.string.direct)
            connected -> getString(R.string.toolbox_nat_route_follow)
            else -> getString(R.string.toolbox_nat_route_disconnected)
        }
        binding.speedServerText.text = selectedServer?.let { srv ->
            listOf(srv.sponsor, srv.name, srv.cc).filter { it.isNotBlank() }.joinToString(" · ")
                .ifBlank { srv.host }
        } ?: getString(R.string.toolbox_speed_server_auto)

        binding.speedSourceBadge.text = providerDisplayName(provider)
        val streamText = if (streams <= 1) getString(R.string.toolbox_speed_single_thread) else "${streams}x"
        val dnsTag = if (useSystemDns) " · System DNS" else ""
        binding.speedConfigBadge.text = "${protocolDisplayName(protocol)} · $streamText · ${duration}s$dnsTag"
    }

    private fun updateStepperUi(phase: String) {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val mutedFill = ColorUtils.setAlphaComponent(textPri, 14)
        val activeFill = ColorUtils.setAlphaComponent(primary, 32)
        val doneFill = ColorUtils.setAlphaComponent(Color.parseColor("#1E8E3E"), 24)
        val doneText = Color.parseColor("#1E8E3E")

        val stages = listOf(
            "latency" to binding.stepLatencyBadge,
            "download" to binding.stepDownloadBadge,
            "upload" to binding.stepUploadBadge,
        )
        val activeIndex = when (phase) {
            "connecting", "latency" -> 0
            "download" -> 1
            "upload" -> 2
            "done" -> 3
            else -> -1
        }
        stages.forEachIndexed { idx, (_, view) ->
            when {
                activeIndex > idx -> {
                    view.background = ToolboxUiHelper.makePillDrawable(doneFill, dp2px(12).toFloat())
                    view.setTextColor(doneText)
                }
                activeIndex == idx -> {
                    view.background = ToolboxUiHelper.makePillDrawable(activeFill, dp2px(12).toFloat())
                    view.setTextColor(primary)
                }
                else -> {
                    view.background = ToolboxUiHelper.makePillDrawable(mutedFill, dp2px(12).toFloat())
                    view.setTextColor(textSec)
                }
            }
        }
    }

    private fun showSourceDialog() {
        val keys = arrayOf("cloudflare", "apple", "speedtest")
        val labels = arrayOf("Cloudflare", "Apple", "Ookla Speedtest")
        val checked = keys.indexOf(provider).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_speed_source_title)
            .setSingleChoiceItems(labels, checked) { dlg, which ->
                val picked = keys[which]
                if (picked != provider) {
                    provider = picked
                    selectedServer = null
                    refreshInfoCard()
                }
                dlg.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(20)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad + dp2px(8))
        }

        fun addSectionTitle(resId: Int) {
            root.addView(
                TextView(this).apply {
                    setText(resId)
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textSec)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp2px(14); bottomMargin = dp2px(8) }
                },
            )
        }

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

        // Routing Mode
        addSectionTitle(R.string.toolbox_speed_rule_label)
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_nat_route_follow), getString(R.string.toolbox_direct_bypass_vpn)),
            if (wantDirect) 1 else 0,
        ) { idx ->
            wantDirect = (idx == 1)
        }

        // Server row
        addSectionTitle(R.string.toolbox_speed_server_label)
        val serverRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPri, 12), dp2px(12).toFloat())
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
            val tv = TextView(this@ToolboxSpeedTestActivity).apply {
                text = selectedServer?.let { listOf(it.sponsor, it.name).filter { s -> s.isNotBlank() }.joinToString(" · ") }
                    ?: getString(R.string.toolbox_speed_server_auto)
                textSize = 14f
                setTextColor(textPri)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            addView(tv)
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

        // Connection Mode (Single / Multi)
        addSectionTitle(R.string.toolbox_speed_conn_mode)
        buildSegmentedRow(
            listOf(getString(R.string.toolbox_speed_single_thread), getString(R.string.toolbox_speed_multi_thread)),
            if (streams <= 1) 0 else 1,
        ) { idx ->
            streams = if (idx == 0) 1 else 8
        }

        // Duration
        addSectionTitle(R.string.toolbox_duration_label)
        val durVals = listOf(5, 8, 15, 20)
        buildSegmentedRow(
            durVals.map { "${it}s" },
            durVals.indexOf(duration).takeIf { it >= 0 } ?: 1,
        ) { idx ->
            duration = durVals[idx]
        }

        // Protocol
        addSectionTitle(R.string.toolbox_speed_protocol)
        val protos = listOf("h2", "h3", "h1")
        buildSegmentedRow(
            listOf("HTTP/2", "HTTP/3", "HTTP/1.1"),
            protos.indexOf(protocol).coerceAtLeast(0),
        ) { idx ->
            protocol = protos[idx]
        }

        // System DNS switch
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
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPri = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val pad = dp2px(18)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            TextView(this).apply {
                text = "${getString(R.string.toolbox_speed_pick_server)} (${providerDisplayName(provider)})"
                textSize = 17f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPri)
            },
        )

        val searchInput = EditText(this).apply {
            setHint(R.string.toolbox_speed_search_server)
            textSize = 14f
            background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPri, 12), dp2px(12).toFloat())
            setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp2px(12)
            }
        }
        container.addView(searchInput)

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
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(320))
            addView(listLayout)
        }
        container.addView(scroll)

        var allServers: List<SpeedTestServerModel> = emptyList()
        fun renderList(filter: String) {
            listLayout.removeAllViews()
            // Auto Nearest option at top
            val autoRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val bgColor = if (selectedServer == null) ColorUtils.setAlphaComponent(primary, 24) else Color.TRANSPARENT
                background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                setPadding(dp2px(12), dp2px(11), dp2px(12), dp2px(11))
                addView(
                    TextView(this@ToolboxSpeedTestActivity).apply {
                        setText(R.string.toolbox_speed_server_auto)
                        textSize = 14f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(if (selectedServer == null) primary else textPri)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
                setOnClickListener {
                    selectedServer = null
                    refreshInfoCard()
                    dialog.dismiss()
                }
            }
            listLayout.addView(autoRow)

            val q = filter.trim().lowercase(Locale.ROOT)
            val filtered = if (q.isEmpty()) {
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
                val isSelected = selectedServer?.host == srv.host
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val bgColor = if (isSelected) ColorUtils.setAlphaComponent(primary, 24) else Color.TRANSPARENT
                    background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                }
                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            text = listOf(srv.sponsor, srv.name, srv.cc).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { srv.host }
                            textSize = 14f
                            setTextColor(if (isSelected) primary else textPri)
                        },
                    )
                    addView(
                        TextView(this@ToolboxSpeedTestActivity).apply {
                            text = srv.host
                            textSize = 11.5f
                            setTextColor(textSec)
                        },
                    )
                }
                row.addView(infoCol)
                if (srv.latency >= 0) {
                    row.addView(
                        TextView(this).apply {
                            text = "${"%.0f".format(srv.latency)} ms"
                            textSize = 12f
                            setTextColor(textSec)
                        },
                    )
                }
                row.setOnClickListener {
                    selectedServer = srv
                    provider = "speedtest"
                    refreshInfoCard()
                    dialog.dismiss()
                }
                listLayout.addView(row)
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderList(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        dialog.setContentView(container)
        dialog.show()

        val svc = connection.service
        val useProxy = !wantDirect && ToolboxUiHelper.isServiceConnected(svc)
        val paramsJson = JSONObject().apply {
            put("provider", provider)
            put("direct", !useProxy)
            put("use-system-dns", useSystemDns)
        }.toString()

        runOnDefaultDispatcher {
            val raw = runCatching {
                if (useProxy) svc!!.listActiveToolboxSpeedTestServersJson(paramsJson)
                else Libcore.listToolboxSpeedTestServers(paramsJson)
            }.getOrDefault("")
            val parsed = ToolboxModels.parseSpeedTestServers(raw)
            onMainDispatcher {
                if (!dialog.isShowing) return@onMainDispatcher
                progress.isVisible = false
                allServers = parsed
                renderList(searchInput.text?.toString().orEmpty())
            }
        }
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
        val srvLabel = listOf(state.serverSponsor, state.serverCity, state.serverCountry)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .ifBlank { state.serverHost }
        val entry = SpeedTestHistoryItem(
            timestamp = System.currentTimeMillis(),
            provider = provider,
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
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val stopRed = Color.parseColor("#D93025")
        binding.speedStartBtn.backgroundTintList = ColorStateList.valueOf(if (isRunning) stopRed else primary)
        binding.speedStartBtn.setText(if (isRunning) R.string.toolbox_speed_stop_cta else R.string.toolbox_speed_start_cta)
        copyMenuItem?.isVisible = (lastState != null)
    }

    private fun startSpeedTest() {
        val svc = connection.service
        val useProxyInBg = !wantDirect && ToolboxUiHelper.isServiceConnected(svc)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)

        lastState = null
        historyRecordedForRun = false
        updateStepperUi("connecting")
        binding.speedGaugeView.setState(0.0, getString(R.string.toolbox_speed_phase_connecting), "Mbps", primary)
        binding.speedPhaseNotice.setText(R.string.toolbox_speed_phase_connecting)
        binding.metricDownload.text = "--"
        binding.metricDownloadSub.text = ""
        binding.metricUpload.text = "--"
        binding.metricUploadSub.text = ""
        binding.metricIdleLatency.text = "--"
        binding.metricLoadedLatency.text = ""
        binding.metricJitter.text = "--"
        binding.metricBytesSub.text = ""
        binding.speedMetaFooter.isVisible = false
        binding.speedMetaFooter.text = ""
        binding.speedWaveChart.setSamples(emptyList(), primary)
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("provider", provider)
            put("direct", !useProxyInBg)
            put("streams", streams)
            put("duration", duration)
            put("protocol", protocol)
            put("use-system-dns", useSystemDns)
            selectedServer?.let { srv ->
                put(
                    "server",
                    JSONObject().apply {
                        put("host", srv.host)
                        put("name", srv.name)
                        put("city", srv.name)
                        put("cc", srv.cc)
                        put("country", srv.cc)
                        put("sponsor", srv.sponsor)
                    },
                )
            }
        }.toString()

        runOnDefaultDispatcher {
            if (useProxyInBg) {
                val started = runCatching { svc!!.startActiveToolboxSpeedTest(paramsJson) }.getOrDefault(false)
                if (!started) {
                    onMainDispatcher {
                        if (!isFinishing && !isDestroyed) {
                            binding.speedGaugeView.setState(null, getString(R.string.error_title), "Mbps", primary)
                            binding.speedPhaseNotice.setText(R.string.error_title)
                            setRunningUi(false)
                        }
                    }
                    return@runOnDefaultDispatcher
                }
                while (running) {
                    val snapJson = runCatching { svc!!.getActiveToolboxSpeedTestJson() }.getOrDefault("{}")
                    val snap = ToolboxModels.parseSpeedTestState(snapJson)
                    onMainDispatcher {
                        if (!isFinishing && !isDestroyed && snap != null) {
                            applyState(snap)
                        }
                    }
                    if (snap?.phase == "done") break
                    delay(200)
                }
                onMainDispatcher {
                    if (!isFinishing && !isDestroyed) setRunningUi(false)
                }
            } else {
                val cb = ToolboxCallback { stateJson ->
                    if (stateJson.isNullOrBlank()) return@ToolboxCallback
                    val parsed = ToolboxModels.parseSpeedTestState(stateJson) ?: return@ToolboxCallback
                    runOnMainDispatcher {
                        if (!isFinishing && !isDestroyed) applyState(parsed)
                    }
                }
                val finalJson = Libcore.startToolboxSpeedTest(paramsJson, cb)
                val finalState = ToolboxModels.parseSpeedTestState(finalJson)
                onMainDispatcher {
                    if (isFinishing || isDestroyed) return@onMainDispatcher
                    if (finalState != null) applyState(finalState)
                    setRunningUi(false)
                }
            }
        }
    }

    private fun stopSpeedTest() {
        running = false
        Libcore.cancelToolboxSpeedTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveToolboxSpeedTest() }
        }
        setRunningUi(false)
    }

    private fun applyState(state: SpeedTestStateModel) {
        lastState = state
        copyMenuItem?.isVisible = true
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)

        updateStepperUi(state.phase)
        val phaseLabel = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_speed_phase_connecting)
            "latency" -> getString(R.string.toolbox_speed_phase_latency)
            "download" -> getString(R.string.toolbox_speed_phase_download)
            "upload" -> getString(R.string.toolbox_speed_phase_upload)
            else -> getString(R.string.toolbox_completed)
        }

        if (state.error.isNotBlank()) {
            binding.speedGaugeView.setState(null, getString(R.string.error_title), "Mbps", primary)
            binding.speedPhaseNotice.text = when (state.error) {
                "cancelled" -> getString(R.string.toolbox_cancelled)
                "blocked" -> getString(R.string.toolbox_speed_error_blocked)
                else -> getString(R.string.toolbox_error_network)
            }
            setRunningUi(false)
            return
        }

        val gaugeVal: Double? = when (state.phase) {
            "connecting", "latency" -> 0.0
            "download", "upload" -> state.speed
            else -> maxOf(state.download, state.upload)
        }
        binding.speedGaugeView.setState(gaugeVal, phaseLabel, "Mbps", primary)
        binding.speedPhaseNotice.text = if (state.fallback) {
            getString(R.string.toolbox_speed_fallback_note)
        } else {
            phaseLabel
        }
        binding.speedWaveChart.setSamples(state.samples, primary)

        binding.metricDownload.text = if (state.download > 0) "${"%.1f".format(state.download)} Mbps" else "--"
        binding.metricDownloadSub.text = if (state.downloadLatency >= 0) {
            "Loaded ${"%.0f".format(state.downloadLatency)} ms"
        } else {
            ""
        }
        binding.metricUpload.text = if (state.upload > 0) "${"%.1f".format(state.upload)} Mbps" else "--"
        binding.metricUploadSub.text = if (state.uploadLatency >= 0) {
            "Loaded ${"%.0f".format(state.uploadLatency)} ms"
        } else {
            ""
        }
        binding.metricIdleLatency.text = if (state.latency >= 0) "${"%.1f".format(state.latency)} ms" else "--"
        binding.metricLoadedLatency.text = when {
            state.rpm > 0 -> "RPM ${state.rpm}"
            state.downloadLatency >= 0 || state.uploadLatency >= 0 -> {
                val dl = if (state.downloadLatency >= 0) "${"%.0f".format(state.downloadLatency)}" else "-"
                val ul = if (state.uploadLatency >= 0) "${"%.0f".format(state.uploadLatency)}" else "-"
                "↓$dl / ↑$ul ms"
            }
            else -> ""
        }
        binding.metricJitter.text = if (state.jitter >= 0 && state.latency >= 0) "${"%.1f".format(state.jitter)} ms" else "--"
        binding.metricBytesSub.text = if (state.bytes > 0) ToolboxModels.formatBytes(state.bytes) else ""

        val parts = mutableListOf<String>()
        parts.add(if (state.direct) getString(R.string.direct) else state.outbound.ifBlank { getString(R.string.proxy) })
        val srvText = listOf(state.serverSponsor, state.serverCity, state.serverCountry)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (srvText.isNotBlank()) parts.add(srvText)
        if (state.exitIp.isNotBlank()) parts.add(state.exitIp)
        if (state.protocol.isNotBlank()) parts.add(protocolDisplayName(state.protocol))
        binding.speedMetaFooter.isVisible = parts.isNotEmpty()
        binding.speedMetaFooter.text = parts.joinToString(" · ")

        if (state.phase == "done") {
            saveHistoryIfDone(state)
            setRunningUi(false)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        refreshInfoCard()
    }

    override fun onServiceConnected(service: ISagerNetService) {
        refreshInfoCard()
    }

    override fun onDestroy() {
        running = false
        Libcore.cancelToolboxSpeedTest()
        runOnDefaultDispatcher {
            runCatching { connection.service?.cancelActiveToolboxSpeedTest() }
        }
        connection.disconnect(this)
        super.onDestroy()
    }
}
