package io.nekohasekai.sagernet.ui.route

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.widget.SmoothFastScrollRecyclerView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutRuleSetItemBinding
import io.nekohasekai.sagernet.databinding.LayoutRuleSetPickerBinding
import io.nekohasekai.sagernet.ktx.crossFadeFrom
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.route.RuleSetCatalog
import io.nekohasekai.sagernet.route.RuleSetReferences
import io.nekohasekai.sagernet.route.RuleSets
import io.nekohasekai.sagernet.ui.ThemedActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Searchable multi-select rule-set picker over `srslist.h` (~2300+ remote rule-sets)
 * plus custom `.srs` URLs, local imported rule-sets, and remote auto-update interval settings.
 */
class RuleSetPickerActivity : ThemedActivity() {

    companion object {
        const val EXTRA_RULE_SETS = "ruleSets"
        const val EXTRA_EDITING_RULE_ID = "editingRuleId"
        private const val STATE_SELECTED = "selected"
        private const val STATE_TAB = "currentTab"

        const val TAB_ALL = 0
        const val TAB_CUSTOM = 1
        const val TAB_SELECTED = 2
    }

    data class Request(val selected: List<String>, val editingRuleId: Long = 0L)

    class Contract : ActivityResultContract<Request, List<String>?>() {
        override fun createIntent(context: Context, input: Request) =
            Intent(context, RuleSetPickerActivity::class.java)
                .putStringArrayListExtra(EXTRA_RULE_SETS, ArrayList(input.selected))
                .putExtra(EXTRA_EDITING_RULE_ID, input.editingRuleId)

        override fun parseResult(resultCode: Int, intent: Intent?): List<String>? =
            if (resultCode == RESULT_OK) intent?.getStringArrayListExtra(EXTRA_RULE_SETS) else null
    }

    private enum class Kind { KNOWN, URL, LOCAL, CUSTOM_DB, UNKNOWN }

    private class Row(val entry: String, val source: String, val kind: Kind, val file: File? = null)

    private lateinit var binding: LayoutRuleSetPickerBinding
    private val selected = LinkedHashSet<String>()
    private var editingRuleId = 0L
    private lateinit var catalog: RuleSetCatalog
    private lateinit var references: RuleSetReferences
    private var searchJob: Job? = null
    private var rows = emptyList<Row>()
    private val adapter = RowAdapter()
    private var currentTab = TAB_ALL

