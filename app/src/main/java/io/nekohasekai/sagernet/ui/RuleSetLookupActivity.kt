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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutToolboxRulesetLookupBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.RuleSetLookupResultModel
import io.nekohasekai.sagernet.utils.RuleSetMatchModel
import io.nekohasekai.sagernet.utils.ToolboxModels
import io.nekohasekai.sagernet.utils.ToolboxUiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import org.json.JSONArray
import org.json.JSONObject

class RuleSetLookupActivity : ThemedActivity(), SagerConnection.Callback {

    private lateinit var binding: LayoutToolboxRulesetLookupBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private var serviceRef: ISagerNetService? = null

    private var filterMode = "all"
    private var tapAction = "view"
    private var resolveDns = true
    private var lastResult: RuleSetLookupResultModel? = null
    private val historyKey = "toolbox_ruleset_lookup_history"
    private val historyList = mutableListOf<String>()

    companion object {
        private const val MENU_SETTINGS = 101
        private const val PREF_TAP_ACTION = "toolbox_ruleset_tap_action"
        private const val PREF_RESOLVE_DNS = "toolbox_ruleset_resolve_dns"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutToolboxRulesetLookupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.apply {
            setTitle(R.string.toolbox_ruleset_lookup)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }
        toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.scrollView) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(bottom = navBars.bottom + dp2px(20))
            insets
        }

        tapAction = runCatching { DataStore.profileCacheStore.getString(PREF_TAP_ACTION) }.getOrNull()
            ?.takeIf { it == "copy" || it == "view" } ?: "view"
        resolveDns = runCatching { DataStore.profileCacheStore.getString(PREF_RESOLVE_DNS) }.getOrNull() != "0"

        connection.connect(this, this)
        setupInputControls()
        loadHistory()
        renderHistoryPills()
        refreshLocalIndex()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, MENU_SETTINGS, 0, R.string.toolbox_ruleset_settings_title)
            .setIcon(R.drawable.ic_action_settings)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_SETTINGS) {
            showSettingsSheet()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    override fun onDestroy() {
        super.onDestroy()
        connection.disconnect(this)
    }

    override fun onServiceConnected(service: ISagerNetService) {
        serviceRef = service
        refreshLocalIndex()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) = Unit

    private fun setupInputControls() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val surface = getColorAttr(R.attr.colorSurface)
        binding.searchSurface.background = ToolboxUiHelper.makePillDrawable(surface, dp2px(16).toFloat())
        binding.submitBtn.background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(primary, 28), dp2px(19).toFloat())
        binding.searchInput.setText("")
        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                binding.clearBtn.isVisible = !s.isNullOrEmpty()
            }
        })
        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runLookup()
                true
            } else {
                false
            }
        }
        binding.clearBtn.setOnClickListener {
            binding.searchInput.setText("")
        }
        binding.clearHistoryBtn.setOnClickListener {
            ToolboxUiHelper.clearHistoryWithUndo(binding.root, historyKey, 10) {
                loadHistory()
                renderHistoryPills()
            }
        }
        binding.submitBtn.setOnClickListener { runLookup() }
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

    private fun pushHistory(q: String) {
        val trimmed = q.trim()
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
                    binding.searchInput.setText(item)
                    binding.searchInput.setSelection(item.length)
                    runLookup()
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

    private fun refreshLocalIndex() {
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                val svc = serviceRef
                if (svc != null && ToolboxUiHelper.isServiceConnected(svc)) {
                    runCatching { svc.listLocalRuleSetsJson() }.getOrDefault("")
                } else {
                    runCatching { Libcore.listLocalRuleSetsJSON(null) }.getOrDefault("")
                }
            }
            val summary = ToolboxModels.parseLocalRuleSetSummary(raw)
            if (summary != null) {
                val geoipStatus = if (summary.geoipReady) getString(R.string.toolbox_ruleset_ready) else getString(R.string.toolbox_ruleset_missing)
                binding.indexSummaryTitle.text = getString(
                    R.string.toolbox_ruleset_index_stats,
                    summary.srsCount,
                    summary.geositeCount,
                    geoipStatus
                )
            }
        }
    }

    private fun runLookup() {
        val target = binding.searchInput.text?.toString()?.trim().orEmpty()
        if (target.isEmpty()) {
            Toast.makeText(this, R.string.toolbox_ruleset_lookup_hint, Toast.LENGTH_SHORT).show()
            return
        }
        binding.submitBtn.isEnabled = false
        binding.submitBtn.alpha = 0.45f
        pushHistory(target)

        val reqJson = JSONObject().apply {
            put("target", target)
            put("resolveIp", resolveDns)
        }.toString()

        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                val svc = serviceRef
                if (svc != null && ToolboxUiHelper.isServiceConnected(svc)) {
                    runCatching { svc.lookupRuleSetsJson(reqJson) }.getOrDefault("")
                } else {
                    runCatching { Libcore.lookupRuleSetsJSON(null, reqJson) }.getOrDefault("")
                }
            }
            binding.submitBtn.isEnabled = true
            binding.submitBtn.alpha = 1f
            lastResult = ToolboxModels.parseRuleSetLookupResult(raw)
            renderResults()
        }
    }

    private fun renderFilterPills() {
        binding.filterRow.removeAllViews()
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColorAttr(R.attr.colorSurface)

        val filters = listOf(
            "all" to getString(R.string.toolbox_filter_all),
            "ref" to getString(R.string.toolbox_ruleset_filter_ref),
            "srs" to "SRS",
            "geosite" to "GeoSite",
            "geoip" to "GeoIP",
        )
        filters.forEach { (key, label) ->
            val active = filterMode == key
            binding.filterRow.addView(TextView(this).apply {
                text = label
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
                    filterMode = key
                    renderResults()
                }
            })
        }
    }

    private fun renderResults() {
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val secondary = getColorAttr(android.R.attr.textColorSecondary)
        val primaryText = getColorAttr(android.R.attr.textColorPrimary)
        val res = lastResult
        binding.matchesContainer.removeAllViews()

        if (res == null) {
            binding.filterScroll.isVisible = false
            return
        }
        if (res.error.isNotBlank()) {
            binding.filterScroll.isVisible = false
            binding.matchesContainer.addView(MaterialCardView(this).apply {
                radius = dp2px(16).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(getColor(R.color.md3_surface))
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ip_lookup_invalid)
                    textSize = 14f
                    setTextColor(Color.parseColor("#EF4444"))
                    setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(14))
                })
            })
            return
        }

        binding.filterScroll.isVisible = true
        renderFilterPills()

        if (res.ips.isNotEmpty()) {
            binding.indexSummarySub.text = "${getString(R.string.toolbox_route_trace_resolved)}: ${res.ips.joinToString(", ")} · ${"%.1f".format(res.elapsedMs)} ms"
        } else {
            binding.indexSummarySub.text = "${getString(R.string.toolbox_ruleset_elapsed, "%.1f".format(res.elapsedMs))}"
        }

        val filtered = res.matches.filter { m ->
            when (filterMode) {
                "ref" -> m.referenced
                "srs" -> m.kind == "srs"
                "geosite" -> m.kind == "geosite"
                "geoip" -> m.kind == "geoip"
                else -> true
            }
        }

        if (filtered.isEmpty()) {
            binding.matchesContainer.addView(MaterialCardView(this).apply {
                radius = dp2px(18).toFloat()
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(getColor(R.color.md3_surface))
                addView(TextView(context).apply {
                    text = getString(R.string.toolbox_ruleset_no_matches)
                    textSize = 14f
                    setTextColor(secondary)
                    gravity = Gravity.CENTER
                    setPadding(dp2px(16), dp2px(24), dp2px(16), dp2px(24))
                })
            })
            return
        }

        val grouped = filtered.groupBy { it.kind.lowercase() }
        val orderedKinds = listOf("geoip", "geosite", "srs") + grouped.keys.filter { it !in listOf("geoip", "geosite", "srs") }
        orderedKinds.forEach { kindKey ->
            val items = grouped[kindKey].orEmpty()
            if (items.isNotEmpty()) {
                binding.matchesContainer.addView(TextView(this).apply {
                    text = "${kindKey.uppercase()} · ${items.size}"
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(secondary)
                    setPadding(dp2px(4), dp2px(6), dp2px(4), dp2px(6))
                })
                binding.matchesContainer.addView(buildGroupCard(items, secondary, primaryText))
            }
        }
    }

    private fun copyRuleSetTag(item: RuleSetMatchModel) {
        val tagText = if (item.kind == "srs") item.name else "${item.kind}:${item.name}"
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("RuleSetTag", tagText))
        Toast.makeText(this, R.string.copy_success, Toast.LENGTH_SHORT).show()
    }

    private fun buildGroupCard(
        items: List<RuleSetMatchModel>,
        secondary: Int,
        primaryText: Int,
    ): MaterialCardView {
        val hitGreen = Color.parseColor("#10B981")
        return MaterialCardView(this).apply {
            radius = dp2px(18).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(getColor(R.color.md3_surface))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp2px(12) }

            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            items.forEachIndexed { idx, item ->
                if (idx > 0) {
                    col.addView(View(context).apply {
                        setBackgroundColor(Color.parseColor("#14000000"))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp2px(1),
                        ).apply { marginStart = dp2px(14); marginEnd = dp2px(14) }
                    })
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
                    setOnClickListener {
                        if (tapAction == "copy") copyRuleSetTag(item) else showSampleDialog(item)
                    }
                    setOnLongClickListener {
                        copyRuleSetTag(item)
                        true
                    }
                }
                val infoCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp2px(8)
                    }
                }
                infoCol.addView(TextView(context).apply {
                    text = item.name
                    textSize = 14.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(primaryText)
                })
                val subParts = mutableListOf<String>()
                if (item.file.isNotBlank()) subParts.add(item.file)
                if (item.count > 0) subParts.add(getString(R.string.toolbox_ruleset_entry_count, item.count))
                if (item.via.isNotBlank()) subParts.add("${getString(R.string.toolbox_ruleset_matched_via)}: ${item.via}")
                if (subParts.isNotEmpty()) {
                    infoCol.addView(TextView(context).apply {
                        text = subParts.joinToString(" · ")
                        textSize = 12f
                        setTextColor(secondary)
                        setPadding(0, dp2px(3), 0, 0)
                    })
                }
                row.addView(infoCol)

                if (item.referenced) {
                    row.addView(TextView(context).apply {
                        text = getString(R.string.toolbox_ruleset_referenced_badge)
                        textSize = 11f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(hitGreen)
                        background = ToolboxUiHelper.makePillDrawable(ColorUtils.setAlphaComponent(hitGreen, 24), dp2px(10).toFloat())
                        setPadding(dp2px(8), dp2px(3), dp2px(8), dp2px(3))
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { marginEnd = dp2px(6) }
                    })
                }
                row.addView(ImageView(context).apply {
                    setImageResource(R.drawable.ic_chevron_right_24)
                    imageTintList = ColorStateList.valueOf(secondary)
                    layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
                })
                col.addView(row)
            }
            addView(col)
        }
    }

    private fun showSettingsSheet() {
        val sheet = BottomSheetDialog(this)
        val primary = getColorAttr(com.google.android.material.R.attr.colorPrimary)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val surface = getColor(R.color.md3_surface)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.md3_background))
            setPadding(dp2px(16), dp2px(14), dp2px(16), dp2px(22))
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_settings_title)
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(dp2px(4), dp2px(4), dp2px(4), dp2px(12))
        })

        // Tap action card
        val tapCard = MaterialCardView(this).apply {
            radius = dp2px(16).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp2px(10) }
        }
        val tapCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
        }
        tapCol.addView(TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_tap_action)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(0, 0, 0, dp2px(10))
        })
        val tapTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = ToolboxUiHelper.makeSegmentedTrackDrawable(this@RuleSetLookupActivity)
            setPadding(dp2px(3), dp2px(3), dp2px(3), dp2px(3))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp2px(38))
        }
        val tabView = TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_tap_view)
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        val tabCopy = TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_tap_copy)
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        val tapTabs = listOf(tabView, tabCopy)
        fun updateTapUi(mode: String) {
            tapAction = mode
            runCatching { DataStore.profileCacheStore.putString(PREF_TAP_ACTION, mode) }
            ToolboxUiHelper.styleSegmentedGroup(tapTabs, if (mode == "copy") 1 else 0, this)
        }
        tabView.setOnClickListener { updateTapUi("view") }
        tabCopy.setOnClickListener { updateTapUi("copy") }
        updateTapUi(tapAction)
        tapTrack.addView(tabView)
        tapTrack.addView(tabCopy)
        tapCol.addView(tapTrack)
        tapCard.addView(tapCol)
        root.addView(tapCard)

        // Resolve DNS switch card
        val dnsCard = MaterialCardView(this).apply {
            radius = dp2px(16).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val dnsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
        }
        val dnsLabels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp2px(12)
            }
        }
        dnsLabels.addView(TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_resolve_dns)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
        })
        dnsLabels.addView(TextView(this).apply {
            text = getString(R.string.toolbox_ruleset_resolve_dns_desc)
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dp2px(3), 0, 0)
        })
        val dnsSwitch = SwitchMaterial(this).apply {
            isChecked = resolveDns
            setOnCheckedChangeListener { _, checked ->
                resolveDns = checked
                runCatching { DataStore.profileCacheStore.putString(PREF_RESOLVE_DNS, if (checked) "1" else "0") }
            }
        }
        dnsRow.addView(dnsLabels)
        dnsRow.addView(dnsSwitch)
        dnsCard.addView(dnsRow)
        root.addView(dnsCard)

        // Keep reference clean for primary tint consistency
        primary.let { }

        sheet.setContentView(root)
        sheet.show()
    }

    private fun showSampleDialog(item: RuleSetMatchModel) {
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { Libcore.inspectRuleSetSampleJSON(item.kind, item.name, 40) }.getOrDefault("")
            }
            val parsed = ToolboxModels.parseRuleSetSampleResult(raw)
            val body = if (parsed != null && parsed.samples.isNotEmpty()) {
                parsed.samples.joinToString("\n")
            } else {
                parsed?.error?.ifBlank { getString(R.string.toolbox_ruleset_no_matches) } ?: getString(R.string.toolbox_ruleset_no_matches)
            }
            MaterialAlertDialogBuilder(this@RuleSetLookupActivity)
                .setTitle("${item.kind.uppercase()} · ${item.name} (${parsed?.total ?: item.count})")
                .setMessage(body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }
}
