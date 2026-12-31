package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.*
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.databinding.LayoutGroupItemBinding
import io.nekohasekai.sagernet.fmt.internal.NodeSearchMatcher
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.toBytesString
import java.lang.NumberFormatException
import java.text.SimpleDateFormat
import java.util.*
import android.graphics.Color

class GroupFragment : ToolbarFragment(R.layout.layout_group),
    Toolbar.OnMenuItemClickListener {

    lateinit var activity: MainActivity
    lateinit var groupListView: RecyclerView
    lateinit var layoutManager: LinearLayoutManager
    lateinit var groupAdapter: GroupAdapter
    lateinit var undoManager: UndoSnackbarManager<ProxyGroup>

    private var currentSearchQuery: String = ""
    private var searchMenuItem: MenuItem? = null
    private var emptySearchView: TextView? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_group)
        toolbar.inflateMenu(R.menu.add_group_menu)
        toolbar.setOnMenuItemClickListener(this)
        emptySearchView = view.findViewById(R.id.empty_group_search_text)
        setupToolbarSearch()

        groupListView = view.findViewById(R.id.group_list)
        updateBottomPadding()
        layoutManager = FixedLinearLayoutManager(groupListView)
        groupListView.layoutManager = layoutManager
        groupAdapter = GroupAdapter()
        GroupManager.addListener(groupAdapter)
        groupListView.adapter = groupAdapter
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            groupListView.attachSmoothOverscroll()
        }

        undoManager = UndoSnackbarManager(activity, groupAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START
        ) {
            override fun getSwipeDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder
            ): Int {
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                if (currentSearchQuery.isNotBlank() || proxyGroup.ungrouped || proxyGroup.id in GroupUpdater.updating) {
                    return 0
                }
                return super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION) return
                val proxyGroup = (viewHolder as GroupHolder).proxyGroup
                groupAdapter.notifyItemChanged(index)
                requestDeleteGroup(proxyGroup, fromSwipe = true)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                groupAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                groupAdapter.commitMove()
            }
        }).attachToRecyclerView(groupListView)

    }

    private fun setupToolbarSearch() {
        val ctx = requireContext()
        val primaryTextColor = ctx.getColorAttr(android.R.attr.textColorPrimary)
        val secondaryTextColor = ctx.getColorAttr(android.R.attr.textColorSecondary)

        for (i in 0 until toolbar.menu.size()) {
            toolbar.menu.getItem(i).icon?.let { icon ->
                val tinted = icon.mutate()
                DrawableCompat.setTint(tinted, primaryTextColor)
                toolbar.menu.getItem(i).icon = tinted
            }
        }

        val item = toolbar.menu.findItem(R.id.action_search) ?: return
        searchMenuItem = item
        val searchView = item.actionView as? SearchView ?: return
        searchView.queryHint = getString(R.string.group_search_hint)
        searchView.maxWidth = Int.MAX_VALUE
        val editText = searchView.findViewById<SearchView.SearchAutoComplete>(androidx.appcompat.R.id.search_src_text)
        editText?.setTextColor(primaryTextColor)
        editText?.setHintTextColor(secondaryTextColor)
        searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_button)?.setColorFilter(primaryTextColor)
        searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon)?.setColorFilter(secondaryTextColor)
        searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)?.setColorFilter(primaryTextColor)

        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                currentSearchQuery = query.orEmpty()
                if (::groupAdapter.isInitialized) {
                    groupAdapter.applyFilter(currentSearchQuery)
                }
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                currentSearchQuery = newText.orEmpty()
                if (::groupAdapter.isInitialized) {
                    groupAdapter.applyFilter(currentSearchQuery)
                }
                return true
            }
        })

        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(menuItem: MenuItem): Boolean {
                toolbar.menu.findItem(R.id.action_update_all)?.isVisible = false
                toolbar.menu.findItem(R.id.action_new_group)?.isVisible = false
                return true
            }

            override fun onMenuItemActionCollapse(menuItem: MenuItem): Boolean {
                toolbar.menu.findItem(R.id.action_update_all)?.isVisible = true
                toolbar.menu.findItem(R.id.action_new_group)?.isVisible = true
                currentSearchQuery = ""
                if (::groupAdapter.isInitialized) {
                    groupAdapter.applyFilter("")
                }
                return true
            }
        })
    }

    override fun onBackPressed(): Boolean {
        val item = searchMenuItem
        if (item != null && item.isActionViewExpanded) {
            item.collapseActionView()
            return true
        }
        return super.onBackPressed()
    }

    fun updateBottomPadding() {
        if (!::groupListView.isInitialized) return
        groupListView.clipToPadding = false
        groupListView.updatePadding(bottom = dp2px(if (DataStore.showBottomBar) 80 else 4))
    }

    private fun requestDeleteGroup(proxyGroup: ProxyGroup, fromSwipe: Boolean) {
        if (proxyGroup.ungrouped) return
        val groupId = proxyGroup.id
        runOnDefaultDispatcher {
            val activeId = DataStore.currentProfile.takeIf { it > 0L } ?: DataStore.selectedProxy
            val activeProxy = if (activeId > 0L) SagerDatabase.proxyDao.getById(activeId) else null
            if (DataStore.serviceState != BaseService.State.Stopped && activeProxy?.groupId == groupId) {
                onMainDispatcher {
                    if (!isAdded) return@onMainDispatcher
                    alert(getString(R.string.cannot_delete_active_group)).tryToShow()
                }
                return@runOnDefaultDispatcher
            }
            val count = SagerDatabase.proxyDao.countByGroup(groupId).toInt()
            onMainDispatcher {
                if (!isAdded) return@onMainDispatcher
                if (!fromSwipe || DataStore.confirmProfileDelete) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.delete)
                        .setMessage(getString(R.string.group_delete_confirm_detail, proxyGroup.displayName(), count))
                        .setPositiveButton(R.string.yes) { _, _ -> performDeleteGroup(proxyGroup) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .let { builder ->
                            io.nekohasekai.sagernet.ui.motion.SmoothMotion.run { builder.showSmooth() }
                        }
                } else {
                    performDeleteGroup(proxyGroup)
                }
            }
        }
    }

    private fun performDeleteGroup(proxyGroup: ProxyGroup) {
        val groupId = proxyGroup.id
        undoManager.flush()
        runOnDefaultDispatcher {
            if (DataStore.selectedProxy > 0L) {
                val currentProxy = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                if (currentProxy != null && currentProxy.groupId == groupId) {
                    val fallback = SagerDatabase.proxyDao.getAll().firstOrNull {
                        it.groupId != groupId && !DataStore.isGroupDisabled(it.groupId)
                    }
                    DataStore.selectedProxy = fallback?.id ?: 0L
                }
            }
            if (DataStore.selectedGroup == groupId) {
                val remaining = SagerDatabase.groupDao.allGroups().filter { it.id != groupId }
                DataStore.selectedGroup = remaining.firstOrNull()?.id ?: 0L
            }
            GroupManager.deleteGroup(groupId)
            onMainDispatcher {
                safeSnackbar(getString(R.string.group_deleted, proxyGroup.displayName()))
            }
        }
    }

    private var lastCompactGroupCards: Boolean? = null
    private val disabledById = HashMap<Long, Boolean>()

    override fun onResume() {
        super.onResume()
        if (::groupAdapter.isInitialized) {
            val compact = DataStore.compactGroupCards
            val changed = lastCompactGroupCards != null && lastCompactGroupCards != compact
            lastCompactGroupCards = compact
            if (changed) groupAdapter.notifyDataSetChanged()
        }
        SubscriptionUpdater.checkPendingUpdates(onlyIfConnected = false)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_group -> {
                startActivity(Intent(context, GroupSettingsActivity::class.java))
            }

            R.id.action_update_all -> {
                MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                    .setMessage(R.string.update_all_subscription)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            SagerDatabase.groupDao.allGroups().filter { it.type == GroupType.SUBSCRIPTION }.forEach { group ->
                                GroupUpdater.startUpdate(group, true)
                            }
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
        }
        return true
    }

    private lateinit var selectedGroup: ProxyGroup

    private val exportProfiles =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    val profiles = SagerDatabase.proxyDao.getByGroup(selectedGroup.id)
                    val links = profiles.joinToString("\n") { it.toStdLink(compact = true) }
                    try {
                        val resolver = (context ?: MessageStore.getCurrentActivity() ?: SagerNet.application).contentResolver
                        resolver.openOutputStream(data)!!.bufferedWriter().use {
                            it.write(links)
                        }
                        onMainDispatcher {
                            safeSnackbar(R.string.action_export_msg)
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            safeSnackbar(e.readableMessage)
                        }
                    }

                }
            }
        }

    inner class GroupAdapter : RecyclerView.Adapter<GroupHolder>(),
        GroupManager.Listener,
        UndoSnackbarManager.Interface<ProxyGroup> {

        private val allGroups = ArrayList<ProxyGroup>()
        private val groupMemberNames = HashMap<Long, List<String>>()
        val groupList = ArrayList<ProxyGroup>()
        private var hasLoaded = false

        fun applyFilter(query: String) {
            val trimmed = query.trim()
            groupList.clear()
            if (trimmed.isEmpty()) {
                groupList.addAll(allGroups)
            } else {
                val tokens = NodeSearchMatcher.tokenizeQuery(trimmed)
                for (group in allGroups) {
                    val members = groupMemberNames[group.id].orEmpty()
                    if (NodeSearchMatcher.matchesGroupSearch(group.displayName(), members, tokens)) {
                        groupList.add(group)
                    }
                }
            }
            val showEmpty = hasLoaded && trimmed.isNotEmpty() && groupList.isEmpty()
            emptySearchView?.isVisible = showEmpty
            if (showEmpty) {
                emptySearchView?.text = getString(R.string.group_search_empty, trimmed)
            }
            groupListView.post {
                notifyDataSetChanged()
            }
        }

        suspend fun reload() {
            // 自动清理历史遗留的多余空未分组（老版本升级容错）
            val allInDb = SagerDatabase.groupDao.allGroups()
            val ungroupedInDb = allInDb.filter { it.ungrouped }
            if (ungroupedInDb.size > 1) {
                for (ug in ungroupedInDb) {
                    if (SagerDatabase.proxyDao.countByGroup(ug.id) == 0L && SagerDatabase.groupDao.allGroups().filter { it.ungrouped }.size > 1) {
                        SagerDatabase.groupDao.deleteById(ug.id)
                        HomeGroupState(ug.id).clear()
                    }
                }
            }
            val groups = SagerDatabase.groupDao.allGroups().toMutableList()
            if (groups.size > 1) {
                groups.removeAll { it.ungrouped && SagerDatabase.proxyDao.countByGroup(it.id) == 0L }
            }
            val disabled = groups.associate { it.id to DataStore.isGroupDisabled(it.id) }
            val memberNamesMap = HashMap<Long, List<String>>(groups.size)
            for (g in groups) {
                val names = runCatching {
                    SagerDatabase.proxyDao.getByGroup(g.id).mapNotNull { it.displayName() }
                }.getOrDefault(emptyList())
                memberNamesMap[g.id] = names
            }
            onMainDispatcher {
                allGroups.clear()
                allGroups.addAll(groups)
                groupMemberNames.clear()
                groupMemberNames.putAll(memberNamesMap)
                // A switch pressed while the names were loading wins over the snapshot.
                disabled.forEach { (id, value) -> disabledById.getOrPut(id) { value } }
                hasLoaded = true
                applyFilter(currentSearchQuery)
            }
        }

        init {
            setHasStableIds(true)

            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupHolder {
            return GroupHolder(LayoutGroupItemBinding.inflate(layoutInflater, parent, false))
        }

        override fun onBindViewHolder(holder: GroupHolder, position: Int) {
            holder.bind(groupList[position])
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        private val updated = HashSet<ProxyGroup>()

        fun move(from: Int, to: Int) {
            val first = groupList[from]
            var previousOrder = first.userOrder
            val (step, range) = if (from < to) Pair(1, from until to) else Pair(
                -1, to + 1 downTo from
            )
            for (i in range) {
                val next = groupList[i + step]
                val order = next.userOrder
                next.userOrder = previousOrder
                previousOrder = order
                groupList[i] = next
                updated.add(next)
            }
            first.userOrder = previousOrder
            groupList[to] = first
            updated.add(first)
            if (currentSearchQuery.isBlank()) {
                allGroups.clear()
                allGroups.addAll(groupList)
            }
            notifyItemMoved(from, to)
        }

        fun commitMove() = runOnDefaultDispatcher {
            updated.forEach { SagerDatabase.groupDao.updateGroup(it) }
            updated.clear()
        }

        fun remove(index: Int) {
            val removed = groupList.removeAt(index)
            allGroups.removeAll { it.id == removed.id }
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, ProxyGroup>>) {
            for ((index, item) in actions) {
                val safeIndex = index.coerceIn(0, groupList.size)
                groupList.add(safeIndex, item)
                if (allGroups.none { it.id == item.id }) {
                    allGroups.add(item)
                }
                notifyItemInserted(safeIndex)
            }
        }

        override fun commit(actions: List<Pair<Int, ProxyGroup>>) {
            val groups = actions.map { it.second }
            runOnDefaultDispatcher {
                GroupManager.deleteGroup(groups)
                reload()
            }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            reload()
            delay(300L)

            onMainDispatcher {
                undoManager.flush()
                if (group.type == GroupType.SUBSCRIPTION) {
                    GroupUpdater.startUpdate(group, true)
                }
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            val remaining = runCatching { SagerDatabase.groupDao.allGroups().size }.getOrDefault(0)
            onMainDispatcher {
                undoManager.flush()
                allGroups.removeAll { it.id == groupId }
                groupMemberNames.remove(groupId)
                disabledById.remove(groupId)
                val index = groupList.indexOfFirst { it.id == groupId }
                if (index == -1) return@onMainDispatcher
                if (remaining <= 2) {
                    runOnDefaultDispatcher {
                        reload()
                    }
                } else {
                    groupList.removeAt(index)
                    notifyItemRemoved(index)
                }
            }
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            val memberNames = runCatching {
                SagerDatabase.proxyDao.getByGroup(group.id).mapNotNull { it.displayName() }
            }.getOrDefault(emptyList())
            onMainDispatcher {
                val allIdx = allGroups.indexOfFirst { it.id == group.id }
                if (allIdx == -1) {
                    runOnDefaultDispatcher { reload() }
                    return@onMainDispatcher
                }
                allGroups[allIdx] = group
                groupMemberNames[group.id] = memberNames
                val index = groupList.indexOfFirst { it.id == group.id }
                if (index != -1) {
                    groupList[index] = group
                }
                undoManager.flush()
                if (currentSearchQuery.isNotBlank()) {
                    applyFilter(currentSearchQuery)
                } else if (index != -1) {
                    notifyItemChanged(index)
                }
            }
        }

        override suspend fun groupUpdated(groupId: Long) {
            val memberNames = runCatching {
                SagerDatabase.proxyDao.getByGroup(groupId).mapNotNull { it.displayName() }
            }.getOrDefault(emptyList())
            onMainDispatcher {
                if (allGroups.none { it.id == groupId }) {
                    runOnDefaultDispatcher { reload() }
                    return@onMainDispatcher
                }
                groupMemberNames[groupId] = memberNames
                val index = groupList.indexOfFirst { it.id == groupId }
                if (currentSearchQuery.isNotBlank()) {
                    applyFilter(currentSearchQuery)
                } else if (index != -1) {
                    notifyItemChanged(index)
                }
            }
        }

    }

    override fun onDestroy() {
        if (::groupAdapter.isInitialized) {
            GroupManager.removeListener(groupAdapter)
        }

        super.onDestroy()

        if (!::undoManager.isInitialized) return
        undoManager.flush()
    }

    inner class GroupHolder(binding: LayoutGroupItemBinding) :
        RecyclerView.ViewHolder(binding.root),
        PopupMenu.OnMenuItemClickListener {

        lateinit var proxyGroup: ProxyGroup
        val groupName = binding.groupName
        val groupStatus = binding.groupStatus
        val groupTraffic = binding.groupTraffic
        val groupTrafficProgress = binding.groupTrafficProgress
        val groupUser = binding.groupUser
        val editButton = binding.edit
        val optionsButton = binding.options
        val updateButton = binding.groupUpdate
        val subscriptionUpdateProgress = binding.subscriptionUpdateProgress

        override fun onMenuItemClick(item: MenuItem): Boolean {

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                safeSnackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
            }

            when (item.itemId) {
                R.id.action_universal_qr -> {
                    QRCodeDialog(
                        proxyGroup.toUniversalLink(), proxyGroup.displayName()
                    ).showAllowingStateLoss(parentFragmentManager)
                }

                R.id.action_universal_clipboard -> {
                    export(proxyGroup.toUniversalLink())
                }

                R.id.action_export_clipboard -> {
                    runOnDefaultDispatcher {
                        val profiles = SagerDatabase.proxyDao.getByGroup(selectedGroup.id)
                        val links = profiles.joinToString("\n") { it.toStdLink(compact = true) }
                        onMainDispatcher {
                            SagerNet.trySetPrimaryClip(links)
                            safeSnackbar(R.string.copy_toast_msg)
                        }
                    }
                }

                R.id.action_export_file -> {
                    startFilesForResult(exportProfiles, "profiles_${proxyGroup.displayName()}.txt")
                }

                R.id.action_toggle_group_disabled -> {
                    val currentDisabled = DataStore.isGroupDisabled(proxyGroup.id)
                    val newDisabled = !currentDisabled
                    DataStore.setGroupDisabled(proxyGroup.id, newDisabled)
                    disabledById[proxyGroup.id] = newDisabled
                    groupAdapter.notifyItemChanged(bindingAdapterPosition)
                    val msg = if (newDisabled) R.string.subscription_disabled else R.string.subscription_enabled
                    safeSnackbar(msg)
                    runOnDefaultDispatcher {
                        if (newDisabled && DataStore.selectedProxy > 0L) {
                            val currentProxy = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                            if (currentProxy != null && currentProxy.groupId == proxyGroup.id) {
                                val fallback = SagerDatabase.proxyDao.getAll().firstOrNull { !DataStore.isGroupDisabled(it.groupId) }
                                DataStore.selectedProxy = fallback?.id ?: 0L
                            }
                        }
                        GroupManager.postReload(proxyGroup.id)
                    }
                }

                R.id.action_clear -> {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.confirm)
                        .setMessage(R.string.clear_profiles_message)
                        .setPositiveButton(R.string.yes) { _, _ ->
                            runOnDefaultDispatcher {
                                GroupManager.clearGroup(proxyGroup.id)
                                groupAdapter.reload()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }

                R.id.action_delete_group -> {
                    requestDeleteGroup(proxyGroup, fromSwipe = false)
                }
            }

            return true
        }

        private fun formatRelativeTime(seconds: Long): String {
            if (seconds <= 0L) return getString(R.string.group_status_empty_subscription)
            val diffSec = (System.currentTimeMillis() / 1000L) - seconds
            return when {
                diffSec < 60L -> getString(R.string.strategy_time_just_now)
                diffSec < 3600L -> getString(R.string.msg_minutes_ago, diffSec / 60)
                diffSec < 86400L -> getString(R.string.msg_hours_ago, diffSec / 3600)
                diffSec < 30L * 86400L -> getString(R.string.msg_days_ago, diffSec / 86400)
                else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(seconds * 1000L))
            }
        }

        private fun renderSubscriptionInfo(
            expireMillis: Long,
            usedBytes: Long,
            totalBytes: Long,
            lastUpdatedSec: Long,
            fallbackTrafficStr: String? = null,
            fallbackUsedStr: String? = null
        ) {
            val secondaryColor = itemView.context.getColorAttr(android.R.attr.textColorSecondary)
            val isExpired = expireMillis > 0L && System.currentTimeMillis() > expireMillis

            if (expireMillis > 0L) {
                val dateStr = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0] ?: Locale.getDefault()).format(Date(expireMillis))
                if (isExpired) {
                    groupUser.text = getString(R.string.msg_plan_expired, dateStr)
                    groupUser.setTextColor(Color.parseColor("#E53935"))
                } else {
                    groupUser.text = getString(R.string.msg_plan_expires, dateStr)
                    groupUser.setTextColor(secondaryColor)
                }
            } else {
                groupUser.text = getString(R.string.msg_plan_unlimited)
                groupUser.setTextColor(secondaryColor)
            }

            if (totalBytes > 0L) {
                groupTrafficProgress.isVisible = true
                val percent = ((usedBytes.toDouble() / totalBytes.toDouble()) * 100).toInt().coerceIn(0, 100)
                groupTrafficProgress.progress = percent
                if (isExpired || percent >= 90) {
                    groupTrafficProgress.setIndicatorColor(Color.parseColor("#E53935"))
                } else {
                    groupTrafficProgress.setIndicatorColor(itemView.context.getColorAttr(R.attr.colorPrimary))
                }
            } else {
                groupTrafficProgress.isGone = true
            }

            val usageStr = if (totalBytes > 0L) {
                "${usedBytes.toBytesString()} / ${totalBytes.toBytesString()}"
            } else if (usedBytes > 0L) {
                getString(R.string.msg_usage_unlimited, usedBytes.toBytesString())
            } else if (fallbackTrafficStr != null) {
                if (fallbackUsedStr != null) "$fallbackUsedStr / $fallbackTrafficStr" else fallbackTrafficStr
            } else {
                getString(R.string.msg_unlimited)
            }

            val timeStr = if (lastUpdatedSec > 0L) {
                formatRelativeTime(lastUpdatedSec)
            } else {
                getString(R.string.group_status_empty_subscription)
            }

            groupStatus.text = if (totalBytes > 0L || usedBytes > 0L || fallbackTrafficStr != null || lastUpdatedSec > 0L) {
                "$usageStr · $timeStr"
            } else {
                getString(R.string.group_status_empty_subscription)
            }
        }

        private fun renderBasicInfo(size: Long) {
            val secondaryColor = itemView.context.getColorAttr(android.R.attr.textColorSecondary)
            groupUser.setText(R.string.group_local_configuration)
            groupUser.setTextColor(secondaryColor)
            groupTrafficProgress.isGone = true
            groupStatus.text = if (size == 0L) {
                getString(R.string.group_status_empty)
            } else {
                getString(R.string.group_status_proxies, size)
            }
        }

        fun bind(group: ProxyGroup) {
            proxyGroup = group

            itemView.setOnClickListener { }

            val isDisabled = disabledById[proxyGroup.id] == true
            editButton.isVisible = true
            updateButton.isInvisible = proxyGroup.type != GroupType.SUBSCRIPTION
            val label = proxyGroup.groupLabel(groupName.context)
            groupName.text = if (isDisabled) "$label ${getString(R.string.group_disabled_status)}" else label
            itemView.alpha = if (isDisabled) 0.6f else 1.0f

            editButton.setOnClickListener {
                startActivity(Intent(it.context, GroupSettingsActivity::class.java).apply {
                    putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                })
            }

            updateButton.setOnClickListener {
                GroupUpdater.startUpdate(proxyGroup, true)
            }

            optionsButton.setOnClickListener {
                selectedGroup = proxyGroup

                val popup = PopupMenu(requireContext(), it)
                popup.menuInflater.inflate(R.menu.group_action_menu, popup.menu)

                popup.menu.findItem(R.id.action_toggle_group_disabled)?.title =
                    getString(if (isDisabled) R.string.group_enable else R.string.group_disable)

                if (proxyGroup.type != GroupType.SUBSCRIPTION) {
                    popup.menu.removeItem(R.id.action_share_subscription)
                }
                popup.setOnMenuItemClickListener(this)
                moe.matsuri.nb4a.ui.MenuScrimHelper.showPopupMenuWithScrim(
                    popup = popup,
                    activity = activity,
                    anchor = it,
                    gravity = Gravity.END,
                    onItemSelected = this,
                )
            }

            if (proxyGroup.id in GroupUpdater.updating) {
                subscriptionUpdateProgress.isVisible = true

                if (!GroupUpdater.progress.containsKey(proxyGroup.id)) {
                    subscriptionUpdateProgress.isIndeterminate = true
                } else {
                    subscriptionUpdateProgress.isIndeterminate = false
                    GroupUpdater.progress[proxyGroup.id]?.let {
                        subscriptionUpdateProgress.max = it.max
                        subscriptionUpdateProgress.progress = it.progress
                    }
                }

                updateButton.isInvisible = true
                editButton.isGone = true
            } else {
                subscriptionUpdateProgress.isVisible = false
                updateButton.isInvisible = proxyGroup.type != GroupType.SUBSCRIPTION
                editButton.isVisible = true
            }

            if (proxyGroup.type == GroupType.SUBSCRIPTION) {
                if (!(lastCompactGroupCards ?: DataStore.compactGroupCards)) {
                    groupTrafficProgress.isGone = true
                    val subscription = proxyGroup.subscription
                    groupUser.text = subscription?.link.orEmpty()
                    groupUser.setTextColor(itemView.context.getColorAttr(android.R.attr.textColorSecondary))
                    runOnDefaultDispatcher {
                        val size = SagerDatabase.proxyDao.countByGroup(group.id)
                        val timeStr = if (subscription?.lastUpdated != null && subscription.lastUpdated > 0) {
                            formatRelativeTime(subscription.lastUpdated.toLong())
                        } else ""
                        val countStr = getString(R.string.group_status_proxies, size)
                        onMainDispatcher {
                            groupStatus.text = if (timeStr.isNotEmpty()) "$countStr · $timeStr" else countStr
                        }
                    }
                    return
                }

                val subscription = proxyGroup.subscription
                var usedBytes = 0L
                var totalBytes = 0L
                var expireMillis = 0L
                val lastUpdatedSec = subscription?.lastUpdated?.toLong() ?: 0L

                if (subscription != null) {
                    if (!subscription.subscriptionUserinfo.isNullOrBlank()) {
                        val info = subscription.subscriptionUserinfo
                        fun extract(pattern: String): Long {
                            return Regex(pattern, RegexOption.IGNORE_CASE).find(info)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                        }
                        val up = extract("upload=([0-9]+)")
                        val down = extract("download=([0-9]+)")
                        usedBytes = up + down
                        totalBytes = extract("total=([0-9]+)")
                        val exp = extract("expire=([0-9]+)")
                        if (exp > 0L) {
                            expireMillis = if (exp > 100_000_000_000L) exp else exp * 1000L
                        }
                    } else if (subscription.bytesUsed != null || subscription.bytesRemaining != null) {
                        usedBytes = subscription.bytesUsed ?: 0L
                        totalBytes = (subscription.bytesUsed ?: 0L) + (subscription.bytesRemaining ?: 0L)
                        if (subscription.expiryDate != null && subscription.expiryDate > 0) {
                            val exp = subscription.expiryDate.toLong()
                            expireMillis = if (exp > 100_000_000_000L) exp else exp * 1000L
                        }
                    }
                }

                renderSubscriptionInfo(expireMillis, usedBytes, totalBytes, lastUpdatedSec)

                runOnDefaultDispatcher {
                    val size = SagerDatabase.proxyDao.countByGroup(group.id)
                    var fallbackExpireMillis = expireMillis
                    var fallbackTrafficStr: String? = null
                    var fallbackUsedStr: String? = null

                    if (usedBytes == 0L && totalBytes == 0L && expireMillis <= 0L && size > 0L) {
                        val expireRegex = Regex(".*(?:套餐到期|到期时间|过期时间|到期)[：:]\\s*([0-9]{4}[-/][0-9]{2}[-/][0-9]{2})", RegexOption.IGNORE_CASE)
                        val trafficRegex = Regex(".*(?:剩余流量|可用流量|剩余)[：:]\\s*([0-9.]+\\s*[KMGT]?B|无限|不限|不限量)", RegexOption.IGNORE_CASE)
                        val usedRegex = Regex(".*(?:已用流量|已用|已使用)[：:]\\s*([0-9.]+\\s*[KMGT]?B)", RegexOption.IGNORE_CASE)
                        val allGroupProfiles = SagerDatabase.proxyDao.getByGroup(group.id)
                        for (p in allGroupProfiles) {
                            val name = p.displayName()
                            if (fallbackExpireMillis <= 0L) {
                                val m = expireRegex.find(name)
                                if (m != null) {
                                    try {
                                        val dateStr = m.groupValues[1].replace('/', '-')
                                        fallbackExpireMillis = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(dateStr)?.time ?: 0L
                                    } catch (_: Throwable) {}
                                }
                            }
                            if (fallbackTrafficStr == null) {
                                val m = trafficRegex.find(name)
                                if (m != null) {
                                    fallbackTrafficStr = m.groupValues[1].trim()
                                }
                            }
                            if (fallbackUsedStr == null) {
                                val m = usedRegex.find(name)
                                if (m != null) {
                                    fallbackUsedStr = m.groupValues[1].trim()
                                }
                            }
                        }
                    }

                    if (fallbackExpireMillis != expireMillis || fallbackTrafficStr != null || fallbackUsedStr != null) {
                        onMainDispatcher {
                            if (proxyGroup.id != group.id) return@onMainDispatcher
                            renderSubscriptionInfo(
                                fallbackExpireMillis,
                                usedBytes,
                                totalBytes,
                                lastUpdatedSec,
                                fallbackTrafficStr,
                                fallbackUsedStr
                            )
                        }
                    }
                }
            } else {
                renderBasicInfo(0L)
                runOnDefaultDispatcher {
                    val size = SagerDatabase.proxyDao.countByGroup(group.id)
                    onMainDispatcher {
                        if (proxyGroup.id != group.id) return@onMainDispatcher
                        renderBasicInfo(size)
                    }
                }
            }

        }
    }

}