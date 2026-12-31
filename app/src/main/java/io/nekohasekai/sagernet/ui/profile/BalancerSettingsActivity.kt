package io.nekohasekai.sagernet.ui.profile

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatSpinner
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.StrategyGroupSnapshot
import io.nekohasekai.sagernet.bg.StrategySnapshot
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.preference.EditTextPreferenceModifiers
import io.nekohasekai.sagernet.fmt.internal.BalancerBean
import io.nekohasekai.sagernet.fmt.internal.BalancerCountries
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.fmt.internal.NodeSearchMatcher
import io.nekohasekai.sagernet.fmt.wouldCreateChainCycle
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ui.ProfileSelectActivity
import io.nekohasekai.sagernet.widget.OutboundPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration
import java.util.Locale

class BalancerSettingsActivity : ProfileSettingsActivity<BalancerBean>(R.layout.layout_balancer_settings) {

    companion object {
        private const val STATE_ADVANCED_EXPANDED = "balancer_advanced_expanded"
        private const val ORDER_TIER_BASE = 6001
    }

    private data class PreviewOverrides(
        val selectionMode: String? = null,
    )

    private lateinit var frontProxyPreference: OutboundPreference
    private lateinit var landingProxyPreference: OutboundPreference
    private val groupNameMap = HashMap<Long, String>()
    private val tiersList = ArrayList<BalancerBean.PriorityTier>()
    private val tierPrefs = ArrayList<Preference>()
    private var lastTierCounts: List<Int> = emptyList()
    private var refreshMatchSummaryFn: ((PreviewOverrides) -> Unit)? = null
    private var refreshExplicitSummaryFn: (() -> Unit)? = null
    private var refreshNodeListFn: (() -> Unit)? = null
    private var syncAutoMixedTypeFn: (() -> Unit)? = null
    private var rebuildTierPrefsFn: (() -> Unit)? = null
    private var previewSummaryJob: Job? = null
    private var advancedExpanded = false

    override fun onDestroy() {
        previewSummaryJob?.cancel()
        previewSummaryJob = null
        super.onDestroy()
    }

    private val selectedFrontId: Long
        get() = if (DataStore.balancerFrontProxyTmp == OutboundPreference.VALUE_SELECT_PROFILE.toInt())
            DataStore.balancerFrontProxy else -1L
    private val selectedLandingId: Long
        get() = if (DataStore.balancerLandingProxyTmp == OutboundPreference.VALUE_SELECT_PROFILE.toInt())
            DataStore.balancerLandingProxy else -1L

    private suspend fun selectedChainHop(id: Long): ProxyEntity? {
        val profile = ProfileManager.getProfile(id)
        val error = when {
            profile == null -> R.string.rl_missing
            wouldCreateChainCycle(DataStore.editingId, profile) -> R.string.circular_reference
            else -> return profile
        }
        onMainDispatcher {
            Toast.makeText(this@BalancerSettingsActivity, error, Toast.LENGTH_LONG).show()
        }
        return null
    }

