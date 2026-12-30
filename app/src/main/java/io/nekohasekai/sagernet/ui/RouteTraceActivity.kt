package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxRouteTraceBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.DnsTraceResultModel
import io.nekohasekai.sagernet.utils.RouteTraceResultModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class RouteTraceActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutToolboxRouteTraceBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var serviceRef: ISagerNetService? = null

    private var dnsMode = false
    private var network = "tcp"
    private var port = 443
    private var matchedOnly = false
    private var tracingMode: Boolean? = null
    private var lastRouteResult: RouteTraceResultModel? = null
    private var lastDnsResult: DnsTraceResultModel? = null
    private var copyMenuItem: MenuItem? = null

    private val historyKey = "toolbox_route_trace_history"
    private val historyList = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxRouteTraceBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_route_trace)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(20))
            insets
        }

        connection.connect(this, this)
        setupModeTabs()
        setupInputControls()
        loadHistory()
        renderHistoryPills()
        refreshConnectionNotice()
    }

    override fun onDestroy() {
        super.onDestroy()
        connection.disconnect(this)
    }

    override fun onServiceConnected(service: ISagerNetService) {
        serviceRef = service
        refreshConnectionNotice()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        refreshConnectionNotice()
    }

    private fun refreshConnectionNotice() {
        val connected = ToolboxUiHelper.isServiceConnected(serviceRef)
        binding.disconnectedNotice.isVisible = !connected
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        copyMenuItem = menu.add(0, 1, 0, R.string.toolbox_copy).apply {
            setIcon(R.drawable.ic_content_copy)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            isVisible = false
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) {
            val report = if (dnsMode) {
                lastDnsResult?.let { ToolboxModels.formatDnsTraceReport(it) }.orEmpty()
            } else {
                lastRouteResult?.let { ToolboxModels.formatRouteTraceReport(it) }.orEmpty()
            }
            if (report.isNotBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("TraceReport", report))
                Toast.makeText(this, R.string.copy_success, Toast.LENGTH_SHORT).show()
            }
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupModeTabs() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)

        binding.modeTrack.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(22).toFloat())
        binding.targetSurface.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
        binding.submitBtn.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(19).toFloat())
        binding.netProtoTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.portBox.background = ToolboxUiHelper.makePillDrawable(
            ColorUtils.setAlphaComponent(getColorAttr(android.R.attr.textColorPrimary), 14),
            dp2px(12).toFloat()
        )

        fun applyTab(selected: Boolean, tv: TextView) {
            tv.setTextColor(if (selected) primary else secondary)
            tv.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.background = if (selected) {
                ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(18).toFloat())
            } else {
                null
            }
        }
        applyTab(!dnsMode, binding.tabRoute)
        applyTab(dnsMode, binding.tabDns)
        binding.protoPortCard.isVisible = !dnsMode
        ToolboxUiHelper.styleSegmentedGroup(
            listOf(binding.netTcpBtn, binding.netUdpBtn),
            if (network == "udp") 1 else 0,
            this,
        )

        binding.tabRoute.setOnClickListener {
            if (dnsMode) {
                dnsMode = false
                setupModeTabs()
                renderActiveResult()
            }
        }
        binding.tabDns.setOnClickListener {
            if (!dnsMode) {
                dnsMode = true
                setupModeTabs()
                renderActiveResult()
            }
        }
    }

    private fun setupInputControls() {
        binding.targetInput.setText("")
        binding.targetInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                binding.clearBtn.isVisible = !s.isNullOrEmpty()
            }
        })
        binding.targetInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runTrace()
                true
            } else {
                false
            }
        }
        binding.clearBtn.setOnClickListener {
            binding.targetInput.setText("")
        }
        binding.submitBtn.setOnClickListener { runTrace() }
        binding.netTcpBtn.setOnClickListener {
            network = "tcp"
            ToolboxUiHelper.styleSegmentedGroup(listOf(binding.netTcpBtn, binding.netUdpBtn), 0, this)
        }
        binding.netUdpBtn.setOnClickListener {
            network = "udp"
            ToolboxUiHelper.styleSegmentedGroup(listOf(binding.netTcpBtn, binding.netUdpBtn), 1, this)
        }
        binding.clearHistoryBtn.setOnClickListener {
            ToolboxUiHelper.clearHistoryWithUndo(binding.root, historyKey, 10) {
                loadHistory()
                renderHistoryPills()
            }
        }
        binding.stepsFilterBtn.setOnClickListener {
            matchedOnly = !matchedOnly
            renderActiveResult()
        }
    }

    private fun loadHistory() {
        historyList.clear()
        val raw = runCatching { DataStore.profileCacheStore.getString(historyKey) }.getOrNull().orEmpty()
        if (raw.isBlank()) return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotEmpty() && !historyList.contains(v)) historyList.add(v)
            }
        }
    }

    private fun pushHistory(target: String) {
        val trimmed = target.trim()
        if (trimmed.isEmpty()) return
        historyList.remove(trimmed)
        historyList.add(0, trimmed)
        while (historyList.size > 10) historyList.removeAt(historyList.lastIndex)
        val arr = JSONArray()
        historyList.forEach { arr.put(it) }
        runCatching { DataStore.profileCacheStore.putString(historyKey, arr.toString()) }
        renderHistoryPills()
    }

    private fun renderHistoryPills() {
        binding.historyRow.removeAllViews()
        binding.historyBar.isVisible = historyList.isNotEmpty()
        if (historyList.isEmpty()) return
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColor(R.color.md3_surface)
        historyList.forEach { item ->
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(surface, dp2px(14).toFloat())
                setPadding(dp2px(10), dp2px(6), dp2px(12), dp2px(6))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    binding.targetInput.setText(item)
                    binding.targetInput.setSelection(item.length)
                    runTrace()
                }
            }
            pill.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_baseline_history_24)
                imageTintList = ColorStateList.valueOf(secondary)
                layoutParams = LinearLayout.LayoutParams(dp2px(14), dp2px(14)).apply { marginEnd = dp2px(5) }
            })
            pill.addView(TextView(this).apply {
                text = item
                textSize = 12f
                setTextColor(secondary)
            })
            binding.historyRow.addView(pill)
        }
    }

    private fun runTrace() {
        if (tracingMode != null) return
        val target = binding.targetInput.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_route_trace_hint, Toast.LENGTH_SHORT).show()
            return
        }
        if (!ToolboxUiHelper.isServiceConnected(serviceRef)) {
            Toast.makeText(this, R.string.toolbox_not_connected_hint, Toast.LENGTH_SHORT).show()
            return
        }
        val svc = serviceRef ?: run {
            Toast.makeText(this, R.string.toolbox_not_connected_hint, Toast.LENGTH_SHORT).show()
            return
        }

        binding.submitBtn.isEnabled = false
        binding.submitBtn.alpha = 0.45f
        pushHistory(target)

        port = (binding.portInput.text?.toString()?.toIntOrNull() ?: 443).coerceIn(1, 65535)
        val isDns = dnsMode
        val reqJson = JSONObject().apply {
            put("target", target)
            put("network", network)
            put("port", port)
        }.toString()

        tracingMode = isDns
        renderActiveResult()
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                if (isDns) {
                    runCatching { svc.traceActiveDnsJson(reqJson) }.getOrDefault("""{"error":"failed"}""")
                } else {
                    runCatching { svc.traceActiveRouteJson(reqJson) }.getOrDefault("""{"error":"failed"}""")
                }
            }
            tracingMode = null
            binding.submitBtn.isEnabled = true
            binding.submitBtn.alpha = 1f

            if (isDns) {
                lastDnsResult = ToolboxModels.parseDnsTraceResult(raw.ifBlank { """{"error":"failed"}""" })
            } else {
                lastRouteResult = ToolboxModels.parseRouteTraceResult(raw.ifBlank { """{"error":"failed"}""" })
            }
            renderActiveResult()
        }
    }

    private fun traceError(error: String): String = when (error) {
        "invalid" -> getString(if (dnsMode) R.string.toolbox_route_trace_invalid_dns else R.string.toolbox_route_trace_invalid_route)
        "stopped" -> getString(R.string.toolbox_not_connected_hint)
        "failed" -> getString(R.string.toolbox_route_trace_request_failed)
        "resolve_failed" -> getString(R.string.toolbox_route_trace_resolve_failed)
        else -> error
    }

    private fun addAsciiName(host: String, color: Int) {
        if (host.split('.').any { it.startsWith("xn--") }) {
            addDetailText(getString(R.string.toolbox_route_trace_ascii, host), color)
        }
    }

    private fun renderActiveResult() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        binding.heroDetailsContainer.removeAllViews()
        binding.stepsContainer.removeAllViews()
        if (tracingMode == dnsMode) {
            copyMenuItem?.isVisible = false
            binding.heroLabel.setText(R.string.toolbox_route_trace_working)
            binding.heroSub.text = binding.targetInput.text
            binding.heroDetailsContainer.isVisible = false
            binding.stepsHeaderRow.isVisible = false
            return
        }

        if (!dnsMode) {
            val res = lastRouteResult
            if (res == null) {
                copyMenuItem?.isVisible = false
                binding.heroLabel.setText(R.string.toolbox_route_trace_hero_empty)
                binding.heroSub.setText(R.string.toolbox_route_trace_hero_sub_empty)
                binding.heroDetailsContainer.isVisible = false
                binding.stepsHeaderRow.isVisible = false
                return
            }
            copyMenuItem?.isVisible = res.error.isBlank()
            if (res.error.isNotBlank()) {
                binding.heroLabel.setText(R.string.toolbox_route_trace_failed)
                binding.heroSub.text = traceError(res.error)
                binding.heroDetailsContainer.isVisible = false
                binding.stepsHeaderRow.isVisible = false
                return
            }

            binding.heroLabel.text = "${getString(R.string.toolbox_route_trace_final_outbound)}: ${res.finalOutbound}"
            binding.heroSub.text = if (res.matched != null) {
                "${getString(R.string.toolbox_route_trace_matched_rule)} #${res.matched.index + 1} (${res.matched.type}) · ${"%.2f".format(res.matchTimeMs)} ms"
            } else {
                "${getString(R.string.toolbox_route_trace_fallback)} · ${"%.2f".format(res.matchTimeMs)} ms"
            }

            binding.heroDetailsContainer.isVisible = true
            addAsciiName(res.host, secondary)
            if (res.chains.isNotEmpty()) {
                addDetailText(
                    "${getString(R.string.toolbox_route_trace_chain)}: ${res.chains.joinToString(" → ") { "${it.tag} (${it.type})" }}",
                    primary
                )
            }
            if (res.resolvedIps.isNotEmpty()) {
                val fakeTag = if (res.isFakeIp) " [Fake-IP]" else ""
                addDetailText(
                    "${getString(R.string.toolbox_route_trace_resolved)}: ${res.resolvedIps.joinToString(", ")}$fakeTag",
                    secondary
                )
            } else if (res.dstIp.isNotBlank()) {
                addDetailText("${getString(R.string.toolbox_route_trace_dst_ip)}: ${res.dstIp}", secondary)
            }

            binding.stepsHeaderRow.isVisible = res.steps.isNotEmpty()
            binding.stepsTitle.text = "${getString(R.string.toolbox_route_trace_steps)} (${res.checkedRules}/${res.totalRules})"
            binding.stepsFilterBtn.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(primary, if (matchedOnly) 28 else 12),
                dp2px(14).toFloat()
            )
            binding.stepsFilterBtn.setTextColor(if (matchedOnly) primary else secondary)

            val shownSteps = if (matchedOnly) res.steps.filter { it.matched } else res.steps
            shownSteps.forEach { st ->
                addStepCard(
                    index = st.index,
                    badge = st.type,
                    payload = st.payload,
                    targetTag = st.outbound.ifBlank { st.action },
                    matched = st.matched,
                    skipped = when (st.skipped) {
                        "no-ip" -> getString(R.string.toolbox_route_trace_no_ip)
                        "non-terminal:resolve" -> getString(R.string.toolbox_route_trace_continue)
                        else -> st.skipped
                    },
                    durationUs = st.durationUs,
                    primary = primary,
                    secondary = secondary,
                    primaryText = primaryText
                )
            }
        } else {
            val res = lastDnsResult
            if (res == null) {
                copyMenuItem?.isVisible = false
                binding.heroLabel.setText(R.string.toolbox_route_trace_hero_empty)
                binding.heroSub.setText(R.string.toolbox_route_trace_dns_sub_empty)
                binding.heroDetailsContainer.isVisible = false
                binding.stepsHeaderRow.isVisible = false
                return
            }
            copyMenuItem?.isVisible = res.error.isBlank()
            if (res.error.isNotBlank()) {
                binding.heroLabel.setText(R.string.toolbox_route_trace_failed)
                binding.heroSub.text = traceError(res.error)
                binding.heroDetailsContainer.isVisible = false
                binding.stepsHeaderRow.isVisible = false
                return
            }

            binding.heroLabel.text = "${getString(R.string.toolbox_route_trace_dns_server)}: ${res.matchedServer}"
            binding.heroSub.text = if (res.matched != null) {
                "${getString(R.string.toolbox_route_trace_matched_rule)} #${res.matched.index + 1} · ${"%.2f".format(res.elapsedMs)} ms"
            } else {
                "${getString(R.string.toolbox_route_trace_fallback)} · ${"%.2f".format(res.elapsedMs)} ms"
            }

            binding.heroDetailsContainer.isVisible = true
            addAsciiName(res.domain, secondary)
            if (res.resolvedIps.isNotEmpty()) {
                val fakeTag = if (res.isFakeIp) " [Fake-IP]" else ""
                addDetailText("${getString(R.string.toolbox_route_trace_resolved)}: ${res.resolvedIps.joinToString(", ")}$fakeTag", primary)
            } else if (res.resolveError.isNotBlank()) {
                addDetailText(res.resolveError, Color.parseColor("#EF4444"))
            }
            addDetailText(
                "Fake-IP: ${if (res.fakeIpEnabled) "ON" else "OFF"} · ${getString(R.string.toolbox_route_trace_default_server)}: ${res.finalServer}",
                secondary
            )

            binding.stepsHeaderRow.isVisible = res.steps.isNotEmpty()
            binding.stepsTitle.text = "${getString(R.string.toolbox_route_trace_steps)} (${res.steps.size}/${res.totalRules})"
            binding.stepsFilterBtn.background = ToolboxUiHelper.makePillDrawable(
                ColorUtils.setAlphaComponent(primary, if (matchedOnly) 28 else 12),
                dp2px(14).toFloat()
            )
            binding.stepsFilterBtn.setTextColor(if (matchedOnly) primary else secondary)

            val shown = if (matchedOnly) res.steps.filter { it.matched } else res.steps
            shown.forEach { st ->
                addStepCard(
                    index = st.index,
                    badge = "DNS",
                    payload = st.payload,
                    targetTag = st.server.ifBlank { st.action },
                    matched = st.matched,
                    skipped = st.skipped,
                    durationUs = st.durationUs,
                    primary = primary,
                    secondary = secondary,
                    primaryText = primaryText
                )
            }
        }
    }

    private fun addDetailText(msg: String, color: Int) {
        binding.heroDetailsContainer.addView(TextView(this).apply {
            text = msg
            textSize = 13f
            setTextColor(color)
            setPadding(0, dp2px(3), 0, 0)
        })
    }

    private fun addStepCard(
        index: Int,
        badge: String,
        payload: String,
        targetTag: String,
        matched: Boolean,
        skipped: String,
        durationUs: Long,
        primary: Int,
        secondary: Int,
        primaryText: Int,
    ) {
        val hitGreen = Color.parseColor("#10B981")
        val card = MaterialCardView(this).apply {
            radius = dp2px(16).toFloat()
            cardElevation = 0f
            setCardBackgroundColor(getColor(R.color.md3_surface))
            if (matched) {
                strokeWidth = dp2px(1)
                strokeColor = hitGreen
            } else {
                strokeWidth = 0
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp2px(8) }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(14), dp2px(11), dp2px(14), dp2px(11))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = "#${index + 1} · $badge"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (matched) hitGreen else secondary)
            background = ToolboxUiHelper.makePillDrawable(
                if (matched) ColorUtils.setAlphaComponent(hitGreen, 24) else ColorUtils.setAlphaComponent(primaryText, 14),
                dp2px(10).toFloat()
            )
            setPadding(dp2px(8), dp2px(3), dp2px(8), dp2px(3))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp2px(8) }
        })
        top.addView(TextView(this).apply {
            text = if (matched) "\u2713 $targetTag" else targetTag
            textSize = 12f
            typeface = if (matched) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            setTextColor(if (matched) hitGreen else secondary)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(TextView(this).apply {
            text = "${durationUs}μs"
            textSize = 11f
            setTextColor(secondary)
        })
        col.addView(top)

        col.addView(TextView(this).apply {
            text = if (skipped.isNotBlank()) "$payload ($skipped)" else payload
            textSize = 13f
            setTextColor(primaryText)
            setPadding(0, dp2px(6), 0, 0)
        })
        card.addView(col)
        binding.stepsContainer.addView(card)
    }
}
