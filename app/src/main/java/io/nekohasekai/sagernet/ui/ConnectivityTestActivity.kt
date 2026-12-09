package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutToolboxConnectivityBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.ServiceCategory
import io.nekohasekai.sagernet.utils.ServiceDiagnosticsManager
import io.nekohasekai.sagernet.utils.ServiceStatusItem
import io.nekohasekai.sagernet.utils.ServiceTestState
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class ConnectivityTestActivity : ThemedActivity() {

    private data class BatchScopeOption(
        val title: String,
        val groupId: Long?,
    )

    private data class BatchNodeResult(
        val profile: ProxyEntity,
        val status: ServiceStatusItem,
    )

    private lateinit var binding: LayoutToolboxConnectivityBinding
    private val serviceList = mutableListOf<ServiceStatusItem>()
    private var selectedCategory = ServiceCategory.ALL
    private var testingAll = false
    private var testJob: Job? = null
    private var batchJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxConnectivityBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_connectivity)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomBar) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }

        serviceList.clear()
        serviceList.addAll(ServiceDiagnosticsManager.createInitialList())

        setupCategoryTabs()
        renderServices()
        updateSummaryStats()

        binding.testAllBtn.setOnClickListener {
            if (testingAll) {
                testJob?.cancel()
                testingAll = false
                binding.testAllBtn.setText(R.string.toolbox_conn_test_all)
            } else {
                startTestCurrentCategory()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        testJob?.cancel()
        batchJob?.cancel()
    }

    private fun setupCategoryTabs() {
        binding.categoryRow.removeAllViews()
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)

        ServiceCategory.entries.forEach { cat ->
            val active = cat == selectedCategory
            val tv = TextView(this).apply {
                text = cat.label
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
                    selectedCategory = cat
                    setupCategoryTabs()
                    renderServices()
                }
            }
            binding.categoryRow.addView(tv)
        }
    }

    private fun filteredServices(): List<ServiceStatusItem> {
        return if (selectedCategory == ServiceCategory.ALL) {
            serviceList
        } else {
            serviceList.filter { it.category == selectedCategory }
        }
    }

    private fun updateSummaryStats() {
        var avail = 0
        var restricted = 0
        var unavail = 0
        serviceList.forEach { item ->
            when (item.state) {
                ServiceTestState.AVAILABLE -> avail++
                ServiceTestState.RESTRICTED -> restricted++
                ServiceTestState.UNAVAILABLE -> unavail++
                else -> Unit
            }
        }
        binding.statUnlocked.text = avail.toString()
        binding.statRestricted.text = restricted.toString()
        binding.statUnavailable.text = unavail.toString()
    }

    private fun renderServices() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        binding.serviceListContainer.removeAllViews()

        filteredServices().forEach { item ->
            val card = MaterialCardView(this).apply {
                radius = dp2px(18).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(getColor(R.color.md3_surface))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp2px(10) }
                setOnClickListener { testSingleService(item) }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
            }

            row.addView(ImageView(this).apply {
                setImageResource(item.iconRes)
                layoutParams = LinearLayout.LayoutParams(dp2px(32), dp2px(32)).apply {
                    marginEnd = dp2px(12)
                }
            })

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = item.name
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primaryText)
            })
            val (stateText, stateColor) = stateLabelAndColor(item, primary, secondary)
            infoCol.addView(TextView(this).apply {
                text = stateText
                textSize = 12f
                setTextColor(stateColor)
                setPadding(0, dp2px(2), 0, 0)
            })
            row.addView(infoCol)

            row.addView(TextView(this).apply {
                text = getString(R.string.toolbox_conn_batch_btn)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(primary)
                background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(14).toFloat())
                setPadding(dp2px(12), dp2px(6), dp2px(12), dp2px(6))
                setOnClickListener { openBatchPicker(item) }
            })

            card.addView(row)
            binding.serviceListContainer.addView(card)
        }
    }

    private fun stateLabelAndColor(item: ServiceStatusItem, primary: Int, secondary: Int): Pair<String, Int> {
        return when (item.state) {
            ServiceTestState.IDLE -> getString(R.string.toolbox_conn_tap_to_test) to secondary
            ServiceTestState.TESTING -> getString(R.string.toolbox_conn_testing) to primary
            ServiceTestState.AVAILABLE -> {
                val extra = item.subtitle.takeIf { it.isNotBlank() && it != "-" }
                (extra ?: getString(R.string.toolbox_conn_available)) to Color.parseColor("#10B981")
            }
            ServiceTestState.RESTRICTED -> {
                val extra = item.subtitle.takeIf { it.isNotBlank() && it != "-" }
                ("${getString(R.string.toolbox_conn_restricted)} ${extra.orEmpty()}".trim()) to Color.parseColor("#F59E0B")
            }
            ServiceTestState.UNAVAILABLE -> getString(R.string.toolbox_conn_unavailable) to Color.parseColor("#EF4444")
        }
    }

    private fun testSingleService(item: ServiceStatusItem) {
        if (!DataStore.serviceState.connected) {
            Toast.makeText(this, R.string.toolbox_not_connected_hint, Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            ServiceDiagnosticsManager.testService(item) {
                runOnUiThread {
                    renderServices()
                    updateSummaryStats()
                }
            }
        }
    }

    private fun startTestCurrentCategory() {
        if (!DataStore.serviceState.connected) {
            Toast.makeText(this, R.string.toolbox_not_connected_hint, Toast.LENGTH_SHORT).show()
            return
        }
        testJob?.cancel()
        testingAll = true
        binding.testAllBtn.setText(R.string.toolbox_stop)
        val targets = filteredServices()
        testJob = lifecycleScope.launch {
            try {
                targets.map { item ->
                    launch {
                        ServiceDiagnosticsManager.testService(item) {
                            runOnUiThread {
                                renderServices()
                                updateSummaryStats()
                            }
                        }
                    }
                }.forEach { it.join() }
            } finally {
                testingAll = false
                binding.testAllBtn.setText(R.string.toolbox_conn_test_all)
            }
        }
    }

    private fun openBatchPicker(service: ServiceStatusItem) {
        lifecycleScope.launch {
            val scopes = withContext(Dispatchers.IO) {
                val list = mutableListOf<BatchScopeOption>()
                val currentGroupId = DataStore.selectedGroupForImport()
                val groups = SagerDatabase.groupDao.allGroups()
                val curGroup = groups.firstOrNull { it.id == currentGroupId }
                if (curGroup != null && SagerDatabase.proxyDao.countByGroup(curGroup.id) > 0L) {
                    list.add(BatchScopeOption("${getString(R.string.toolbox_conn_current_group)} (${curGroup.displayName()})", curGroup.id))
                }
                groups.forEach { g ->
                    val cnt = SagerDatabase.proxyDao.countByGroup(g.id)
                    if (cnt > 0L && g.id != curGroup?.id) {
                        list.add(BatchScopeOption("${g.displayName()} ($cnt)", g.id))
                    }
                }
                list.add(BatchScopeOption(getString(R.string.toolbox_conn_all_nodes), null))
                list
            }

            if (scopes.isEmpty()) {
                Toast.makeText(this@ConnectivityTestActivity, R.string.toolbox_conn_no_nodes, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = scopes.map { it.title }.toTypedArray()
            MaterialAlertDialogBuilder(this@ConnectivityTestActivity)
                .setTitle("${service.name} · ${getString(R.string.toolbox_conn_select_scope)}")
                .setItems(labels) { _, which ->
                    val chosen = scopes[which]
                    startBatchNodeCheck(service, chosen)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun startBatchNodeCheck(template: ServiceStatusItem, scope: BatchScopeOption) {
        batchJob?.cancel()
        val sheet = BottomSheetDialog(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val surface = getColorAttr(R.attr.colorSurface)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.md3_background))
            setPadding(dp2px(16), dp2px(16), dp2px(16), dp2px(20))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(this).apply {
            text = "${template.name} · ${scope.title}"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primaryText)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeView = TextView(this).apply {
            text = getString(R.string.toolbox_stop)
            textSize = 13f
            setTextColor(primary)
            setPadding(dp2px(8), dp2px(4), dp2px(8), dp2px(4))
        }
        headerRow.addView(titleView)
        headerRow.addView(closeView)
        root.addView(headerRow)

        val progressText = TextView(this).apply {
            text = getString(R.string.loading)
            textSize = 12f
            setTextColor(secondary)
            setPadding(0, dp2px(6), 0, dp2px(6))
        }
        root.addView(progressText)

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp2px(6)
            ).apply { bottomMargin = dp2px(10) }
        }
        root.addView(progressBar)

        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp2px(10) }
        }
        root.addView(filterRow)

        val resultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp2px(360)
            )
            addView(resultsBox)
        }
        root.addView(scroll)

        sheet.setContentView(root)

        var filterMode = 0 // 0=all, 1=available, 2=restricted
        val batchResults = mutableListOf<BatchNodeResult>()

        fun refreshFilterAndList() {
            filterRow.removeAllViews()
            listOf(
                0 to getString(R.string.toolbox_conn_filter_all),
                1 to getString(R.string.toolbox_conn_available),
                2 to getString(R.string.toolbox_conn_restricted),
            ).forEach { (id, lbl) ->
                val active = id == filterMode
                filterRow.addView(TextView(this).apply {
                    text = lbl
                    textSize = 12f
                    typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (active) primary else secondary)
                    background = ToolboxUiHelper.makePillDrawable(
                        if (active) ColorUtils.setAlphaComponent(primary, 26) else surface,
                        dp2px(14).toFloat()
                    )
                    setPadding(dp2px(12), dp2px(6), dp2px(12), dp2px(6))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp2px(8) }
                    setOnClickListener {
                        filterMode = id
                        refreshFilterAndList()
                    }
                })
            }

            resultsBox.removeAllViews()
            val sorted = batchResults.filter {
                when (filterMode) {
                    1 -> it.status.state == ServiceTestState.AVAILABLE
                    2 -> it.status.state == ServiceTestState.RESTRICTED
                    else -> true
                }
            }.sortedWith(compareBy<BatchNodeResult>(
                {
                    when (it.status.state) {
                        ServiceTestState.AVAILABLE -> 0
                        ServiceTestState.RESTRICTED -> 1
                        ServiceTestState.TESTING -> 2
                        else -> 3
                    }
                },
                { if (it.status.latencyMs > 0L) it.status.latencyMs else Long.MAX_VALUE }
            ))

            sorted.forEach { res ->
                val itemCard = MaterialCardView(this).apply {
                    radius = dp2px(14).toFloat()
                    cardElevation = 0f
                    setCardBackgroundColor(surface)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp2px(8) }
                }
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp2px(12), dp2px(10), dp2px(12), dp2px(10))
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = res.profile.displayName()
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(primaryText)
                    maxLines = 1
                })
                val (lbl, color) = stateLabelAndColor(res.status, primary, secondary)
                col.addView(TextView(this).apply {
                    text = lbl
                    textSize = 12f
                    setTextColor(color)
                    setPadding(0, dp2px(2), 0, 0)
                })
                r.addView(col)

                if (res.status.state == ServiceTestState.AVAILABLE || res.status.state == ServiceTestState.RESTRICTED) {
                    r.addView(TextView(this).apply {
                        text = getString(R.string.toolbox_conn_switch_node)
                        textSize = 12f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(primary)
                        background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 24), dp2px(12).toFloat())
                        setPadding(dp2px(10), dp2px(5), dp2px(10), dp2px(5))
                        setOnClickListener {
                            DataStore.selectedProxy = res.profile.id
                            runCatching { SagerNet.reloadService() }
                            Toast.makeText(
                                this@ConnectivityTestActivity,
                                getString(R.string.toolbox_conn_switched, res.profile.displayName()),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    })
                }
                itemCard.addView(r)
                resultsBox.addView(itemCard)
            }
        }

        closeView.setOnClickListener {
            batchJob?.cancel()
            sheet.dismiss()
        }
        sheet.setOnDismissListener {
            batchJob?.cancel()
        }
        sheet.show()

        batchJob = lifecycleScope.launch {
            val nodes = withContext(Dispatchers.IO) {
                if (scope.groupId != null) {
                    SagerDatabase.proxyDao.getByGroup(scope.groupId)
                } else {
                    SagerDatabase.proxyDao.getAll()
                }.filter { !it.needExternal() }
            }

            if (nodes.isEmpty()) {
                progressText.text = getString(R.string.toolbox_conn_no_nodes)
                progressBar.isVisible = false
                return@launch
            }

            val sem = Semaphore(4)
            var doneCount = 0
            val total = nodes.size
            progressText.text = getString(R.string.toolbox_conn_batch_progress, 0, total)
            refreshFilterAndList()

            nodes.map { profile ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val tested = ServiceDiagnosticsManager.testServiceOnProfile(template, profile, 10_000L)
                        withContext(Dispatchers.Main) {
                            batchResults.add(BatchNodeResult(profile, tested))
                            doneCount++
                            progressBar.progress = (doneCount * 100 / total).coerceIn(0, 100)
                            progressText.text = getString(R.string.toolbox_conn_batch_progress, doneCount, total)
                            refreshFilterAndList()
                        }
                    }
                }
            }.awaitAll()

            closeView.text = getString(R.string.close)
        }
    }
}
