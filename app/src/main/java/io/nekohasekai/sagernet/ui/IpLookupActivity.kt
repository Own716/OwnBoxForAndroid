package io.nekohasekai.sagernet.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxIpLookupBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.IpRiskSeverity
import io.nekohasekai.sagernet.utils.LandingIpInfo
import io.nekohasekai.sagernet.utils.LandingIpManager
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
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

class IpLookupActivity : ThemedActivity() {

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
    private val historyKey = "toolbox_ip_lookup_history"
    private val historyList = mutableListOf<String>()
    private var mineJob: Job? = null
    private var searchJob: Job? = null
    private var showingResults = false
    private val currentResults = mutableListOf<IpCardEntry>()
    private var proxyExitEntry = IpCardEntry(label = "")
    private var directExitEntry = IpCardEntry(label = "")
    private var refreshMenuItem: MenuItem? = null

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

        proxyExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_proxy_exit), loading = true)
        directExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_direct_exit), loading = true)

        setupSearchControls()
        loadHistory()
        renderHistoryPills()
        loadMyNetwork()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        refreshMenuItem = menu.add(0, 1, 0, R.string.refresh).apply {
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
                loadMyNetwork()
            }
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun setupSearchControls() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val surface = getColorAttr(R.attr.colorSurface)
        binding.searchSurface.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
        binding.searchBtn.backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 28))
        binding.searchBtn.setTextColor(primary)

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
        binding.historyScroll.isVisible = historyList.isNotEmpty()
        if (historyList.isEmpty()) return
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)
        historyList.forEach { q ->
            val tv = TextView(this).apply {
                text = q
                textSize = 12f
                setTextColor(secondary)
                setPadding(dp2px(12), dp2px(6), dp2px(12), dp2px(6))
                background = ToolboxUiHelper.makePillDrawable(surface, dp2px(14).toFloat())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp2px(8)
                }
                setOnClickListener {
                    binding.queryInput.setText(q)
                    binding.queryInput.setSelection(q.length)
                    startSearch(q)
                }
            }
            binding.historyRow.addView(tv)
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

    private fun loadMyNetwork() {
        mineJob?.cancel()
        proxyExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_proxy_exit), loading = true)
        directExitEntry = IpCardEntry(label = getString(R.string.toolbox_ip_lookup_direct_exit), loading = true)
        renderMyNetwork()

        mineJob = lifecycleScope.launch {
            val proxyDeferred = async(Dispatchers.IO) {
                if (!DataStore.serviceState.connected) {
                    IpCardEntry(
                        label = getString(R.string.toolbox_ip_lookup_proxy_exit),
                        error = getString(R.string.toolbox_not_connected_hint),
                    )
                } else {
                    val res = LandingIpManager.queryLandingIp(DataStore.selectedProxy, forceRefresh = true)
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
        binding.mineContainer.addView(buildIpCardView(proxyExitEntry, isProxyEntry = true) { loadMyNetwork() })
        binding.mineContainer.addView(buildIpCardView(directExitEntry, isProxyEntry = false) { loadMyNetwork() })
        binding.mineContainer.addView(buildLocalNetworkCard())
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
        if (DataStore.serviceState.connected) {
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
                buildIpCardView(entry, isProxyEntry = false, onRetry = {
                    startSearch(binding.queryInput.text?.toString().orEmpty())
                }, onRiskToggle = {
                    toggleRiskForResult(idx)
                })
            )
        }
    }

    private fun toggleRiskForResult(idx: Int) {
        if (idx !in currentResults.indices) return
        val item = currentResults[idx]
        if (item.riskLoading || item.ip.isEmpty()) return
        if (item.riskReport != null && item.showRiskExpanded) {
            currentResults[idx] = item.copy(showRiskExpanded = false)
            renderSearchResults()
            return
        }
        if (!DataStore.serviceState.connected) {
            Toast.makeText(this, getString(R.string.toolbox_not_connected_hint), Toast.LENGTH_SHORT).show()
            return
        }
        currentResults[idx] = item.copy(riskLoading = true, riskError = false, showRiskExpanded = true)
        renderSearchResults()
        lifecycleScope.launch {
            val res = LandingIpManager.queryIpRiskReport(item.ip, isCurrentEgress = false)
            val report = res.getOrNull()
            currentResults[idx] = currentResults[idx].copy(
                riskReport = report,
                riskLoading = false,
                riskError = report == null,
                showRiskExpanded = true,
            )
            renderSearchResults()
        }
    }

    private fun buildLoadingBanner(query: String): View {
        return MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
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
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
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
                    setTextColor(Color.parseColor("#EF4444"))
                    setPadding(0, dp2px(4), 0, 0)
                })
            }
        }
        topRow.addView(titleCol)

        if (entry.ip.isNotBlank() && ToolboxModels.classifyIpAddress(entry.ip) == ToolboxModels.IpAddressClass.PUBLIC && onRiskToggle != null) {
            topRow.addView(TextView(this).apply {
                text = getString(R.string.toolbox_ip_lookup_risk_btn)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(12).toFloat())
                setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp2px(6) }
                setOnClickListener { onRiskToggle() }
            })
        }

        if (entry.ip.isNotBlank()) {
            topRow.addView(TextView(this).apply {
                text = getString(R.string.toolbox_copy)
                textSize = 12f
                setTextColor(secondary)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(secondary, 24), dp2px(12).toFloat())
                setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
                setOnClickListener {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("IP", entry.ip))
                    Toast.makeText(this@IpLookupActivity, R.string.copy_success, Toast.LENGTH_SHORT).show()
                }
            })
        } else if (entry.error.isNotBlank() && onRetry != null) {
            topRow.addView(TextView(this).apply {
                text = getString(R.string.retry)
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
                rootCol.addView(buildKvLine(getString(R.string.toolbox_ip_lookup_location), locationLine, secondary, primaryText))
            }
            val asnOrg = listOf(info.asn, info.org.ifBlank { info.isp })
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (asnOrg.isNotBlank()) {
                rootCol.addView(buildKvLine(getString(R.string.toolbox_ip_lookup_asn), asnOrg, secondary, primaryText))
            }
            if (isProxyEntry && info.riskScore > 0) {
                val badgeText = "${info.typeLabel} · ${info.levelLabel} (${info.riskScore})"
                rootCol.addView(buildKvLine(getString(R.string.toolbox_ip_lookup_type), badgeText, secondary, primaryText))
            }
        } else if (entry.ip.isNotBlank() && !entry.loading) {
            val cls = ToolboxModels.classifyIpAddress(entry.ip)
            if (cls != ToolboxModels.IpAddressClass.PUBLIC) {
                rootCol.addView(buildKvLine(getString(R.string.toolbox_ip_lookup_type), cls.name, secondary, primaryText))
            }
        }

        if (entry.showRiskExpanded) {
            rootCol.addView(View(this).apply {
                setBackgroundColor(ColorUtils.setAlphaComponent(secondary, 40))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp2px(1)
                ).apply {
                    topMargin = dp2px(10)
                    bottomMargin = dp2px(8)
                }
            })
            when {
                entry.riskLoading -> {
                    rootCol.addView(TextView(this).apply {
                        text = getString(R.string.toolbox_ip_lookup_risk_loading)
                        textSize = 13f
                        setTextColor(secondary)
                    })
                }
                entry.riskError || entry.riskReport == null -> {
                    rootCol.addView(TextView(this).apply {
                        text = getString(R.string.toolbox_ip_lookup_fetch_failed)
                        textSize = 13f
                        setTextColor(Color.parseColor("#EF4444"))
                    })
                }
                else -> {
                    val risk = entry.riskReport
                    val riskColor = when (risk.severity) {
                        IpRiskSeverity.LOW -> Color.parseColor("#10B981")
                        IpRiskSeverity.MEDIUM -> Color.parseColor("#F59E0B")
                        IpRiskSeverity.HIGH, IpRiskSeverity.VERY_HIGH -> Color.parseColor("#EF4444")
                    }
                    val severityLabel = when (risk.severity) {
                        IpRiskSeverity.LOW -> "低风险"
                        IpRiskSeverity.MEDIUM -> "中风险"
                        IpRiskSeverity.HIGH -> "高风险"
                        IpRiskSeverity.VERY_HIGH -> "极高风险"
                    }
                    rootCol.addView(TextView(this).apply {
                        text = "${getString(R.string.toolbox_ip_lookup_risk_score)}: ${risk.score} ($severityLabel)"
                        textSize = 13f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(riskColor)
                    })
                    val hitChecks = risk.checks.filter { it.hit != null }.joinToString(" · ") {
                        "${it.key}: ${if (it.hit == true) "Yes" else "No"}"
                    }
                    if (hitChecks.isNotBlank()) {
                        rootCol.addView(TextView(this).apply {
                            text = hitChecks
                            textSize = 12f
                            setTextColor(secondary)
                            setPadding(0, dp2px(4), 0, 0)
                        })
                    }
                }
            }
        }

        card.addView(rootCol)
        return card
    }

    private fun buildLocalNetworkCard(): View {
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val endpoints = ToolboxUiHelper.detectLocalNetworkEndpoints(this)
        val lanIp = ToolboxUiHelper.detectLocalLanIp(this).orEmpty()
        val transportLabel = detectNetworkTypeLabel()

        return MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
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
                addView(buildKvLine(getString(R.string.toolbox_ip_lookup_net_type), transportLabel, secondary, primaryText))
                if (lanIp.isNotBlank()) {
                    addView(buildKvLine(getString(R.string.toolbox_ip_lookup_lan_ip), lanIp, secondary, primaryText))
                }
                if (!endpoints.gateway.isNullOrBlank()) {
                    addView(buildKvLine(getString(R.string.toolbox_ip_lookup_gateway), endpoints.gateway, secondary, primaryText))
                }
                if (endpoints.dnsServers.isNotEmpty()) {
                    addView(buildKvLine(getString(R.string.toolbox_ip_lookup_system_dns), endpoints.dnsServers.joinToString(", "), secondary, primaryText))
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

    private fun buildKvLine(label: String, value: String, labelColor: Int, valColor: Int): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp2px(6), 0, 0)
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
