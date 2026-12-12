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
import android.view.View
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.LayoutToolboxLocalPingBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.LocalPingReplyModel
import io.nekohasekai.sagernet.utils.LocalPingStateModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import libcore.Libcore
import libcore.ToolboxCallback
import org.json.JSONObject

class LocalPingActivity : ThemedActivity() {

    private lateinit var binding: LayoutToolboxLocalPingBinding
    private var running = false
    private var lastState: LocalPingStateModel? = null
    private val liveReplies = mutableListOf<LocalPingReplyModel>()
    private val seenSeq = mutableSetOf<Int>()

    private var protocol = "icmp"
    private var tcpPort = 443
    private var udpPort = 53
    private var countValue = 10
    private var intervalValue = 1000
    private var sizeValue = 56
    private var copyMenuItem: MenuItem? = null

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

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        setupVisualStyles()
        setupProtocolTabs()
        setupPresetTracks()
        setupTargetControls()
        populateQuickTargets()
        setRunningUi(false)

        binding.pingStartBtn.setOnClickListener {
            if (running) stopPing() else startPing()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_toolbox_copy, menu)
        copyMenuItem = menu.findItem(R.id.action_copy_report)
        copyMenuItem?.isVisible = liveReplies.isNotEmpty()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_copy_report) {
            val report = ToolboxModels.formatLocalPingReport(lastState, liveReplies.toList())
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("LocalPing", report))
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupVisualStyles() {
        binding.pingProgressBadge.minEms = 7
        binding.pingProgressBadge.gravity = android.view.Gravity.CENTER
        listOf(binding.pingProgressBadge, binding.metricAvg, binding.metricLoss).forEach {
            it.fontFeatureSettings = "tnum"
        }
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val tileFill = ColorUtils.setAlphaComponent(textPrimary, 12)
        val tileRadius = dp2px(12).toFloat()

        binding.pingProtocolTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.pingCountTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.pingIntervalTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.pingSizeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.pingEmptyIconBg.background = ToolboxUiHelper.makeCircleDrawable(ColorUtils.setAlphaComponent(primary, 28))
        binding.pingPortBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 30),
            dp2px(10).toFloat(),
        )
        binding.pingPortBadge.setTextColor(primary)
        binding.pingProgressBadge.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(primary, 28),
            dp2px(10).toFloat(),
        )
        binding.pingProgressBadge.setTextColor(primary)

        listOf(binding.tileAvg, binding.tileLoss, binding.tileMinMax, binding.tileJitter).forEach {
            it.background = ToolboxUiHelper.makePillDrawable(tileFill, tileRadius)
        }
    }

    private fun setupProtocolTabs() {
        val tabs = listOf(binding.tabIcmp, binding.tabTcp, binding.tabUdp)
        val protocols = listOf("icmp", "tcp", "udp")

        fun selectProto(idx: Int) {
            protocol = protocols[idx]
            ToolboxUiHelper.styleSegmentedGroup(tabs, idx, this)
            updateProtocolUi()
        }

        tabs.forEachIndexed { idx, view ->
            view.setOnClickListener {
                if (!running) selectProto(idx)
            }
        }
        selectProto(0)
    }

    private fun updateProtocolUi() {
        when (protocol) {
            "tcp" -> {
                binding.pingPortBadge.isVisible = true
                binding.pingPortBadge.text = ":$tcpPort"
                binding.pingSizeRow.isVisible = false
                binding.pingTipText.setText(R.string.toolbox_ping_tip_tcp)
            }
            "udp" -> {
                binding.pingPortBadge.isVisible = true
                binding.pingPortBadge.text = ":$udpPort"
                binding.pingSizeRow.isVisible = (udpPort != 53)
                binding.pingTipText.setText(R.string.toolbox_ping_tip_udp)
            }
            else -> {
                binding.pingPortBadge.isVisible = false
                binding.pingSizeRow.isVisible = true
                binding.pingTipText.setText(R.string.toolbox_ping_tip_icmp)
            }
        }
    }

    private fun setupPresetTracks() {
        val counts = listOf(5, 10, 50)
        val countBtns = listOf(binding.countPreset5, binding.countPreset10, binding.countPreset50, binding.countPresetCustom)
        fun refreshCount() {
            val idx = counts.indexOf(countValue)
            ToolboxUiHelper.stylePresetRow(countBtns, if (idx >= 0) idx else 3, this)
            ToolboxUiHelper.setEditIconOrText(
                binding.countPresetCustom,
                if (idx == -1) "$countValue" else null,
                idx == -1,
                this,
            )
        }
        counts.forEachIndexed { idx, v ->
            countBtns[idx].setOnClickListener { countValue = v; refreshCount() }
        }
        binding.countPresetCustom.setOnClickListener {
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_count_hint),
                "1 - 9999",
                countValue,
                1,
                9999,
            ) { v ->
                countValue = v
                refreshCount()
            }
        }
        refreshCount()

        val intervals = listOf(200, 500, 1000)
        val intervalBtns = listOf(binding.intervalPreset200, binding.intervalPreset500, binding.intervalPreset1000, binding.intervalPresetCustom)
        fun refreshInterval() {
            val idx = intervals.indexOf(intervalValue)
            ToolboxUiHelper.stylePresetRow(intervalBtns, if (idx >= 0) idx else 3, this)
            ToolboxUiHelper.setEditIconOrText(
                binding.intervalPresetCustom,
                if (idx == -1) "${intervalValue}ms" else null,
                idx == -1,
                this,
            )
        }
        intervals.forEachIndexed { idx, v ->
            intervalBtns[idx].setOnClickListener { intervalValue = v; refreshInterval() }
        }
        binding.intervalPresetCustom.setOnClickListener {
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_interval_hint),
                "100 - 10000 ms",
                intervalValue,
                100,
                10000,
            ) { v ->
                intervalValue = v
                refreshInterval()
            }
        }
        refreshInterval()

        val sizes = listOf(32, 56, 1472)
        val sizeBtns = listOf(binding.sizePreset32, binding.sizePreset56, binding.sizePreset1472, binding.sizePresetCustom)
        fun refreshSize() {
            val idx = sizes.indexOf(sizeValue)
            ToolboxUiHelper.stylePresetRow(sizeBtns, if (idx >= 0) idx else 3, this)
            ToolboxUiHelper.setEditIconOrText(
                binding.sizePresetCustom,
                if (idx == -1) "${sizeValue}B" else null,
                idx == -1,
                this,
            )
        }
        sizes.forEachIndexed { idx, v ->
            sizeBtns[idx].setOnClickListener { sizeValue = v; refreshSize() }
        }
        binding.sizePresetCustom.setOnClickListener {
            ToolboxUiHelper.showNumberInputDialog(
                this,
                getString(R.string.toolbox_size_hint),
                "0 - 65000 B",
                sizeValue,
                0,
                65000,
            ) { v ->
                sizeValue = v
                refreshSize()
            }
        }
        refreshSize()
    }

    private fun setupTargetControls() {
        binding.pingClearBtn.isVisible = !binding.pingTarget.text.isNullOrEmpty()
        binding.pingTarget.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.pingClearBtn.isVisible = !s.isNullOrEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.pingClearBtn.setOnClickListener {
            binding.pingTarget.setText("")
            binding.pingTarget.requestFocus()
        }
        binding.pingTarget.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE && !running) {
                startPing()
                true
            } else {
                false
            }
        }
        binding.pingPortBadge.setOnClickListener { showPortPickerDialog() }
    }

    private fun showPortPickerDialog() {
        val current = if (protocol == "tcp") tcpPort else udpPort
        val presets = if (protocol == "tcp") {
            arrayOf("80 (HTTP)", "443 (HTTPS)", "22 (SSH)", "8080", getString(R.string.toolbox_custom_port))
        } else {
            arrayOf("53 (DNS)", "443 (QUIC)", "3478 (STUN)", "123 (NTP)", getString(R.string.toolbox_custom_port))
        }
        val portNumbers = if (protocol == "tcp") intArrayOf(80, 443, 22, 8080) else intArrayOf(53, 443, 3478, 123)

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbox_port_hint)
            .setItems(presets) { _, which ->
                if (which < portNumbers.size) {
                    val chosen = portNumbers[which]
                    if (protocol == "tcp") tcpPort = chosen else udpPort = chosen
                    updateProtocolUi()
                } else {
                    ToolboxUiHelper.showNumberInputDialog(
                        this,
                        getString(R.string.toolbox_port_hint),
                        "1 - 65535",
                        current,
                        1,
                        65535,
                    ) { p ->
                        if (protocol == "tcp") tcpPort = p else udpPort = p
                        updateProtocolUi()
                    }
                }
            }
            .show()
    }

    private fun populateQuickTargets() {
        binding.pingQuickTargetsContainer.removeAllViews()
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
                    binding.pingTarget.setText(targetValue)
                    binding.pingTarget.setSelection(targetValue.length)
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
            binding.pingQuickTargetsContainer.addView(pill)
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
        listOf(
            binding.tabIcmp, binding.tabTcp, binding.tabUdp,
            binding.pingTarget, binding.pingClearBtn, binding.pingPortBadge,
            binding.countPreset5, binding.countPreset10, binding.countPreset50, binding.countPresetCustom,
            binding.intervalPreset200, binding.intervalPreset500, binding.intervalPreset1000, binding.intervalPresetCustom,
            binding.sizePreset32, binding.sizePreset56, binding.sizePreset1472, binding.sizePresetCustom,
        ).forEach { it.isEnabled = !isRunning }
        for (index in 0 until binding.pingQuickTargetsContainer.childCount) {
            binding.pingQuickTargetsContainer.getChildAt(index).isEnabled = !isRunning
        }
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        ToolboxUiHelper.styleActionButton(
            binding.pingStartBtn,
            isRunning = isRunning,
            idleBgColor = primary,
            idleText = getString(R.string.toolbox_ping_start_cta),
            stopText = getString(R.string.toolbox_ping_stop_cta),
        )
        copyMenuItem?.isVisible = liveReplies.isNotEmpty()
    }

    private fun startPing() {
        val target = binding.pingTarget.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }
        val activePort = when (protocol) {
            "tcp" -> tcpPort
            "udp" -> udpPort
            else -> 0
        }

        lastState = null
        liveReplies.clear()
        seenSeq.clear()
        binding.pingEmptyState.isVisible = false
        binding.pingLivePanel.isVisible = true
        binding.pingStatusText.setText(R.string.toolbox_resolving_target)
        binding.pingProgressBadge.text = "0 / $countValue"
        binding.metricAvg.text = "--"
        binding.metricLoss.text = "--"
        binding.metricMinMax.text = "--"
        binding.metricJitter.text = "--"
        binding.pingRepliesList.removeAllViews()
        binding.pingChart.setReplies(emptyList(), getColorAttr(com.google.android.material.R.attr.colorPrimary))
        setRunningUi(true)

        val paramsJson = JSONObject().apply {
            put("target", target)
            put("protocol", protocol)
            put("port", activePort)
            put("count", countValue)
            put("interval", intervalValue)
            put("size", sizeValue)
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
            binding.pingStatusText.text = when (state.error) {
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "resolve" -> getString(R.string.toolbox_error_resolve)
                "denied" -> getString(R.string.toolbox_error_icmp_denied)
                else -> getString(R.string.toolbox_error_network)
            }
            binding.pingProgressBadge.text = getString(R.string.error_title)
            setRunningUi(false)
            return
        }

        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        val proto = state.protocol.uppercase()
        val portPart = if (state.port > 0) ":${state.port}" else ""
        binding.pingStatusText.text = "${state.target}$addrPart · $proto$portPart"
        binding.pingProgressBadge.text = if (state.phase == "done") {
            getString(R.string.toolbox_completed)
        } else {
            "${state.sent} / ${state.count}"
        }

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val okGreen = Color.parseColor("#22A06B")
        val warnAmber = Color.parseColor("#E59A1A")
        val errRed = Color.parseColor("#D93025")

        val stats = ToolboxModels.computeLocalPingStats(liveReplies)
        binding.metricAvg.text = stats.avgRtt?.let { "${"%.1f".format(it)} ms" } ?: "--"
        binding.metricLoss.text = if (stats.sent > 0) "${"%.1f".format(stats.lossPercent)}%" else "--"
        binding.metricLoss.setTextColor(
            when {
                stats.sent == 0 -> getColorAttr(android.R.attr.textColorPrimary)
                stats.lossPercent == 0.0 -> okGreen
                stats.lossPercent < 25.0 -> warnAmber
                else -> errRed
            },
        )
        binding.metricMinMax.text = if (stats.minRtt != null && stats.maxRtt != null) {
            "${"%.1f".format(stats.minRtt)} / ${"%.1f".format(stats.maxRtt)} ms"
        } else {
            "--"
        }
        binding.metricJitter.text = stats.jitter?.let { "${"%.2f".format(it)} ms" } ?: "--"

        binding.pingChart.setReplies(liveReplies, primary)

        binding.pingRepliesList.removeAllViews()
        val recent = liveReplies.asReversed().take(50)
        for (r in recent) {
            val dotColor = when (r.status) {
                "ok" -> okGreen
                "closed" -> warnAmber
                else -> errRed
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp2px(5), 0, dp2px(5))
            }
            row.addView(
                View(this).apply {
                    background = ToolboxUiHelper.makePillDrawable(dotColor, dp2px(4).toFloat())
                    layoutParams = LinearLayout.LayoutParams(dp2px(7), dp2px(7)).apply {
                        marginEnd = dp2px(10)
                    }
                },
            )
            row.addView(
                TextView(this).apply {
                    text = "#${r.seq}"
                    textSize = 13f
                    setTextColor(getColorAttr(android.R.attr.textColorSecondary))
                    layoutParams = LinearLayout.LayoutParams(dp2px(42), LinearLayout.LayoutParams.WRAP_CONTENT)
                },
            )
            val detail = when (r.status) {
                "ok" -> buildString {
                    if (r.ttl > 0) append("TTL ${r.ttl}")
                    if (r.bytes > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${r.bytes} B")
                    }
                    if (isEmpty()) append(getString(R.string.toolbox_reply_ok))
                }
                "closed" -> getString(R.string.toolbox_reply_closed)
                "timeout" -> getString(R.string.toolbox_reply_timeout)
                "unreachable" -> getString(R.string.toolbox_reply_unreachable)
                else -> getString(R.string.toolbox_reply_error)
            }
            row.addView(
                TextView(this).apply {
                    text = detail
                    textSize = 13f
                    setTextColor(getColorAttr(android.R.attr.textColorSecondary))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            row.addView(
                TextView(this).apply {
                    text = if (r.status == "ok" || r.status == "closed") "${"%.2f".format(r.rtt)} ms" else "--"
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(dotColor)
                },
            )
            binding.pingRepliesList.addView(row)
        }

        copyMenuItem?.isVisible = liveReplies.isNotEmpty()
        if (isFinal) {
            setRunningUi(false)
        }
    }

    override fun onDestroy() {
        Libcore.cancelLocalPing()
        super.onDestroy()
    }
}