    val selectProfileForAddFront = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profileId = it.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0) ?: 0L
            val profile = selectedChainHop(profileId) ?: return@runOnDefaultDispatcher
            DataStore.balancerFrontProxy = profile.id
            DataStore.balancerFrontProxyTmp = OutboundPreference.VALUE_SELECT_PROFILE.toInt()
            DataStore.dirty = true
            onMainDispatcher {
                if (::frontProxyPreference.isInitialized) {
                    frontProxyPreference.value = OutboundPreference.VALUE_SELECT_PROFILE
                }
                refreshMatchSummaryFn?.invoke(PreviewOverrides())
            }
        }
    }

    val selectProfileForAddLanding = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profileId = it.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0) ?: 0L
            val profile = selectedChainHop(profileId) ?: return@runOnDefaultDispatcher
            DataStore.balancerLandingProxy = profile.id
            DataStore.balancerLandingProxyTmp = OutboundPreference.VALUE_SELECT_PROFILE.toInt()
            DataStore.dirty = true
            onMainDispatcher {
                if (::landingProxyPreference.isInitialized) {
                    landingProxyPreference.value = OutboundPreference.VALUE_SELECT_PROFILE
                }
                refreshMatchSummaryFn?.invoke(PreviewOverrides())
            }
        }
    }

    override fun createEntity(): BalancerBean {
        val count = runCatching { SagerDatabase.proxyDao.getByType(ProxyEntity.TYPE_BALANCER).size }.getOrDefault(0) + 1
        return BalancerBean().apply {
            name = String.format(Locale.ROOT, "Auto-Select %02d", count)
            balancerType = BalancerBean.TYPE_MIXED
        }
    }

    val proxyList = ArrayList<ProxyEntity>()

    override fun BalancerBean.init() {
        DataStore.profileName = name
        DataStore.balancerType = balancerType
        val gids = if (targetGroupIds != null && targetGroupIds.isNotEmpty()) {
            targetGroupIds
        } else if (targetGroupId > 0L) {
            listOf(targetGroupId)
        } else {
            emptyList()
        }
        DataStore.balancerTargetGroups = gids.joinToString(",")
        DataStore.balancerTargetGroup = gids.firstOrNull() ?: 0L

        val normalizedSelectionMode = when {
            isFallbackMode() -> BalancerBean.SELECTION_FALLBACK
            isPriorityMode() -> BalancerBean.SELECTION_PRIORITY
            else -> BalancerBean.SELECTION_LATENCY
        }
        DataStore.balancerSelectionMode = normalizedSelectionMode
        DataStore.balancerStrategy = normalizedSelectionMode

        DataStore.balancerBalanceEnabled = balanceEnabled
        DataStore.balancerIncludedCountries = includedCountries.orEmpty()
        DataStore.balancerExcludedCountries = excludedCountries.orEmpty()
        DataStore.balancerBalanceMode = if (balanceMode == BalancerBean.BALANCE_PER_CONNECTION) {
            BalancerBean.BALANCE_PER_CONNECTION
        } else {
            BalancerBean.BALANCE_TIMED_ROTATION
        }
        DataStore.balancerBalanceIntervalSec = balanceIntervalSec.takeIf { it > 0 } ?: 30

        DataStore.balancerInterval = interval

        val normalizedTolerance = if (toleranceUnit == "s") {
            tolerance.coerceAtLeast(0) * 1000
        } else {
            tolerance
        }
        DataStore.balancerTolerance = normalizedTolerance
        DataStore.balancerToleranceUnit = "ms"
        DataStore.balancerInterruptOnSwitch = interruptOnSwitch
        DataStore.balancerLearnFromConnections = learnFromConnections
        DataStore.balancerSiteMemory = siteMemory
        DataStore.balancerSiteMemoryMinutes = siteMemoryMinutes
        DataStore.balancerFallbackAutoRevert = fallbackAutoRevert
        DataStore.balancerFallbackMaxFails = fallbackMaxFails.coerceIn(1, 20)

        DataStore.balancerTestUrl = testUrl ?: ""
        DataStore.balancerProbeTimeoutSec = if (probeTimeoutSec > 0) probeTimeoutSec.coerceIn(1, 15).toString() else ""
        DataStore.balancerProbeConcurrency = if (probeConcurrency > 0) probeConcurrency.coerceIn(1, 16).toString() else ""
        DataStore.balancerFrontProxy = frontProxy
        DataStore.balancerFrontProxyTmp = if (frontProxy > 0L) OutboundPreference.VALUE_SELECT_PROFILE.toInt() else 0
        DataStore.balancerLandingProxy = landingProxy
        DataStore.balancerLandingProxyTmp = if (landingProxy > 0L) OutboundPreference.VALUE_SELECT_PROFILE.toInt() else 0
        DataStore.balancerNameExclude = nameExclude ?: ""
        DataStore.balancerNameInclude = nameInclude ?: ""
        DataStore.balancerTiers = BalancerBean.tiersToJson(tiers)
        DataStore.serverProtocol = proxies.joinToString(",")
    }

    override fun BalancerBean.serialize() {
        name = DataStore.profileName
        balancerType = DataStore.balancerType
        val gids = parseGroupIds(DataStore.balancerTargetGroups)
        targetGroupIds = ArrayList(gids)
        targetGroupId = gids.firstOrNull() ?: 0L

        selectionMode = when (DataStore.balancerSelectionMode) {
            BalancerBean.SELECTION_FALLBACK -> BalancerBean.SELECTION_FALLBACK
            BalancerBean.SELECTION_PRIORITY -> BalancerBean.SELECTION_PRIORITY
            else -> BalancerBean.SELECTION_LATENCY
        }
        strategy = selectionMode

        balanceEnabled = DataStore.balancerBalanceEnabled
        includedCountries = DataStore.balancerIncludedCountries
        excludedCountries = DataStore.balancerExcludedCountries
        balanceMode = if (DataStore.balancerBalanceMode == BalancerBean.BALANCE_PER_CONNECTION) {
            BalancerBean.BALANCE_PER_CONNECTION
        } else {
            BalancerBean.BALANCE_TIMED_ROTATION
        }
        balanceIntervalSec = DataStore.balancerBalanceIntervalSec

        countryFilter = ""
        countryMatchMode = BalancerBean.COUNTRY_MATCH_SMART
        interval = DataStore.balancerInterval
        tolerance = DataStore.balancerTolerance
        toleranceUnit = "ms"
        interruptOnSwitch = DataStore.balancerInterruptOnSwitch
        learnFromConnections = DataStore.balancerLearnFromConnections
        siteMemory = DataStore.balancerSiteMemory
        siteMemoryMinutes = DataStore.balancerSiteMemoryMinutes.coerceIn(1, 1440)
        fallbackAutoRevert = DataStore.balancerFallbackAutoRevert
        fallbackMaxFails = DataStore.balancerFallbackMaxFails.coerceIn(1, 20)

        testUrl = DataStore.balancerTestUrl.trim()
        probeTimeoutSec = DataStore.balancerProbeTimeoutSec.trim().toIntOrNull()?.takeIf { it > 0 }?.coerceIn(1, 15) ?: 0
        probeConcurrency = DataStore.balancerProbeConcurrency.trim().toIntOrNull()?.takeIf { it > 0 }?.coerceIn(1, 16) ?: 0
        frontProxy = selectedFrontId
        landingProxy = selectedLandingId
        nameExclude = DataStore.balancerNameExclude
        nameInclude = DataStore.balancerNameInclude
        tiers = BalancerBean.parseTiersJson(DataStore.balancerTiers)
        proxies = proxyList.map { it.id }
        initializeDefaultValues()
    }

    override suspend fun saveAndExit() {
        // Revalidate before the base activity stops a running profile. The user may
        // have changed the member list after setting the exclusions.
        if (DataStore.balancerExcludedCountries.isNotBlank() || DataStore.balancerNameExclude.isNotBlank() ||
            (DataStore.balancerType != BalancerBean.TYPE_LIST &&
                (DataStore.balancerIncludedCountries.isNotBlank() || DataStore.balancerNameInclude.isNotBlank()))
        ) {
            val result = try {
                val draft = BalancerBean().apply { serialize() }
                BalancerMemberResolver.resolve(draft, selfId = DataStore.editingId)
            } catch (error: Exception) {
                Logs.e(error)
                onMainDispatcher {
                    Toast.makeText(this@BalancerSettingsActivity, error.readableMessage, Toast.LENGTH_LONG).show()
                }
                return
            }
            val errorMessage = when {
                result.excludeRegexInvalid || (result.includeRegexInvalid && DataStore.balancerType != BalancerBean.TYPE_LIST) ->
                    R.string.balancer_exclusions_invalid
                result.filteredByInclusion && result.members.isEmpty() && result.excludedCount == 0 -> R.string.node_filter_no_matches
                result.excludedCount > 0 && result.members.isEmpty() -> R.string.balancer_exclusions_empty
                else -> null
            }
            if (errorMessage != null) {
                onMainDispatcher {
                    Toast.makeText(this@BalancerSettingsActivity, errorMessage, Toast.LENGTH_LONG).show()
                }
                return
            }
        }
        super.saveAndExit()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ADVANCED_EXPANDED, advancedExpanded)
    }

    override fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.balancer_preferences)

        val frontPref = findPreference<OutboundPreference>("balancerFrontProxy")
        frontPref?.apply {
            frontProxyPreference = this
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            value = DataStore.balancerFrontProxyTmp.toString()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == OutboundPreference.VALUE_SELECT_PROFILE) {
                    selectProfileForAddFront.launch(
                        Intent(this@BalancerSettingsActivity, ProfileSelectActivity::class.java).apply {
                            putExtra(ProfileSelectActivity.EXTRA_EXCLUDE_IDS, longArrayOf(DataStore.editingId))
                            ProfileManager.getProfile(selectedFrontId)?.let {
                                putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                            }
                        }
                    )
                    false
                } else {
                    DataStore.balancerFrontProxy = -1L
                    DataStore.balancerFrontProxyTmp = 0
                    DataStore.dirty = true
                    runOnMainDispatcher { refreshMatchSummaryFn?.invoke(PreviewOverrides()) }
                    true
                }
            }
        }

        val landingPref = findPreference<OutboundPreference>("balancerLandingProxy")
        landingPref?.apply {
            landingProxyPreference = this
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            value = DataStore.balancerLandingProxyTmp.toString()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == OutboundPreference.VALUE_SELECT_PROFILE) {
                    selectProfileForAddLanding.launch(
                        Intent(this@BalancerSettingsActivity, ProfileSelectActivity::class.java).apply {
                            putExtra(ProfileSelectActivity.EXTRA_EXCLUDE_IDS, longArrayOf(DataStore.editingId))
                            ProfileManager.getProfile(selectedLandingId)?.let {
                                putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                            }
                        }
                    )
                    false
                } else {
                    DataStore.balancerLandingProxy = -1L
                    DataStore.balancerLandingProxyTmp = 0
                    DataStore.dirty = true
                    runOnMainDispatcher { refreshMatchSummaryFn?.invoke(PreviewOverrides()) }
                    true
                }
            }
        }

        val groupPref = findPreference<Preference>("balancerTargetGroup")
        val explicitNodesPref = findPreference<Preference>("balancerExplicitNodes")
        val localNodeListPref = findPreference<Preference>("balancerNodeList")
        val allGroups = runCatching { SagerDatabase.groupDao.allGroups() }.getOrDefault(emptyList())
        groupNameMap.clear()
        allGroups.filter { !it.ungrouped }.forEach { groupNameMap[it.id] = it.displayName() }

        fun updateGroupSummary() {
            val selectedGids = parseGroupIds(DataStore.balancerTargetGroups).toSet()
            val matchedGroups = allGroups.filter { selectedGids.contains(it.id) }
            groupPref?.summary = when {
                matchedGroups.isEmpty() -> getString(R.string.balancer_no_group_selected)
                matchedGroups.size <= 2 -> matchedGroups.joinToString(", ") { it.displayName() }
                else -> "${matchedGroups.size}: " + matchedGroups.take(2).joinToString(", ") { it.displayName() } + "..."
            }
        }
        updateGroupSummary()

        fun updateExplicitNodesSummary() {
            explicitNodesPref?.summary = if (proxyList.isEmpty()) {
                val resId = if (DataStore.balancerType == BalancerBean.TYPE_GROUP) {
                    R.string.balancer_explicit_nodes_group_hint
                } else {
                    R.string.balancer_explicit_nodes_empty
                }
                getString(resId)
            } else {
                val previewNames = proxyList.take(3).joinToString(", ") { it.displayName() }
                val suffix = if (proxyList.size > 3) "..." else ""
                getString(R.string.balancer_explicit_nodes_summary, proxyList.size, previewNames + suffix)
            }
        }
        refreshExplicitSummaryFn = { updateExplicitNodesSummary() }
        updateExplicitNodesSummary()

        groupPref?.setOnPreferenceClickListener {
            val currentSelected = parseGroupIds(DataStore.balancerTargetGroups).toMutableSet()
            if (currentSelected.isEmpty() && DataStore.balancerTargetGroup > 0L) {
                currentSelected.add(DataStore.balancerTargetGroup)
            }
            showSearchableTargetGroupDialog(allGroups, currentSelected) { newGids ->
                DataStore.balancerTargetGroups = newGids.joinToString(",")
                DataStore.balancerTargetGroup = newGids.firstOrNull() ?: 0L
                DataStore.dirty = true
                updateGroupSummary()
                refreshMatchSummaryFn?.invoke(PreviewOverrides())
            }
            true
        }

        explicitNodesPref?.setOnPreferenceClickListener {
            if (proxyList.isEmpty()) {
                launchMultiSelectNodes()
            } else {
                launchNodeListManager()
            }
            true
        }

        val nameIncludePref = findPreference<Preference>("balancerNameInclude")
        var latestPreview: BalancerMemberResolver.ResolutionResult? = null
        val exclusionsPref = findPreference<Preference>("balancerNameExclude")
        val matchSummaryPref = findPreference<Preference>("balancerMatchSummary")
        val addTierPref = findPreference<Preference>("balancerAddTier")

        tiersList.clear()
        tiersList.addAll(BalancerBean.parseTiersJson(DataStore.balancerTiers))

        fun syncTiersDataStore() {
            DataStore.balancerTiers = BalancerBean.tiersToJson(tiersList)
        }

        fun formatTierSummary(tier: BalancerBean.PriorityTier, matchedCount: Int): String {
            val groupLabel = if (tier.groupId > 0L) {
                groupNameMap[tier.groupId] ?: getString(R.string.balancer_tier_missing_group, tier.groupId)
            } else {
                ""
            }
            val filterLabel = requireContext().filterLabel(
                BalancerCountries.parse(tier.countries), tier.nameFilter.orEmpty().trim(),
            )
            return when {
                groupLabel.isNotEmpty() && filterLabel.isNotEmpty() ->
                    getString(R.string.balancer_tier_sum_both, groupLabel, filterLabel, matchedCount)
                groupLabel.isNotEmpty() ->
                    getString(R.string.balancer_tier_sum_group_only, groupLabel, matchedCount)
                filterLabel.isNotEmpty() ->
                    getString(R.string.node_include_summary, filterLabel, matchedCount)
                else -> getString(R.string.balancer_tier_sum_all, matchedCount)
            }
        }

        fun updateAddTierSummary() {
            addTierPref?.summary = when {
                tiersList.isEmpty() -> getString(R.string.balancer_add_tier_empty_hint)
                else -> {
                    val base = getString(R.string.balancer_add_tier_sum)
                    val fallbackCount = lastTierCounts.getOrNull(tiersList.size) ?: 0
                    if (fallbackCount > 0) {
                        base + "\n" + getString(R.string.balancer_tier_fallback_note, fallbackCount)
                    } else {
                        base
                    }
                }
            }
        }

        var showTierDialog: ((Int?) -> Unit)? = null

        fun rebuildTierPreferences() {
            val screen = preferenceScreen ?: return
            screen.isOrderingAsAdded = false
            tierPrefs.forEach { screen.removePreference(it) }
            tierPrefs.clear()
            val mode = DataStore.balancerSelectionMode
            val isFallback = mode == BalancerBean.SELECTION_FALLBACK
            val isPriority = mode == BalancerBean.SELECTION_PRIORITY
            findPreference<EditTextPreference>("balancerTolerance")?.isVisible =
                !isFallback && (!isPriority || tiersList.isNotEmpty())
            addTierPref?.isVisible = isPriority
            if (!isPriority) return

            tiersList.forEachIndexed { index, tier ->
                val pref = Preference(this@BalancerSettingsActivity).apply {
                    key = "balancerTier_$index"
                    order = ORDER_TIER_BASE + index
                    title = getString(R.string.balancer_tier_title, index + 1)
                    setIcon(R.drawable.ic_baseline_layers_24)
                    summary = formatTierSummary(tier, lastTierCounts.getOrNull(index) ?: 0)
                    isVisible = true
                    setOnPreferenceClickListener {
                        showTierDialog?.invoke(index)
                        true
                    }
                }
                screen.addPreference(pref)
                tierPrefs.add(pref)
            }
            updateAddTierSummary()
        }
        rebuildTierPrefsFn = { rebuildTierPreferences() }

        showTierDialog = { editIndex ->
            val existing = editIndex?.let { tiersList.getOrNull(it) }
            val dialogView = LayoutInflater.from(this@BalancerSettingsActivity)
                .inflate(R.layout.layout_balancer_tier_dialog, null)
            val groupLabel = dialogView.findViewById<TextView>(R.id.tier_group_label)
            val groupSpinner = dialogView.findViewById<AppCompatSpinner>(R.id.tier_group_spinner)
            val filterButton = dialogView.findViewById<MaterialButton>(R.id.tier_filter_button)
            val moveActions = dialogView.findViewById<View>(R.id.tier_move_actions)
            val moveUpBtn = dialogView.findViewById<MaterialButton>(R.id.tier_move_up)
            val moveDownBtn = dialogView.findViewById<MaterialButton>(R.id.tier_move_down)

            val selectedGids = parseGroupIds(DataStore.balancerTargetGroups).ifEmpty {
                if (DataStore.balancerTargetGroup > 0L) listOf(DataStore.balancerTargetGroup) else emptyList()
            }.toSet()
            val selectedGroups = allGroups.filter { selectedGids.contains(it.id) }
            val spinnerItems = ArrayList<Pair<Long, String>>().apply {
                add(-1L to getString(R.string.balancer_tier_any_group))
                selectedGroups.forEach { add(it.id to it.displayName()) }
                val existingGid = existing?.groupId ?: -1L
                if (existingGid > 0L && none { it.first == existingGid }) {
                    add(existingGid to (groupNameMap[existingGid] ?: getString(R.string.balancer_tier_missing_group, existingGid)))
                }
            }
            val showGroupSelector = spinnerItems.size > 1
            groupLabel.visibility = if (showGroupSelector) View.VISIBLE else View.GONE
            groupSpinner.visibility = if (showGroupSelector) View.VISIBLE else View.GONE
            if (showGroupSelector) {
                val adapter = ArrayAdapter(
                    this@BalancerSettingsActivity,
                    android.R.layout.simple_spinner_item,
                    spinnerItems.map { it.second }
                ).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                groupSpinner.adapter = adapter
                val initialPos = spinnerItems.indexOfFirst { it.first == (existing?.groupId ?: -1L) }
                groupSpinner.setSelection(if (initialPos >= 0) initialPos else 0)
            }

            var selected = BalancerCountries.parse(existing?.countries)
            var pattern = existing?.nameFilter.orEmpty()
            fun chosenGroup(): Long = if (showGroupSelector) {
                spinnerItems.getOrNull(groupSpinner.selectedItemPosition)?.first ?: -1L
            } else -1L
            fun updateFilterButton() {
                val label = requireContext().filterLabel(selected, pattern)
                filterButton.text = listOf(getString(R.string.node_filter_tier), label)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            }
            updateFilterButton()
            filterButton.setOnClickListener {
                val group = chosenGroup()
                val tierIndex = editIndex ?: tiersList.size
                val pool = latestPreview?.let { res ->
                    res.members.filter { entity ->
                        (group <= 0L || entity.groupId == group) &&
                            (res.memberTierIndices[entity.id] ?: tiersList.size) >= tierIndex
                    }.map { entity ->
                        val name = entity.displayName()
                        BalancerMemberResolver.FilterCandidate(name, BalancerCountries.identify(name))
                    }
                }.orEmpty()
                requireContext().showNodeFilter(NodeFilterUse.TIER, pool, selected, pattern) { regions, expression ->
                    selected = regions
                    pattern = expression.trim()
                    updateFilterButton()
                }
            }
            fun buildValidatedTier(): BalancerBean.PriorityTier? {
                if (pattern.isNotBlank() && runCatching { Regex(pattern) }.isFailure) {
                    Toast.makeText(requireContext(), R.string.balancer_tier_regex_invalid, Toast.LENGTH_LONG).show()
                    return null
                }
                return BalancerBean.PriorityTier(chosenGroup(), pattern, selected.sorted().joinToString(","))
            }

            val builder = MaterialAlertDialogBuilder(this@BalancerSettingsActivity)
                .setTitle(
                    if (editIndex == null) getString(R.string.balancer_tier_dialog_add)
                    else getString(R.string.balancer_tier_dialog_edit, editIndex + 1)
                )
                .setView(dialogView)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)

            if (editIndex != null) {
                builder.setNeutralButton(R.string.delete) { _, _ ->
                    if (editIndex in tiersList.indices) {
                        tiersList.removeAt(editIndex)
                        syncTiersDataStore()
                        DataStore.dirty = true
                        rebuildTierPreferences()
                        refreshMatchSummaryFn?.invoke(PreviewOverrides())
                    }
                }
            }

            val dialog = builder.create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                    val updated = buildValidatedTier() ?: return@setOnClickListener
                    if (editIndex == null) {
                        tiersList.add(updated)
                    } else if (editIndex in tiersList.indices) {
                        tiersList[editIndex] = updated
                    }
                    syncTiersDataStore()
                    DataStore.dirty = true
                    rebuildTierPreferences()
                    refreshMatchSummaryFn?.invoke(PreviewOverrides())
                    dialog.dismiss()
                }
            }

            if (editIndex != null && tiersList.size > 1) {
                moveActions.visibility = View.VISIBLE
                moveUpBtn.isEnabled = editIndex > 0
                moveDownBtn.isEnabled = editIndex < tiersList.lastIndex
                moveUpBtn.setOnClickListener {
                    val updated = buildValidatedTier() ?: return@setOnClickListener
                    if (editIndex in 1 until tiersList.size) {
                        tiersList[editIndex] = updated
                        val swapped = tiersList[editIndex - 1]
                        tiersList[editIndex - 1] = tiersList[editIndex]
                        tiersList[editIndex] = swapped
                        syncTiersDataStore()
                        DataStore.dirty = true
                        rebuildTierPreferences()
                        refreshMatchSummaryFn?.invoke(PreviewOverrides())
                        dialog.dismiss()
                    }
                }
                moveDownBtn.setOnClickListener {
                    val updated = buildValidatedTier() ?: return@setOnClickListener
                    if (editIndex in 0 until tiersList.lastIndex) {
                        tiersList[editIndex] = updated
                        val swapped = tiersList[editIndex + 1]
                        tiersList[editIndex + 1] = tiersList[editIndex]
                        tiersList[editIndex] = swapped
                        syncTiersDataStore()
                        DataStore.dirty = true
                        rebuildTierPreferences()
                        refreshMatchSummaryFn?.invoke(PreviewOverrides())
                        dialog.dismiss()
                    }
                }
            } else {
                moveActions.visibility = View.GONE
            }

            dialog.show()
        }

        addTierPref?.setOnPreferenceClickListener {
            showTierDialog?.invoke(null)
            true
        }

        val editingProfileId = DataStore.editingId
        var localSummary: String? = null
        var previewIds: Set<Long> = emptySet()
        var liveSnapshot: StrategyGroupSnapshot? = null
        fun showMatchSummary() {
            val local = localSummary ?: return
            val live = liveSnapshot?.takeIf { it.matchesEditor(editingProfileId, previewIds) }
            matchSummaryPref?.summary = live?.countsText(requireContext()) ?: local
        }
        if (editingProfileId > 0L && matchSummaryPref != null) {
            observeActiveStrategy { snapshot ->
                liveSnapshot = snapshot
                showMatchSummary()
            }
        }

        fun refreshMatchSummary(overrides: PreviewOverrides = PreviewOverrides()) {
            val type = DataStore.balancerType
            val gids = parseGroupIds(DataStore.balancerTargetGroups).ifEmpty {
                if (DataStore.balancerTargetGroup > 0L) listOf(DataStore.balancerTargetGroup) else emptyList()
            }
            val extraIds = proxyList.map { it.id }
            val excludePattern = DataStore.balancerNameExclude
            val includePattern = DataStore.balancerNameInclude
            val inclusions = BalancerCountries.parse(DataStore.balancerIncludedCountries)
            nameIncludePref?.isEnabled = false
            latestPreview = null
            val selectionMode = overrides.selectionMode ?: DataStore.balancerSelectionMode
            val exclusions = BalancerCountries.parse(DataStore.balancerExcludedCountries)
            exclusionsPref?.isEnabled = false
            val tiersSnapshot = tiersList.map { it.copy() }
            val selfId = DataStore.editingId
            val frontId = selectedFrontId
            val landingId = selectedLandingId

            previewSummaryJob?.cancel()
            previewSummaryJob = runOnDefaultDispatcher {
                val filterSpec = BalancerMemberResolver.FilterSpec(
                    balancerType = type,
                    targetGroupIds = gids,
                    explicitProxyIds = extraIds,
                    nameExclude = excludePattern,
                    nameInclude = includePattern,
                    selfId = selfId,
                    frontProxyId = frontId,
                    landingProxyId = landingId,
                    selectionMode = selectionMode,
                    tiers = tiersSnapshot,
                    excludedCountries = exclusions,
                    includedCountries = inclusions,
                    collectFilterCandidates = true,
                )
                val res = BalancerMemberResolver.resolve(filterSpec)
                ensureActive()
                val summaryText = formatPreviewSummary(res)
                val ids = if (res.hasRegexError || res.matchedCandidateCount <= 0) emptySet()
                    else res.members.mapTo(mutableSetOf()) { it.id }
                ensureActive()
                onMainDispatcher {
                    lastTierCounts = res.tierCounts
                    tierPrefs.forEachIndexed { idx, pref ->
                        tiersList.getOrNull(idx)?.let { tier ->
                            pref.summary = formatTierSummary(tier, lastTierCounts.getOrNull(idx) ?: 0)
                        }
                    }
                    updateAddTierSummary()
                    latestPreview = res
                    nameIncludePref?.bindNodeFilter(NodeFilterUse.INCLUDE, res, inclusions, includePattern) { selected, expression ->
                        DataStore.balancerIncludedCountries = selected.sorted().joinToString(",")
                        DataStore.balancerNameInclude = expression
                        DataStore.dirty = true
                        refreshMatchSummary()
                    }
                    exclusionsPref?.bindNodeFilter(NodeFilterUse.EXCLUDE, res, exclusions, excludePattern) { selected, expression ->
                        DataStore.dirty = true
                        DataStore.balancerExcludedCountries = selected.sorted().joinToString(",")
                        DataStore.balancerNameExclude = expression
                        refreshMatchSummary()
                    }
                    localSummary = summaryText
                    previewIds = ids
                    showMatchSummary()
                }
            }
        }
        refreshMatchSummaryFn = { ov -> refreshMatchSummary(ov) }

        fun formatNodeOrderSummary(): String {
            if (proxyList.isEmpty()) return getString(R.string.balancer_node_order_summary_empty)
            val previewNames = proxyList.take(3).joinToString(", ") { it.displayName() }
            val suffix = if (proxyList.size > 3) "..." else ""
            return getString(R.string.balancer_node_order_summary, proxyList.size, previewNames + suffix)
        }

        fun syncNodeListUi(
            type: Int = DataStore.balancerType,
            selectionMode: String = DataStore.balancerSelectionMode,
        ) {
            val isFallback = selectionMode == BalancerBean.SELECTION_FALLBACK
            localNodeListPref?.isVisible = shouldShowNodeList(type, selectionMode)
            if (isFallback) {
                localNodeListPref?.setTitle(R.string.balancer_fallback_order_title)
            } else {
                localNodeListPref?.setTitle(R.string.balancer_node_order_title)
            }
            localNodeListPref?.summary = if (isFallback && proxyList.isNotEmpty()) {
                getString(R.string.ui_primary_node, proxyList.first().displayName(), proxyList.size - 1)
            } else formatNodeOrderSummary()
        }
        refreshNodeListFn = { syncNodeListUi() }

        localNodeListPref?.setOnPreferenceClickListener {
            launchNodeListManager()
            true
        }

        val typePref = findPreference<SimpleMenuPreference>("balancerType")

        fun updateTypeVisibility(type: Int) {
            val hasGroup = type == BalancerBean.TYPE_GROUP || type == BalancerBean.TYPE_MIXED
            groupPref?.isVisible = hasGroup
            nameIncludePref?.isVisible = hasGroup
            explicitNodesPref?.isVisible = true
            updateExplicitNodesSummary()
            syncNodeListUi(type, DataStore.balancerSelectionMode)
            refreshMatchSummary()
        }

        syncAutoMixedTypeFn = {
            if (DataStore.balancerType == BalancerBean.TYPE_GROUP && proxyList.isNotEmpty()) {
                DataStore.balancerType = BalancerBean.TYPE_MIXED
                typePref?.value = BalancerBean.TYPE_MIXED.toString()
                updateTypeVisibility(BalancerBean.TYPE_MIXED)
            }
        }

        typePref?.value = DataStore.balancerType.toString()
        typePref?.setOnPreferenceChangeListener { _, newValue ->
            val type = (newValue as? String)?.toIntOrNull() ?: BalancerBean.TYPE_MIXED
            DataStore.balancerType = type
            updateTypeVisibility(type)
            true
        }

        // Advanced collapsible section
        val catUseWhich = findPreference<PreferenceCategory>("balancerCatUseWhich")
        val catHealth = findPreference<PreferenceCategory>("balancerCatHealth")
        val catLoadBalance = findPreference<PreferenceCategory>("balancerCatLoadBalance")
        val catChain = findPreference<PreferenceCategory>("balancerCatChain")
        val advancedTogglePref = findPreference<Preference>("balancerAdvancedToggle")

        bindIntPref("balancerInterval", 300, 5, R.string.balancer_unit_seconds)
        bindIntPref("balancerSiteMemoryMinutes", 60, 1, R.string.balancer_unit_minutes, maxValue = 1440)
        val tolerancePref = bindIntPref("balancerTolerance", 30, 0, R.string.balancer_unit_ms)
        val toleranceSummaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
            val parsed = current.text?.trim()?.toIntOrNull()
            val effective = if (parsed != null && parsed >= 0) parsed else 30
            getString(R.string.balancer_unit_ms, effective)
        }
        tolerancePref?.summaryProvider = toleranceSummaryProvider

        val balanceSwitchPref = findPreference<SwitchPreferenceCompat>("balancerBalanceEnabled")
        val balanceModePref = findPreference<SimpleMenuPreference>("balancerBalanceMode")
        val balanceIntervalPref = bindIntPref("balancerBalanceIntervalSec", 30, 1, R.string.balancer_unit_seconds)
        val selectionModePref = findPreference<SimpleMenuPreference>("balancerSelectionMode")
        val fallbackAutoRevertPref = findPreference<SwitchPreferenceCompat>("balancerFallbackAutoRevert")
        val fallbackMaxFailsPref = bindIntPref("balancerFallbackMaxFails", 2, 1, null)
        fallbackMaxFailsPref?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
            val parsed = current.text?.trim()?.toIntOrNull()
            val effective = (parsed ?: 2).coerceIn(1, 20)
            "$effective · ${getString(R.string.balancer_fallback_max_fails_summary)}"
        }

        val probeTimeoutPref = findPreference<EditTextPreference>("balancerProbeTimeoutSec")
        probeTimeoutPref?.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        val probeTimeoutSummaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
            val parsed = current.text?.trim()?.toIntOrNull()
            if (parsed != null && parsed in 1..15) {
                getString(R.string.balancer_unit_seconds, parsed)
            } else if (DataStore.balancerSelectionMode == BalancerBean.SELECTION_FALLBACK) {
                getString(R.string.balancer_probe_timeout_default_fallback, 3)
            } else {
                val timeoutMs = DataStore.connectionTestTimeout.coerceIn(1000, 15000)
                val secText = if (timeoutMs % 1000 == 0) {
                    (timeoutMs / 1000).toString()
                } else {
                    String.format(Locale.ROOT, "%.1f", timeoutMs / 1000.0).trimEnd('0').trimEnd('.')
                }
                getString(R.string.balancer_probe_timeout_default, secText)
            }
        }
        probeTimeoutPref?.summaryProvider = probeTimeoutSummaryProvider
        probeTimeoutPref?.setOnPreferenceChangeListener { pref, newValue ->
            val raw = (newValue as? String)?.trim().orEmpty()
            if (raw.isEmpty() || raw == "0") {
                DataStore.balancerProbeTimeoutSec = ""
                (pref as? EditTextPreference)?.text = ""
                DataStore.dirty = true
                false
            } else {
                val parsed = raw.toIntOrNull()
                if (parsed != null && parsed in 1..15) {
                    DataStore.dirty = true
                    true
                } else {
                    false
                }
            }
        }

        val probeConcurrencyPref = findPreference<EditTextPreference>("balancerProbeConcurrency")
        probeConcurrencyPref?.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        probeConcurrencyPref?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
            val parsed = current.text?.trim()?.toIntOrNull()
            if (parsed != null && parsed in 1..16) {
                parsed.toString()
            } else {
                getString(R.string.balancer_probe_concurrency_default, DataStore.connectionTestConcurrent.coerceIn(4, 12))
            }
        }
        probeConcurrencyPref?.setOnPreferenceChangeListener { pref, newValue ->
            val raw = (newValue as? String)?.trim().orEmpty()
            if (raw.isEmpty() || raw == "0") {
                DataStore.balancerProbeConcurrency = ""
                (pref as? EditTextPreference)?.text = ""
                DataStore.dirty = true
                false
            } else {
                val parsed = raw.toIntOrNull()
                if (parsed != null && parsed in 1..16) {
                    DataStore.dirty = true
                    true
                } else {
                    false
                }
            }
        }

        fun applyCategoryVisibility(balanceOn: Boolean) {
            catUseWhich?.isVisible = advancedExpanded
            catHealth?.isVisible = advancedExpanded
            catChain?.isVisible = advancedExpanded
            catLoadBalance?.isVisible = advancedExpanded && balanceOn
        }

        fun applyAdvancedExpanded(expanded: Boolean, balanceEnabledOverride: Boolean? = null) {
            advancedExpanded = expanded
            applyCategoryVisibility(balanceEnabledOverride ?: DataStore.balancerBalanceEnabled)
            advancedTogglePref?.setSummary(if (expanded) R.string.balancer_advanced_hide else R.string.balancer_advanced_show)
            advancedTogglePref?.setIcon(
                if (expanded) R.drawable.ic_baseline_keyboard_arrow_up_24 else R.drawable.ic_baseline_keyboard_arrow_down_24
            )
        }
        applyAdvancedExpanded(advancedExpanded)
        advancedTogglePref?.setOnPreferenceClickListener {
            applyAdvancedExpanded(!advancedExpanded)
            true
        }

        fun updateSelectionAndBalanceUi(
            selectionOverride: String? = null,
            balanceEnabledOverride: Boolean? = null,
            balanceModeOverride: String? = null,
        ) {
            val mode = selectionOverride ?: DataStore.balancerSelectionMode
            val isFallback = mode == BalancerBean.SELECTION_FALLBACK
            val isPriority = mode == BalancerBean.SELECTION_PRIORITY
            this@BalancerSettingsActivity.supportActionBar?.subtitle = getString(when {
                isFallback -> R.string.balancer_selection_fallback
                isPriority -> R.string.balancer_selection_priority
                else -> R.string.balancer_selection_latency
            })
            selectionModePref?.value = mode
            selectionModePref?.setSummary(
                when {
                    isFallback -> R.string.balancer_selection_fallback_sum
                    isPriority -> R.string.balancer_selection_priority_sum
                    else -> R.string.balancer_selection_latency_sum
                }
            )

            fallbackAutoRevertPref?.isVisible = isFallback
            fallbackMaxFailsPref?.isVisible = isFallback
            balanceSwitchPref?.isVisible = !isFallback

            tolerancePref?.isVisible = !isFallback && (!isPriority || tiersList.isNotEmpty())
            tolerancePref?.setTitle(R.string.balancer_tolerance_title)
            tolerancePref?.summaryProvider = toleranceSummaryProvider
            probeTimeoutPref?.summaryProvider = probeTimeoutSummaryProvider

            rebuildTierPreferences()
            syncNodeListUi(DataStore.balancerType, mode)

            val balanceOn = if (isFallback) false else (balanceEnabledOverride ?: DataStore.balancerBalanceEnabled)
            val balMode = balanceModeOverride ?: DataStore.balancerBalanceMode
            balanceModePref?.value = balMode
            val balModeLabel = getString(
                if (balMode == BalancerBean.BALANCE_PER_CONNECTION) {
                    R.string.balancer_balance_mode_per_conn
                } else {
                    R.string.balancer_balance_mode_timed
                }
            )
            balanceSwitchPref?.summary = if (balanceOn) {
                getString(R.string.balancer_balance_enabled_on_sum, balModeLabel)
            } else {
                getString(R.string.balancer_balance_enabled_off_sum)
            }

            applyCategoryVisibility(balanceOn && !isFallback)
            balanceModePref?.isEnabled = balanceOn && !isFallback
            balanceIntervalPref?.isVisible = balanceOn && !isFallback && balMode != BalancerBean.BALANCE_PER_CONNECTION
        }

        selectionModePref?.setOnPreferenceChangeListener { _, newValue ->
            val mode = (newValue as? String) ?: BalancerBean.SELECTION_LATENCY
            DataStore.balancerSelectionMode = mode
            DataStore.balancerStrategy = mode
            updateSelectionAndBalanceUi(selectionOverride = mode)
            refreshMatchSummary(PreviewOverrides(selectionMode = mode))
            true
        }

        balanceSwitchPref?.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as? Boolean ?: false
            updateSelectionAndBalanceUi(balanceEnabledOverride = enabled)
            true
        }

        balanceModePref?.setOnPreferenceChangeListener { _, newValue ->
            val mode = (newValue as? String) ?: BalancerBean.BALANCE_TIMED_ROTATION
            updateSelectionAndBalanceUi(balanceModeOverride = mode)
            true
        }

        val testUrlPref = findPreference<EditTextPreference>("balancerTestUrl")
        testUrlPref?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { pref ->
            val custom = pref.text?.trim().orEmpty()
            if (custom.isBlank()) {
                getString(R.string.balancer_test_url_default, DataStore.connectionTestURL)
            } else {
                custom
            }
        }

        updateSelectionAndBalanceUi()
        updateTypeVisibility(DataStore.balancerType)
    }

    private fun PreferenceFragmentCompat.bindIntPref(
        key: String,
        defaultValue: Int,
        minValue: Int,
        unitResId: Int?,
        zeroAsUnlimited: Boolean = false,
        maxValue: Int = Int.MAX_VALUE,
        onValidChange: ((Int) -> Unit)? = null,
    ): EditTextPreference? {
        val pref = findPreference<EditTextPreference>(key) ?: return null
        pref.setOnBindEditTextListener(EditTextPreferenceModifiers.Number)
        pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> { current ->
            val parsed = current.text?.trim()?.toIntOrNull()
            val effective = if (parsed != null && parsed >= minValue) parsed else defaultValue
            when {
                zeroAsUnlimited && effective <= 0 -> getString(R.string.balancer_unlimited)
                unitResId != null -> getString(unitResId, effective)
                else -> effective.toString()
            }
        }
        pref.setOnPreferenceChangeListener { _, newValue ->
            val parsed = (newValue as? String)?.trim()?.toIntOrNull()
            if (parsed == null || parsed < minValue || parsed > maxValue) {
                false
            } else {
                onValidChange?.invoke(parsed)
                true
            }
        }
        return pref
    }

    private fun parseGroupIds(raw: String): List<Long> {
        return raw.split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { it > 0L }
    }

    private fun shouldShowNodeList(
        type: Int = DataStore.balancerType,
        selectionMode: String = DataStore.balancerSelectionMode,
    ): Boolean =
        (selectionMode == BalancerBean.SELECTION_PRIORITY || selectionMode == BalancerBean.SELECTION_FALLBACK) &&
            hasExplicitListType(type) &&
            proxyList.isNotEmpty()

    private fun hasExplicitListType(type: Int): Boolean =
        type == BalancerBean.TYPE_LIST || type == BalancerBean.TYPE_MIXED

    private fun syncServerProtocol() {
        DataStore.serverProtocol = proxyList.joinToString(",") { it.id.toString() }
    }

    private fun buildExcludeIds(): LongArray {
        val excludeList = mutableListOf<Long>()
        if (DataStore.editingId > 0L) excludeList.add(DataStore.editingId)
        selectedFrontId.takeIf { it > 0L }?.let { excludeList.add(it) }
        selectedLandingId.takeIf { it > 0L }?.let { excludeList.add(it) }
        return excludeList.toLongArray()
    }

    private fun PreferenceFragmentCompat.observeActiveStrategy(onSnapshot: (StrategyGroupSnapshot?) -> Unit) {
        val context = requireContext()
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
                try {
                    while (isActive) {
                        if (DataStore.serviceState.started) connection.connect(context, null)
                        else connection.disconnect(context)
                        val service = connection.service
                        val snapshot = if (service == null) null else withContext(Dispatchers.IO) {
                            StrategySnapshot.parse(runCatching { service.getActiveStrategySnapshotJson() }.getOrNull())
                        }
                        onSnapshot(snapshot.takeIf { DataStore.serviceState.started && service === connection.service })
                        delay(if (DataStore.serviceState.started && service == null) 250L else 3000L)
                    }
                } finally {
                    connection.disconnect(context)
                }
            }
        }
    }

    private fun formatPreviewSummary(
        res: BalancerMemberResolver.ResolutionResult,
    ): String {
        val passed = res.members.count { it.status == 1 && it.ping > 0 }
        val failed = res.members.count { it.status == 2 || it.status == 3 }
        val base = if (res.matchedCandidateCount <= 0) {
            getString(if (res.excludedCount > 0) R.string.balancer_exclusions_empty else R.string.balancer_match_summary_empty)
        } else {
            getString(R.string.ui_pool_counts, res.totalCount, passed, res.totalCount - passed - failed, failed)
        }
        return if (res.hasRegexError) {
            getString(R.string.balancer_match_summary_regex_error, base)
        } else {
            base
        }
    }

    private fun launchNodeListManager() {
        val excludeIds = buildExcludeIds()
        val allowReorder = DataStore.balancerSelectionMode != BalancerBean.SELECTION_LATENCY
        editNodeOrderLauncher.launch(
            Intent(this@BalancerSettingsActivity, BalancerNodeOrderActivity::class.java).apply {
                putExtra(BalancerNodeOrderActivity.EXTRA_NODE_IDS, proxyList.map { it.id }.toLongArray())
                putExtra(BalancerNodeOrderActivity.EXTRA_TIERS_JSON, BalancerBean.tiersToJson(tiersList))
                putExtra(BalancerNodeOrderActivity.EXTRA_EDITING_ID, DataStore.editingId)
                putExtra(BalancerNodeOrderActivity.EXTRA_ALLOW_REORDER, allowReorder)
                putExtra("showPrimaryNode", DataStore.balancerSelectionMode == BalancerBean.SELECTION_FALLBACK)
                if (excludeIds.isNotEmpty()) {
                    putExtra(BalancerNodeOrderActivity.EXTRA_EXCLUDE_IDS, excludeIds)
                }
            },
        )
    }

    private fun launchMultiSelectNodes() {
        val excludeIds = buildExcludeIds()

        selectProfileForAdd.launch(
            Intent(this@BalancerSettingsActivity, ProfileSelectActivity::class.java).apply {
                putExtra(ProfileSelectActivity.EXTRA_MULTI_SELECT, true)
                putExtra(ProfileSelectActivity.EXTRA_EXCLUDE_BALANCERS, true)
                putExtra(
                    ProfileSelectActivity.EXTRA_SELECTED_IDS,
                    proxyList.map { it.id }.toLongArray(),
                )
                if (excludeIds.isNotEmpty()) {
                    putExtra(ProfileSelectActivity.EXTRA_EXCLUDE_IDS, excludeIds)
                }
            }
        )
    }

    /**
     * Displays a searchable multi-choice group selector for strategy group sources.
     */
    private fun showSearchableTargetGroupDialog(
        allGroups: List<ProxyGroup>,
        initialSelected: MutableSet<Long>,
        onConfirmed: (List<Long>) -> Unit,
    ) {
        val ctx = this@BalancerSettingsActivity
        val selectedIds = HashSet<Long>(initialSelected)
        val countByGroup = HashMap<Long, Int>(allGroups.size)
        val disabledByGroup = HashMap<Long, Boolean>()
        val memberNamesByGroup = HashMap<Long, List<String>>(allGroups.size)
        var currentQuery = ""
        val filteredGroups = ArrayList(allGroups)

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp2px(18), dp2px(12), dp2px(18), dp2px(4))
        }

        val searchCard = MaterialCardView(ctx).apply {
            radius = dp2px(20).toFloat()
            cardElevation = 0f
            strokeWidth = dp2px(1)
            strokeColor = ctx.getColour(R.color.card_stroke)
            setCardBackgroundColor(ctx.getColorAttr(com.google.android.material.R.attr.colorSurface))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp2px(42),
            )
        }
        val searchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(12), 0, dp2px(4), 0)
        }
        val searchIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_search_24)
            setColorFilter(ctx.getColorAttr(android.R.attr.textColorSecondary))
            layoutParams = LinearLayout.LayoutParams(dp2px(18), dp2px(18))
        }
        val searchInput = EditText(ctx).apply {
            hint = getString(R.string.balancer_select_group_search_hint)
            setSingleLine(true)
            background = null
            textSize = 14f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorPrimary))
            setHintTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                marginStart = dp2px(8)
            }
        }
        val clearBtn = ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_navigation_close)
            setColorFilter(ctx.getColorAttr(android.R.attr.textColorSecondary))
            background = null
            isVisible = false
            setPadding(dp2px(6), dp2px(6), dp2px(6), dp2px(6))
            layoutParams = LinearLayout.LayoutParams(dp2px(32), dp2px(32))
        }
        searchRow.addView(searchIcon)
        searchRow.addView(searchInput)
        searchRow.addView(clearBtn)
        searchCard.addView(searchRow)
        root.addView(searchCard)

        val actionStrip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp2px(4), dp2px(8), dp2px(2), dp2px(4))
        }
        val countLabel = TextView(ctx).apply {
            textSize = 12f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val selectVisibleBtn = TextView(ctx).apply {
            textSize = 12f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ctx.getColorAttr(R.attr.colorPrimary))
            setPadding(dp2px(10), dp2px(4), dp2px(10), dp2px(4))
        }
        val clearAllBtn = TextView(ctx).apply {
            text = getString(R.string.selected_nodes_clear)
            textSize = 12f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
            setPadding(dp2px(8), dp2px(4), dp2px(4), dp2px(4))
        }
        actionStrip.addView(countLabel)
        actionStrip.addView(selectVisibleBtn)
        actionStrip.addView(clearAllBtn)
        root.addView(actionStrip)

        val emptyText = TextView(ctx).apply {
            text = getString(R.string.balancer_select_group_empty)
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(ctx.getColorAttr(android.R.attr.textColorSecondary))
            setPadding(dp2px(16), dp2px(24), dp2px(16), dp2px(24))
            isVisible = allGroups.isEmpty()
        }
        root.addView(emptyText)

        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            val maxH = (resources.displayMetrics.heightPixels * 0.45f).toInt()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (allGroups.size > 6) maxH else ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            isVisible = allGroups.isNotEmpty()
        }
        root.addView(recycler)

        fun updateActionStrip() {
            countLabel.text = getString(
                R.string.balancer_select_group_selected_count,
                selectedIds.size,
                allGroups.size,
            )
            val visibleSelectedAll = filteredGroups.isNotEmpty() && filteredGroups.all { it.id in selectedIds }
            selectVisibleBtn.text = getString(
                if (visibleSelectedAll) R.string.deselect_all_current else R.string.select_all_current,
                filteredGroups.size,
            )
            selectVisibleBtn.isEnabled = filteredGroups.isNotEmpty()
            clearAllBtn.isVisible = selectedIds.isNotEmpty()
        }

        val groupAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp2px(46)
                    setPadding(dp2px(4), dp2px(6), dp2px(6), dp2px(6))
                    layoutParams = RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                val check = CheckBox(parent.context).apply {
                    isClickable = false
                    isFocusable = false
                }
                val label = TextView(parent.context).apply {
                    textSize = 14f
                    setTextColor(parent.context.getColorAttr(android.R.attr.textColorPrimary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = dp2px(8)
                    }
                }
                val countBadge = TextView(parent.context).apply {
                    textSize = 12f
                    setTextColor(parent.context.getColorAttr(android.R.attr.textColorSecondary))
                    setPadding(dp2px(8), 0, 0, 0)
                }
                row.addView(check)
                row.addView(label)
                row.addView(countBadge)
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun getItemCount(): Int = filteredGroups.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = holder.itemView as? LinearLayout ?: return
                val check = row.getChildAt(0) as? CheckBox ?: return
                val label = row.getChildAt(1) as? TextView ?: return
                val countBadge = row.getChildAt(2) as? TextView ?: return
                val group = filteredGroups[position]

                val isDisabled = disabledByGroup.getOrPut(group.id) { DataStore.isGroupDisabled(group.id) }
                val display = if (isDisabled) {
                    "${group.displayName()} ${getString(R.string.group_disabled_status)}"
                } else {
                    group.displayName()
                }
                label.text = display
                row.alpha = if (isDisabled) 0.65f else 1.0f
                val count = countByGroup[group.id]
                countBadge.text = if (count != null) "$count" else ""
                check.isChecked = group.id in selectedIds

                row.setOnClickListener {
                    if (!selectedIds.add(group.id)) {
                        selectedIds.remove(group.id)
                    }
                    check.isChecked = group.id in selectedIds
                    updateActionStrip()
                }
            }
        }
        recycler.adapter = groupAdapter

        fun applyFilter(query: String) {
            currentQuery = query
            filteredGroups.clear()
            val tokens = NodeSearchMatcher.tokenizeQuery(query)
            for (g in allGroups) {
                val names = memberNamesByGroup[g.id].orEmpty()
                if (NodeSearchMatcher.matchesGroupSearch(g.displayName(), names, tokens)) {
                    filteredGroups.add(g)
                }
            }
            emptyText.isVisible = filteredGroups.isEmpty()
            recycler.isVisible = filteredGroups.isNotEmpty()
            groupAdapter.notifyDataSetChanged()
            updateActionStrip()
        }

        clearBtn.setOnClickListener {
            searchInput.setText("")
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                clearBtn.isVisible = q.isNotEmpty()
                applyFilter(q)
            }
        })
        selectVisibleBtn.setOnClickListener {
            if (filteredGroups.isEmpty()) return@setOnClickListener
            val allSelected = filteredGroups.all { it.id in selectedIds }
            if (allSelected) {
                filteredGroups.forEach { selectedIds.remove(it.id) }
            } else {
                filteredGroups.forEach { selectedIds.add(it.id) }
            }
            groupAdapter.notifyDataSetChanged()
            updateActionStrip()
        }
        clearAllBtn.setOnClickListener {
            selectedIds.clear()
            groupAdapter.notifyDataSetChanged()
            updateActionStrip()
        }

        updateActionStrip()

        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.balancer_select_group)
            .setView(root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newGids = allGroups.filter { it.id in selectedIds }.map { it.id }
                onConfirmed(newGids)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()

        runOnDefaultDispatcher {
            val loadedCounts = HashMap<Long, Int>(allGroups.size)
            val loadedNames = HashMap<Long, List<String>>(allGroups.size)
            for (g in allGroups) {
                val profiles = runCatching { SagerDatabase.proxyDao.getByGroup(g.id) }.getOrDefault(emptyList())
                loadedCounts[g.id] = profiles.size
                loadedNames[g.id] = profiles.mapNotNull { it.displayName() }
            }
            onMainDispatcher {
                if (isFinishing || isDestroyed || !dialog.isShowing) return@onMainDispatcher
                countByGroup.putAll(loadedCounts)
                memberNamesByGroup.putAll(loadedNames)
                applyFilter(currentQuery)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        advancedExpanded = savedInstanceState?.getBoolean(STATE_ADVANCED_EXPANDED, false) ?: false
        super.onCreate(savedInstanceState)
        supportActionBar?.setTitle(R.string.balancer)
    }

    override fun PreferenceFragmentCompat.viewCreated(view: View, savedInstanceState: Bundle?) {
        TelegramGroupedPreferenceDecoration.applyTo(listView, styleFormText = true)
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            reloadExplicitNodes()
        }
    }

    private suspend fun reloadExplicitNodes() {
        val idList = DataStore.serverProtocol.split(",")
            .mapNotNull { it.takeIf { s -> s.isNotBlank() }?.toLongOrNull() }
        val loaded = ArrayList<ProxyEntity>()
        if (idList.isNotEmpty()) {
            val profiles = ProfileManager.getProfiles(idList).associateBy { it.id }
            for (id in idList) {
                profiles[id]?.let { loaded.add(it) }
            }
        }
        onMainDispatcher {
            proxyList.clear()
            proxyList.addAll(loaded)
            refreshNodeListFn?.invoke()
            refreshExplicitSummaryFn?.invoke()
            refreshMatchSummaryFn?.invoke(PreviewOverrides())
        }
    }

    fun testProfileAllowed(profile: ProxyEntity): Boolean {
        if (profile.id == DataStore.editingId) return false
        if (profile.id == selectedFrontId || profile.id == selectedLandingId) return false
        if (profile.type == ProxyEntity.TYPE_CHAIN && wouldCreateChainCycle(DataStore.editingId, profile)) return false
        if (profile.type == ProxyEntity.TYPE_BALANCER) {
            val bean = profile.balancerBean ?: return true
            if (bean.proxies.contains(DataStore.editingId)) return false
            if (bean.frontProxy == DataStore.editingId || bean.landingProxy == DataStore.editingId) return false
        }
        return true
    }

    val editNodeOrderLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
                val data = result.data ?: return@runOnDefaultDispatcher
                val resultIds = data.getLongArrayExtra(BalancerNodeOrderActivity.EXTRA_RESULT_NODE_IDS)
                    ?: return@runOnDefaultDispatcher
                val profileMap = if (resultIds.isNotEmpty()) {
                    ProfileManager.getProfiles(resultIds.toList()).associateBy { it.id }
                } else {
                    emptyMap()
                }
                val reordered = ArrayList<ProxyEntity>()
                val seen = HashSet<Long>()
                for (id in resultIds) {
                    if (seen.add(id)) {
                        profileMap[id]?.let { reordered.add(it) }
                    }
                }
                onMainDispatcher {
                    proxyList.clear()
                    proxyList.addAll(reordered)
                    syncServerProtocol()
                    DataStore.dirty = true
                    if (proxyList.isNotEmpty()) {
                        syncAutoMixedTypeFn?.invoke()
                    }
                    refreshNodeListFn?.invoke()
                    refreshExplicitSummaryFn?.invoke()
                    refreshMatchSummaryFn?.invoke(PreviewOverrides())
                }
            }
        }

    val selectProfileForAdd =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
                DataStore.dirty = true
                val data = result.data ?: return@runOnDefaultDispatcher
                val multiIds = data.getLongArrayExtra(ProfileSelectActivity.EXTRA_PROFILE_IDS)
                if (multiIds != null) {
                    val profiles = ProfileManager.getProfiles(multiIds.toList()).associateBy { it.id }
                    var circularFound = false
                    val newProxyList = ArrayList<ProxyEntity>()
                    val seen = HashSet<Long>()
                    for (id in multiIds) {
                        if (seen.add(id)) {
                            val p = profiles[id] ?: continue
                            if (!testProfileAllowed(p)) {
                                circularFound = true
                                continue
                            }
                            newProxyList.add(p)
                        }
                    }
                    onMainDispatcher {
                        if (circularFound) {
                            MaterialAlertDialogBuilder(this@BalancerSettingsActivity)
                                .setTitle(R.string.circular_reference)
                                .setMessage(R.string.circular_reference_sum)
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                        proxyList.clear()
                        proxyList.addAll(newProxyList)
                        syncServerProtocol()
                        if (proxyList.isNotEmpty()) {
                            syncAutoMixedTypeFn?.invoke()
                        }
                        refreshNodeListFn?.invoke()
                        refreshExplicitSummaryFn?.invoke()
                        refreshMatchSummaryFn?.invoke(PreviewOverrides())
                    }
                } else {
                    val singleId = data.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L)
                    if (singleId > 0L) {
                        val profile = ProfileManager.getProfile(singleId)
                        if (profile != null) {
                            if (!testProfileAllowed(profile)) {
                                onMainDispatcher {
                                    MaterialAlertDialogBuilder(this@BalancerSettingsActivity)
                                        .setTitle(R.string.circular_reference)
                                        .setMessage(R.string.circular_reference_sum)
                                        .setPositiveButton(android.R.string.ok, null)
                                        .show()
                                }
                            } else {
                                onMainDispatcher {
                                    if (proxyList.none { it.id == profile.id }) {
                                        proxyList.add(profile)
                                        refreshNodeListFn?.invoke()
                                    }
                                    syncServerProtocol()
                                    syncAutoMixedTypeFn?.invoke()
                                    refreshExplicitSummaryFn?.invoke()
                                    refreshMatchSummaryFn?.invoke(PreviewOverrides())
                                }
                            }
                        }
                    }
                }
            }
        }
}
