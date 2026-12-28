package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.ui.settings.enableMultiLineTitles

import android.annotation.SuppressLint
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.LayoutRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import io.nekohasekai.sagernet.fmt.internal.BalancerCountries
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.ui.profile.NodeFilterUse
import io.nekohasekai.sagernet.ui.profile.filterLabel
import io.nekohasekai.sagernet.ui.profile.showNodeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.github.shadowsocks.plugin.Empty
import com.github.shadowsocks.plugin.fragment.AlertDialogFragment
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.SubscriptionFilterMode
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.OutboundPreference
import kotlinx.parcelize.Parcelize
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import moe.matsuri.nb4a.ui.TelegramGroupedPreferenceDecoration

@Suppress("UNCHECKED_CAST")
class GroupSettingsActivity(
    @LayoutRes resId: Int = R.layout.layout_config_settings,
) : ThemedActivity(resId),
    OnPreferenceDataStoreChangeListener {

    private lateinit var frontProxyPreference: OutboundPreference
    private lateinit var landingProxyPreference: OutboundPreference
    var isUngrouped: Boolean = false
    private var editingGroupId: Long = 0L
    private var isRecreated: Boolean = false
    private var initialDirty: Boolean = false
    private var restoredDirty: Boolean = false

    private data class GroupEditableSnapshot(
        val name: String?,
        val type: Int,
        val order: Int,
        val isSelector: Boolean,
        val frontProxy: Long,
        val landingProxy: Long,
        val ungrouped: Boolean,
        val groupUrlTestUrl: String,
        val subLink: String,
        val subForceResolve: Boolean,
        val subDeduplication: Boolean,
        val subUpdateModeOverride: Int,
        val subUpdateWhenConnectedOnly: Boolean,
        val subCustomUserAgent: String,
        val subLockUserAgent: Boolean,
        val subRetainValidNodes: Boolean,
        val subAutoUpdate: Boolean,
        val subAutoUpdateDelay: Int,
        val subFilterMode: Int,
        val subFilterRegex: String,
        val subFilterCountries: String,
        val subUserinfo: String,
    )

    private fun snapshotEditableState(group: ProxyGroup, urlTestUrl: String): GroupEditableSnapshot {
        val sub = if (group.type == GroupType.SUBSCRIPTION) group.subscription else null
        return GroupEditableSnapshot(
            name = group.name?.takeIf { it.isNotBlank() },
            type = group.type,
            order = group.order,
            isSelector = group.isSelector,
            frontProxy = group.frontProxy,
            landingProxy = group.landingProxy,
            ungrouped = group.ungrouped,
            groupUrlTestUrl = urlTestUrl.trim(),
            subLink = sub?.link.orEmpty(),
            subForceResolve = sub?.forceResolve ?: false,
            subDeduplication = sub?.deduplication ?: false,
            subUpdateModeOverride = sub?.updateModeOverride ?: 0,
            subUpdateWhenConnectedOnly = sub?.updateWhenConnectedOnly ?: false,
            subCustomUserAgent = sub?.customUserAgent.orEmpty(),
            subLockUserAgent = sub?.lockUserAgent ?: false,
            subRetainValidNodes = sub?.retainValidNodes ?: false,
            subAutoUpdate = sub?.autoUpdate ?: false,
            subAutoUpdateDelay = (sub?.autoUpdateDelay ?: 1440).coerceAtLeast(15),
            subFilterMode = sub?.filterMode ?: 0,
            subFilterRegex = sub?.filterRegex.orEmpty(),
            subFilterCountries = sub?.filterCountries.orEmpty(),
            subUserinfo = sub?.subscriptionUserinfo.orEmpty(),
        )
    }

    fun ProxyGroup.init() {
        DataStore.groupName = name.takeIf { !it.isNullOrBlank() } ?: if (ungrouped) getString(R.string.group_default) else ""
        DataStore.groupType = type
        DataStore.groupOrder = order
        DataStore.groupIsSelector = isSelector
        DataStore.groupUrlTestUrl = DataStore.rawGroupUrlTestUrl(id)

        DataStore.frontProxy = frontProxy
        DataStore.landingProxy = landingProxy
        DataStore.frontProxyTmp =
            if (frontProxy > 0L) OutboundPreference.VALUE_SELECT_PROFILE.toInt() else 0
        DataStore.landingProxyTmp =
            if (landingProxy > 0L) OutboundPreference.VALUE_SELECT_PROFILE.toInt() else 0

        val subscription = subscription ?: SubscriptionBean().applyDefaultValues()
        DataStore.subscriptionLink = subscription.link
        DataStore.subscriptionForceResolve = subscription.forceResolve
        DataStore.subscriptionDeduplication = subscription.deduplication
        DataStore.subscriptionUpdateModeOverride = subscription.updateModeOverride
        DataStore.subscriptionUpdateWhenConnectedOnly = subscription.updateWhenConnectedOnly
        DataStore.subscriptionUserAgent = subscription.customUserAgent
        DataStore.subscriptionLockUserAgent = subscription.lockUserAgent ?: false
        DataStore.subscriptionRetainValidNodes = subscription.retainValidNodes ?: false
        DataStore.subscriptionAutoUpdate = subscription.autoUpdate
        DataStore.subscriptionAutoUpdateDelay = (subscription.autoUpdateDelay ?: 1440).coerceAtLeast(15)
        DataStore.subscriptionFilterMode = subscription.filterMode
        DataStore.subscriptionFilterRegex = subscription.filterRegex
        DataStore.subscriptionFilterCountries = subscription.filterCountries.orEmpty()
        // Throne upstream 尚未支持自定义服务器 DNS，入口停用期间不再加载其 UI 缓存。
        // 保留原代码以便未来恢复功能：
        // DataStore.subscriptionServerDns = subscription.serverDnsResolver ?: ""
    }

    fun ProxyGroup.serialize() {
        val rawName = DataStore.groupName.trim()
        name = if (rawName.isNotBlank() && !RawUpdater.isDefaultGroupName(rawName)) {
            rawName
        } else if (type == GroupType.SUBSCRIPTION) {
            val candidate = DataStore.subscriptionLink.takeIf { it.isNotBlank() }?.let { link: String ->
                RawUpdater.extractAirportName(link)
            }
            candidate ?: (if (rawName.isNotBlank()) rawName else ("Subscription #" + System.currentTimeMillis()))
        } else {
            if (rawName.isNotBlank()) rawName else "My group"
        }
        type = DataStore.groupType
        order = DataStore.groupOrder
        isSelector = DataStore.groupIsSelector
        DataStore.setGroupUrlTestUrl(id, DataStore.groupUrlTestUrl)

        frontProxy =
            if (DataStore.frontProxyTmp == OutboundPreference.VALUE_SELECT_PROFILE.toInt() && DataStore.frontProxy > 0L) {
                DataStore.frontProxy
            } else {
                -1L
            }
        landingProxy =
            if (DataStore.landingProxyTmp == OutboundPreference.VALUE_SELECT_PROFILE.toInt() && DataStore.landingProxy > 0L) {
                DataStore.landingProxy
            } else {
                -1L
            }

        val isSubscription = type == GroupType.SUBSCRIPTION
        if (isSubscription) {
            subscription = (subscription ?: SubscriptionBean().applyDefaultValues()).apply {
                link = DataStore.subscriptionLink
                forceResolve = DataStore.subscriptionForceResolve
                deduplication = DataStore.subscriptionDeduplication
                updateModeOverride = DataStore.subscriptionUpdateModeOverride
                updateWhenConnectedOnly = DataStore.subscriptionUpdateWhenConnectedOnly
                customUserAgent = DataStore.subscriptionUserAgent
                lockUserAgent = DataStore.subscriptionLockUserAgent
                retainValidNodes = DataStore.subscriptionRetainValidNodes
                autoUpdate = DataStore.subscriptionAutoUpdate
                autoUpdateDelay = DataStore.subscriptionAutoUpdateDelay.coerceAtLeast(15)
                filterMode = DataStore.subscriptionFilterMode
                filterRegex = DataStore.subscriptionFilterRegex
                filterCountries = DataStore.subscriptionFilterCountries
                // 入口停用期间不要用未展示的 UI 缓存覆盖历史数据库值。
                // 保留原代码以便未来恢复功能：
                // serverDnsResolver = DataStore.subscriptionServerDns
            }
        }
    }

    private var isFromClipboard = false

    fun needSave(): Boolean {
        return DataStore.dirty
    }

    fun PreferenceFragmentCompat.createPreferences(
        savedInstanceState: Bundle?,
        rootKey: String?,
    ) {
        addPreferencesFromResource(R.xml.group_preferences)

        frontProxyPreference = findPreference(Key.GROUP_FRONT_PROXY)!!
        frontProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            value = DataStore.frontProxyTmp.toString()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == OutboundPreference.VALUE_SELECT_PROFILE) {
                    selectProfileForAddFront.launch(
                        Intent(
                            this@GroupSettingsActivity, ProfileSelectActivity::class.java
                        ).apply {
                            ProfileManager.getProfile(DataStore.frontProxy)?.let {
                                putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                            }
                        }
                    )
                    false
                } else {
                    true
                }
            }
        }
        landingProxyPreference = findPreference(Key.GROUP_LANDING_PROXY)!!
        landingProxyPreference.apply {
            setEntries(R.array.front_proxy_entry)
            setEntryValues(R.array.front_proxy_value)
            value = DataStore.landingProxyTmp.toString()
            setOnPreferenceChangeListener { _, newValue ->
                if (newValue.toString() == OutboundPreference.VALUE_SELECT_PROFILE) {
                    selectProfileForAddLanding.launch(
                        Intent(
                            this@GroupSettingsActivity, ProfileSelectActivity::class.java
                        ).apply {
                            ProfileManager.getProfile(DataStore.landingProxy)?.let {
                                putExtra(ProfileSelectActivity.EXTRA_SELECTED, it)
                            }
                        }
                    )
                    false
                } else {
                    true
                }
            }
        }

        findPreference<EditTextPreference>("subscriptionLink")?.summaryProvider =
            Preference.SummaryProvider<EditTextPreference> { pref ->
                val uri = android.net.Uri.parse(pref.text.orEmpty())
                uri.host?.let { "$it/…" } ?: getString(R.string.ui_unset)
            }

        val groupType = findPreference<SimpleMenuPreference>(Key.GROUP_TYPE)!!
        val groupSubscription = findPreference<PreferenceCategory>(Key.GROUP_SUBSCRIPTION)!!
        val subscriptionUpdate = findPreference<PreferenceCategory>(Key.SUBSCRIPTION_UPDATE)!!

        if (isUngrouped) {
            groupType.isVisible = false
        }

        fun updateGroupType(groupType: Int = DataStore.groupType) {
            val isSubscription = groupType == GroupType.SUBSCRIPTION
            groupSubscription.isVisible = isSubscription
            subscriptionUpdate.isVisible = isSubscription
        }
        updateGroupType()
        groupType.setOnPreferenceChangeListener { _, newValue ->
            updateGroupType((newValue as String).toInt())
            if (newValue.toInt() == GroupType.SUBSCRIPTION) listView.post {
                if (isAdded) scrollToPreference("subscriptionLink")
            }
            true
        }


        val updateMethod = requireNotNull(findPreference<ListPreference>(Key.SUBSCRIPTION_UPDATE_MODE_OVERRIDE))
        val connectedOnly = requireNotNull(
            findPreference<SwitchPreferenceCompat>(Key.SUBSCRIPTION_UPDATE_WHEN_CONNECTED_ONLY)
        )
        val globalMethods = resources.getStringArray(R.array.subscription_update_connection_modes)
        updateMethod.summaryProvider = Preference.SummaryProvider<ListPreference> { pref ->
            if (pref.value == "0") {
                val current = globalMethods.getOrNull(DataStore.subscriptionUpdateConnectionMode) ?: globalMethods.first()
                "${pref.entry}\n$current"
            } else pref.entry ?: ""
        }
        fun showConnectionHint(value: String?) {
            val direct = value == "2" || (value == "0" && DataStore.subscriptionUpdateConnectionMode == 2)
            connectedOnly.setSummary(
                if (direct) R.string.subscription_direct_connection_hint else R.string.update_when_connected_only_sum
            )
        }
        showConnectionHint(updateMethod.value)
        updateMethod.setOnPreferenceChangeListener { _, value ->
            showConnectionHint(value as String)
            true
        }

        val subscriptionAutoUpdate =
            findPreference<SwitchPreferenceCompat>(Key.SUBSCRIPTION_AUTO_UPDATE)!!
        val subscriptionAutoUpdateDelay =
            findPreference<Preference>(Key.SUBSCRIPTION_AUTO_UPDATE_DELAY)!!

        fun updateDelaySummary(enabled: Boolean = subscriptionAutoUpdate.isChecked) {
            subscriptionAutoUpdateDelay.isEnabled = enabled
            subscriptionAutoUpdateDelay.summary = SubscriptionAutoUpdateDialog.formatSummary(
                requireContext(),
                DataStore.subscriptionAutoUpdateDelay,
                enabled
            )
        }
        updateDelaySummary()

        subscriptionAutoUpdateDelay.setOnPreferenceClickListener {
            SubscriptionAutoUpdateDialog.show(
                requireContext(),
                DataStore.subscriptionAutoUpdateDelay
            ) { newMinutes ->
                DataStore.subscriptionAutoUpdateDelay = newMinutes
                DataStore.dirty = true
                updateDelaySummary()
            }
            true
        }

        subscriptionAutoUpdate.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            DataStore.subscriptionAutoUpdate = enabled
            DataStore.dirty = true
            updateDelaySummary(enabled)
            true
        }

        val subscriptionFilterMode =
            findPreference<SimpleMenuPreference>(Key.SUBSCRIPTION_FILTER_MODE)!!
        val filterPreference = requireNotNull(findPreference<Preference>(Key.SUBSCRIPTION_FILTER_REGEX))
        fun updateFilterMode(filterMode: Int = DataStore.subscriptionFilterMode) {
            filterPreference.isVisible = filterMode != SubscriptionFilterMode.DISABLED
            val use = if (filterMode == SubscriptionFilterMode.EXCLUDE) NodeFilterUse.SUB_EXCLUDE else NodeFilterUse.SUB_INCLUDE
            val saved = BalancerCountries.parse(DataStore.subscriptionFilterCountries)
            val pattern = DataStore.subscriptionFilterRegex
            filterPreference.setTitle(use.title)
            filterPreference.summary = requireContext().filterLabel(saved, pattern)
                .ifBlank { getString(R.string.balancer_exclusions_none) }
            filterPreference.setOnPreferenceClickListener {
                filterPreference.isEnabled = false
                viewLifecycleOwner.lifecycleScope.launch {
                    val pool = try {
                        withContext(Dispatchers.IO) {
                            if (editingGroupId <= 0L) emptyList() else {
                                SagerDatabase.proxyDao.getByGroup(editingGroupId).map { entity ->
                                    val name = entity.displayName()
                                    BalancerMemberResolver.FilterCandidate(name, BalancerCountries.identify(name))
                                }
                            }
                        }
                    } finally {
                        filterPreference.isEnabled = true
                    }
                    if (!isResumed || filterMode != DataStore.subscriptionFilterMode) return@launch
                    requireContext().showNodeFilter(use, pool, saved, pattern) { regions, expression ->
                        DataStore.subscriptionFilterCountries = regions.sorted().joinToString(",")
                        DataStore.subscriptionFilterRegex = expression
                        DataStore.dirty = true
                        updateFilterMode()
                    }
                }
                true
            }
        }
        updateFilterMode()
        subscriptionFilterMode.setOnPreferenceChangeListener { _, newValue ->
            updateFilterMode((newValue as String).toInt())
            true
        }

        // Throne upstream 尚未支持自定义服务器 DNS，XML 入口及对应监听同步停用。
        // 若仅移除 XML 而继续强制查找 Preference，findPreference() 会返回 null，
        // 随后的 !! 会使整个设置页进入 createPreferences 异常处理。
        /* 保留原代码以便未来恢复功能：
        val subscriptionServerDns =
            findPreference<EditTextPreference>(Key.SUBSCRIPTION_SERVER_DNS)!!
        subscriptionServerDns.setOnPreferenceChangeListener { pref, newValue ->
            val value = (newValue as String).trim()
            if (isValidServerDns(value)) {
                if (value != newValue) {
                    (pref as EditTextPreference).text = value
                    false
                } else {
                    true
                }
            } else {
                Toast.makeText(
                    requireContext(),
                    R.string.server_dns_invalid,
                    Toast.LENGTH_LONG,
                ).show()
                false
            }
        }
        */
    }

    class UnsavedChangesDialogFragment : AlertDialogFragment<Empty, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.unsaved_changes_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    (requireActivity() as GroupSettingsActivity).saveAndExit()
                }
            }
            setNegativeButton(R.string.no) { _, _ ->
                requireActivity().finish()
            }
            setNeutralButton(android.R.string.cancel, null)
        }
    }

    @Parcelize
    data class GroupIdArg(val groupId: Long) : Parcelable
    class DeleteConfirmationDialogFragment : AlertDialogFragment<GroupIdArg, Empty>() {
        override fun AlertDialog.Builder.prepare(listener: DialogInterface.OnClickListener) {
            setTitle(R.string.delete_group_prompt)
            setPositiveButton(R.string.yes) { _, _ ->
                runOnDefaultDispatcher {
                    GroupManager.deleteGroup(arg.groupId)
                }
                requireActivity().finish()
            }
            setNegativeButton(R.string.no, null)
        }
    }

    companion object {
        const val EXTRA_GROUP_ID = "id"
        const val EXTRA_FROM_CLIPBOARD = "fromClipboard"
        const val EXTRA_GROUP_SUBSCRIPTION_LINK = "subscription_link"

        private const val STATE_EDITING_ID = "group_settings_editing_id"
        private const val STATE_IS_UNGROUPED = "group_settings_is_ungrouped"
        private const val STATE_IS_FROM_CLIPBOARD = "group_settings_is_from_clipboard"
        private const val STATE_DIRTY = "group_settings_dirty"
        private const val STATE_FRONT_PROXY = "group_settings_front_proxy"
        private const val STATE_FRONT_PROXY_TMP = "group_settings_front_proxy_tmp"
        private const val STATE_LANDING_PROXY = "group_settings_landing_proxy"
        private const val STATE_LANDING_PROXY_TMP = "group_settings_landing_proxy_tmp"
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(STATE_EDITING_ID, editingGroupId)
        outState.putBoolean(STATE_IS_UNGROUPED, isUngrouped)
        outState.putBoolean(STATE_IS_FROM_CLIPBOARD, isFromClipboard)
        outState.putBoolean(STATE_DIRTY, DataStore.dirty || restoredDirty)
        outState.putLong(STATE_FRONT_PROXY, DataStore.frontProxy)
        outState.putInt(STATE_FRONT_PROXY_TMP, DataStore.frontProxyTmp)
        outState.putLong(STATE_LANDING_PROXY, DataStore.landingProxy)
        outState.putInt(STATE_LANDING_PROXY_TMP, DataStore.landingProxyTmp)
    }

    @SuppressLint("CommitTransaction")
    override fun onCreate(savedInstanceState: Bundle?) {
        editingGroupId = savedInstanceState?.getLong(
            STATE_EDITING_ID,
            intent.getLongExtra(EXTRA_GROUP_ID, 0L)
        ) ?: intent.getLongExtra(EXTRA_GROUP_ID, 0L)

        var missingRecreatedEntity = false
        if (savedInstanceState != null) {
            isRecreated = true
            isUngrouped = savedInstanceState.getBoolean(STATE_IS_UNGROUPED, false)
            isFromClipboard = savedInstanceState.getBoolean(STATE_IS_FROM_CLIPBOARD, false)
            restoredDirty = savedInstanceState.getBoolean(STATE_DIRTY, false)

            // TempDatabase is in-memory; rehydrate base fields before super.onCreate creates the PreferenceFragment.
            if (DataStore.editingId != editingGroupId) {
                if (editingGroupId == 0L) {
                    ProxyGroup().init()
                } else {
                    val entity = SagerDatabase.groupDao.getById(editingGroupId)
                    if (entity == null) {
                        missingRecreatedEntity = true
                    } else {
                        isUngrouped = entity.ungrouped
                        entity.init()
                    }
                }
            }
            DataStore.editingId = editingGroupId
            if (savedInstanceState.containsKey(STATE_FRONT_PROXY)) {
                DataStore.frontProxy = savedInstanceState.getLong(STATE_FRONT_PROXY, -1L)
            }
            if (savedInstanceState.containsKey(STATE_FRONT_PROXY_TMP)) {
                DataStore.frontProxyTmp = savedInstanceState.getInt(STATE_FRONT_PROXY_TMP, 0)
            }
            if (savedInstanceState.containsKey(STATE_LANDING_PROXY)) {
                DataStore.landingProxy = savedInstanceState.getLong(STATE_LANDING_PROXY, -1L)
            }
            if (savedInstanceState.containsKey(STATE_LANDING_PROXY_TMP)) {
                DataStore.landingProxyTmp = savedInstanceState.getInt(STATE_LANDING_PROXY_TMP, 0)
            }
            DataStore.dirty = restoredDirty
        }

        super.onCreate(savedInstanceState)
        if (missingRecreatedEntity) {
            finish()
            return
        }
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.group_settings)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }
        onBackPressedDispatcher.addCallback(this) {
            if (needSave()) {
                UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }

        if (savedInstanceState == null) {
            val editingId = editingGroupId
            isFromClipboard = intent.getBooleanExtra(EXTRA_FROM_CLIPBOARD, false)
            val subscriptionLink = intent.getStringExtra(EXTRA_GROUP_SUBSCRIPTION_LINK)
            DataStore.editingId = editingId
            runOnDefaultDispatcher {
                if (editingId == 0L) {
                    val group = ProxyGroup()
                    group.init()
                    
                    // 如果有订阅链接，设置为订阅类型并填充链接
                    if (!subscriptionLink.isNullOrEmpty()) {
                        DataStore.groupType = GroupType.SUBSCRIPTION
                        DataStore.subscriptionLink = subscriptionLink
                        val candidate = RawUpdater.extractAirportName(subscriptionLink)
                        if (!candidate.isNullOrBlank()) {
                            DataStore.groupName = candidate
                        }
                        initialDirty = true
                        DataStore.dirty = true
                    }
                } else {
                    val entity = SagerDatabase.groupDao.getById(editingId)
                    if (entity == null) {
                        onMainDispatcher {
                            finish()
                        }
                        return@runOnDefaultDispatcher
                    }
                    isUngrouped = entity.ungrouped
                    entity.init()
                }

                onMainDispatcher {
                    invalidateOptionsMenu()
                    supportFragmentManager.beginTransaction()
                        .replace(R.id.settings, MyPreferenceFragmentCompat())
                        .commit()
                }
            }

        }

    }

    suspend fun saveAndExit() {

        val editingId = editingGroupId.takeIf { it > 0L } ?: DataStore.editingId
        if (editingId == 0L) {
            val newGroup = GroupManager.createGroup(ProxyGroup().apply { serialize() })
            if (isFromClipboard && newGroup.type == GroupType.SUBSCRIPTION && !newGroup.subscription?.link.isNullOrEmpty()) {
                GroupUpdater.startUpdate(newGroup, true)
            }
        } else {
            val entity = SagerDatabase.groupDao.getById(editingId)
            if (entity == null) {
                onMainDispatcher { finish() }
                return
            }
            val before = snapshotEditableState(entity, DataStore.rawGroupUrlTestUrl(entity.id))
            val wasUngrouped = entity.ungrouped
            val keepUserInfo = (entity.type == GroupType.SUBSCRIPTION &&
                    DataStore.groupType == GroupType.SUBSCRIPTION &&
                    entity.subscription?.link == DataStore.subscriptionLink)
            if (!keepUserInfo) {
                entity.subscription?.subscriptionUserinfo = "";
            }
            entity.serialize()
            if (wasUngrouped) {
                entity.ungrouped = true
                entity.type = GroupType.BASIC
                val customName = DataStore.groupName.trim()
                entity.name = if (customName.isBlank() || customName == getString(R.string.group_default)) null else customName
            }
            val after = snapshotEditableState(entity, DataStore.rawGroupUrlTestUrl(entity.id))
            if (before != after) {
                GroupManager.updateGroup(entity)
                // Changing only the subscription download route never needs a VPN restart.
                val routeOnly = before.copy(subUpdateModeOverride = after.subUpdateModeOverride) == after
                if (!routeOnly && DataStore.serviceState.canStop) {
                    SagerNet.reloadService()
                }
            }
        }

        onMainDispatcher { finish() }

    }

    val child by lazy { supportFragmentManager.findFragmentById(R.id.settings) as MyPreferenceFragmentCompat }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.profile_config_menu, menu)
        menu.findItem(R.id.action_delete)?.isVisible = editingGroupId != 0L && !isUngrouped
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val fragment = supportFragmentManager.findFragmentById(R.id.settings) as? MyPreferenceFragmentCompat
        return fragment?.onOptionsItemSelected(item) == true || super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        if (needSave()) {
            UnsavedChangesDialogFragment().apply { key() }.show(supportFragmentManager, null)
            return true
        }
        if (!super.onSupportNavigateUp()) finish()
        return true
    }

    override fun onDestroy() {
        DataStore.profileCacheStore.unregisterChangeListener(this)
        super.onDestroy()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key != Key.PROFILE_DIRTY) {
            DataStore.dirty = true
            restoredDirty = true
        }
    }

    class MyPreferenceFragmentCompat : PreferenceFragmentCompat() {

        var activity: GroupSettingsActivity? = null

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.preferenceDataStore = DataStore.profileCacheStore
            try {
                activity = (requireActivity() as GroupSettingsActivity).apply {
                    createPreferences(savedInstanceState, rootKey)
                }
                preferenceScreen?.enableMultiLineTitles()
            } catch (e: Exception) {
                Toast.makeText(
                    SagerNet.application,
                    "Error on createPreferences, please try again.",
                    Toast.LENGTH_SHORT
                ).show()
                Logs.e(e)
            }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)

            ViewCompat.setOnApplyWindowInsetsListener(listView, ListListener)
            setDivider(null)
            setDividerHeight(0)
            TelegramGroupedPreferenceDecoration.applyTo(listView, styleFormText = true)
            val host = activity ?: (requireActivity() as? GroupSettingsActivity)
            activity = host
            if (host != null) {
                if (!host.isRecreated) {
                    DataStore.dirty = host.initialDirty
                } else {
                    DataStore.dirty = host.restoredDirty || DataStore.dirty
                }
                DataStore.profileCacheStore.registerChangeListener(host)
            }
        }

        override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
            R.id.action_delete -> {
                val editingId = activity?.editingGroupId?.takeIf { it > 0L } ?: DataStore.editingId
                if (editingId == 0L) {
                    requireActivity().finish()
                } else {
                    DeleteConfirmationDialogFragment().apply {
                        arg(GroupIdArg(editingId))
                        key()
                    }.show(parentFragmentManager, null)
                }
                true
            }

            R.id.action_apply -> {
                val host = activity ?: (requireActivity() as? GroupSettingsActivity)
                runOnDefaultDispatcher {
                    host?.saveAndExit()
                }
                true
            }

            else -> false
        }

    }

    object PasswordSummaryProvider : Preference.SummaryProvider<EditTextPreference> {

        override fun provideSummary(preference: EditTextPreference): CharSequence {
            val text = preference.text
            return if (text.isNullOrBlank()) {
                preference.context.getString(androidx.preference.R.string.not_set)
            } else {
                "\u2022".repeat(text.length)
            }
        }

    }

    val selectProfileForAddFront = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profileId = it.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
            val profile = ProfileManager.getProfile(profileId) ?: return@runOnDefaultDispatcher
            DataStore.frontProxy = profile.id
            DataStore.frontProxyTmp = OutboundPreference.VALUE_SELECT_PROFILE.toInt()
            DataStore.dirty = true
            restoredDirty = true
            onMainDispatcher {
                if (::frontProxyPreference.isInitialized) {
                    frontProxyPreference.value = OutboundPreference.VALUE_SELECT_PROFILE
                }
            }
        }
    }

    val selectProfileForAddLanding = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (it.resultCode == Activity.RESULT_OK) runOnDefaultDispatcher {
            val profileId = it.data?.getLongExtra(ProfileSelectActivity.EXTRA_PROFILE_ID, 0L) ?: 0L
            val profile = ProfileManager.getProfile(profileId) ?: return@runOnDefaultDispatcher
            DataStore.landingProxy = profile.id
            DataStore.landingProxyTmp = OutboundPreference.VALUE_SELECT_PROFILE.toInt()
            DataStore.dirty = true
            restoredDirty = true
            onMainDispatcher {
                if (::landingProxyPreference.isInitialized) {
                    landingProxyPreference.value = OutboundPreference.VALUE_SELECT_PROFILE
                }
            }
        }
    }

}

/* 自定义服务器 DNS 的 UI 恢复时一并恢复此校验函数。
private fun isValidServerDns(raw: String): Boolean {
    val value = raw.trim()
    if (value.isEmpty()) return true
    if (value.any { it.isISOControl() || it.isWhitespace() }) return false

    if (value.contains("://")) {
        val scheme = value.substringBefore("://").lowercase()
        if (scheme !in setOf("https", "tls", "quic")) return false
        val rest = value.substringAfter("://")
        val host = rest.substringBefore("/").substringBefore("?")
        val bare = host.substringBeforeLast(":").trim('[', ']')
        return bare.isNotEmpty()
    }

    val host = value.substringBeforeLast(":").trim('[', ']')
    return host.isNotEmpty()
}
*/
