package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.databinding.LayoutToolboxSpeedtestBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.SpeedTestStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.delay
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class ToolboxSpeedTestActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutToolboxSpeedtestBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var running = false
    private var wantDirect = false
    private var provider = "cloudflare"
    private var streams = 8
    private var duration = 8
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

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        setupVisualStyles()
        setupSelectors()

        binding.speedStartBtn.setOnClickListener {
            if (running) stopSpeedTest() else startSpeedTest()
        }

        connection.connect(this, this)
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
            val report = ToolboxModels.formatSpeedTestReport(state)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SpeedTest", report))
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

        binding.speedModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.speedProviderTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.speedStreamsTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.speedDurationTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.speedEmptyIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, radius)
        binding.speedPhaseBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 28),
            dp2px(10).toFloat(),
        )
        binding.speedPhaseBadge.setTextColor(primary)

        listOf(binding.tileDownload, binding.tileUpload, binding.tileIdleLatency, binding.tileLoadedLatency).forEach {
            it.background = ToolboxUiHelper.makePillDrawable(tileFill, radius)
        }
    }

    private fun setupSelectors() {
        val modeTabs = listOf(binding.tabSpeedFollow, binding.tabSpeedDirect)
        fun selectMode(idx: Int) {
            wantDirect = (idx == 1)
            ToolboxUiHelper.styleSegmentedGroup(modeTabs, idx, this)
        }
        modeTabs[0].setOnClickListener { if (!running) selectMode(0) }
        modeTabs[1].setOnClickListener { if (!running) selectMode(1) }
        selectMode(0)

        val providers = listOf("cloudflare", "apple", "speedtest")
        val provBtns = listOf(binding.providerCf, binding.providerApple, binding.providerOokla)
        provBtns.forEachIndexed { idx, view ->
            view.setOnClickListener {
                if (!running) {
                    provider = providers[idx]
                    ToolboxUiHelper.stylePresetRow(provBtns, idx, this)
                }
            }
        }
        ToolboxUiHelper.stylePresetRow(provBtns, 0, this)

        val streamVals = listOf(4, 8, 12)
        val streamBtns = listOf(binding.streams4, binding.streams8, binding.streams12)
        streamBtns.forEachIndexed { idx, view ->
            view.setOnClickListener {
                if (!running) {
                    streams = streamVals[idx]
                    ToolboxUiHelper.stylePresetRow(streamBtns, idx, this)
                }
            }
        }
        ToolboxUiHelper.stylePresetRow(streamBtns, 1, this)

        val durVals = listOf(5, 8, 15)
        val durBtns = listOf(binding.dur5, binding.dur8, binding.dur15)
        durBtns.forEachIndexed { idx, view ->
            view.setOnClickListener {
                if (!running) {
                    duration = durVals[idx]
                    ToolboxUiHelper.stylePresetRow(durBtns, idx, this)
                }
            }
        }
        ToolboxUiHelper.stylePresetRow(durBtns, 1, this)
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

        lastState = null
        binding.speedEmptyState.isVisible = false
        binding.speedLivePanel.isVisible = true
        binding.speedLiveMbps.text = "0.0 Mbps"
        binding.speedPhaseBadge.setText(R.string.toolbox_nat_phase_connecting)
        binding.speedProgressBar.progress = 4
        binding.metricDownload.text = "--"
        binding.metricUpload.text = "--"
        binding.metricIdleLatency.text = "--"
        binding.metricLoadedLatency.text = "--"
        binding.speedMetaFooter.text = ""
        binding.speedWaveChart.setSamples(emptyList(), getColorAttr(com.google.android.material.R.attr.colorPrimary))
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("provider", provider)
            put("direct", !useProxyInBg)
            put("streams", streams)
            put("duration", duration)
        }.toString()

        runOnDefaultDispatcher {
            if (useProxyInBg) {
                val started = runCatching { svc!!.startActiveToolboxSpeedTest(paramsJson) }.getOrDefault(false)
                if (!started) {
                    onMainDispatcher {
                        if (!isFinishing && !isDestroyed) {
                            binding.speedPhaseBadge.setText(R.string.error_title)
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

        binding.speedProgressBar.progress = (state.progress * 100).toInt().coerceIn(4, 100)
        binding.speedPhaseBadge.text = when (state.phase) {
            "connecting" -> getString(R.string.toolbox_speed_phase_connecting)
            "latency" -> getString(R.string.toolbox_speed_phase_latency)
            "download" -> getString(R.string.toolbox_speed_phase_download)
            "upload" -> getString(R.string.toolbox_speed_phase_upload)
            else -> getString(R.string.toolbox_completed)
        }

        if (state.error.isNotBlank()) {
            binding.speedPhaseBadge.setText(R.string.error_title)
            binding.speedLiveMbps.text = "--"
            binding.speedMetaFooter.text = when (state.error) {
                "cancelled" -> getString(R.string.toolbox_cancelled)
                "blocked" -> getString(R.string.toolbox_speed_error_blocked)
                else -> getString(R.string.toolbox_error_network)
            }
            setRunningUi(false)
            return
        }

        val displayMbps = when (state.phase) {
            "download", "upload" -> state.speed
            else -> maxOf(state.download, state.upload)
        }
        binding.speedLiveMbps.text = "${"%.1f".format(displayMbps)} Mbps"
        binding.speedWaveChart.setSamples(state.samples, primary)

        binding.metricDownload.text = if (state.download > 0) "${"%.1f".format(state.download)} Mbps" else "--"
        binding.metricUpload.text = if (state.upload > 0) "${"%.1f".format(state.upload)} Mbps" else "--"
        binding.metricIdleLatency.text = if (state.latency >= 0) {
            "${"%.1f".format(state.latency)} ms · 抖动 ${"%.1f".format(state.jitter)} ms"
        } else {
            "--"
        }
        binding.metricLoadedLatency.text = if (state.downloadLatency >= 0 || state.uploadLatency >= 0) {
            val dl = if (state.downloadLatency >= 0) "${"%.0f".format(state.downloadLatency)}" else "-"
            val ul = if (state.uploadLatency >= 0) "${"%.0f".format(state.uploadLatency)}" else "-"
            "下 $dl / 上 $ul ms"
        } else {
            "--"
        }

        val parts = mutableListOf<String>()
        parts.add(if (state.direct) "路径: 直连" else "路径: ${state.outbound.ifBlank { "代理" }}")
        val srvText = listOf(state.serverSponsor, state.serverCity, state.serverCountry)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        if (srvText.isNotBlank()) parts.add("节点: $srvText")
        if (state.exitIp.isNotBlank()) parts.add("出口 IP: ${state.exitIp}")
        parts.add("流量: ${ToolboxModels.formatBytes(state.bytes)}")
        binding.speedMetaFooter.text = parts.joinToString("  ·  ")

        if (state.phase == "done") {
            setRunningUi(false)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onServiceConnected(service: ISagerNetService) {}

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
