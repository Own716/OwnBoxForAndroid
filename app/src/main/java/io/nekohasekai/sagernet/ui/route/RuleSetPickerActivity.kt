package io.nekohasekai.sagernet.ui.route

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.nekohasekai.sagernet.widget.SmoothFastScrollRecyclerView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.databinding.LayoutRuleSetItemBinding
import io.nekohasekai.sagernet.databinding.LayoutRuleSetPickerBinding
import io.nekohasekai.sagernet.ktx.crossFadeFrom
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.route.RuleSetCatalog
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
        private const val STATE_SELECTED = "selected"
        private const val STATE_TAB = "currentTab"

        const val TAB_ALL = 0
        const val TAB_CUSTOM = 1
        const val TAB_SELECTED = 2
    }

    class Contract : ActivityResultContract<List<String>, List<String>?>() {
        override fun createIntent(context: Context, input: List<String>) =
            Intent(context, RuleSetPickerActivity::class.java).putStringArrayListExtra(EXTRA_RULE_SETS, ArrayList(input))

        override fun parseResult(resultCode: Int, intent: Intent?): List<String>? =
            if (resultCode == RESULT_OK) intent?.getStringArrayListExtra(EXTRA_RULE_SETS) else null
    }

    private enum class Kind { KNOWN, URL, LOCAL, CUSTOM_DB, UNKNOWN }

    private class Row(val entry: String, val source: String, val kind: Kind, val file: File? = null)

    private lateinit var binding: LayoutRuleSetPickerBinding
    private val selected = LinkedHashSet<String>()
    private lateinit var catalog: RuleSetCatalog
    private var searchJob: Job? = null
    private val cacheDirSrs by lazy { File(getExternalFilesDir(null) ?: filesDir, "srs") }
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

    private fun getCustomRows(selected: Set<String>): List<Row> {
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

        // 3. URLs and custom rule sets from DataStore or selected
        val allCustom = (DataStore.customRuleSets + selected.filter { it.startsWith("local:") || RuleSets.isUrl(it) }).distinct()
        for (item in allCustom) {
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
        if (!::catalog.isInitialized) return
        searchJob?.cancel()
        val query = binding.search.text?.toString()?.trim().orEmpty()
        val tab = currentTab
        val selection = selected.toSet()
        val source = catalog
        searchJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { searchRows(source, tab, query, selection) }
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

    private fun searchRows(catalog: RuleSetCatalog, tab: Int, query: String, selected: Set<String>): List<Row> {
        val matches = when (tab) {
            TAB_CUSTOM -> getCustomRows(selected).filter { it.entry.contains(query, true) }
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
            matches.partition { isEntrySelected(it.entry, selected) }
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

    private fun isEntrySelected(entry: String, selected: Set<String> = this.selected): Boolean =
        entry in selected || entry.replaceFirst('-', ':') in selected

    private fun toggleSelection(entry: String) {
        val colonVariant = entry.replaceFirst('-', ':')
        val removed = selected.remove(entry) or selected.remove(colonVariant)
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
            val text = io.nekohasekai.sagernet.SagerNet.clipboard.primaryClip
                ?.getItemAt(0)?.text?.toString().orEmpty().trim()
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

            binding.root.setOnLongClickListener {
                val targetFile = row.file
                if ((row.kind == Kind.LOCAL || row.kind == Kind.CUSTOM_DB) && targetFile != null && targetFile.isFile) {
                    MaterialAlertDialogBuilder(this@RuleSetPickerActivity)
                        .setTitle(R.string.delete)
                        .setMessage(getString(R.string.rule_set_delete_confirm))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            targetFile.delete()
                            selected.remove(row.entry)
                            selected.remove(targetFile.name)
                            val set = DataStore.customRuleSets.toMutableSet()
                            set.remove(targetFile.name)
                            set.remove(row.entry)
                            DataStore.customRuleSets = set
                            updateSubtitle()
                            rebuild()
                            Toast.makeText(this@RuleSetPickerActivity, getString(R.string.rule_set_deleted, targetFile.name), Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                } else if (row.kind == Kind.URL) {
                    val displayName = RuleSets.shortName(row.entry)
                    MaterialAlertDialogBuilder(this@RuleSetPickerActivity)
                        .setTitle(R.string.delete)
                        .setMessage(getString(R.string.rule_set_delete_url_confirm, displayName))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            selected.remove(row.entry)
                            val set = DataStore.customRuleSets.toMutableSet()
                            set.remove(row.entry)
                            DataStore.customRuleSets = set
                            updateSubtitle()
                            rebuild()
                            Toast.makeText(this@RuleSetPickerActivity, getString(R.string.rule_set_deleted, displayName), Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                } else {
                    false
                }
            }
        }

        fun bind(row: Row) {
            this.row = row
            binding.name.text = when {
                row.kind == Kind.URL -> RuleSets.shortName(row.entry)
                row.entry.startsWith("local:") -> row.entry.removePrefix("local:")
                else -> row.entry
            }

            cancelLookup()
            val source = when (row.kind) {
                Kind.KNOWN -> row.source
                Kind.URL -> getString(R.string.rule_set_url_source, row.source)
                Kind.LOCAL -> getString(R.string.rule_set_local_source)
                Kind.CUSTOM_DB -> getString(R.string.rule_set_custom_db_source)
                Kind.UNKNOWN -> getString(R.string.rule_set_unknown)
            }
            binding.source.text = source
            if (row.kind == Kind.KNOWN || row.kind == Kind.URL) {
                lookup = lifecycleScope.launch {
                    val size = withContext(Dispatchers.IO) {
                        val url = catalog.urlOf(row.entry) ?: RuleSets.cleanUrl(row.entry)
                        val tag = RuleSets.tagFor(row.entry)
                        val file = File(libcore.Libcore.remoteRulePath(tag, url))
                        if (file.isFile) file.takeIf { it.lastModified() > 0 }?.length()
                        else RuleSets.findCachedSrsFile(cacheDirSrs, row.entry)?.length()
                    }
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
