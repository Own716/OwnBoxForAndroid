package io.nekohasekai.sagernet.ui

import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import io.nekohasekai.sagernet.database.TrafficStatsDb
import io.nekohasekai.sagernet.databinding.LayoutToolboxTrafficStatsBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import io.nekohasekai.sagernet.widget.TrafficBarChartView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class ToolboxTrafficStatsActivity : ThemedActivity(), SagerConnection.Callback {

    private enum class Period {
        TODAY,
        WEEK,
        MONTH,
        ALL,
    }

    private enum class RankDimension {
        HOSTS,
        APPS,
        PROFILES,
        RULES,
    }

    private data class RankRowItem(
        val title: String,
        val subtitle: String,
        val totalBytes: Long,
        val detailLine: String,
    )

    private lateinit var binding: LayoutToolboxTrafficStatsBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var serviceRef: ISagerNetService? = null
    private var selectedPeriod = Period.TODAY
    private var selectedDimension = RankDimension.HOSTS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxTrafficStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_traffic_stats)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        connection.connect(this, this)
        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(28))
            insets
        }
        setupChartControls()
        setupPeriodTrack()
        setupDimensionTabs()
        reloadData()
    }

    private fun setupChartControls() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        binding.chartLegendProxy.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 36), dp2px(10).toFloat())
        binding.chartLegendProxy.setTextColor(primary)
        binding.chartLegendDirect.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 18), dp2px(10).toFloat())
        binding.chartLegendDirect.setTextColor(getColorAttr(android.R.attr.textColorSecondary))
        binding.trafficBarChart.onBarSelected = { slice ->
            if (slice == null) {
                binding.chartSelectedInfo.isVisible = false
            } else {
                binding.chartSelectedInfo.isVisible = true
                binding.chartSelectedInfo.text = getString(
                    R.string.toolbox_traffic_selected_bar,
                    slice.label,
                    ToolboxModels.formatBytes(slice.total),
                    ToolboxModels.formatBytes(slice.proxyBytes),
                    ToolboxModels.formatBytes(slice.directBytes),
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        connection.disconnect(this)
    }

    override fun onServiceConnected(service: ISagerNetService) {
        serviceRef = service
        reloadData()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        reloadData()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.refresh).apply {
            setIcon(R.drawable.ic_baseline_refresh_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        menu.add(0, 2, 1, R.string.clear_traffic_statistics).apply {
            setIcon(R.drawable.ic_baseline_delete_24)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            1 -> {
                reloadData()
                true
            }
            2 -> {
                confirmClearAll()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun confirmClearAll() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_traffic_statistics)
            .setMessage(R.string.toolbox_traffic_clear_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { serviceRef?.clearSessionTrafficStats() }
                        TrafficStatsDb.clearAll()
                    }
                    Toast.makeText(this@ToolboxTrafficStatsActivity, R.string.toolbox_traffic_cleared, Toast.LENGTH_SHORT).show()
                    reloadData()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setupPeriodTrack() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)
        binding.periodTrack.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(21).toFloat())
        binding.proxyRatioBar.progressTintList = ColorStateList.valueOf(primary)
        binding.proxyRatioBar.progressBackgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 42))

        val buttons = listOf(
            Period.TODAY to binding.periodToday,
            Period.WEEK to binding.periodWeek,
            Period.MONTH to binding.periodMonth,
            Period.ALL to binding.periodAll,
        )
        buttons.forEach { (p, tv) ->
            val active = p == selectedPeriod
            tv.setTextColor(if (active) primary else secondary)
            tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.background = if (active) {
                ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 26), dp2px(17).toFloat())
            } else {
                null
            }
            tv.setOnClickListener {
                selectedPeriod = p
                setupPeriodTrack()
                reloadData()
            }
        }
    }

    private fun setupDimensionTabs() {
        binding.dimensionRow.removeAllViews()
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)

        val tabs = listOf(
            RankDimension.HOSTS to getString(R.string.toolbox_traffic_tab_hosts),
            RankDimension.APPS to getString(R.string.toolbox_traffic_tab_apps),
            RankDimension.PROFILES to getString(R.string.toolbox_traffic_tab_profiles),
            RankDimension.RULES to getString(R.string.toolbox_traffic_tab_rules),
        )
        tabs.forEach { (dim, label) ->
            val active = dim == selectedDimension
            val tv = TextView(this).apply {
                text = label
                textSize = 13f
                typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (active) primary else secondary)
                background = ToolboxUiHelper.makePillDrawable(
                    if (active) ColorUtils.setAlphaComponent(primary, 26) else surface,
                    dp2px(16).toFloat()
                )
                setPadding(dp2px(14), dp2px(8), dp2px(14), dp2px(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp2px(8) }
                setOnClickListener {
                    selectedDimension = dim
                    setupDimensionTabs()
                    reloadData()
                }
            }
            binding.dimensionRow.addView(tv)
        }
    }

    private fun reloadData() {
        val period = selectedPeriod
        val dim = selectedDimension
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val pendingGeneralRaw = runCatching { serviceRef?.pendingTrafficStatsJson }.getOrNull().orEmpty()
                val pendingToolboxRaw = runCatching { serviceRef?.pendingToolboxTrafficJson }.getOrNull().orEmpty()
                val pendingGenObj = if (pendingGeneralRaw.isNotBlank()) runCatching { JSONObject(pendingGeneralRaw) }.getOrNull() else null
                val pendingToolbox = ToolboxModels.parsePendingToolboxTraffic(pendingToolboxRaw)

                val sinceDay = when (period) {
                    Period.TODAY -> TrafficStatsDb.formatDay()
                    Period.WEEK -> TrafficStatsDb.dayDaysAgo(6)
                    Period.MONTH -> TrafficStatsDb.dayDaysAgo(29)
                    Period.ALL -> null
                }
                val pendingGenDay = pendingGenObj?.optString("day", TrafficStatsDb.formatDay()).orEmpty()
                val includePendingGen = pendingGenObj != null && (sinceDay == null || pendingGenDay >= sinceDay)
                val includePendingTb = pendingToolbox.day.isNotBlank() && (sinceDay == null || pendingToolbox.day >= sinceDay)

                val dbSummary = TrafficStatsDb.querySummary(sinceDay)
                val sumObj = if (includePendingGen) pendingGenObj?.optJSONObject("summary") else null
                val totalProxyRx = dbSummary.proxyRx + (sumObj?.optLong("proxyRx", 0L) ?: 0L)
                val totalProxyTx = dbSummary.proxyTx + (sumObj?.optLong("proxyTx", 0L) ?: 0L)
                val totalDirectRx = dbSummary.directRx + (sumObj?.optLong("directRx", 0L) ?: 0L)
                val totalDirectTx = dbSummary.directTx + (sumObj?.optLong("directTx", 0L) ?: 0L)

                val chartSlices = if (period == Period.TODAY) {
                    val today = TrafficStatsDb.formatDay()
                    val byHour = HashMap<Int, TrafficBarChartView.BarSlice>()
                    for (r in TrafficStatsDb.queryHourlyRows(today)) {
                        byHour[r.hour] = TrafficBarChartView.BarSlice(
                            label = r.hour.toString().padStart(2, '0'),
                            proxyBytes = r.totalProxy,
                            directBytes = r.totalDirect,
                        )
                    }
                    if (includePendingTb && pendingToolbox.day == today) {
                        for (h in pendingToolbox.hours) {
                            val existing = byHour[h.hour]
                            byHour[h.hour] = TrafficBarChartView.BarSlice(
                                label = h.hour.toString().padStart(2, '0'),
                                proxyBytes = (existing?.proxyBytes ?: 0L) + h.proxyRx + h.proxyTx,
                                directBytes = (existing?.directBytes ?: 0L) + h.directRx + h.directTx,
                            )
                        }
                    }
                    (0..23).map { hr ->
                        byHour[hr] ?: TrafficBarChartView.BarSlice(hr.toString().padStart(2, '0'), 0L, 0L)
                    }
                } else {
                    val daysMap = LinkedHashMap<String, TrafficStatsDb.DailyRow>()
                    for (r in TrafficStatsDb.queryDailyRows(sinceDay)) {
                        daysMap[r.day] = r
                    }
                    if (includePendingGen && sumObj != null && pendingGenDay.isNotBlank()) {
                        val ex = daysMap[pendingGenDay]
                        daysMap[pendingGenDay] = TrafficStatsDb.DailyRow(
                            day = pendingGenDay,
                            proxyRx = (ex?.proxyRx ?: 0L) + sumObj.optLong("proxyRx", 0L),
                            proxyTx = (ex?.proxyTx ?: 0L) + sumObj.optLong("proxyTx", 0L),
                            directRx = (ex?.directRx ?: 0L) + sumObj.optLong("directRx", 0L),
                            directTx = (ex?.directTx ?: 0L) + sumObj.optLong("directTx", 0L),
                        )
                    }
                    val count = if (period == Period.WEEK) 7 else 14
                    val resultBars = mutableListOf<TrafficBarChartView.BarSlice>()
                    for (ago in (count - 1) downTo 0) {
                        val dayKey = TrafficStatsDb.dayDaysAgo(ago)
                        val row = daysMap[dayKey]
                        val shortLabel = if (dayKey.length >= 10) dayKey.substring(5) else dayKey
                        resultBars.add(
                            TrafficBarChartView.BarSlice(
                                label = shortLabel,
                                proxyBytes = row?.totalProxy ?: 0L,
                                directBytes = row?.totalDirect ?: 0L,
                            )
                        )
                    }
                    resultBars
                }

                val rankItems: List<RankRowItem> = when (dim) {
                    RankDimension.HOSTS -> {
                        val map = LinkedHashMap<String, TrafficStatsDb.HostDelta>()
                        for (r in TrafficStatsDb.queryHostRows(sinceDay, 80)) {
                            map[r.host] = TrafficStatsDb.HostDelta(r.host, r.proxyRx, r.proxyTx, r.directRx, r.directTx, r.hits)
                        }
                        if (includePendingTb) {
                            for (p in pendingToolbox.hosts) {
                                val cur = map.getOrPut(p.host) { TrafficStatsDb.HostDelta(p.host) }
                                cur.proxyRx += p.proxyRx
                                cur.proxyTx += p.proxyTx
                                cur.directRx += p.directRx
                                cur.directTx += p.directTx
                                cur.hits += p.hits
                            }
                        }
                        map.values.sortedByDescending { it.proxyRx + it.proxyTx + it.directRx + it.directTx }
                            .take(50)
                            .map { h ->
                                val pTot = h.proxyRx + h.proxyTx
                                val dTot = h.directRx + h.directTx
                                RankRowItem(
                                    title = h.host,
                                    subtitle = "${getString(R.string.toolbox_traffic_hits, h.hits)}",
                                    totalBytes = pTot + dTot,
                                    detailLine = "${getString(R.string.proxy)}: ${ToolboxModels.formatBytes(pTot)} · ${getString(R.string.direct)}: ${ToolboxModels.formatBytes(dTot)}",
                                )
                            }
                    }

                    RankDimension.RULES -> {
                        val map = LinkedHashMap<String, TrafficStatsDb.RuleDelta>()
                        for (r in TrafficStatsDb.queryRuleRows(sinceDay, 80)) {
                            map[r.rule] = TrafficStatsDb.RuleDelta(r.rule, r.proxyRx, r.proxyTx, r.directRx, r.directTx, r.hits)
                        }
                        if (includePendingTb) {
                            for (p in pendingToolbox.rules) {
                                val cur = map.getOrPut(p.rule) { TrafficStatsDb.RuleDelta(p.rule) }
                                cur.proxyRx += p.proxyRx
                                cur.proxyTx += p.proxyTx
                                cur.directRx += p.directRx
                                cur.directTx += p.directTx
                                cur.hits += p.hits
                            }
                        }
                        map.values.sortedByDescending { it.proxyRx + it.proxyTx + it.directRx + it.directTx }
                            .take(50)
                            .map { r ->
                                val tot = r.proxyRx + r.proxyTx + r.directRx + r.directTx
                                RankRowItem(
                                    title = r.rule,
                                    subtitle = "${getString(R.string.toolbox_traffic_hits, r.hits)}",
                                    totalBytes = tot,
                                    detailLine = "↓ ${ToolboxModels.formatBytes(r.proxyRx + r.directRx)} · ↑ ${ToolboxModels.formatBytes(r.proxyTx + r.directTx)}",
                                )
                            }
                    }

                    RankDimension.PROFILES -> {
                        val map = LinkedHashMap<Long, TrafficStatsDb.ProfileDelta>()
                        for (r in TrafficStatsDb.queryProfileRows(sinceDay)) {
                            map[r.profileId] = TrafficStatsDb.ProfileDelta(r.profileId, r.profileName, r.profileType, r.rx, r.tx)
                        }
                        if (includePendingGen) {
                            pendingGenObj?.optJSONArray("profiles")?.let { arr ->
                                for (i in 0 until arr.length()) {
                                    val o = arr.optJSONObject(i) ?: continue
                                    val id = o.optLong("profileId", 0L)
                                    val rx = o.optLong("rx", 0L)
                                    val tx = o.optLong("tx", 0L)
                                    if (id <= 0L || rx + tx <= 0L) continue
                                    val cur = map.getOrPut(id) {
                                        TrafficStatsDb.ProfileDelta(id, o.optString("profileName", ""), o.optString("profileType", ""))
                                    }
                                    cur.rx += rx
                                    cur.tx += tx
                                }
                            }
                        }
                        map.values.sortedByDescending { it.rx + it.tx }
                            .take(50)
                            .map { p ->
                                RankRowItem(
                                    title = p.profileName.ifBlank { getString(R.string.traffic_stats_unknown_profile) },
                                    subtitle = p.profileType,
                                    totalBytes = p.rx + p.tx,
                                    detailLine = "↓ ${ToolboxModels.formatBytes(p.rx)} · ↑ ${ToolboxModels.formatBytes(p.tx)}",
                                )
                            }
                    }

                    RankDimension.APPS -> {
                        val map = LinkedHashMap<String, TrafficStatsDb.AppDelta>()
                        for (r in TrafficStatsDb.queryAppRows(sinceDay)) {
                            map[r.appKey] = TrafficStatsDb.AppDelta(r.appKey, r.uid, r.packageName, r.proxyRx, r.proxyTx, r.directRx, r.directTx)
                        }
                        if (includePendingGen) {
                            pendingGenObj?.optJSONArray("apps")?.let { arr ->
                                for (i in 0 until arr.length()) {
                                    val o = arr.optJSONObject(i) ?: continue
                                    val key = o.optString("appKey", "")
                                    if (key.isBlank()) continue
                                    val cur = map.getOrPut(key) {
                                        TrafficStatsDb.AppDelta(key, o.optInt("uid", -1), o.optString("packageName", ""))
                                    }
                                    cur.proxyRx += o.optLong("proxyRx", 0L)
                                    cur.proxyTx += o.optLong("proxyTx", 0L)
                                    cur.directRx += o.optLong("directRx", 0L)
                                    cur.directTx += o.optLong("directTx", 0L)
                                }
                            }
                        }
                        map.values.sortedByDescending { it.proxyRx + it.proxyTx + it.directRx + it.directTx }
                            .take(50)
                            .map { a ->
                                val label = resolveAppName(a.appKey, a.packageName)
                                val pTot = a.proxyRx + a.proxyTx
                                val dTot = a.directRx + a.directTx
                                RankRowItem(
                                    title = label,
                                    subtitle = if (a.packageName.isNotBlank() && a.packageName != label) a.packageName else "",
                                    totalBytes = pTot + dTot,
                                    detailLine = "${getString(R.string.proxy)}: ${ToolboxModels.formatBytes(pTot)} · ${getString(R.string.direct)}: ${ToolboxModels.formatBytes(dTot)}",
                                )
                            }
                    }
                }

                StatsUiPayload(
                    proxyBytes = totalProxyRx + totalProxyTx,
                    directBytes = totalDirectRx + totalDirectTx,
                    downBytes = totalProxyRx + totalDirectRx,
                    upBytes = totalProxyTx + totalDirectTx,
                    bars = chartSlices,
                    ranks = rankItems,
                )
            }

            bindLoadedStats(loaded)
        }
    }

    private data class StatsUiPayload(
        val proxyBytes: Long,
        val directBytes: Long,
        val downBytes: Long,
        val upBytes: Long,
        val bars: List<TrafficBarChartView.BarSlice>,
        val ranks: List<RankRowItem>,
    )

    private fun resolveAppName(appKey: String, pkg: String): String {
        val targetPkg = pkg.ifBlank { appKey }
        if (targetPkg.isNotBlank() && !targetPkg.startsWith("uid:") && targetPkg != "system") {
            val label = runCatching {
                val ai = packageManager.getApplicationInfo(targetPkg, PackageManager.MATCH_DISABLED_COMPONENTS)
                packageManager.getApplicationLabel(ai).toString()
            }.getOrNull()
            if (!label.isNullOrBlank()) return label
        }
        return when {
            appKey == "system" -> getString(R.string.traffic_stats_system)
            appKey.startsWith("uid:") -> "UID ${appKey.removePrefix("uid:")}"
            else -> targetPkg
        }
    }

    private fun bindLoadedStats(payload: StatsUiPayload) {
        val totalAll = payload.proxyBytes + payload.directBytes
        binding.totalBytesText.text = ToolboxModels.formatBytes(totalAll)
        val proxyPct = if (totalAll > 0L) ((payload.proxyBytes * 100.0) / totalAll).toInt().coerceIn(0, 100) else 0
        binding.proxyRatioBar.progress = proxyPct
        binding.proxyBytesText.text = "${getString(R.string.proxy)}: ${ToolboxModels.formatBytes(payload.proxyBytes)} ($proxyPct%)"
        binding.directBytesText.text = "${getString(R.string.direct)}: ${ToolboxModels.formatBytes(payload.directBytes)}"
        binding.downBytesText.text = "↓ ${ToolboxModels.formatBytes(payload.downBytes)}"
        binding.upBytesText.text = "↑ ${ToolboxModels.formatBytes(payload.upBytes)}"

        binding.chartTitle.setText(
            if (selectedPeriod == Period.TODAY) R.string.toolbox_traffic_chart_hourly
            else R.string.toolbox_traffic_chart_daily
        )
        binding.trafficBarChart.setBars(payload.bars)

        binding.rankingContainer.removeAllViews()
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)

        if (payload.ranks.isEmpty()) {
            binding.rankingContainer.addView(MaterialCardView(this).apply {
                radius = dp2px(18).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(getColor(R.color.md3_surface))
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_traffic_empty)
                    textSize = 14f
                    setTextColor(secondary)
                    gravity = Gravity.CENTER
                    setPadding(dp2px(16), dp2px(24), dp2px(16), dp2px(24))
                })
            })
            return
        }

        val maxRowBytes = payload.ranks.maxOf { it.totalBytes }.coerceAtLeast(1L)
        payload.ranks.forEachIndexed { idx, row ->
            val card = MaterialCardView(this).apply {
                radius = dp2px(16).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(getColor(R.color.md3_surface))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp2px(8) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
            }
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(TextView(this).apply {
                text = "${idx + 1}"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(primary)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(12).toFloat())
                layoutParams = LinearLayout.LayoutParams(dp2px(26), dp2px(24)).apply { marginEnd = dp2px(10) }
            })
            val titleCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp2px(12)
                }
            }
            titleCol.addView(TextView(this).apply {
                text = row.title
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryText)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (row.subtitle.isNotBlank()) {
                titleCol.addView(TextView(this).apply {
                    text = row.subtitle
                    textSize = 11f
                    setTextColor(secondary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            top.addView(titleCol)
            top.addView(TextView(this).apply {
                text = ToolboxModels.formatBytes(row.totalBytes)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryText)
            })
            col.addView(top)

            col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = ((row.totalBytes * 100L) / maxRowBytes).toInt().coerceIn(2, 100)
                progressTintList = ColorStateList.valueOf(primary)
                progressBackgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(primary, 24))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp2px(4)
                ).apply { topMargin = dp2px(8) }
            })

            col.addView(TextView(this).apply {
                text = row.detailLine
                textSize = 11f
                setTextColor(secondary)
                setPadding(0, dp2px(5), 0, 0)
            })

            card.addView(col)
            binding.rankingContainer.addView(card)
        }
    }
}
