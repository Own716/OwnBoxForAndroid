package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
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
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxDnsQueryBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.utils.DnsQueryResultModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import libcore.Libcore
import org.json.JSONArray
import org.json.JSONObject

class DnsQueryActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        private const val HISTORY_KEY = "toolbox_dns_query_history"
        private const val MAX_HISTORY = 12
    }

    private lateinit var binding: LayoutToolboxDnsQueryBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var lastResult: DnsQueryResultModel? = null
    private var lastCompareResults: List<DnsQueryResultModel>? = null
    private var mode = "follow"
    private var recordType = "A"
    private var customServer = "https://dns.google/dns-query"
    private var copyMenuItem: MenuItem? = null
    private var clearMenuItem: MenuItem? = null
    private var serviceConnectedFlag = false

    private val recordTypes = listOf("A", "AAAA", "CNAME", "HTTPS", "TXT", "MX", "NS", "SOA", "PTR", "SRV")
    private val presetServers = listOf(
        "223.5.5.5",
        "119.29.29.29",
        "https://dns.alidns.com/dns-query",
        "1.1.1.1",
        "8.8.8.8",
        "https://cloudflare-dns.com/dns-query",
        "https://dns.google/dns-query",
        "tls://dns.google",
        "quic://dns.adguard-dns.com",
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxDnsQueryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_dns_query)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(24))
            insets
        }

        setupVisualStyles()
        setupModeTabs()
        setupDomainControls()
        populateQuickDomains()
        setupRecordTypes()
        setupServerPicker()
        refreshFollowAvailability()

        binding.dnsSubmitBtn.setOnClickListener { executeQuery() }
        binding.dnsClearHistoryBtn.setOnClickListener {
            ToolboxUiHelper.clearHistoryWithUndo(binding.root, HISTORY_KEY, MAX_HISTORY, ignoreCase = true) {
                populateQuickDomains()
            }
        }
        binding.dnsCompareSwitch.setOnCheckedChangeListener { _, checked ->
            binding.dnsCustomPanel.isVisible = checked || (mode == "custom")
        }

        connection.connect(this, this)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        clearMenuItem = menu.add(0, 1, 0, R.string.clear_cache).apply {
            setIcon(R.drawable.baseline_delete_sweep_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            isVisible = (lastResult != null || !lastCompareResults.isNullOrEmpty())
        }
        copyMenuItem = menu.add(0, 2, 1, R.string.toolbox_copy).apply {
            setIcon(R.drawable.ic_content_copy)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            isVisible = (lastResult != null || !lastCompareResults.isNullOrEmpty())
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> {
                lastResult = null
                lastCompareResults = null
                binding.dnsLivePanel.isVisible = false
                binding.dnsEmptyState.isVisible = true
                clearMenuItem?.isVisible = false
                copyMenuItem?.isVisible = false
                true
            }
            2 -> {
                val report = lastCompareResults?.let { ToolboxModels.formatDnsCompareReport(it) }
                    ?: lastResult?.let { ToolboxModels.formatDnsQueryReport(it) }
                    ?: return true
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("DnsQuery", report))
                Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setupVisualStyles() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        binding.dnsModeTrack.background = ToolboxUiHelper.makeSegmentedTrackDrawable(this)
        binding.dnsEmptyIconBg.background = ToolboxUiHelper.makeIconBadgeDrawable(primary, dp2px(12).toFloat())
        binding.dnsSubmitBtn.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(19).toFloat())
    }

    private fun refreshFollowAvailability() {
        serviceConnectedFlag = ToolboxUiHelper.isServiceConnected(connection.service)
        binding.dnsFollowWarning.isVisible = !serviceConnectedFlag
        binding.tabModeFollow.alpha = if (serviceConnectedFlag) 1f else 0.45f
        if (!serviceConnectedFlag && mode == "follow") {
            selectMode(1)
        }
    }

    private fun selectMode(idx: Int) {
        val tabs = listOf(binding.tabModeFollow, binding.tabModeSystem, binding.tabModeCustom)
        val modes = listOf("follow", "system", "custom")
        mode = modes[idx]
        ToolboxUiHelper.styleSegmentedGroup(tabs, idx, this)
        if (!serviceConnectedFlag) {
            binding.tabModeFollow.alpha = 0.45f
        }
        binding.dnsCustomPanel.isVisible = (mode == "custom") || binding.dnsCompareSwitch.isChecked
        binding.dnsTipText.setText(
            when (mode) {
                "system" -> R.string.toolbox_dns_tip_system
                "custom" -> R.string.toolbox_dns_tip_custom
                else -> R.string.toolbox_dns_tip_follow
            },
        )
    }

    private fun setupModeTabs() {
        val tabs = listOf(binding.tabModeFollow, binding.tabModeSystem, binding.tabModeCustom)
        tabs[0].setOnClickListener {
            if (!ToolboxUiHelper.isServiceConnected(connection.service)) {
                Toast.makeText(this, R.string.toolbox_dns_follow_unavailable, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            selectMode(0)
        }
        tabs[1].setOnClickListener { selectMode(1) }
        tabs[2].setOnClickListener { selectMode(2) }
        selectMode(if (ToolboxUiHelper.isServiceConnected(connection.service)) 0 else 1)
    }

    private fun setupDomainControls() {
        binding.dnsClearBtn.isVisible = !binding.dnsDomainInput.text.isNullOrEmpty()
        binding.dnsDomainInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.dnsClearBtn.isVisible = !s.isNullOrEmpty()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.dnsClearBtn.setOnClickListener {
            binding.dnsDomainInput.setText("")
            binding.dnsDomainInput.requestFocus()
        }
        binding.dnsDomainInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                executeQuery()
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

    private fun pushHistory(domain: String) {
        val list = listOf(domain) + loadHistory().filterNot { it.equals(domain, ignoreCase = true) }
        val trimmed = list.take(MAX_HISTORY)
        DataStore.profileCacheStore.putString(HISTORY_KEY, JSONArray(trimmed).toString())
        populateQuickDomains()
    }

    private fun populateQuickDomains() {
        binding.dnsQuickDomainsContainer.removeAllViews()
        val surface = getColor(R.color.md3_surface)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)
        val history = loadHistory()
        binding.dnsClearHistoryBtn.isVisible = history.isNotEmpty()
        val items = if (history.isNotEmpty()) history else listOf("google.com", "github.com", "baidu.com", "cloudflare.com")
        items.forEach { d ->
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
                    binding.dnsDomainInput.setText(d)
                    binding.dnsDomainInput.setSelection(d.length)
                }
            }
            if (history.isNotEmpty()) {
                pill.addView(
                    ImageView(this).apply {
                        setImageResource(R.drawable.ic_baseline_history_24)
                        imageTintList = ColorStateList.valueOf(textSec)
                        layoutParams = LinearLayout.LayoutParams(dp2px(14), dp2px(14)).apply { marginEnd = dp2px(5) }
                    },
                )
            }
            pill.addView(
                TextView(this).apply {
                    text = d
                    textSize = 12.5f
                    setTextColor(textPrimary)
                },
            )
            binding.dnsQuickDomainsContainer.addView(pill)
        }
    }

    private fun setupRecordTypes() {
        binding.dnsTypeChipGroup.removeAllViews()
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val strokeCol = ColorUtils.setAlphaComponent(textPrimary, 40)
        val radius = dp2px(14).toFloat()

        val pillViews = mutableListOf<Pair<String, TextView>>()
        fun refreshStyles() {
            for ((typeName, tv) in pillViews) {
                val active = (typeName == recordType)
                tv.text = if (active) "✓  $typeName" else typeName
                tv.isSelected = active
                tv.minWidth = tv.paint.measureText("✓  $typeName").toInt() + tv.paddingLeft + tv.paddingRight + dp2px(3)
                tv.setTextColor(if (active) io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(this, primary) else textPrimary)
                tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                tv.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = radius
                    if (active) {
                        setColor(ColorUtils.setAlphaComponent(primary, 32))
                    } else {
                        setColor(Color.TRANSPARENT)
                        setStroke(dp2px(1), strokeCol)
                    }
                }
            }
        }

        recordTypes.forEach { typeName ->
            val tv = TextView(this).apply {
                textSize = 12.5f
                gravity = Gravity.CENTER
                setPadding(dp2px(13), dp2px(7), dp2px(13), dp2px(7))
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setOnClickListener {
                    recordType = typeName
                    refreshStyles()
                }
            }
            pillViews.add(typeName to tv)
            binding.dnsTypeChipGroup.addView(tv)
        }
        refreshStyles()
    }

    private fun setupServerPicker() {
        binding.dnsSelectedServerText.text = customServer
        binding.dnsServerRow.setOnClickListener {
            showServerBottomSheet()
        }
    }

    private fun showServerBottomSheet() {
        val sheet = BottomSheetDialog(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val surface = getColor(R.color.md3_surface)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.md3_background))
            setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(20))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.toolbox_dns_server_label)
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(dp2px(4), dp2px(4), dp2px(4), dp2px(12))
        })

        val scroll = androidx.core.widget.NestedScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        presetServers.forEach { srv ->
            val selected = srv.equals(customServer, ignoreCase = true)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ToolboxUiHelper.makePillDrawable(
                    if (selected) ColorUtils.setAlphaComponent(primary, 24) else surface,
                    dp2px(14).toFloat(),
                )
                setPadding(dp2px(14), dp2px(11), dp2px(14), dp2px(11))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp2px(6) }
                setOnClickListener {
                    customServer = srv
                    binding.dnsSelectedServerText.text = srv
                    sheet.dismiss()
                }
            }
            row.addView(TextView(this).apply {
                text = srv
                textSize = 13.5f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) primary else textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (selected) {
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_baseline_check_24)
                    imageTintList = ColorStateList.valueOf(primary)
                    layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
                })
            }
            listCol.addView(row)
        }
        scroll.addView(listCol)
        root.addView(scroll)

        val customCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
            setPadding(dp2px(12), dp2px(6), dp2px(8), dp2px(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp2px(10) }
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.toolbox_dns_custom_placeholder)
            setText(if (presetServers.contains(customServer)) "" else customServer)
            background = null
            textSize = 13.5f
            isSingleLine = true
            setHorizontallyScrolling(true)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val applyBtn = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.toolbox_nat_custom_apply)
            setPadding(dp2px(14), 0, dp2px(14), 0)
            minimumHeight = dp2px(36)
            setOnClickListener {
                val valStr = input.text?.toString()?.trim().orEmpty()
                if (valStr.isNotEmpty()) {
                    customServer = valStr
                    binding.dnsSelectedServerText.text = valStr
                    sheet.dismiss()
                }
            }
        }
        customCard.addView(input)
        customCard.addView(applyBtn)
        root.addView(customCard)

        sheet.setContentView(root)
        sheet.show()
    }

    private fun runSingleQuery(targetMode: String, domain: String, direct: Boolean): DnsQueryResultModel? {
        val paramsJson = JSONObject().apply {
            put("domain", domain)
            put("type", recordType)
            put("mode", targetMode)
            put("server", customServer)
            put("direct", direct)
            if (targetMode == "system") {
                val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this@DnsQueryActivity)
                if (endpoints.dnsServers.isNotEmpty()) {
                    put("system-servers", JSONArray(endpoints.dnsServers))
                }
            }
        }.toString()
        val svc = connection.service
        val isConnected = ToolboxUiHelper.isServiceConnected(svc)
        val useBgService = (targetMode == "follow") || (targetMode == "custom" && !direct)
        val rawJson = if (useBgService && isConnected) {
            runCatching { svc!!.queryActiveDnsJson(paramsJson) }
                .getOrElse { Libcore.queryDns(paramsJson) }
        } else {
            Libcore.queryDns(paramsJson)
        }
        return ToolboxModels.parseDnsQueryResult(rawJson)
    }

    private fun executeQuery() {
        val domain = binding.dnsDomainInput.text?.toString()?.trim().orEmpty()
        if (domain.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_error_invalid_target, Toast.LENGTH_SHORT).show()
            return
        }
        val direct = binding.dnsDirectSwitch.isChecked
        val compare = binding.dnsCompareSwitch.isChecked
        pushHistory(domain)

        binding.dnsSubmitBtn.isEnabled = false
        binding.dnsEmptyState.isVisible = false
        binding.dnsLivePanel.isVisible = true
        binding.dnsResultTitle.setText(R.string.testing_dns)
        binding.dnsBadgesRow.removeAllViews()
        binding.dnsCompareSummaryBanner.isVisible = false
        binding.dnsAnswersContainer.removeAllViews()

        if (compare) {
            lastResult = null
            lastCompareResults = null
            val connected = ToolboxUiHelper.isServiceConnected(connection.service)
            val modesToQuery = mutableListOf<String>()
            if (connected) modesToQuery.add("follow")
            modesToQuery.add("system")
            modesToQuery.add("custom")

            runOnDefaultDispatcher {
                val results = coroutineScope {
                    modesToQuery.map { m ->
                        async { runSingleQuery(m, domain, direct) }
                    }.awaitAll().filterNotNull()
                }
                onMainDispatcher {
                    if (isFinishing || isDestroyed) return@onMainDispatcher
                    binding.dnsSubmitBtn.isEnabled = true
                    if (results.isEmpty()) {
                        binding.dnsResultTitle.setText(R.string.toolbox_error_network)
                    } else {
                        applyCompareResults(domain, results)
                    }
                }
            }
        } else {
            lastCompareResults = null
            val selectedMode = mode
            runOnDefaultDispatcher {
                val result = runSingleQuery(selectedMode, domain, direct)
                onMainDispatcher {
                    if (isFinishing || isDestroyed) return@onMainDispatcher
                    binding.dnsSubmitBtn.isEnabled = true
                    if (result != null) {
                        applyResult(result)
                    } else {
                        binding.dnsResultTitle.setText(R.string.toolbox_error_network)
                    }
                }
            }
        }
    }

    private fun addBadge(text: String, bgColor: Int, fgColor: Int) {
        binding.dnsBadgesRow.addView(
            TextView(this).apply {
                this.text = text
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(fgColor)
                background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(9).toFloat())
                setPadding(dp2px(9), dp2px(4), dp2px(9), dp2px(4))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp2px(6) }
            },
        )
    }

    private fun applyCompareResults(domain: String, results: List<DnsQueryResultModel>) {
        lastCompareResults = results
        copyMenuItem?.isVisible = true
        clearMenuItem?.isVisible = true
        binding.dnsEmptyState.isVisible = false
        binding.dnsLivePanel.isVisible = true
        binding.dnsBadgesRow.removeAllViews()
        binding.dnsAnswersContainer.removeAllViews()

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val okGreen = Color.parseColor("#22A06B")
        val warnAmber = Color.parseColor("#E59A1A")
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)

        binding.dnsResultTitle.text = "$domain ($recordType) · ${getString(R.string.toolbox_dns_compare)}"
        val hasFakeIp = results.any { it.route == "fake-ip" }
        val answerSets = results.filter { it.error.isBlank() }.map { r ->
            r.answers.map { "${it.type}:${it.data}" }.toSet()
        }
        val allConsistent = answerSets.size >= 2 && answerSets.distinct().size == 1
        binding.dnsCompareSummaryBanner.isVisible = true
        when {
            hasFakeIp -> {
                binding.dnsCompareSummaryBanner.text = getString(R.string.toolbox_dns_diff_fakeip)
                binding.dnsCompareSummaryBanner.setTextColor(primary)
                binding.dnsCompareSummaryBanner.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(10).toFloat())
            }
            allConsistent -> {
                binding.dnsCompareSummaryBanner.text = getString(R.string.toolbox_dns_diff_consistent)
                binding.dnsCompareSummaryBanner.setTextColor(okGreen)
                binding.dnsCompareSummaryBanner.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(okGreen, 24), dp2px(10).toFloat())
            }
            else -> {
                binding.dnsCompareSummaryBanner.text = getString(R.string.toolbox_dns_diff_diverged)
                binding.dnsCompareSummaryBanner.setTextColor(warnAmber)
                binding.dnsCompareSummaryBanner.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(warnAmber, 24), dp2px(10).toFloat())
            }
        }

        results.forEach { r ->
            val modeTitle = when (r.mode) {
                "follow" -> getString(R.string.toolbox_dns_mode_follow)
                "system" -> getString(R.string.toolbox_dns_mode_system)
                else -> "${getString(R.string.toolbox_dns_mode_custom)} (${r.server})"
            }
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(textPrimary, 8), dp2px(14).toFloat())
                setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp2px(8) }
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(this).apply {
                text = modeTitle
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            top.addView(TextView(this).apply {
                text = if (r.error.isBlank()) "${r.rcode} · ${"%.1f".format(r.elapsed)}ms" else r.error
                textSize = 11.5f
                setTextColor(if (r.error.isBlank()) textSec else Color.parseColor("#D93025"))
            })
            block.addView(top)
            if (r.error.isBlank()) {
                if (r.answers.isEmpty()) {
                    block.addView(TextView(this).apply {
                        setText(R.string.toolbox_dns_no_answers)
                        textSize = 12.5f
                        setTextColor(textSec)
                        setPadding(0, dp2px(4), 0, 0)
                    })
                } else {
                    r.answers.forEach { ans ->
                        block.addView(TextView(this).apply {
                            text = "[${ans.type}] ${ans.data}  (TTL ${ans.ttl}s)"
                            textSize = 13f
                            setTextColor(textPrimary)
                            setPadding(0, dp2px(4), 0, 0)
                        })
                    }
                }
            }
            binding.dnsAnswersContainer.addView(block)
        }
    }

    private fun applyResult(res: DnsQueryResultModel) {
        lastResult = res
        copyMenuItem?.isVisible = true
        clearMenuItem?.isVisible = true
        binding.dnsEmptyState.isVisible = false
        binding.dnsLivePanel.isVisible = true
        binding.dnsCompareSummaryBanner.isVisible = false
        binding.dnsBadgesRow.removeAllViews()
        binding.dnsAnswersContainer.removeAllViews()

        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val okGreen = Color.parseColor("#22A06B")
        val warnAmber = Color.parseColor("#E59A1A")
        val errRed = Color.parseColor("#D93025")
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSec = getColorAttr(android.R.attr.textColorSecondary)

        if (res.error.isNotBlank()) {
            binding.dnsResultTitle.text = when (res.error) {
                "stopped" -> getString(R.string.toolbox_dns_error_stopped)
                "invalid" -> getString(R.string.toolbox_error_invalid_target)
                "server" -> getString(R.string.toolbox_dns_error_server)
                else -> "${getString(R.string.toolbox_error_network)}: ${res.error}"
            }
            addBadge(getString(R.string.error_title), ColorUtils.setAlphaComponent(errRed, 28), errRed)
            return
        }

        binding.dnsResultTitle.text = "${res.domain} (${res.type})"
        val rcodeColor = when (res.rcode) {
            "NOERROR" -> okGreen
            "NXDOMAIN" -> warnAmber
            else -> errRed
        }
        addBadge(res.rcode.ifBlank { "OK" }, ColorUtils.setAlphaComponent(rcodeColor, 28), rcodeColor)
        addBadge("${"%.1f".format(res.elapsed)} ms", ColorUtils.setAlphaComponent(textPrimary, 16), textSec)
        val routeText = when (res.route) {
            "fake-ip" -> "Fake-IP"
            "proxy" -> getString(R.string.msg_proxy_label, res.outbound.ifBlank { "PROXY" })
            "direct" -> getString(R.string.direct)
            "system" -> getString(R.string.toolbox_ip_lookup_system_dns)
            else -> if (res.outbound.isNotBlank()) getString(R.string.msg_rule_label, res.outbound) else res.server
        }
        if (routeText.isNotBlank()) {
            addBadge(routeText, ColorUtils.setAlphaComponent(primary, 26), primary)
        }

        if (res.answers.isEmpty()) {
            binding.dnsAnswersContainer.addView(
                TextView(this).apply {
                    setText(R.string.toolbox_dns_no_answers)
                    setTextColor(textSec)
                    textSize = 13.5f
                },
            )
            return
        }

        for (ans in res.answers) {
            val cardRow = LinearLayout(this).apply {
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
                isClickable = true
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("DNS Record", ans.data))
                    Toast.makeText(this@DnsQueryActivity, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show()
                }
            }
            cardRow.addView(
                TextView(this).apply {
                    text = ans.type
                    textSize = 11.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(primary)
                    background = ToolboxUiHelper.makePillDrawable(
                        ColorUtils.setAlphaComponent(primary, 26),
                        dp2px(8).toFloat(),
                    )
                    setPadding(dp2px(8), dp2px(4), dp2px(8), dp2px(4))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp2px(10) }
                },
            )
            val center = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            center.addView(
                TextView(this).apply {
                    text = ans.data
                    textSize = 14.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                },
            )
            center.addView(
                TextView(this).apply {
                    text = ans.name
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            cardRow.addView(center)
            cardRow.addView(
                TextView(this).apply {
                    text = "TTL ${ans.ttl}s"
                    textSize = 11.5f
                    setTextColor(textSec)
                },
            )
            binding.dnsAnswersContainer.addView(cardRow)
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        refreshFollowAvailability()
    }

    override fun onServiceConnected(service: ISagerNetService) {
        refreshFollowAvailability()
    }

    override fun onDestroy() {
        connection.disconnect(this)
        super.onDestroy()
    }
}
