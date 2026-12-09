package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.chip.Chip
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxLocalPingBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.LocalPingReplyModel
import io.nekohasekai.sagernet.utils.LocalPingStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class LocalPingActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxLocalPingBinding
    private var running = false
    private var lastState: LocalPingStateModel? = null
    private val liveReplies = mutableListOf<LocalPingReplyModel>()
    private val seenSeq = mutableSetOf<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxLocalPingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_local_ping)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        for (i in 0 until binding.pingTargetPresets.childCount) {
            val chip = binding.pingTargetPresets.getChildAt(i) as? Chip ?: continue
            chip.setOnClickListener {
                binding.pingTarget.setText(chip.text)
            }
        }

        binding.pingProtocolGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipIcmp
            updateProtocolFields(checkedId)
        }
        updateProtocolFields(binding.pingProtocolGroup.checkedChipId)

        binding.pingTarget.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (!running) startPing()
                true
            } else {
                false
            }
        }

        binding.pingStartBtn.setOnClickListener {
            if (running) {
                stopPing()
            } else {
                startPing()
            }
        }

        binding.pingCopyBtn.setOnClickListener {
            val report = ToolboxModels.formatLocalPingReport(lastState, liveReplies.toList())
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("LocalPing", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectedProtocol(): String = when (binding.pingProtocolGroup.checkedChipId) {
        R.id.chipTcp -> "tcp"
        R.id.chipUdp -> "udp"
        else -> "icmp"
    }

    private fun updateProtocolFields(checkedId: Int) {
        when (checkedId) {
            R.id.chipTcp -> {
                binding.pingPortLayout.visibility = View.VISIBLE
                binding.pingSizeLayout.visibility = View.GONE
                val currentPort = binding.pingPort.text?.toString()?.trim().orEmpty()
                if (currentPort.isEmpty() || currentPort == "53") {
                    binding.pingPort.setText("443")
                }
            }
            R.id.chipUdp -> {
                binding.pingPortLayout.visibility = View.VISIBLE
                binding.pingSizeLayout.visibility = View.VISIBLE
                val currentPort = binding.pingPort.text?.toString()?.trim().orEmpty()
                if (currentPort.isEmpty() || currentPort == "443") {
                    binding.pingPort.setText("53")
                }
            }
            else -> {
                binding.pingPortLayout.visibility = View.GONE
                binding.pingSizeLayout.visibility = View.VISIBLE
            }
        }
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        binding.pingStartBtn.setText(if (isRunning) R.string.stop else R.string.start)
        binding.pingCopyBtn.isEnabled = liveReplies.isNotEmpty()
    }

    private fun startPing() {
        val target = binding.pingTarget.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            binding.pingTarget.error = getString(R.string.toolbox_error_invalid_target)
            return
        }
        val protocol = selectedProtocol()
        val port = binding.pingPort.text?.toString()?.toIntOrNull() ?: 0
        val count = binding.pingCount.text?.toString()?.toIntOrNull() ?: 10
        val interval = binding.pingInterval.text?.toString()?.toIntOrNull() ?: 1000
        val size = binding.pingSize.text?.toString()?.toIntOrNull() ?: 56

        lastState = null
        liveReplies.clear()
        seenSeq.clear()
        binding.pingSummaryCard.isVisible = true
        binding.pingRepliesCard.isVisible = false
        binding.pingStatusText.setText(R.string.toolbox_resolving_target)
        binding.pingStatsText.text = ""
        binding.pingRepliesText.text = ""
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("target", target)
            put("protocol", protocol)
            put("port", port)
            put("count", count)
            put("interval", interval)
            put("size", size)
        }.toString()

        runOnDefaultDispatcher {
            val cb = ToolboxCallback { stateJson ->
                if (stateJson.isNullOrBlank()) return@ToolboxCallback
                val parsed = ToolboxModels.parseLocalPingState(stateJson) ?: return@ToolboxCallback
                runOnMainDispatcher {
                    if (isFinishing || isDestroyed) return@runOnMainDispatcher
                    applyPingState(parsed, isFinal = parsed.phase == "done")
                }
            }
            val finalJson = Libcore.startLocalPing(paramsJson, cb)
            val finalState = ToolboxModels.parseLocalPingState(finalJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (finalState != null) {
                    applyPingState(finalState, isFinal = true)
                }
                setRunningUi(false)
            }
        }
    }

    private fun stopPing() {
        Libcore.cancelLocalPing()
        setRunningUi(false)
    }

    private fun applyPingState(state: LocalPingStateModel, isFinal: Boolean) {
        lastState = state
        if (state.replies.isNotEmpty()) {
            liveReplies.clear()
            seenSeq.clear()
            liveReplies.addAll(state.replies)
            state.replies.forEach { seenSeq.add(it.seq) }
        } else if (state.reply != null && seenSeq.add(state.reply.seq)) {
            liveReplies.add(state.reply)
            liveReplies.sortBy { it.seq }
        }

        if (state.error.isNotBlank()) {
            binding.pingStatusText.text = pingErrorText(state.error)
            binding.pingStatsText.text = ""
            setRunningUi(false)
            return
        }

        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        val proto = state.protocol.uppercase()
        val portPart = if (state.port > 0) ":${state.port}" else ""
        binding.pingStatusText.text = when (state.phase) {
            "resolving" -> getString(R.string.toolbox_resolving_target)
            "running" -> "${state.target}$addrPart · $proto$portPart · ${state.sent}/${state.count}"
            else -> "${state.target}$addrPart · $proto$portPart · ${getString(R.string.toolbox_completed)}"
        }

        val stats = ToolboxModels.computeLocalPingStats(liveReplies)
        val rttLine = if (stats.minRtt != null && stats.avgRtt != null && stats.maxRtt != null) {
            val jitterStr = stats.jitter?.let { " · 抖动 ${"%.2f".format(it)} ms" } ?: ""
            "\n延迟: 最小 ${"%.2f".format(stats.minRtt)} ms · 平均 ${"%.2f".format(stats.avgRtt)} ms · 最大 ${"%.2f".format(stats.maxRtt)} ms$jitterStr"
        } else {
            ""
        }
        binding.pingStatsText.text =
            "已发送 ${stats.sent} · 成功 ${stats.received} · 丢包 ${stats.lost} (${"%.1f".format(stats.lossPercent)}%)" + rttLine

        if (liveReplies.isNotEmpty()) {
            binding.pingRepliesCard.isVisible = true
            binding.pingRepliesText.text = liveReplies.joinToString("\n") { r ->
                when (r.status) {
                    "ok" -> {
                        val ttlStr = if (r.ttl > 0) "  TTL=${r.ttl}" else ""
                        val bytesStr = if (r.bytes > 0) "  ${r.bytes}B" else ""
                        "#${r.seq}  ${"%.2f".format(r.rtt)} ms$ttlStr$bytesStr"
                    }
                    "closed" -> "#${r.seq}  端口关闭 (${"%.2f".format(r.rtt)} ms)"
                    "timeout" -> "#${r.seq}  请求超时"
                    "unreachable" -> "#${r.seq}  目标不可达"
                    else -> "#${r.seq}  错误"
                }
            }
        }
        binding.pingCopyBtn.isEnabled = liveReplies.isNotEmpty()
        if (isFinal) {
            setRunningUi(false)
        }
    }

    private fun pingErrorText(code: String): String = when (code) {
        "invalid" -> getString(R.string.toolbox_error_invalid_target)
        "resolve" -> getString(R.string.toolbox_error_resolve)
        "denied" -> getString(R.string.toolbox_error_icmp_denied)
        else -> getString(R.string.toolbox_error_network)
    }

    override fun onDestroy() {
        Libcore.cancelLocalPing()
        super.onDestroy()
    }
}
