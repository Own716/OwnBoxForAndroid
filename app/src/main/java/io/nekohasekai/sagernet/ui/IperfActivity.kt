package io.nekohasekai.sagernet.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxIperfBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.IperfStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class IperfActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxIperfBinding
    private var isServerRole = false
    private var clientRunning = false
    private var serverRunning = false

    private var port = 5201
    private var protocol = "tcp"
    private var direction = "upload"
    private var parallel = 4
    private var duration = 10
    private var udpBandwidth = 100.0
    private var lanIp = "127.0.0.1"
    private var lastState: IperfStateModel? = null
    private var copyMenuItem: MenuItem? = null

    private val qrScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val raw = result.data?.getStringExtra(ScannerActivity.EXTRA_SCANNED_TEXT).orEmpty().trim()
        if (raw.isEmpty()) return@registerForActivityResult
        val parsed = ToolboxModels.parseIperfScanTarget(raw)
        if (parsed == null) {
            Toast.makeText(this, R.string.toolbox_iperf_scan_invalid, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        val (scanHost, scanPort) = parsed
        binding.iperfHostInput.setText(scanHost)
        binding.iperfHostInput.setSelection(scanHost.length)
        if (scanPort != null && scanPort in 1..65535) {
            port = scanPort
        }
        binding.iperfPortBadge.text = ":$port"
        refreshServerCard()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxIperfBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_iperf)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        lanIp = ToolboxUiHelper.detectLocalLanIp(this) ?: "127.0.0.1"
        setupVisualStyles()
        setupSelectors()
        setupHostControls()
        populateQuickHosts()
        refreshServerCard()
        updateActionButtonUi()

        binding.iperfActionBtn.setOnClickListener {
            if (isServerRole) {
                if (serverRunning) stopServer() else startServer()
            } else {
                if (clientRunning) stopClient() else startClient()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = (lastState != null)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report) {
            val state = lastState ?: return true
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("iPerf3", ToolboxModels.formatIperfReport(state)))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val tileFill = ColorUtils.setAlphaComponent(textPrimary, 12)
        val radius = dp2px(12).toFloat()

        listOf(
            binding.iperfRoleTrack,
            binding.iperfProtoTrack,
            binding.iperfDirTrack,
            binding.iperfParallelTrack,
            binding.iperfDurTrack,
            binding.iperfBwTrack,
        ).forEach { it.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this) }

        binding.iperfEmptyIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        binding.iperfScanBtn.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 24))
        binding.iperfScanBtn.imageTintList = ColorStateList.valueOf(primary)
        val pillBg = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(10).toFloat())
        binding.iperfPortBadge.background = pillBg
        binding.iperfPortBadge.setTextColor(primary)
        binding.iperfServerPortBadge.background = pillBg
        binding.iperfServerPortBadge.setTextColor(primary)
        binding.iperfStatusBadge.background = pillBg
        binding.iperfStatusBadge.setTextColor(primary)
        binding.iperfCommandPill.background = ToolboxUiHelper.makePillDrawable(tileFill, radius)

        listOf(binding.tileIperfAvg, binding.tileIperfBytes, binding.tileIperfExtra).forEach {
            it.background = ToolboxUiHelper.makePillDrawable(tileFill, radius)
        }
    }

    private fun setupSelectors() {
        val roleTabs = listOf(binding.tabRoleClient, binding.tabRoleServer)
        fun selectRole(idx: Int) {
            if (clientRunning || serverRunning) return
            isServerRole = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(roleTabs, idx, this)
            binding.iperfClientConfig.isVisible = !isServerRole
            binding.iperfServerConfig.isVisible = isServerRole
            updateActionButtonUi()
        }
        roleTabs[0].setOnClickListener { selectRole(0) }
        roleTabs[1].setOnClickListener { selectRole(1) }
        selectRole(0)

        val protoBtns = listOf(binding.iperfTcp, binding.iperfUdp)
        protoBtns[0].setOnClickListener {
            if (!clientRunning) {
                protocol = "tcp"
                ToolboxUiHelper.stylePresetRow(protoBtns, 0, this)
                binding.iperfBwRow.isVisible = false
            }
        }
        protoBtns[1].setOnClickListener {
            if (!clientRunning) {
                protocol = "udp"
                ToolboxUiHelper.stylePresetRow(protoBtns, 1, this)
                binding.iperfBwRow.isVisible = true
            }
        }
        ToolboxUiHelper.stylePresetRow(protoBtns, 0, this)

        val dirs = listOf("upload", "download", "bidirectional")
        val dirBtns = listOf(binding.iperfDirUp, binding.iperfDirDown, binding.iperfDirBidir)
        dirBtns.forEachIndexed { idx, v ->
            v.setOnClickListener {
                if (!clientRunning) {
                    direction = dirs[idx]
                    ToolboxUiHelper.stylePresetRow(dirBtns, idx, this)
                }
            }
        }
        ToolboxUiHelper.stylePresetRow(dirBtns, 0, this)

        val pVals = listOf(1, 4, 8)
        val pBtns = listOf(binding.iperfP1, binding.iperfP4, binding.iperfP8, binding.iperfPCustom)
        fun refreshParallel() {
            val presetIdx = pVals.indexOf(parallel)
            ToolboxUiHelper.stylePresetRow(pBtns, if (presetIdx >= 0) presetIdx else 3, this)
            ToolboxUiHelper.setEditIconOrText(
                binding.iperfPCustom,
                if (presetIdx == -1) parallel.toString() else null,
                presetIdx == -1,
                this,
            )
        }
        pBtns.take(3).forEachIndexed { idx, v ->
            v.setOnClickListener {
                if (!clientRunning) {
                    parallel = pVals[idx]
                    refreshParallel()
                }
            }
        }
        binding.iperfPCustom.setOnClickListener {
            if (clientRunning) return@setOnClickListener
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_streams_label),
                "1 - 64",
                parallel,
                1,
                64,
            ) { v ->
                parallel = v
                refreshParallel()
            }
        }
        refreshParallel()

        val dVals = listOf(5, 10, 30)
        val dBtns = listOf(binding.iperfDur5, binding.iperfDur10, binding.iperfDur30, binding.iperfDurCustom)
        fun refreshDuration() {
            val presetIdx = dVals.indexOf(duration)
            ToolboxUiHelper.stylePresetRow(dBtns, if (presetIdx >= 0) presetIdx else 3, this)
            ToolboxUiHelper.setEditIconOrText(
                binding.iperfDurCustom,
                if (presetIdx == -1) "${duration}s" else null,
                presetIdx == -1,
                this,
            )
        }
        dBtns.take(3).forEachIndexed { idx, v ->
            v.setOnClickListener {
                if (!clientRunning) {
                    duration = dVals[idx]
                    refreshDuration()
                }
            }
        }
        binding.iperfDurCustom.setOnClickListener {
            if (clientRunning) return@setOnClickListener
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_duration_label),
                "1 - 300",
                duration,
                1,
                300,
            ) { v ->
                duration = v
                refreshDuration()
            }
        }
        refreshDuration()

        val bwVals = listOf(50.0, 100.0, 500.0)
        val bwBtns = listOf(binding.iperfBw50, binding.iperfBw100, binding.iperfBw500)
        bwBtns.forEachIndexed { idx, v ->
            v.setOnClickListener {
                if (!clientRunning) {
                    udpBandwidth = bwVals[idx]
                    ToolboxUiHelper.stylePresetRow(bwBtns, idx, this)
                }
            }
        }
        ToolboxUiHelper.stylePresetRow(bwBtns, 1, this)
    }

    private fun setupHostControls() {
        binding.iperfClearBtn.isVisible = !binding.iperfHostInput.text.isNullOrEmpty()
        binding.iperfHostInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.iperfClearBtn.isVisible = !s.isNullOrEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.iperfClearBtn.setOnClickListener {
            binding.iperfHostInput.setText("")
            binding.iperfHostInput.requestFocus()
        }
        binding.iperfScanBtn.setOnClickListener {
            if (clientRunning || serverRunning) return@setOnClickListener
            val intent = Intent(this, ScannerActivity::class.java).apply {
                putExtra(ScannerActivity.EXTRA_RETURN_TEXT, true)
            }
            qrScanLauncher.launch(intent)
        }
        binding.iperfHostInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && !isServerRole && !clientRunning) {
                startClient()
                true
            } else {
                false
            }
        }

        val editPort = {
            if (!clientRunning && !serverRunning) {
                ToolboxUiHelper.showNumberInputDialog(
                    this,
                    getString(R.string.toolbox_port_hint),
                    "1 - 65535",
                    port,
                    1,
                    65535,
                ) { p ->
                    port = p
                    binding.iperfPortBadge.text = ":$port"
                    refreshServerCard()
                }
            }
        }
        binding.iperfPortBadge.setOnClickListener { editPort() }
        binding.iperfServerPortBadge.setOnClickListener { editPort() }
        binding.iperfCommandPill.setOnClickListener {
            val cmd = binding.iperfCommandPill.text.toString()
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("iPerf3 Command", cmd))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }
    }

    private fun populateQuickHosts() {
        binding.iperfQuickHosts.removeAllViews()
        val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val surface = getColor(R.color.md3_surface)

        fun addPill(label: String, host: String, highlight: Boolean) {
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(
                    if (highlight) ColorUtils.setAlphaComponent(primary, 24) else surface,
                    dp2px(16).toFloat(),
                )
                setPadding(dp2px(12), dp2px(7), dp2px(12), dp2px(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    binding.iperfHostInput.setText(host)
                    binding.iperfHostInput.setSelection(host.length)
                }
            }
            if (highlight) {
                pill.addView(
                    ImageView(this).apply {
                        setImageResource(R.drawable.ic_hardware_router)
                        imageTintList = ColorStateList.valueOf(primary)
                        layoutParams = LinearLayout.LayoutParams(dp2px(15), dp2px(15)).apply { marginEnd = dp2px(6) }
                    },
                )
            }
            pill.addView(
                TextView(this).apply {
                    text = label
                    textSize = 12.5f
                    setTextColor(if (highlight) primary else getColorAttr(android.R.attr.textColorPrimary))
                },
            )
            binding.iperfQuickHosts.addView(pill)
        }

        endpoints.gateway?.let { gw ->
            addPill("${getString(R.string.toolbox_quick_gateway)} $gw", gw, true)
        }
        addPill("127.0.0.1", "127.0.0.1", false)
    }

    private fun refreshServerCard() {
        binding.iperfKeepAwakeHint.setText(
            if (serverRunning) R.string.toolbox_iperf_keep_awake else R.string.ui_iperf_waiting
        )
        binding.iperfLocalIpText.text = lanIp
        binding.iperfServerPortBadge.text = ":$port"
        binding.iperfCommandPill.text = "iperf3 -c $lanIp -p $port"
        if (serverRunning) {
            val qrBitmap = ToolboxUiHelper.createQrBitmap(
                "iperf3://$lanIp:$port",
                dp2px(160),
                Color.BLACK,
                Color.WHITE,
            )
            binding.iperfServerQrImage.isVisible = (qrBitmap != null)
            if (qrBitmap != null) {
                binding.iperfServerQrImage.setImageBitmap(qrBitmap)
            }
        } else {
            binding.iperfServerQrImage.isVisible = false
        }
    }

    private fun updateKeepScreenOn() {
        if (clientRunning || serverRunning) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun updateActionButtonUi() {
        updateKeepScreenOn()
        val active = if (isServerRole) serverRunning else clientRunning
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val idleLabel = getString(
            if (isServerRole) R.string.toolbox_iperf_start_server_cta else R.string.toolbox_iperf_start_client_cta,
        )
        val stopLabel = getString(
            if (isServerRole) R.string.toolbox_iperf_stop_server_cta else R.string.toolbox_iperf_stop_client_cta,
        )
        ToolboxUiHelper.styleActionButton(
            binding.iperfActionBtn,
            isRunning = active,
            idleBgColor = primary,
            idleText = idleLabel,
            stopText = stopLabel,
        )
        copyMenuItem?.isVisible = (lastState != null)
    }

    private fun startClient() {
        val host = binding.iperfHostInput.text?.toString()?.trim().orEmpty()
        if (host.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }

        lastState = null
        binding.iperfEmptyState.isVisible = false
        binding.iperfLivePanel.isVisible = true
        binding.iperfLiveMbps.text = "0.0 Mbps"
        binding.iperfStatusBadge.setText(R.string.toolbox_nat_phase_connecting)
        binding.iperfWaveChart.setSamples(emptyList(), getColorAttr(com.google.android.material.R.attr.colorPrimary))
        binding.iperfIntervalsContainer.removeAllViews()
        binding.metricIperfAvg.text = "--"
        binding.metricIperfBytes.text = "--"
        binding.metricIperfExtra.text = "--"
        binding.iperfPeerFooter.text = ""
        clientRunning = true
        updateActionButtonUi()

        val paramsJson = JSONObject().apply {
            put("host", host)
            put("port", port)
            put("protocol", protocol)
            put("direction", direction)
            put("parallel", parallel)
            put("duration", duration)
            put("bandwidth", udpBandwidth)
        }.toString()

        runOnDefaultDispatcher {
            val cb = ToolboxCallback { stateJson ->
                if (stateJson.isNullOrBlank()) return@ToolboxCallback
                val parsed = ToolboxModels.parseIperfState(stateJson) ?: return@ToolboxCallback
                runOnMainDispatcher {
                    if (!isFinishing && !isDestroyed) applyState(parsed)
                }
            }
            val finalJson = Libcore.startIperfClient(paramsJson, cb)
            val finalState = ToolboxModels.parseIperfState(finalJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (finalState != null) applyState(finalState)
                clientRunning = false
                updateActionButtonUi()
            }
        }
    }

    private fun stopClient() {
        Libcore.cancelIperfClient()
        clientRunning = false
        updateActionButtonUi()
    }

    private fun startServer() {
        val paramsJson = JSONObject().apply { put("port", port) }.toString()
        serverRunning = true
        binding.iperfEmptyState.isVisible = true
        binding.iperfLivePanel.isVisible = false
        binding.iperfEmptyTitle.setText(R.string.toolbox_iperf_server_listening)
        binding.iperfEmptySubtitle.text = "iperf3 -c $lanIp -p $port"
        refreshServerCard()
        updateActionButtonUi()

        runOnDefaultDispatcher {
            val cb = ToolboxCallback { stateJson ->
                if (stateJson.isNullOrBlank()) return@ToolboxCallback
                val parsed = ToolboxModels.parseIperfState(stateJson) ?: return@ToolboxCallback
                runOnMainDispatcher {
                    if (!isFinishing && !isDestroyed) applyState(parsed)
                }
            }
            val infoJson = Libcore.startIperfServer(paramsJson, cb)
            val info = ToolboxModels.parseIperfServerInfo(infoJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (info == null || info.error.isNotBlank()) {
                    serverRunning = false
                    Toast.makeText(
                        this@IperfActivity,
                        if (info?.error == "port-in-use") getString(R.string.toolbox_iperf_error_port_in_use)
                        else getString(R.string.toolbox_error_network),
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    port = info.port
                    refreshServerCard()
                }
                updateActionButtonUi()
            }
        }
    }

    private fun stopServer() {
        Libcore.stopIperfServer()
        serverRunning = false
        binding.iperfEmptyTitle.setText(R.string.toolbox_iperf_result_title)
        binding.iperfEmptySubtitle.setText(R.string.toolbox_iperf_empty_hint)
        refreshServerCard()
        updateActionButtonUi()
    }

    private fun applyState(state: IperfStateModel) {
        lastState = state
        copyMenuItem?.isVisible = true
        binding.iperfEmptyState.isVisible = false
        binding.iperfLivePanel.isVisible = true

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        if (state.error.isNotBlank()) {
            val errRed = Color.parseColor("#D93025")
            binding.iperfStatusBadge.setText(R.string.error_title)
            binding.iperfStatusBadge.setTextColor(errRed)
            binding.iperfStatusBadge.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(errRed, 28),
                dp2px(10).toFloat(),
            )
            binding.iperfLiveMbps.text = "--"
            binding.iperfPeerFooter.text = when (state.error) {
                "refused" -> getString(R.string.toolbox_iperf_error_refused)
                "busy" -> getString(R.string.toolbox_iperf_error_busy)
                "timeout" -> getString(R.string.toolbox_reply_timeout)
                "cancelled" -> getString(R.string.toolbox_cancelled)
                else -> "${getString(R.string.toolbox_error_network)} (${state.error})"
            }
            return
        }

        val isDone = state.phase == "done"
        val badgeColor = if (isDone) Color.parseColor("#1E8E3E") else primary
        binding.iperfStatusBadge.setTextColor(badgeColor)
        binding.iperfStatusBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(badgeColor, 28),
            dp2px(10).toFloat(),
        )

        val isBidir = state.direction == "bidirectional" &&
            (state.uploadSpeed > 0.0 || state.downloadSpeed > 0.0)
        val liveVal = if (state.phase == "running") state.speed else state.avgSpeed
        binding.iperfLiveMbps.text = if (isBidir) {
            "↑ ${"%.1f".format(state.uploadSpeed)} / ↓ ${"%.1f".format(state.downloadSpeed)} Mbps"
        } else {
            "${"%.1f".format(liveVal)} Mbps"
        }
        val dirLabel = when (state.direction) {
            "download" -> getString(R.string.toolbox_iperf_dir_down)
            "bidirectional" -> getString(R.string.toolbox_iperf_dir_bidir)
            else -> getString(R.string.toolbox_iperf_dir_up)
        }
        binding.iperfStatusBadge.text = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_nat_phase_connecting)
            "running" -> "${state.protocol.uppercase()} · $dirLabel"
            else -> getString(R.string.toolbox_completed)
        }
        binding.iperfWaveChart.setSamples(state.samples, primary)

        binding.metricIperfAvg.text = if (isBidir) {
            "↑${"%.1f".format(state.uploadSpeed)} ↓${"%.1f".format(state.downloadSpeed)}"
        } else {
            "${"%.1f".format(state.avgSpeed)} Mbps"
        }
        binding.metricIperfBytes.text = if (isBidir && (state.uploadBytes > 0 || state.downloadBytes > 0)) {
            "↑${ToolboxModels.formatBytes(state.uploadBytes)} / ↓${ToolboxModels.formatBytes(state.downloadBytes)}"
        } else {
            ToolboxModels.formatBytes(state.bytes)
        }
        binding.metricIperfExtra.text = if (state.protocol == "udp" && state.packets > 0) {
            val lossPct = state.lostPackets * 100.0 / state.packets
            "${"%.1f".format(state.jitterMs)}ms / ${"%.1f".format(lossPct)}%"
        } else {
            "${"%.1f".format(state.elapsed)} / ${state.duration.toInt()}s"
        }
        binding.iperfPeerFooter.text = getString(R.string.msg_iperf_peer, state.peer, state.parallel)

        binding.iperfIntervalsContainer.removeAllViews()
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        for (iv in state.intervals.asReversed().take(15)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp2px(4), 0, dp2px(4))
            }
            row.addView(
                TextView(this).apply {
                    text = "${iv.sec}s"
                    textSize = 12.5f
                    setTextColor(textSec)
                    layoutParams = LinearLayout.LayoutParams(dp2px(44), LinearLayout.LayoutParams.WRAP_CONTENT)
                },
            )
            row.addView(
                TextView(this).apply {
                    text = ToolboxModels.formatBytes(iv.bytes)
                    textSize = 12.5f
                    setTextColor(textSec)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            row.addView(
                TextView(this).apply {
                    text = "${"%.1f".format(iv.speed)} Mbps"
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                },
            )
            binding.iperfIntervalsContainer.addView(row)
        }
    }

    override fun onDestroy() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Libcore.cancelIperfClient()
        Libcore.stopIperfServer()
        super.onDestroy()
    }
}