    private val importRuleSetLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val fileName = try {
                withContext(Dispatchers.IO) {
                    val name = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
                    } ?: "ruleset_${System.currentTimeMillis()}.srs"
                    val dir = File(getExternalFilesDir("rulesets") ?: filesDir, "rulesets").apply { mkdirs() }
                    val dest = File(dir, File(name).name)
                    checkNotNull(contentResolver.openInputStream(uri)).use { input ->
                        dest.outputStream().use { input.copyTo(it) }
                    }
                    dest.name
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MaterialAlertDialogBuilder(this@RuleSetPickerActivity)
                    .setTitle(R.string.error_title)
                    .setMessage(e.message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            DataStore.customRuleSets = DataStore.customRuleSets + fileName
            selected.add("local:$fileName")
            updateSubtitle()
            showCustomRows()
            Toast.makeText(this@RuleSetPickerActivity, getString(R.string.rule_set_import_success, fileName), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCustomRows() {
        if (currentTab == TAB_CUSTOM) rebuild()
        else binding.ruleSetTabs.getTabAt(TAB_CUSTOM)?.select()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutRuleSetPickerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setTitle(R.string.rule_set_picker_title)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.baseline_arrow_back_24)
        }

        editingRuleId = intent.getLongExtra(EXTRA_EDITING_RULE_ID, 0L)
        val initial = savedInstanceState?.getStringArrayList(STATE_SELECTED)
            ?: intent.getStringArrayListExtra(EXTRA_RULE_SETS).orEmpty()
        initial.map { it.trim() }.filterTo(selected) { it.isNotEmpty() }
        updateSubtitle()

        binding.list.layoutManager = LinearLayoutManager(this, RecyclerView.VERTICAL, false)
        binding.list.adapter = adapter
        ViewCompat.setOnApplyWindowInsetsListener(binding.list) { view, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.updatePadding(bottom = navBars.bottom + dp2px(16))
            insets
        }
        binding.search.addTextChangedListener { rebuild() }
        onBackPressedDispatcher.addCallback(this) { finishWithResult() }

        binding.ruleSetTabs.addTab(binding.ruleSetTabs.newTab().setText(R.string.rule_set_tab_all))
        binding.ruleSetTabs.addTab(binding.ruleSetTabs.newTab().setText(R.string.rule_set_tab_custom))
        binding.ruleSetTabs.addTab(binding.ruleSetTabs.newTab().setText(R.string.rule_set_tab_selected))

        binding.ruleSetTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentTab = tab?.position ?: TAB_ALL
                rebuild()
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        val restoredTab = savedInstanceState?.getInt(STATE_TAB, -1) ?: -1
        currentTab = when {
            restoredTab in TAB_ALL..TAB_SELECTED -> restoredTab
            selected.isNotEmpty() -> TAB_SELECTED
            else -> TAB_ALL
        }
        if (currentTab != TAB_ALL) {
            binding.ruleSetTabs.getTabAt(currentTab)?.select()
        }

        lifecycleScope.launch {
            references = readReferences() ?: RuleSetReferences(emptyList(), emptyList())
            catalog = withContext(Dispatchers.IO) { RuleSetCatalog.current() }
            rebuild()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_SELECTED, ArrayList(selected))
        outState.putInt(STATE_TAB, currentTab)
    }

    private fun updateSubtitle() {
        val countText = getString(R.string.picker_selected, selected.size)
        val interval = RuleSets.normalizeUpdateInterval(DataStore.rulesUpdateInterval)
        supportActionBar?.subtitle = if (interval != null) {
            "$countText · ${RuleSets.formatUpdateInterval(this, interval)}"
        } else {
            countText
        }
    }

    private suspend fun readReferences(): RuleSetReferences? = try {
        withContext(Dispatchers.IO) {
            RuleSetReferences(SagerDatabase.rulesDao.allRules(), RuleSetCatalog.localRuleSetDirs(this@RuleSetPickerActivity))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Toast.makeText(this, R.string.rule_set_check_failed, Toast.LENGTH_LONG).show()
        null
    }

    private fun referenceLabel(row: Row): String {
        if (row.kind != Kind.URL && row.kind != Kind.LOCAL && row.kind != Kind.CUSTOM_DB) return ""
        val count = references.routes(row.entry).size
        return if (count == 0) getString(R.string.rule_set_unreferenced)
        else resources.getQuantityString(R.plurals.rule_set_reference_count, count, count)
    }

    private fun getCustomRows(selected: Set<String>, saved: RuleSetReferences): List<Row> {
        val result = mutableListOf<Row>()
        val seenEntries = mutableSetOf<String>()

        // 1. Local files in rulesets/ directory
        val rulesDir = File(getExternalFilesDir("rulesets") ?: filesDir, "rulesets")
        rulesDir.listFiles()?.forEach { file ->
            if (file.isFile) {
                val entry = "local:${file.name}"
                seenEntries.add(entry)
                seenEntries.add(file.name)
                result.add(Row(entry, getString(R.string.rule_set_local_source), Kind.LOCAL, file))
            }
        }

        // 2. Custom db files in app storage (e.g. geoip-lite.db, geosite-lite.db)
        val extFilesDir = getExternalFilesDir(null) ?: filesDir
        extFilesDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".db") && file.name !in setOf("geoip.db", "geosite.db")) {
                val entry = "local:${file.name}"
                if (entry !in seenEntries) {
                    seenEntries.add(entry)
                    seenEntries.add(file.name)
                    result.add(Row(entry, getString(R.string.rule_set_custom_db_source), Kind.CUSTOM_DB, file))
                }
            }
        }

        // Keep the combined view separate from both the library and the draft.
        for (item in saved.entries(DataStore.customRuleSets, selected)) {
            if (item !in seenEntries) {
                seenEntries.add(item)
                if (RuleSets.isUrl(item)) {
                    result.add(Row(item, RuleSets.source(item), Kind.URL))
                } else if (item.startsWith("local:")) {
                    result.add(localRow(item))
                }
            }
        }

