package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxIpLookupBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.IpRiskCheckItem
import io.nekohasekai.sagernet.utils.IpRiskGroup
import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.IpRiskSeverity
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import io.nekohasekai.sagernet.widget.RiskGradientBarView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress

class IpLookupActivity : ThemedActivity(), SagerConnection.Callback {

    private data class IpCardEntry(
        val label: String,
        val ip: String = "",
        val info: LandingIpInfo? = null,
        val loading: Boolean = false,
        val error: String = "",
        val riskReport: IpRiskReport? = null,
        val riskLoading: Boolean = false,
        val riskError: Boolean = false,
        val showRiskExpanded: Boolean = false,
    )

    private lateinit var binding: LayoutToolboxIpLookupBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var serviceRef: ISagerNetService? = null
    private val historyKey = "toolbox_ip_lookup_history"
    private val historyList = mutableListOf<String>()
    private var mineJob: Job? = null
    private var searchJob: Job? = null
    private var showingResults = false
    private val currentResults = mutableListOf<IpCardEntry>()
    private var proxyExitEntry = IpCardEntry(label = "")
    private var directExitEntry = IpCardEntry(label = "")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxIpLookupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_ip_lookup)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(24))
            insets
        }

        proxyExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_proxy_exit), loading = true)
        directExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_direct_exit), loading = true)

        connection.connect(this, this)
        setupSearchControls()
        loadHistory()
        renderHistoryPills()
        loadMyNetwork()
    }

    override fun onDestroy() {
        super.onDestroy()
        connection.disconnect(this)
    }

    override fun onServiceConnected(service: ISagerNetService) {
        serviceRef = service
        if (!showingResults) {
            loadMyNetwork()
        }
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        if (!showingResults) {
            loadMyNetwork()
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.refresh).apply {
            setIcon(R.drawable.ic_baseline_refresh_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) {
            if (showingResults) {
                startSearch(binding.queryInput.text?.toString().orEmpty())
            } else {
                loadMyNetwork(manual = true)
            }
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupSearchControls() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val surface = getColorAttr(R.attr.colorSurface)
        binding.searchSurface.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(18).toFloat())
        binding.searchBtn.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(19).toFloat())

        binding.queryInput.setText("")
        binding.queryInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                binding.clearBtn.isVisible = !s.isNullOrEmpty()
            }
        })
        binding.queryInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                startSearch(binding.queryInput.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }
        binding.clearBtn.setOnClickListener {
            binding.queryInput.setText("")
            returnToMyNetwork()
        }
        binding.searchBtn.setOnClickListener {
            startSearch(binding.queryInput.text?.toString().orEmpty())
        }
        binding.clearHistoryBtn.setOnClickListener {
            ToolboxUiHelper.clearHistoryWithUndo(binding.root, historyKey, 10) {
                loadHistory()
                renderHistoryPills()
            }
        }
        binding.backToMineBtn.setOnClickListener {
            binding.queryInput.setText("")
            returnToMyNetwork()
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
                if (v.isNotEmpty() && !historyList.contains(v)) {
                    historyList.add(v)
                }
            }
        }
    }

    private fun pushHistory(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        historyList.remove(trimmed)
        historyList.add(0, trimmed)
        while (historyList.size > 10) {
            historyList.removeAt(historyList.lastIndex)
        }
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
        val surface = getColorAttr(R.attr.colorSurface)
        historyList.forEach { q ->
            val pill = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp2px(10), dp2px(6), dp2px(12), dp2px(6))
                background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    binding.queryInput.setText(q)
                    binding.queryInput.setSelection(q.length)
                    startSearch(q)
                }
            }
            pill.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_baseline_history_24)
                imageTintList = ColorStateList.valueOf(secondary)
                layoutParams = LinearLayout.LayoutParams(dp2px(14), dp2px(14)).apply { marginEnd = dp2px(5) }
            })
            pill.addView(TextView(this).apply {
                text = q
                textSize = 12f
                setTextColor(secondary)
            })
            binding.historyRow.addView(pill)
        }
    }

    private fun returnToMyNetwork() {
        showingResults = false
        binding.errorCard.isVisible = false
        binding.resultsContainer.isVisible = false
        binding.mineContainer.isVisible = true
        binding.backToMineBtn.isVisible = false
        binding.sectionTitle.text = getString(R.string.toolbox_ip_lookup_mine)
    }

    private fun loadMyNetwork(manual: Boolean = false) {
        mineJob?.cancel()
        if (!manual && !DataStore.landingIpMode.automatic) {
            val hint = getString(R.string.landing_auto_off)
            proxyExitEntry = IpCardEntry(getString(R.string.toolbox_ip_lookup_proxy_exit), error = hint)
            directExitEntry = IpCardEntry(getString(R.string.toolbox_ip_lookup_direct_exit), error = hint)
            renderMyNetwork()
            return
        }
        proxyExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_proxy_exit), loading = true)
        directExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_direct_exit), loading = true)
        renderMyNetwork()

        mineJob = lifecycleScope.launch {
            val connected = ToolboxUiHelper.isServiceConnected(serviceRef)
            val proxyDeferred = async(Dispatchers.IO) {
                if (!connected) {
                    IpCardEntry(
                        label = getString(R.string.toolbox_ip_lookup_proxy_exit),
                        error = getString(R.string.toolbox_not_connected_hint),
                    )
                } else {
                    val res = LandingIpManager.queryLandingIp(DataStore.selectedProxy, forceRefresh = true, manual = manual)
                    val info = res.getOrNull()
                    if (info != null) {
                        IpCardEntry(
                            label = getString(R.string.toolbox_ip_lookup_proxy_exit),
                            ip = info.ip,
                            info = info,
                        )
                    } else {
                        IpCardEntry(
                            label = getString(R.string.toolbox_ip_lookup_proxy_exit),
                            error = res.exceptionOrNull()?.message ?: getString(R.string.toolbox_ip_lookup_fetch_failed),
                        )
                    }
                }
            }

            val directDeferred = async(Dispatchers.IO) {
                val rawJson = runCatching { Libcore.queryDirectExitIPJSON(6500) }.getOrDefault("")
                val parsed = LandingIpManager.parseDirectIpDetailJson(rawJson)
                if (parsed != null) {
                    IpCardEntry(
                        label = getString(R.string.toolbox_ip_lookup_direct_exit),
                        ip = parsed.ip,
                        info = parsed,
                    )
                } else {
                    val err = runCatching { JSONObject(rawJson).optString("error") }.getOrDefault("")
                    IpCardEntry(
                        label = getString(R.string.toolbox_ip_lookup_direct_exit),
                        error = err.ifBlank { getString(R.string.toolbox_ip_lookup_fetch_failed) },
                    )
                }
            }

            proxyExitEntry = proxyDeferred.await()
            renderMyNetwork()
            directExitEntry = directDeferred.await()
            renderMyNetwork()
        }
    }

    private fun renderMyNetwork() {
        if (showingResults) return
        binding.mineContainer.removeAllViews()
        binding.mineContainer.addView(
            buildIpCardView(
                entry = proxyExitEntry,
                isProxyEntry = true,
                onRetry = { loadMyNetwork(manual = true) },
                onRiskToggle = { toggleRiskForMine(isProxy = true) },
            )
        )
        binding.mineContainer.addView(
            buildIpCardView(
                entry = directExitEntry,
                isProxyEntry = false,
                onRetry = { loadMyNetwork(manual = true) },
                onRiskToggle = { toggleRiskForMine(isProxy = false) },
            )
        )
        binding.mineContainer.addView(buildLocalNetworkCard())
    }

    private fun toggleRiskForMine(isProxy: Boolean) {
        val current = if (isProxy) proxyExitEntry else directExitEntry
        if (current.riskLoading || current.ip.isEmpty()) return
        if (current.riskReport != null && (current.showRiskExpanded || current.riskReport.isFresh(System.currentTimeMillis()))) {
            val toggled = current.copy(showRiskExpanded = !current.showRiskExpanded)
            if (isProxy) proxyExitEntry = toggled else directExitEntry = toggled
            renderMyNetwork()
            return
        }
        val loadingEntry = current.copy(riskLoading = true, riskError = false, showRiskExpanded = true)
        if (isProxy) proxyExitEntry = loadingEntry else directExitEntry = loadingEntry
        renderMyNetwork()

        lifecycleScope.launch {
            val res = LandingIpManager.queryIpRiskReport(
                rawIp = current.ip,
                isCurrentEgress = isProxy,
                allowDirectFallback = true,
            )
            val report = res.getOrNull()
            val latest = if (isProxy) proxyExitEntry else directExitEntry
            if (latest.ip == current.ip) {
                val updated = latest.copy(
                    riskReport = report,
                    riskLoading = false,
                    riskError = report == null,
                    showRiskExpanded = true,
                )
                if (isProxy) proxyExitEntry = updated else directExitEntry = updated
                renderMyNetwork()
            }
        }
    }

    private fun startSearch(rawInput: String) {
        val normalized = ToolboxModels.normalizeIpLookupTarget(rawInput)
        if (normalized == null) {
            binding.errorCard.isVisible = true
            binding.errorText.text = getString(R.string.toolbox_ip_lookup_invalid)
            return
        }
        binding.errorCard.isVisible = false
        searchJob?.cancel()
        showingResults = true
        binding.mineContainer.isVisible = false
        binding.resultsContainer.isVisible = true
        binding.backToMineBtn.isVisible = true
        binding.sectionTitle.text = "${getString(R.string.toolbox_ip_lookup_results)} · $normalized"
        pushHistory(rawInput.trim())

        binding.resultsContainer.removeAllViews()
        binding.resultsContainer.addView(buildLoadingBanner(normalized))

        searchJob = lifecycleScope.launch {
            val resolvedIps = withContext(Dispatchers.IO) {
                if (ToolboxModels.isValidIpLiteral(normalized)) {
                    listOf(normalized)
                } else {
                    resolveTargetIps(normalized).take(6)
                }
            }
            if (resolvedIps.isEmpty()) {
                binding.resultsContainer.removeAllViews()
                binding.errorCard.isVisible = true
                binding.errorText.text = getString(R.string.toolbox_ip_lookup_resolve_failed)
                return@launch
            }

            currentResults.clear()
            resolvedIps.forEach { ip ->
                currentResults.add(IpCardEntry(label = normalized, ip = ip, loading = true))
            }
            renderSearchResults()

            coroutineScope {
                currentResults.indices.map { idx ->
                    async(Dispatchers.IO) {
                        val ip = currentResults[idx].ip
                        val cls = ToolboxModels.classifyIpAddress(ip)
                        if (cls != ToolboxModels.IpAddressClass.PUBLIC) {
                            currentResults[idx] = currentResults[idx].copy(loading = false)
                        } else {
                            val res = LandingIpManager.queryIpBasicDetail(ip, forceRefresh = false, allowDirectFallback = true)
                            val info = res.getOrNull()
                            currentResults[idx] = if (info != null) {
                                currentResults[idx].copy(info = info, loading = false)
                            } else {
                                currentResults[idx].copy(
                                    loading = false,
                                    error = res.exceptionOrNull()?.message ?: getString(R.string.toolbox_ip_lookup_fetch_failed),
                                )
                            }
                        }
                    }
                }.awaitAll()
            }
            renderSearchResults()
        }
    }

    private fun resolveTargetIps(host: String): List<String> {
        val result = LinkedHashSet<String>()
        val svc = serviceRef
        if (svc != null && ToolboxUiHelper.isServiceConnected(svc)) {
            for (type in listOf("A", "AAAA")) {
                val reqJson = JSONObject().apply {
                    put("domain", host)
                    put("type", type)
                    put("mode", "follow")
                }.toString()
                val raw = runCatching { svc.queryActiveDnsJson(reqJson) }.getOrDefault("")
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                obj?.optJSONArray("answers")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val ans = arr.optJSONObject(i) ?: continue
                        val data = ans.optString("data").trim()
                        if (ToolboxModels.isValidIpLiteral(data) &&
                            ToolboxModels.classifyIpAddress(data) != ToolboxModels.IpAddressClass.BENCHMARK
                        ) {
                            result.add(data)
                        }
                    }
                }
            }
        }
        if (result.isEmpty()) {
            for (type in listOf("A", "AAAA")) {
                val reqJson = JSONObject().apply {
                    put("domain", host)
                    put("type", type)
                    put("mode", "system")
                }.toString()
                val raw = runCatching { Libcore.queryDns(reqJson) }.getOrDefault("")
                val obj = runCatching { JSONObject(raw) }.getOrNull()
                obj?.optJSONArray("answers")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val ans = arr.optJSONObject(i) ?: continue
                        val data = ans.optString("data").trim()
                        if (ToolboxModels.isValidIpLiteral(data)) {
                            result.add(data)
                        }
                    }
                }
            }
        }
        if (result.isEmpty()) {
            runCatching {
                InetAddress.getAllByName(host).forEach { addr ->
                    val ip = addr.hostAddress?.substringBefore('%')?.trim().orEmpty()
                    if (ip.isNotEmpty()) result.add(ip)
                }
            }
        }
        return result.toList()
    }

    private fun renderSearchResults() {
        if (!showingResults) return
        binding.resultsContainer.removeAllViews()
        currentResults.forEachIndexed { idx, entry ->
            binding.resultsContainer.addView(
                buildIpCardView(
                    entry = entry,
                    isProxyEntry = false,
                    onRetry = { startSearch(binding.queryInput.text?.toString().orEmpty()) },
                    onRiskToggle = { toggleRiskForResult(idx) },
                )
            )
        }
    }

    private fun toggleRiskForResult(idx: Int) {
        if (idx !in currentResults.indices) return
        val item = currentResults[idx]
        if (item.riskLoading || item.ip.isEmpty()) return
        if (item.riskReport != null && (item.showRiskExpanded || item.riskReport.isFresh(System.currentTimeMillis()))) {
            currentResults[idx] = item.copy(showRiskExpanded = !item.showRiskExpanded)
            renderSearchResults()
            return
        }
        currentResults[idx] = item.copy(riskLoading = true, riskError = false, showRiskExpanded = true)
        renderSearchResults()
        lifecycleScope.launch {
            val res = LandingIpManager.queryIpRiskReport(
                rawIp = item.ip,
                isCurrentEgress = false,
                allowDirectFallback = true,
            )
            val report = res.getOrNull()
            if (idx in currentResults.indices && currentResults[idx].ip == item.ip) {
                currentResults[idx] = currentResults[idx].copy(
                    riskReport = report,
                    riskLoading = false,
                    riskError = report == null,
                    showRiskExpanded = true,
                )
                renderSearchResults()
            }
        }
    }

    private fun buildLoadingBanner(query: String): View {
        return MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(getColor(R.color.md3_surface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(10)
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(14))
                addView(ProgressBar(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp2px(20), dp2px(20))
                })
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ip_lookup_resolving, query)
                    setPadding(dp2px(12), 0, 0, 0)
                    textSize = 14f
                })
            }
            addView(row)
        }
    }

    private fun buildIpCardView(
        entry: IpCardEntry,
        isProxyEntry: Boolean,
        onRetry: (() -> Unit)? = null,
        onRiskToggle: (() -> Unit)? = null,
    ): View {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val card = MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(getColor(R.color.md3_surface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(10)
            }
        }
        val rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(14))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp2px(8)
            }
        }
        if (entry.label.isNotBlank()) {
            titleCol.addView(TextView(this).apply {
                text = entry.label
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
            })
        }

        when {
            entry.loading -> {
                titleCol.addView(TextView(this).apply {
                    text = getString(R.string.loading)
                    textSize = 15f
                    setTextColor(secondary)
                    setPadding(0, dp2px(4), 0, 0)
                })
            }
            entry.ip.isNotBlank() -> {
                val flag = entry.info?.countryFlag.orEmpty()
                titleCol.addView(TextView(this).apply {
                    text = if (flag.isNotBlank()) "$flag ${entry.ip}" else entry.ip
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(primaryText)
                    setPadding(0, dp2px(3), 0, 0)
                })
            }
            else -> {
                titleCol.addView(TextView(this).apply {
                    text = entry.error.ifBlank { getString(R.string.toolbox_ip_lookup_fetch_failed) }
                    textSize = 14f
                    setTextColor(if (entry.error == getString(R.string.toolbox_not_connected_hint) || entry.error == getString(R.string.landing_auto_off)) secondary
                        else io.nekohasekai.sagernet.utils.Theme.resolveReadableThemeColor(context, Color.parseColor("#EF4444")))
                    setPadding(0, dp2px(4), 0, 0)
                })
            }
        }
        topRow.addView(titleCol)

        if (entry.ip.isNotBlank() &&
            ToolboxModels.classifyIpAddress(entry.ip) == ToolboxModels.IpAddressClass.PUBLIC &&
            onRiskToggle != null
        ) {
            topRow.addView(Button(this, null, 0).apply {
                val expanded = entry.showRiskExpanded
                val action = getString(R.string.toolbox_ip_lookup_risk_btn)
                val collapse = getString(R.string.ip_report_collapse)
                text = when {
                    entry.riskLoading -> getString(R.string.loading)
                    expanded -> collapse
                    else -> action
                }
                isAllCaps = false
                contentDescription = if (entry.riskLoading) getString(R.string.toolbox_ip_lookup_risk_loading)
                    else if (expanded) "$collapse · $action" else action
                gravity = Gravity.CENTER
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                val fill = ColorUtils.setAlphaComponent(primary, if (expanded) 38 else 24)
                val surface = ColorUtils.compositeColors(fill, card.cardBackgroundColor.defaultColor)
                val tint = Theme.resolveReadableThemeColor(context, primary, surface)
                setTextColor(tint)
                val arrow = getDrawable(if (expanded) R.drawable.ic_baseline_keyboard_arrow_up_24
                    else R.drawable.ic_baseline_keyboard_arrow_down_24)?.mutate()
                arrow?.setTint(tint)
                arrow?.setBounds(0, 0, dp2px(16), dp2px(16))
                setCompoundDrawablesRelative(null, null, arrow, null)
                compoundDrawablePadding = dp2px(2)
                // Keep the IP in place while the label changes and leave room for large text.
                minWidth = kotlin.math.ceil(maxOf(paint.measureText(action), paint.measureText(collapse))).toInt() +
                    dp2px(38)
                minHeight = dp2px(48)
                val ripple = RippleDrawable(
                    ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 40)),
                    ToolboxUiHelper.makePillDrawable(fill, dp2px(24).toFloat()),
                    ToolboxUiHelper.makePillDrawable(Color.WHITE, dp2px(24).toFloat()),
                )
                background = InsetDrawable(ripple, 0, dp2px(8), 0, dp2px(8))
                setPaddingRelative(dp2px(12), dp2px(8), dp2px(8), dp2px(8))
                isEnabled = !entry.riskLoading
                isFocusable = true
                setOnClickListener { onRiskToggle() }
            })
        }

        if (entry.ip.isNotBlank()) {
            topRow.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_content_copy)
                imageTintList = ColorStateList.valueOf(secondary)
                background = null
                contentDescription = getString(R.string.toolbox_copy)
                layoutParams = LinearLayout.LayoutParams(dp2px(36), dp2px(36))
                setPadding(dp2px(8), dp2px(8), dp2px(8), dp2px(8))
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("IP", entry.ip))
                    Toast.makeText(this@IpLookupActivity, R.string.copy_success, Toast.LENGTH_SHORT).show()
                }
            })
        } else if (entry.error.isNotBlank() && entry.error != getString(R.string.toolbox_not_connected_hint) && onRetry != null) {
            topRow.addView(TextView(this).apply {
                text = getString(if (entry.error == getString(R.string.landing_auto_off)) R.string.landing_check else R.string.retry)
                textSize = 12f
                setTextColor(primary)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(12).toFloat())
                setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
                setOnClickListener { onRetry() }
            })
        }
        rootCol.addView(topRow)

        val info = entry.info
        if (info != null) {
            val locationLine = listOf(info.country, info.region, info.city)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (locationLine.isNotBlank()) {
                rootCol.addView(
                    buildKvLine(
                        getString(R.string.toolbox_ip_lookup_location),
                        locationLine,
                        secondary,
                        primaryText,
                        R.drawable.baseline_public_24,
                    ),
                )
            }
            val asnOrg = listOf(info.asn, info.org.ifBlank { info.isp })
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (asnOrg.isNotBlank()) {
                rootCol.addView(
                    buildKvLine(
                        getString(R.string.toolbox_ip_lookup_asn),
                        asnOrg,
                        secondary,
                        primaryText,
                        R.drawable.ic_baseline_dns_24,
                    ),
                )
            }
            if (isProxyEntry && info.typeLabel.isNotBlank()) {
                val badgeText = ipLabel(info.typeLabel)
                rootCol.addView(
                    buildKvLine(
                        getString(R.string.toolbox_ip_lookup_type),
                        badgeText,
                        secondary,
                        primaryText,
                        R.drawable.ic_baseline_info_24,
                    ),
                )
            }
        } else if (entry.ip.isNotBlank() && !entry.loading) {
            val cls = ToolboxModels.classifyIpAddress(entry.ip)
            if (cls != ToolboxModels.IpAddressClass.PUBLIC) {
                rootCol.addView(
                    buildKvLine(
                        getString(R.string.toolbox_ip_lookup_type),
                        cls.name,
                        secondary,
                        primaryText,
                        R.drawable.ic_baseline_info_24,
                    ),
                )
            }
        }

        if (entry.showRiskExpanded) {
            rootCol.addView(View(this).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(secondary, 36))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp2px(1)
                ).apply {
                    topMargin = dp2px(12)
                    bottomMargin = dp2px(12)
                }
            })
            when {
                entry.riskLoading -> {
                    val waitRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(ProgressBar(context).apply {
                            layoutParams = LinearLayout.LayoutParams(dp2px(16), dp2px(16))
                        })
                        addView(TextView(context).apply {
                            text = getString(R.string.toolbox_ip_lookup_risk_loading)
                            textSize = 13f
                            setTextColor(secondary)
                            setPadding(dp2px(10), 0, 0, 0)
                        })
                    }
                    rootCol.addView(waitRow)
                }
                entry.riskError || entry.riskReport == null -> {
                    rootCol.addView(TextView(this).apply {
                        text = getString(R.string.toolbox_ip_lookup_fetch_failed)
                        textSize = 13f
                        setTextColor(Color.parseColor("#EF4444"))
                    })
                }
                else -> {
                    appendRiskPanel(rootCol, entry.riskReport, secondary, primaryText)
                }
            }
        }

        card.addView(rootCol)
        return card
    }

    private fun appendRiskPanel(
        rootCol: LinearLayout,
        risk: IpRiskReport,
        secondary: Int,
        primaryText: Int,
    ) {
        val rating = risk.displayRating
        val displayScore = rating?.value
        val displaySeverity = rating?.severity
        val heading = if (rating?.isFraud == false) R.string.toolbox_ip_lookup_risk_score else R.string.landing_ip_fraud_score
        rootCol.addView(TextView(this).apply {
            text = if (rating == null) getString(R.string.landing_ip_fraud_score) + " · —"
                else getString(heading) + " · " + rating.source
            if (risk.hasConflictingResults) append("\n" + getString(R.string.ip_report_disagreement))
            textSize = 12f
            setTextColor(secondary)
            if (risk.sources.isNotEmpty()) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_baseline_info_24, 0)
                androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(secondary))
                minimumHeight = dp2px(44)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@IpLookupActivity)
                        .setTitle(R.string.landing_ip_fraud_note_title)
                        .setMessage(ipBreakdown(risk))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        })

        if (displayScore != null && displaySeverity != null) {
            val riskColor = Color.parseColor(displaySeverity.colorHex)
            val severityLabel = when (displaySeverity) {
                IpRiskSeverity.LOW -> getString(R.string.toolbox_ip_risk_low)
                IpRiskSeverity.MEDIUM -> getString(R.string.toolbox_ip_risk_medium)
                IpRiskSeverity.HIGH -> getString(R.string.toolbox_ip_risk_high)
                IpRiskSeverity.VERY_HIGH -> getString(R.string.toolbox_ip_risk_very_high)
            }

            // Score label + big number + pill badge
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            headerRow.addView(TextView(this).apply {
                text = "$displayScore"
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(riskColor)
            })
            headerRow.addView(TextView(this).apply {
                text = " / 100"
                textSize = 13f
                setTextColor(secondary)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            headerRow.addView(TextView(this).apply {
                text = severityLabel
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(riskColor)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(riskColor, 28), dp2px(10).toFloat())
                setPadding(dp2px(10), dp2px(4), dp2px(10), dp2px(4))
            })
            rootCol.addView(headerRow)

            // Gradient bar
            rootCol.addView(RiskGradientBarView(this).apply {
                setScore(displayScore, riskColor)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp2px(22)).apply {
                    topMargin = dp2px(6)
                }
            })
            val axisRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp2px(10)
                }
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ip_risk_low)
                    textSize = 11f
                    setTextColor(secondary)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ip_risk_high)
                    textSize = 11f
                    setTextColor(secondary)
                })
            }
            rootCol.addView(axisRow)
        }

        // Hosting / Proxy status
        val dcHit = risk.checks.any { it.group == IpRiskGroup.DATACENTER && it.key == "Datacenter" && it.hit == true }
        val resHit = risk.checks.any { it.group == IpRiskGroup.DATACENTER && it.key == "Residential Proxy" && it.hit == true }
        rootCol.addView(TextView(this).apply {
            text = getString(R.string.toolbox_ip_risk_type_section)
            textSize = 12f
            setTextColor(secondary)
        })
        val labels = buildList {
            if (risk.isBroadcastIp == false) add(getString(R.string.landing_ip_native_ip))
            if (risk.isBroadcastIp == true) add(getString(R.string.landing_ip_broadcast_ip))
            risk.isResidentialIp?.let { residential ->
                add(getString(if (residential) R.string.panel_ip_residential else R.string.panel_ip_non_residential))
            }
            for (check in risk.checks.filter { it.group == IpRiskGroup.DATACENTER }) {
                add(ipCheckText(check))
            }
        }
        val badgeText = labels.joinToString(" · ").ifBlank { getString(R.string.unknown) }
        val badgeColor = when {
            resHit -> Color.parseColor("#D97706")
            dcHit -> Color.parseColor("#6366F1")
            risk.isBroadcastIp == false -> Color.parseColor("#16A34A")
            else -> secondary
        }
        rootCol.addView(TextView(this).apply {
            text = badgeText
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(badgeColor)
            background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(badgeColor, 26), dp2px(12).toFloat())
            setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp2px(6)
                bottomMargin = dp2px(10)
            }
        })

        // Blacklists & Proxy Types via wrapping ChipGroup
        val blacklists = risk.checks.filter { it.group == IpRiskGroup.BLACKLIST }
        if (blacklists.isNotEmpty()) {
            rootCol.addView(TextView(this).apply {
                text = getString(R.string.toolbox_ip_risk_blacklist) + " · " + ipBlacklistSummary(blacklists)
                textSize = 12f
                setTextColor(secondary)
            })
            rootCol.addView(buildCheckBadgeGroup(blacklists, secondary, primaryText))
        }

        val proxyTypes = risk.checks.filter { it.group == IpRiskGroup.PROXY }
        if (proxyTypes.isNotEmpty()) {
            rootCol.addView(TextView(this).apply {
                text = getString(R.string.toolbox_ip_risk_proxy_type)
                textSize = 12f
                setTextColor(secondary)
            })
            rootCol.addView(buildCheckBadgeGroup(proxyTypes, secondary, primaryText))
        }

        if (risk.hostname.isNotBlank()) {
            rootCol.addView(buildKvLine(getString(R.string.toolbox_ip_risk_hostname), risk.hostname, secondary, primaryText))
        }
        if (risk.source.isNotBlank()) {
            rootCol.addView(TextView(this).apply {
                text = getString(R.string.toolbox_ip_risk_source, risk.source)
                textSize = 11f
                setTextColor(secondary)
                gravity = Gravity.END
                setPadding(0, dp2px(8), 0, 0)
            })
        }
    }

    private fun buildCheckBadgeGroup(items: List<IpRiskCheckItem>, secondary: Int, primaryText: Int): View {
        val group = ChipGroup(this).apply {
            chipSpacingHorizontal = dp2px(6)
            chipSpacingVertical = dp2px(6)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp2px(6)
                bottomMargin = dp2px(10)
            }
        }
        items.forEach { item ->
            val hit = item.hit == true
            val dotColor = Color.parseColor("#EF4444")
            val bgColor = if (hit) {
                ColorUtils.setAlphaComponent(dotColor, 24)
            } else {
                ColorUtils.setAlphaComponent(primaryText, 10)
            }
            val pill = TextView(this).apply {
                background = ToolboxUiHelper.makePillDrawable(bgColor, dp2px(12).toFloat())
                setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
                text = ipCheckText(item, compact = true)
                contentDescription = ipCheckText(item)
                textSize = 12f
                typeface = if (hit) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (hit) Theme.resolveReadableThemeColor(context, dotColor,
                    ColorUtils.compositeColors(bgColor, getColor(R.color.md3_surface))) else secondary)
            }
            group.addView(pill)
        }
        return group
    }

    private fun buildLocalNetworkCard(): View {
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this)
        val lanIp = ToolboxUiHelper.detectLocalLanIp(this).orEmpty()
        val transportLabel = buildString {
            append(detectNetworkTypeLabel())
            if (!endpoints.interfaceName.isNullOrBlank()) {
                append(" · ")
                append(endpoints.interfaceName)
            }
        }

        return MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(getColor(R.color.md3_surface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp2px(12)
            }
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(14))
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ip_lookup_local_net)
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(primary)
                })
                addView(
                    buildKvLine(
                        getString(R.string.toolbox_ip_lookup_net_type),
                        transportLabel,
                        secondary,
                        primaryText,
                        R.drawable.ic_baseline_alt_route_24,
                    ),
                )
                if (lanIp.isNotBlank()) {
                    addView(
                        buildKvLine(
                            getString(R.string.toolbox_ip_lookup_lan_ip),
                            lanIp,
                            secondary,
                            primaryText,
                            R.drawable.baseline_public_24,
                        ),
                    )
                }
                if (!endpoints.gateway.isNullOrBlank()) {
                    addView(
                        buildKvLine(
                            getString(R.string.toolbox_ip_lookup_gateway),
                            endpoints.gateway,
                            secondary,
                            primaryText,
                            R.drawable.ic_hardware_router,
                        ),
                    )
                }
                if (endpoints.dnsServers.isNotEmpty()) {
                    addView(
                        buildKvLine(
                            getString(R.string.toolbox_ip_lookup_system_dns),
                            endpoints.dnsServers.joinToString("\n"),
                            secondary,
                            primaryText,
                            R.drawable.ic_baseline_dns_24,
                        ),
                    )
                }
            }
            addView(col)
        }
    }

    private fun detectNetworkTypeLabel(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "-"
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            return when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> getString(R.string.toolbox_ip_lookup_cellular)
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Network"
            }
        }
        return "-"
    }

    private fun buildKvLine(
        label: String,
        value: String,
        labelColor: Int,
        valColor: Int,
        iconRes: Int? = null,
    ): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            setPadding(0, dp2px(6), 0, 0)
            if (iconRes != null) {
                addView(ImageView(context).apply {
                    setImageResource(iconRes)
                    imageTintList = ColorStateList.valueOf(labelColor)
                    layoutParams = LinearLayout.LayoutParams(dp2px(15), dp2px(15)).apply {
                        topMargin = dp2px(2)
                        marginEnd = dp2px(6)
                    }
                })
            }
            addView(TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(labelColor)
                layoutParams = LinearLayout.LayoutParams(dp2px(88), LinearLayout.LayoutParams.WRAP_CONTENT)
            })
            addView(TextView(context).apply {
                text = value
                textSize = 13f
                setTextColor(valColor)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
    }
}
