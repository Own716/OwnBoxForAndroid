package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.chip.Chip
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxTracerouteBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.TracerouteStateModel
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class TracerouteActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxTracerouteBinding
    private var running = false
    private var lastState: TracerouteStateModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxTracerouteBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_traceroute)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        for (i in 0 until binding.traceTargetPresets.childCount) {
            val chip = binding.traceTargetPresets.getChildAt(i) as? Chip ?: continue
            chip.setOnClickListener {
                binding.traceTarget.setText(chip.text)
            }
        }

        binding.traceTarget.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (!running) startTraceroute()
                true
            } else {
                false
            }
        }

        binding.traceStartBtn.setOnClickListener {
            if (running) {
                stopTraceroute()
            } else {
                startTraceroute()
            }
        }

        binding.traceCopyBtn.setOnClickListener {
            val state = lastState ?: return@setOnClickListener
            val report = ToolboxModels.formatTracerouteReport(state)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Traceroute", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        binding.traceStartBtn.setText(if (isRunning) R.string.stop else R.string.start)
        binding.traceCopyBtn.isEnabled = (lastState?.hops?.isNotEmpty() == true)
    }

    private fun startTraceroute() {
        val target = binding.traceTarget.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            binding.traceTarget.error = getString(R.string.toolbox_error_invalid_target)
            return
        }
        val maxHops = binding.traceMaxHops.text?.toString()?.toIntOrNull() ?: 30
        val count = binding.traceCount.text?.toString()?.toIntOrNull() ?: 5
        val interval = binding.traceInterval.text?.toString()?.toIntOrNull() ?: 1000

        lastState = null
        binding.traceSummaryCard.isVisible = true
        binding.traceHopsCard.isVisible = false
        binding.traceHopsContainer.removeAllViews()
        binding.traceStatusText.setText(R.string.toolbox_resolving_target)
        binding.traceMetaText.text = ""
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("target", target)
            put("max-hops", maxHops)
            put("count", count)
            put("interval", interval)
        }.toString()

        runOnDefaultDispatcher {
            val cb = ToolboxCallback { stateJson ->
                if (stateJson.isNullOrBlank()) return@ToolboxCallback
                val parsed = ToolboxModels.parseTracerouteState(stateJson) ?: return@ToolboxCallback
                runOnMainDispatcher {
                    if (isFinishing || isDestroyed) return@runOnMainDispatcher
                    applyTraceState(parsed, isFinal = parsed.phase == "done")
                }
            }
            val finalJson = Libcore.startTraceroute(paramsJson, cb)
            val finalState = ToolboxModels.parseTracerouteState(finalJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (finalState != null) {
                    applyTraceState(finalState, isFinal = true)
                }
                setRunningUi(false)
            }
        }
    }

    private fun stopTraceroute() {
        Libcore.cancelTraceroute()
        setRunningUi(false)
    }

    private fun applyTraceState(state: TracerouteStateModel, isFinal: Boolean) {
        lastState = state
        if (state.error.isNotBlank()) {
            binding.traceStatusText.text = when (state.error) {
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "resolve" -> getString(R.string.toolbox_error_resolve)
                "denied" -> getString(R.string.toolbox_error_icmp_denied)
                else -> getString(R.string.toolbox_error_network)
            }
            binding.traceMetaText.text = ""
            setRunningUi(false)
            return
        }

        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        binding.traceStatusText.text = when (state.phase) {
            "resolving" -> getString(R.string.toolbox_resolving_target)
            "running" -> "${state.target}$addrPart · 第 ${state.round}/${state.count} 轮"
            else -> "${state.target}$addrPart · ${getString(R.string.toolbox_completed)}"
        }
        val reachedText = if (state.reached > 0) "已到达第 ${state.reached} 跳" else "探测中"
        binding.traceMetaText.text = "$reachedText · 用时 ${"%.1f".format(state.elapsed)}s"

        if (state.hops.isNotEmpty()) {
            binding.traceHopsCard.isVisible = true
            binding.traceHopsContainer.removeAllViews()
            for (hop in state.hops) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dp2px(6), 0, dp2px(6))
                }
                val addrLine = if (hop.addrs.isEmpty()) "*" else hop.addrs.joinToString(", ")
                val reachTag = if (hop.unreachable) " [不可达]" else ""
                val title = TextView(this).apply {
                    text = "#${hop.ttl}  $addrLine$reachTag"
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Body1)
                }
                val statsLine = if (hop.received > 0) {
                    "成功 ${hop.received}/${hop.sent} · 丢包 ${"%.0f".format(hop.lossPercent)}% · 平均 ${"%.1f".format(hop.avg)} ms (最佳 ${"%.1f".format(hop.best)} / 最差 ${"%.1f".format(hop.worst)})"
                } else {
                    "已发 ${hop.sent} · 丢包 ${"%.0f".format(hop.lossPercent)}% · 超时"
                }
                val subtitle = TextView(this).apply {
                    text = statsLine
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_MaterialComponents_Caption)
                }
                row.addView(title)
                row.addView(subtitle)
                binding.traceHopsContainer.addView(row)
            }
        }
        binding.traceCopyBtn.isEnabled = state.hops.isNotEmpty()
        if (isFinal) {
            setRunningUi(false)
        }
    }

    override fun onDestroy() {
        Libcore.cancelTraceroute()
        super.onDestroy()
    }
}
