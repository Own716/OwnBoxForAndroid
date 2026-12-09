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
import io.nekohasekai.sagernet.database.DataStore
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
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

class TracerouteActivity : ThemedActivity() {

    companion object {
        private const val HISTORY_KEY = "toolbox_traceroute_history"
        private const val MAX_HISTORY = 12
    }

    private lateinit var binding: LayoutToolboxTracerouteBinding
    private var running = false
    private var lastState: TracerouteStateModel? = null
    private var roundsCount = 1
    private var continuousMode = false
    private var maxHops = 30
    private var copyMenuItem: MenuItem? = null

    private val geoCache = ConcurrentHashMap<String, String>()
    private val geoInFlight = ConcurrentHashMap.newKeySet<String>()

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
        binding.traceClearHistoryBtn.setOnClickListener {
            DataStore.profileCacheStore.putString(HISTORY_KEY, "[]")
            populateQuickTargets()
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
        val amber = Color.parseColor("#E59A1A")
        val green = Color.parseColor("#1E8E3E")

        binding.traceModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.traceHeroIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        binding.traceMaxHopsBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 24),
            dp2px(10).toFloat(),
        )
        binding.traceMaxHopsBadge.setTextColor(primary)

        binding.traceHopsIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(9).toFloat())
        binding.traceHopsIconImg.imageTintList = ColorStateList.valueOf(primary)
        binding.traceAvgIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(amber, dp2px(9).toFloat())
        binding.traceAvgIconImg.imageTintList = ColorStateList.valueOf(amber)
        binding.traceLossIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(green, dp2px(9).toFloat())
        binding.traceLossIconImg.imageTintList = ColorStateList.valueOf(green)
        binding.traceRoundIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(9).toFloat())
        binding.traceRoundIconImg.imageTintList = ColorStateList.valueOf(primary)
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

        binding.traceMaxHopsBadge.text = "$maxHops hops"
        binding.traceMaxHopsBadge.setOnClickListener {
            if (running) return@setOnClickListener
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_trace_metric_hops),
                "5 - 64",
                maxHops,
                5,
                64,
            ) { v ->
                maxHops = v
                binding.traceMaxHopsBadge.text = "$maxHops hops"
            }
        }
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

    private fun loadHistory(): List<String> {
        val raw = DataStore.profileCacheStore.getString(HISTORY_KEY).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
        }.getOrDefault(emptyList())
    }

    private fun pushHistory(target: String) {
        val updated = (listOf(target) + loadHistory().filterNot { it.equals(target, ignoreCase = true) }).take(MAX_HISTORY)
        DataStore.profileCacheStore.putString(HISTORY_KEY, JSONArray(updated).toString())
        populateQuickTargets()
    }

    private fun populateQuickTargets() {
        binding.traceQuickTargetsContainer.removeAllViews()
        val surface = getColor(R.color.md3_surface)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val history = loadHistory()
        binding.traceClearHistoryBtn.isVisible = history.isNotEmpty()

        val items: List<Pair<String, Int?>> = if (history.isNotEmpty()) {
            history.map { it to R.drawable.ic_baseline_history_24 }
        } else {
            val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this)
            buildList {
                endpoints.gateway?.let { add(it to R.drawable.ic_hardware_router) }
                add("223.5.5.5" to null)
                add("1.1.1.1" to null)
                add("baidu.com" to null)
            }
        }

        for ((value, iconRes) in items) {
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
                setPadding(dp2px(11), dp2px(7), dp2px(12), dp2px(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    binding.traceTarget.setText(value)
                    binding.traceTarget.setSelection(value.length)
                }
            }
            if (iconRes != null) {
                pill.addView(
                    ImageView(this).apply {
                        setImageResource(iconRes)
                        imageTintList = ColorStateList.valueOf(textSecondary)
                        layoutParams = LinearLayout.LayoutParams(dp2px(14), dp2px(14)).apply { marginEnd = dp2px(6) }
                    },
                )
            }
            pill.addView(
                TextView(this).apply {
                    text = value
                    textSize = 12.5f
                    setTextColor(textPrimary)
                },
            )
            binding.traceQuickTargetsContainer.addView(pill)
        }
    }

    private fun setRunningUi(isRunning: Boolean) {
        running = isRunning
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val stopRed = Color.parseColor("#D93025")
        binding.traceHeroSpinner.isVisible = isRunning
        binding.traceHeroIcon.isVisible = !isRunning

        if (isRunning) {
            binding.traceStartBtn.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(stopRed, 28))
            binding.traceStartBtn.setTextColor(stopRed)
            binding.traceStartBtn.setText(R.string.toolbox_trace_stop_cta)
        } else {
            binding.traceStartBtn.backgroundTintList = ColorStateList.valueOf(primary)
            binding.traceStartBtn.setTextColor(Color.WHITE)
            binding.traceStartBtn.setText(if (lastState != null) R.string.toolbox_retest else R.string.toolbox_trace_start_cta)
        }
        copyMenuItem?.isVisible = (lastState?.hops?.isNotEmpty() == true)
    }

    private fun startTraceroute() {
        val target = binding.traceTarget.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }

        lastState = null
        binding.traceLivePanel.isVisible = true
        binding.traceHopsContainer.removeAllViews()
        binding.traceHeroTitle.setText(R.string.toolbox_probing)
        binding.traceHeroSubtitle.setText(R.string.toolbox_resolving_target)
        binding.traceRoundSideLabel.isVisible = false
        binding.traceMetricHops.text = "0"
        binding.traceMetricAvg.text = "--"
        binding.traceMetricLoss.text = "0%"
        binding.traceMetricRound.text = if (continuousMode) getString(R.string.toolbox_trace_continuous_badge, 0) else "0 / $roundsCount"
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
                    applyTraceState(parsed)
                }
            }
            val finalJson = Libcore.startTraceroute(paramsJson, cb)
            val finalState = ToolboxModels.parseTracerouteState(finalJson)
            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (finalState != null) {
                    if (finalState.error != "invalid" && finalState.error != "resolve") {
                        pushHistory(target)
                    }
                    applyTraceState(finalState)
                }
                setRunningUi(false)
            }
        }
    }

    private fun stopTraceroute() {
        Libcore.cancelTraceroute()
        setRunningUi(false)
    }

    private fun isPublicIp(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty() || clean == "*") return false
        return runCatching {
            val addr = InetAddress.getByName(clean)
            !addr.isAnyLocalAddress &&
                !addr.isLoopbackAddress &&
                !addr.isLinkLocalAddress &&
                !addr.isSiteLocalAddress &&
                !addr.isMulticastAddress
        }.getOrDefault(false)
    }

    private fun resolveHopGeoAsync(ip: String) {
        if (geoCache.containsKey(ip) || !isPublicIp(ip) || !geoInFlight.add(ip)) return
        runOnDefaultDispatcher {
            val raw = runCatching { Libcore.lookupIPDetailDirectJSON(ip, 4000) }.getOrDefault("")
            val label = runCatching {
                val o = JSONObject(raw)
                val loc = listOf(o.optString("country"), o.optString("region"), o.optString("city"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .joinToString(" ")
                val asn = o.optString("asn").trim()
                val isp = o.optString("isp").ifBlank { o.optString("org") }.trim()
                listOf(loc, asn, isp).filter { it.isNotEmpty() }.joinToString(" · ")
            }.getOrDefault("")
            geoInFlight.remove(ip)
            if (label.isNotEmpty()) {
                geoCache[ip] = label
                onMainDispatcher {
                    if (!isFinishing && !isDestroyed) {
                        lastState?.let { renderHops(it) }
                    }
                }
            }
        }
    }

    private fun applyTraceState(state: TracerouteStateModel) {
        lastState = state
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val stopRed = Color.parseColor("#D93025")

        if (state.error.isNotBlank()) {
            binding.traceHeroIcon.setImageResource(R.drawable.ic_baseline_running_with_errors_24)
            binding.traceHeroIcon.imageTintList = ColorStateList.valueOf(stopRed)
            binding.traceHeroIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(stopRed, 28))
            binding.traceHeroTitle.setText(R.string.error_title)
            binding.traceHeroSubtitle.text = when (state.error) {
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "resolve" -> getString(R.string.toolbox_error_resolve)
                "denied" -> getString(R.string.toolbox_error_icmp_denied)
                else -> getString(R.string.toolbox_error_network)
            }
            setRunningUi(false)
            return
        }

        val done = (state.phase == "done")
        binding.traceHeroIcon.setImageResource(
            if (done) R.drawable.ic_baseline_check_24 else R.drawable.ic_baseline_alt_route_24,
        )
        binding.traceHeroIcon.imageTintList = ColorStateList.valueOf(primary)
        binding.traceHeroIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))

        binding.traceHeroTitle.setText(if (done) R.string.toolbox_completed else R.string.toolbox_probing)
        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        binding.traceHeroSubtitle.text = "${state.target}$addrPart · ICMP"

        binding.traceRoundSideLabel.isVisible = true
        binding.traceRoundSideLabel.text = if (continuousMode) {
            getString(R.string.toolbox_trace_continuous_badge, state.round)
        } else {
            getString(R.string.toolbox_trace_round_format, state.round, state.count)
        }

        val hopsCount = if (state.reached > 0) state.reached else state.hops.size
        binding.traceMetricHops.text = "$hopsCount"

        val answeredHops = state.hops.filter { it.received > 0 }
        val avgRtt = answeredHops.lastOrNull()?.avg ?: 0.0
        binding.traceMetricAvg.text = if (answeredHops.isNotEmpty()) "${"%.1f".format(avgRtt)} ms" else "--"

        val totalSent = state.hops.sumOf { it.sent }
        val totalRecv = state.hops.sumOf { it.received }
        val overallLoss = if (totalSent > 0) ((totalSent - totalRecv) * 100.0 / totalSent) else 0.0
        binding.traceMetricLoss.text = "${"%.0f".format(overallLoss)}%"
        binding.traceMetricRound.text = if (continuousMode) "${state.round}" else "${state.round} / ${state.count}"

        for (hop in state.hops) {
            hop.addrs.firstOrNull()?.let { resolveHopGeoAsync(it) }
        }
        renderHops(state)
    }

    private fun renderHops(state: TracerouteStateModel) {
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
                setPadding(dp2px(4), dp2px(9), dp2px(4), dp2px(9))
            }

            row.addView(
                TextView(this).apply {
                    text = "${hop.ttl}"
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(if (hop.received > 0) primary else textSec)
                    layoutParams = LinearLayout.LayoutParams(dp2px(28), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp2px(10)
                    }
                },
            )

            val centerCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val primaryIp = hop.addrs.firstOrNull()
            val addrLine = if (hop.addrs.isEmpty()) "*" else hop.addrs.joinToString(", ")
            centerCol.addView(
                TextView(this).apply {
                    text = addrLine + if (hop.unreachable) " [!]" else ""
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (hop.addrs.isEmpty()) textSec else textPrimary)
                },
            )
            val geoLabel = primaryIp?.let { geoCache[it] }
            val subText = if (!geoLabel.isNullOrBlank()) {
                geoLabel
            } else if (hop.received > 0) {
                "最佳 ${"%.1f".format(hop.best)}ms · 最差 ${"%.1f".format(hop.worst)}ms"
            } else {
                "*"
            }
            centerCol.addView(
                TextView(this).apply {
                    text = subText
                    textSize = 12f
                    setTextColor(textSec)
                },
            )
            row.addView(centerCol)

            val rightCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp2px(8)
                }
            }
            val rttColor = when {
                hop.received == 0 -> textSec
                hop.avg < 80 -> okGreen
                hop.avg < 180 -> warnAmber
                else -> errRed
            }
            rightCol.addView(
                TextView(this).apply {
                    text = if (hop.received > 0) "${"%.1f".format(hop.avg)} ms" else getString(R.string.toolbox_reply_timeout)
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(rttColor)
                },
            )
            rightCol.addView(
                TextView(this).apply {
                    text = "${"%.0f".format(hop.lossPercent)}%"
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            row.addView(rightCol)

            binding.traceHopsContainer.addView(row)
        }
    }

    override fun onDestroy() {
        Libcore.cancelTraceroute()
        super.onDestroy()
    }
}