        return result
    }

    @Suppress("NotifyDataSetChanged")
    private fun rebuild() {
        if (!::catalog.isInitialized || !::references.isInitialized) return
        searchJob?.cancel()
        val query = binding.search.text?.toString()?.trim().orEmpty()
        val tab = currentTab
        val selection = selected.toSet()
        val source = catalog
        val saved = references
        searchJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { searchRows(source, tab, query, selection, saved) }
            if (selection != selected) {
                rebuild()
                return@launch
            }
            rows = result
            binding.catalogEmpty.setText(when {
                query.isNotEmpty() -> R.string.ui_no_set_match
                tab == TAB_CUSTOM -> R.string.ui_no_set_import
                tab == TAB_SELECTED -> R.string.ui_no_set_select
                else -> R.string.rule_set_catalog_empty
            })
            binding.catalogEmpty.isVisible = rows.isEmpty()
            adapter.notifyDataSetChanged()
            if (!binding.list.isVisible) binding.list.crossFadeFrom(binding.loading)
        }
    }

    private fun searchRows(catalog: RuleSetCatalog, tab: Int, query: String, selected: Set<String>, saved: RuleSetReferences): List<Row> {
        val matches = when (tab) {
            TAB_CUSTOM -> getCustomRows(selected, saved).filter { it.entry.contains(query, true) }
            TAB_SELECTED -> return selected.map { entry ->
                val url = catalog.urlOf(entry)
                when {
                    entry.startsWith("local:") -> localRow(entry)
                    url != null -> Row(entry.replace(':', '-'), RuleSets.source(url), Kind.KNOWN)
                    RuleSets.isUrl(entry) -> Row(entry, RuleSets.source(entry), Kind.URL)
                    else -> Row(entry, "", Kind.UNKNOWN)
                }
            }.filter { it.entry.contains(query, true) }
            else -> catalog.search(query, Int.MAX_VALUE).map { (name, url) -> Row(name, RuleSets.source(url), Kind.KNOWN) }
        }
        val (picked, rest) = if (tab == TAB_CUSTOM) {
            val keys = selected.mapTo(hashSetOf(), saved::key)
            matches.partition { it.entry in keys }
        } else {
            val normalized = selected.mapTo(HashSet()) { if (catalog.urlOf(it) != null) it.replace(':', '-') else it }
            matches.partition { it.entry in normalized }
        }
        return picked + rest
    }

    private fun localRow(entry: String): Row {
        val db = entry.endsWith(".db", ignoreCase = true)
        val source = getString(if (db) R.string.rule_set_custom_db_source else R.string.rule_set_local_source)
        return Row(entry, source, if (db) Kind.CUSTOM_DB else Kind.LOCAL, RuleSetCatalog.findLocalRuleSetFile(entry, this))
    }

    private fun isEntrySelected(entry: String, selected: Set<String> = this.selected): Boolean {
        if (entry in selected) return true
        if (entry.startsWith("local:")) return selected.any { references.key(it) == references.key(entry) }
        if (RuleSets.isUrl(entry)) return false
        return entry.replaceFirst('-', ':') in selected
    }

    private fun toggleSelection(entry: String) {
        val removed = if (entry.startsWith("local:")) {
            selected.removeAll { references.key(it) == references.key(entry) }
        } else if (RuleSets.isUrl(entry)) {
            selected.remove(entry)
        } else {
            selected.remove(entry) or selected.remove(entry.replaceFirst('-', ':'))
        }
        if (!removed) {
            selected.add(entry)
        }
    }

    private fun finishWithResult() {
        setResult(RESULT_OK, Intent().putStringArrayListExtra(EXTRA_RULE_SETS, ArrayList(selected)))
        finish()
    }

    override fun onSupportNavigateUp(): Boolean {
        finishWithResult()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.rule_set_picker_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_import_file -> {
                importRuleSetLauncher.launch(arrayOf("*/*"))
                return true
            }

            R.id.action_add_url -> {
                addUrl()
                return true
            }

            R.id.action_auto_update_interval -> {
                RuleSetAutoUpdateDialog.show(this) {
                    updateSubtitle()
                }
                return true
            }

            R.id.action_refresh_catalog -> {
                refreshCatalog()
                return true
            }

            R.id.action_clear_selections -> {
                selected.clear()
                updateSubtitle()
                rebuild()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun addUrl() {
        val layout = TextInputLayout(this).apply {
            hint = getString(R.string.rule_set_add_url_hint)
        }
        val input = TextInputEditText(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            minLines = 2
            maxLines = 8
            addTextChangedListener { layout.error = null }
        }
        layout.addView(input)
        val container = FrameLayout(this).apply {
            setPadding(dp2px(20), dp2px(12), dp2px(20), 0)
            addView(layout)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rule_set_add_url)
            .setMessage(R.string.rule_set_add_url_batch_hint)
            .setView(container)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.action_paste, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val text = SagerNet.getClipboardText().trim()
            if (text.isNotEmpty()) {
                input.setText(text)
                input.setSelection(text.length)
                layout.error = null
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val validUrls = RuleSets.entries(input.text.toString()).distinct()
            if (validUrls.isEmpty() || validUrls.any { !RuleSets.isRemoteLink(it) }) {
                layout.error = getString(R.string.rule_set_add_url_invalid)
                return@setOnClickListener
            }
            val customSet = DataStore.customRuleSets.toMutableSet()
            validUrls.forEach { u ->
                selected.add(u)
                customSet.add(u)
            }
            DataStore.customRuleSets = customSet

            updateSubtitle()
            showCustomRows()
            binding.list.scrollToPosition(0)
            Toast.makeText(this, getString(R.string.rule_set_added_count, validUrls.size), Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
    }

    private fun refreshCatalog() {
        Toast.makeText(this, R.string.rule_set_refreshing_catalog, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val error = withContext(Dispatchers.IO) {
                RuleSetCatalog.refreshCatalog()
            }
            catalog = withContext(Dispatchers.IO) { RuleSetCatalog.current() }
            rebuild()
            if (error == null) {
                Toast.makeText(
                    this@RuleSetPickerActivity,
                    getString(R.string.rule_set_refresh_catalog_done, catalog.size),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this@RuleSetPickerActivity,
                    getString(R.string.rule_set_refresh_catalog_failed, error),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showCustomDbDialog(row: Row) {
        val fileName = row.entry.removePrefix("local:")
        MaterialAlertDialogBuilder(this)
            .setTitle(fileName)
            .setMessage(getString(R.string.rule_set_custom_db_dialog_msg, fileName))
            .setPositiveButton(R.string.rule_set_custom_db_search_built_in) { _, _ ->
                currentTab = TAB_ALL
                binding.ruleSetTabs.getTabAt(TAB_ALL)?.select()
                binding.search.requestFocus()
            }
            .setNeutralButton(if (isEntrySelected(row.entry)) R.string.rule_set_deselect else R.string.rule_set_select_anyway) { _, _ ->
                toggleSelection(row.entry)
                adapter.notifyDataSetChanged()
                updateSubtitle()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        if (SagerNet.trySetPrimaryClip(text)) {
            Toast.makeText(this, R.string.rule_set_copied, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, R.string.error_title, Toast.LENGTH_SHORT).show()
        }
    }

    private fun resolveCacheSize(entry: String): Long? {
        val url = catalog.urlOf(entry) ?: RuleSets.cleanUrl(entry)
        val tag = RuleSets.tagFor(entry)
        val file = File(libcore.Libcore.remoteRulePath(tag, url))
        // Report disk use across policy variants. Never promote a legacy
        // cache to active status merely because it has the same display tag.
        val prefix = file.nameWithoutExtension + "--"
        val bytes = file.parentFile?.listFiles()?.asSequence()?.filter {
            it.name.startsWith(prefix) && it.extension == file.extension &&
                it.isFile && it.lastModified() > 0L
        }?.sumOf { it.length() } ?: 0L
        return bytes.takeIf { it > 0 }
    }

    private fun showRowActions(row: Row) {
        val sheet = BottomSheetDialog(this)
        val textPrimary = getColorAttr(android.R.attr.textColorPrimary)
        val textSecondary = getColorAttr(android.R.attr.textColorSecondary)
        val dangerColor = ContextCompat.getColor(this, R.color.color_route_block)
        val surface = ContextCompat.getColor(this, R.color.md3_surface)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val topRadius = dp2px(24).toFloat()
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@RuleSetPickerActivity, R.color.md3_background))
                cornerRadii = floatArrayOf(topRadius, topRadius, topRadius, topRadius, 0f, 0f, 0f, 0f)
            }
            setPadding(dp2px(16), dp2px(10), dp2px(16), dp2px(22))
        }
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.updatePadding(bottom = navBars.bottom + dp2px(22))
            insets
        }

        // Subtle drag handle
        root.addView(View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp2px(2).toFloat()
                setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(textSecondary, 90))
            }
            layoutParams = LinearLayout.LayoutParams(dp2px(32), dp2px(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp2px(12)
            }
        })

        val displayTitle = when {
            row.kind == Kind.URL -> RuleSets.shortName(row.entry)
            row.entry.startsWith("local:") -> row.entry.removePrefix("local:")
            else -> row.entry
        }
        root.addView(TextView(this).apply {
            text = displayTitle
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding(dp2px(4), 0, dp2px(4), dp2px(10))
        })

        // Detail card with selectable full URL / path and cache status
        val detailCard = MaterialCardView(this).apply {
            radius = dp2px(16).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp2px(12) }
        }
        val detailCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(14), dp2px(12), dp2px(14), dp2px(12))
        }
        val primaryDetail = when (row.kind) {
            Kind.URL -> row.entry
            Kind.LOCAL, Kind.CUSTOM_DB -> row.file?.absolutePath ?: row.entry
            Kind.KNOWN -> catalog.urlOf(row.entry) ?: row.entry
            Kind.UNKNOWN -> row.entry
        }
        detailCol.addView(TextView(this).apply {
            text = primaryDetail
            textSize = 13f
            setTextColor(textPrimary)
            setTextIsSelectable(true)
            setLineSpacing(dp2px(2).toFloat(), 1f)
        })
        val statusTextView = TextView(this).apply {
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dp2px(6), 0, 0)
            text = when (row.kind) {
                Kind.KNOWN -> row.source
                Kind.URL -> getString(R.string.rule_set_url_source, row.source)
                Kind.LOCAL -> {
                    val f = row.file
                    if (f != null && f.isFile) {
                        getString(R.string.rule_set_local_source) + " · " + android.text.format.Formatter.formatFileSize(this@RuleSetPickerActivity, f.length())
                    } else getString(R.string.rule_set_local_source)
                }
                Kind.CUSTOM_DB -> {
                    val f = row.file
                    if (f != null && f.isFile) {
                        getString(R.string.rule_set_custom_db_source) + " · " + android.text.format.Formatter.formatFileSize(this@RuleSetPickerActivity, f.length())
                    } else getString(R.string.rule_set_custom_db_source)
                }
                Kind.UNKNOWN -> getString(R.string.rule_set_unknown)
            }
        }
        val reference = referenceLabel(row)
        if (reference.isNotEmpty()) statusTextView.append(" · $reference")
        detailCol.addView(statusTextView)
        detailCard.addView(detailCol)
        root.addView(detailCard)

        var cacheJob: Job? = null
        if (row.kind == Kind.KNOWN || row.kind == Kind.URL) {
            val baseStatus = statusTextView.text.toString()
            cacheJob = lifecycleScope.launch {
                val size = withContext(Dispatchers.IO) { resolveCacheSize(row.entry) }
                if (!sheet.isShowing) return@launch
                if (size != null) {
                    val label = " · " + android.text.format.Formatter.formatFileSize(this@RuleSetPickerActivity, size)
                    statusTextView.text = "$baseStatus ${getString(R.string.msg_cached, label)}"
                } else if (row.kind == Kind.URL) {
                    statusTextView.text = "$baseStatus ${getString(R.string.msg_uncached)}"
                }
            }
        }
        sheet.setOnDismissListener { cacheJob?.cancel() }

        // Action list card
        val actionsCard = MaterialCardView(this).apply {
            radius = dp2px(16).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(surface)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val actionsCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun addAction(iconRes: Int, labelRes: Int, tint: Int = textPrimary, onClick: () -> Unit) {
            if (actionsCol.childCount > 0) {
                actionsCol.addView(View(this).apply {
                    setBackgroundColor(androidx.core.graphics.ColorUtils.setAlphaComponent(textSecondary, 32))
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1).apply {
                        marginStart = dp2px(52)
                    }
                })
            }
            val rowView = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp2px(52)
                setPadding(dp2px(16), dp2px(12), dp2px(16), dp2px(12))
                val outValue = android.util.TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                setBackgroundResource(outValue.resourceId)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    sheet.dismiss()
                    onClick()
                }
            }
            rowView.addView(AppCompatImageView(this).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(tint)
                layoutParams = LinearLayout.LayoutParams(dp2px(22), dp2px(22)).apply {
                    marginEnd = dp2px(14)
                }
            })
            rowView.addView(TextView(this).apply {
                text = getString(labelRes)
                textSize = 15f
                setTextColor(tint)
            })
            actionsCol.addView(rowView)
        }

        when (row.kind) {
            Kind.URL -> {
                addAction(R.drawable.ic_content_copy, R.string.rule_set_copy_url) {
                    copyToClipboard(row.entry)
                }
                addAction(R.drawable.solar_pen_new_square_linear, R.string.rule_set_edit_url) {
                    editUrl(row)
                }
                addAction(R.drawable.ic_baseline_delete_24, R.string.delete, dangerColor) {
                    checkReferences(row) { confirmDeleteUrl(row) }
                }
            }
            Kind.LOCAL, Kind.CUSTOM_DB -> {
                addAction(R.drawable.ic_content_copy, R.string.rule_set_copy_name) {
                    copyToClipboard(row.entry.removePrefix("local:"))
                }
                val targetFile = row.file
                if (targetFile != null && targetFile.isFile && row.entry == "local:${targetFile.name}") {
                    addAction(R.drawable.ic_baseline_delete_24, R.string.delete, dangerColor) {
                        checkReferences(row) { confirmDeleteLocal(row, targetFile) }
                    }
                }
            }
            Kind.KNOWN -> {
                addAction(R.drawable.ic_content_copy, R.string.rule_set_copy_name) {
                    copyToClipboard(row.entry)
                }
                val sourceUrl = catalog.urlOf(row.entry)
                if (!sourceUrl.isNullOrBlank()) {
                    addAction(R.drawable.ic_baseline_link_24, R.string.rule_set_copy_source_url) {
                        copyToClipboard(sourceUrl)
                    }
                }
            }
            Kind.UNKNOWN -> {
                addAction(R.drawable.ic_content_copy, R.string.rule_set_copy_name) {
                    copyToClipboard(row.entry)
                }
                if (row.entry in selected) {
                    addAction(R.drawable.ic_baseline_delete_24, R.string.delete, dangerColor) {
                        selected.remove(row.entry)
                        updateSubtitle()
                        rebuild()
                        Toast.makeText(this, getString(R.string.rule_set_deleted, row.entry), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        actionsCard.addView(actionsCol)
        root.addView(actionsCard)
        sheet.setContentView(root)
        sheet.show()
    }

    private fun editUrl(row: Row) {
        val oldUrl = row.entry
        lifecycleScope.launch {
            val otherCount = withContext(Dispatchers.IO) {
                SagerDatabase.rulesDao.allRules().count {
                    it.id != editingRuleId && RuleSets.containsEntry(it.ruleset, oldUrl)
                }
            }
            if (isFinishing || isDestroyed) return@launch

            val layout = TextInputLayout(this@RuleSetPickerActivity).apply {
                hint = getString(R.string.rule_set_add_url_hint)
                endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            }
            val input = TextInputEditText(layout.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                isSingleLine = false
                minLines = 2
                maxLines = 6
                setText(oldUrl)
                setSelection(oldUrl.length)
                addTextChangedListener { layout.error = null }
            }
            layout.addView(input)

            val container = LinearLayout(this@RuleSetPickerActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp2px(20), dp2px(16), dp2px(20), 0)
                addView(layout)
            }
            val syncCheckBox = if (otherCount > 0) {
                MaterialCheckBox(this@RuleSetPickerActivity).apply {
                    isChecked = true
                    text = getString(R.string.rule_set_edit_sync_other_rules, otherCount)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp2px(12) }
                }.also { container.addView(it) }
            } else {
                null
            }

            val dialog = MaterialAlertDialogBuilder(this@RuleSetPickerActivity)
                .setTitle(R.string.rule_set_edit_url)
                .setView(container)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.action_paste, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show()

            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                val text = SagerNet.getClipboardText().trim()
                if (text.isNotEmpty()) {
                    input.setText(text)
                    input.setSelection(text.length)
                    layout.error = null
                }
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newUrl = RuleSets.parseSingleRemoteLink(input.text?.toString().orEmpty())
                if (newUrl == null) {
                    layout.error = getString(R.string.rule_set_edit_url_invalid)
                    return@setOnClickListener
                }
                if (newUrl == oldUrl) {
                    dialog.dismiss()
                    return@setOnClickListener
                }
                if (newUrl in DataStore.customRuleSets || newUrl in selected) {
                    layout.error = getString(R.string.rule_set_url_exists)
                    return@setOnClickListener
                }

                val syncOther = syncCheckBox?.isChecked == true && otherCount > 0
                val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                val negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                positive.isEnabled = false
                negative.isEnabled = false

                lifecycleScope.launch {
                    try {
                        val customSet = DataStore.customRuleSets.toMutableSet()
                        customSet.remove(oldUrl)
                        customSet.add(newUrl)
                        DataStore.customRuleSets = customSet

                        if (oldUrl in selected) {
                            val replaced = RuleSets.replaceEntry(selected.toList(), oldUrl, newUrl)
                            selected.clear()
                            selected.addAll(replaced)
                        }

                        if (syncOther) {
                            withContext(Dispatchers.IO) {
                                var changed = false
                                for (rule in SagerDatabase.rulesDao.allRules()) {
                                    if (rule.id == editingRuleId) continue
                                    val updatedRuleset = RuleSets.replaceInRulesetText(rule.ruleset, oldUrl, newUrl) ?: continue
                                    rule.ruleset = updatedRuleset
                                    ProfileManager.updateRule(rule)
                                    changed = true
                                }
                                if (changed && DataStore.serviceState.started) {
                                    runCatching { SagerNet.reloadService() }
                                }
                            }
                        }

                        readReferences()?.let { references = it }
                        updateSubtitle()
                        rebuild()
                        Toast.makeText(this@RuleSetPickerActivity, R.string.rule_set_updated, Toast.LENGTH_SHORT).show()
                        dialog.dismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        positive.isEnabled = true
                        negative.isEnabled = true
                        layout.error = e.message ?: getString(R.string.error_title)
                    }
                }
            }
        }
    }

    // Check both before showing confirmation and at the point of removal.
    private fun checkReferences(row: Row, ifUnused: () -> Unit) {
        lifecycleScope.launch {
            val latest = readReferences() ?: return@launch
            if (isFinishing || isDestroyed) return@launch
            references = latest
            val owners = latest.routes(row.entry)
            if (owners.isEmpty()) {
                ifUnused()
                return@launch
            }
            rebuild()
            MaterialAlertDialogBuilder(this@RuleSetPickerActivity)
                .setTitle(R.string.rule_set_in_use)
                .setMessage(getString(R.string.rule_set_remove_references,
                    owners.joinToString("\n") { "• $it" }))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun confirmDeleteLocal(row: Row, targetFile: File) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.rule_set_delete_confirm))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                checkReferences(row) {
                    if (targetFile.delete()) removeUnused(row, targetFile.name)
                    else Toast.makeText(this, R.string.rule_set_delete_failed, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteUrl(row: Row) {
        val displayName = RuleSets.shortName(row.entry)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.rule_set_delete_url_confirm_detail, displayName, row.entry))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                checkReferences(row) { removeUnused(row, displayName) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removeUnused(row: Row, displayName: String) {
        val keys = if (row.kind == Kind.URL) setOf(row.entry) else setOf(row.entry, displayName)
        selected.removeAll(keys)
        DataStore.customRuleSets = DataStore.customRuleSets - keys
        updateSubtitle()
        rebuild()
        Toast.makeText(this, getString(R.string.rule_set_deleted, displayName), Toast.LENGTH_SHORT).show()
    }

    private inner class RowAdapter : RecyclerView.Adapter<RowHolder>(), SmoothFastScrollRecyclerView.SectionedAdapter {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RowHolder(LayoutRuleSetItemBinding.inflate(layoutInflater, parent, false))

        override fun onBindViewHolder(holder: RowHolder, position: Int) = holder.bind(rows[position])

        override fun onViewRecycled(holder: RowHolder) = holder.cancelLookup()

        override fun getItemCount() = rows.size

        override fun getSectionName(position: Int): String {
            if (position !in rows.indices) return "*"
            val row = rows[position]
            return if (row.kind == Kind.KNOWN) {
                row.entry.removePrefix("geoip-").removePrefix("geosite-").take(1).uppercase()
            } else {
                "*"
            }
        }
    }

    private inner class RowHolder(val binding: LayoutRuleSetItemBinding) : RecyclerView.ViewHolder(binding.root) {
        private lateinit var row: Row
        private var lookup: Job? = null
        fun cancelLookup() {
            lookup?.cancel()
            lookup = null
        }
        private val sourceColors = binding.source.textColors

        init {
            binding.root.setOnClickListener {
                if (row.kind == Kind.CUSTOM_DB) {
                    showCustomDbDialog(row)
                } else {
                    toggleSelection(row.entry)
                    binding.check.isChecked = isEntrySelected(row.entry)
                    updateSubtitle()
                }
            }

            binding.more.setOnClickListener {
                showRowActions(row)
            }

            binding.root.setOnLongClickListener {
                showRowActions(row)
                true
            }
        }

        fun bind(row: Row) {
            this.row = row
            binding.name.text = when {
                row.kind == Kind.URL -> RuleSets.shortName(row.entry)
                row.entry.startsWith("local:") -> row.entry.removePrefix("local:")
                else -> row.entry
            }

            val isUrl = row.kind == Kind.URL
            binding.url.isVisible = isUrl
            binding.url.text = if (isUrl) row.entry else ""

            val showMore = row.kind != Kind.KNOWN
            binding.more.isVisible = showMore
            binding.root.setPaddingRelative(
                binding.root.paddingStart,
                binding.root.paddingTop,
                dp2px(if (showMore) 8 else 16),
                binding.root.paddingBottom,
            )

            cancelLookup()
            val description = when (row.kind) {
                Kind.KNOWN -> row.source
                Kind.URL -> getString(R.string.rule_set_url_source, row.source)
                Kind.LOCAL -> getString(R.string.rule_set_local_source)
                Kind.CUSTOM_DB -> getString(R.string.rule_set_custom_db_source)
                Kind.UNKNOWN -> getString(R.string.rule_set_unknown)
            }
            val reference = referenceLabel(row)
            val source = if (reference.isEmpty()) description else "$reference · $description"
            binding.source.text = source
            if (row.kind == Kind.KNOWN || row.kind == Kind.URL) {
                lookup = lifecycleScope.launch {
                    val size = withContext(Dispatchers.IO) { resolveCacheSize(row.entry) }
                    if (size != null) {
                        val label = " · " + android.text.format.Formatter.formatFileSize(this@RuleSetPickerActivity, size)
                        binding.source.text = source + " " + getString(R.string.msg_cached, label)
                    } else if (row.kind == Kind.URL) {
                        binding.source.text = source + " " + getString(R.string.msg_uncached)
                    }
                }
            }
            if (row.kind == Kind.UNKNOWN) {
                binding.source.setTextColor(ContextCompat.getColor(this@RuleSetPickerActivity, R.color.color_route_block))
            } else {
                binding.source.setTextColor(sourceColors)
            }
            binding.check.isChecked = isEntrySelected(row.entry)
        }
    }
}
