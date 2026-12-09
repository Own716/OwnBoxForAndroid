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
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxTracerouteBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import io.nekohasekai.sagernet.utils.TracerouteStateModel
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class TracerouteActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxTracerouteBinding
    private var running = false
    private var lastState: TracerouteStateModel? = null
    private var roundsCount = 1
    private var continuousMode = false
    private var maxHops = 30
    private var copyMenuItem: MenuItem? = null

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

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        setupVisualStyles()
        setupModeAndHops()
        setupTargetControls()
        populateQuickTargets()

        binding.traceStartBtn.setOnClickListener {
            if (running) stopTraceroute() else startTraceroute()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = (lastState?.hops?.isNotEmpty() == true)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report) {
            val state = lastState ?: return true
            val report = ToolboxModels.formatTracerouteReport(state)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Traceroute", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val tileFill = ColorUtils.setAlphaComponent(textPrimary, 12)
        val tileRadius = dp2px(12).toFloat()

        binding.traceModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.traceHopsTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.traceEmptyIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(12).toFloat())
        binding.traceStateBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 28),
            dp2px(10).toFloat(),
        )
        binding.traceStateBadge.setTextColor(primary)

        listOf(binding.traceTileHops, binding.traceTileRound, binding.traceTileElapsed).forEach {
            it.background = ToolboxUiHelper.makePillDrawable(tileFill, tileRadius)
        }
    }

    private fun setupModeAndHops() {
        val modeTabs = listOf(binding.tabTraceFast, binding.tabTraceStandard, binding.tabTraceContinuous)
        fun selectMode(idx: Int) {
            when (idx) {
                0 -> {
                    roundsCount = 1
                    continuousMode = false
                }
                1 -> {
                    roundsCount = 3
                    continuousMode = false
                }
                else -> {
                    roundsCount = 1
                    continuousMode = true
                }
            }
            ToolboxUiHelper.styleSegmentedGroup(modeTabs, idx, this)
        }
        modeTabs[0].setOnClickListener { if (!running) selectMode(0) }
        modeTabs[1].setOnClickListener { if (!running) selectMode(1) }
        modeTabs[2].setOnClickListener { if (!running) selectMode(2) }
        selectMode(0)

        val hopValues = listOf(15, 30, 64)
        val hopBtns = listOf(binding.hopsPreset15, binding.hopsPreset30, binding.hopsPreset64)
        hopValues.forEachIndexed { idx, v ->
            hopBtns[idx].setOnClickListener {
                maxHops = v
                ToolboxUiHelper.stylePresetRow(hopBtns, idx, this)
            }
        }
        ToolboxUiHelper.stylePresetRow(hopBtns, 1, this)
    }

    private fun setupTargetControls() {
        binding.traceClearBtn.isVisible = !binding.traceTarget.text.isNullOrEmpty()
        binding.traceTarget.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.traceClearBtn.isVisible = !s.isNullOrEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.traceClearBtn.setOnClickListener {
            binding.traceTarget.setText("")
            binding.traceTarget.requestFocus()
        }
        binding.traceTarget.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && !running) {
                startTraceroute()
                true
            } else {
                false
            }
        }
    }

    private fun populateQuickTargets() {
        binding.traceQuickTargetsContainer.removeAllViews()
        val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColor(R.color.md3_surface)

        fun addPill(label: String, targetValue: String, iconRes: Int? = null, highlight: Boolean = false) {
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
                    binding.traceTarget.setText(targetValue)
                    binding.traceTarget.setSelection(targetValue.length)
                }
            }
            if (iconRes != null) {
                pill.addView(
                    ImageView(this).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(if (highlight) primary else textSecondary)
                        layoutParams = LinearLayout.LayoutParams(dp2px(15), dp2px(15)).apply {
                            marginEnd = dp2px(6)
                        }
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
            binding.traceQuickTargetsContainer.addView(pill)
        }

        endpoints.gateway?.let { gw ->
            addPill("${getString(R.string.toolbox_quick_gateway)} $gw", gw, R.drawable.ic_hardware_router, true)
        }
        endpoints.dnsServers.forEach { dns ->
            addPill("DNS $dns", dns, R.drawable.ic_action_dns, true)
        }
        listOf("223.5.5.5", "1.1.1.1", "8.8.8.8", "baidu.com").forEach { preset ->
            addPill(preset, preset)
        }
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val stopRed = Color.parseColor("#D93025")
        binding.traceStartBtn.backgroundTintList = ColorStateList.valueOf(if (isRunning) stopRed else primary)
        binding.traceStartBtn.setText(if (isRunning) R.string.toolbox_trace_stop_cta else R.string.toolbox_trace_start_cta)
        copyMenuItem?.isVisible = (lastState?.hops?.isNotEmpty() == true)
    }

    private fun startTraceroute() {
        val target = binding.traceTarget.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }

        lastState = null
        binding.traceEmptyState.isVisible = false
        binding.traceLivePanel.isVisible = true
        binding.traceHopsContainer.removeAllViews()
        binding.traceStatusText.setText(R.string.toolbox_resolving_target)
        binding.traceStateBadge.setText(R.string.toolbox_probing)
        binding.traceMetricHops.text = "--"
        binding.traceMetricRound.text = if (continuousMode) getString(R.string.toolbox_trace_continuous_badge, 0) else "0/$roundsCount"
        binding.traceMetricElapsed.text = "0.0s"
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("target", target)
            put("max-hops", maxHops)
            put("count", roundsCount)
            put("continuous", continuousMode)
            put("interval", 1000)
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
            binding.traceStateBadge.setText(R.string.error_title)
            setRunningUi(false)
            return
        }

        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        binding.traceStatusText.text = "${state.target}$addrPart"
        binding.traceStateBadge.text = if (state.phase == "done") {
            getString(R.string.toolbox_completed)
        } else {
            getString(R.string.toolbox_probing)
        }
        binding.traceMetricHops.text = if (state.reached > 0) "${state.reached} 跳" else "${state.hops.size} 跳"
        binding.traceMetricRound.text = if (continuousMode) {
            getString(R.string.toolbox_trace_continuous_badge, state.round)
        } else {
            "${state.round}/${state.count}"
        }
        binding.traceMetricElapsed.text = "${"%.1f".format(state.elapsed)}s"

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val okGreen = Color.parseColor("#22A06B")
        val warnAmber = Color.parseColor("#E59A1A")
        val errRed = Color.parseColor("#D93025")
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)

        binding.traceHopsContainer.removeAllViews()
        for (hop in state.hops) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(
                    ColorUtils.setAlphaComponent(textPrimary, 10),
                    dp2px(12).toFloat(),
                )
                setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp2px(6) }
            }

            row.addView(
                TextView(this).apply {
                    text = "${hop.ttl}"
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (hop.received > 0) primary else textSec)
                    background = ToolboxUiHelper.makePillDrawable(
                        ColorUtils.setAlphaComponent(if (hop.received > 0) primary else textSec, 26),
                        dp2px(14).toFloat(),
                    )
                    layoutParams = LinearLayout.LayoutParams(dp2px(28), dp2px(28)).apply {
                        marginEnd = dp2px(10)
                    }
                },
            )

            val centerCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val addrLine = if (hop.addrs.isEmpty()) "*" else hop.addrs.joinToString(", ")
            centerCol.addView(
                TextView(this).apply {
                    text = addrLine + if (hop.unreachable) " [不可达]" else ""
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (hop.addrs.isEmpty()) textSec else textPrimary)
                },
            )
            centerCol.addView(
                TextView(this).apply {
                    text = if (hop.received > 0) {
                        "最佳 ${"%.1f".format(hop.best)}ms · 最差 ${"%.1f".format(hop.worst)}ms · 丢包 ${"%.0f".format(hop.lossPercent)}%"
                    } else {
                        "已发 ${hop.sent} · 丢包 ${"%.0f".format(hop.lossPercent)}%"
                    }
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            row.addView(centerCol)

            row.addView(
                TextView(this).apply {
                    text = if (hop.received > 0) "${"%.1f".format(hop.avg)} ms" else "超时"
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(
                        when {
                            hop.received == 0 -> errRed
                            hop.avg > 150 -> warnAmber
                            else -> okGreen
                        },
                    )
                },
            )

            binding.traceHopsContainer.addView(row)
        }

        copyMenuItem?.isVisible = state.hops.isNotEmpty()
        if (isFinal) {
            setRunningUi(false)
        }
    }

    override fun onDestroy() {
        Libcore.cancelTraceroute()
        super.onDestroy()
    }
}
