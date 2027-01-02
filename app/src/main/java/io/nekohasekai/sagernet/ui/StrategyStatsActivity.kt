// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.bg.StrategyGroupSnapshot
import io.nekohasekai.sagernet.bg.StrategyMemberSnapshot
import io.nekohasekai.sagernet.bg.StrategyMemberSnapshot.LatencyState
import io.nekohasekai.sagernet.bg.StrategySnapshot
import io.nekohasekai.sagernet.bg.StrategySnapshotHelper
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.ActivityStrategyStatsBinding
import io.nekohasekai.sagernet.databinding.ItemStrategyMemberBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ui.profile.BalancerSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ProfileSettingsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class StrategyStatsActivity : ThemedActivity(), SagerConnection.Callback {

    companion object {
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_GROUP_ID = "group_id"
        private const val PAYLOAD_TIME = "time"

        private fun bindLatency(view: TextView, member: StrategyMemberSnapshot, checking: Boolean) {
            val context = view.context
            when (val state = member.latencyState(checking)) {
                LatencyState.UNAVAILABLE -> {
                    view.setText(R.string.unavailable)
                    view.setTextColor(context.getColour(R.color.material_red_500))
                }
                LatencyState.MEASURED -> {
                    view.text = context.getString(R.string.strategy_latency_ms, member.delay)
                    view.setTextColor(StrategySnapshot.resolveLatencyColor(context, member.delay))
                }
                else -> {
                    view.setText(when (state) {
                        LatencyState.CHECKING -> R.string.strategy_member_checking
                        LatencyState.NO_DELAY -> R.string.strategy_no_delay
                        else -> R.string.strategy_untested
                    })
                    view.setTextColor(context.getColorAttr(android.R.attr.textColorSecondary))
                }
            }
        }
    }

    private lateinit var binding: ActivityStrategyStatsBinding
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
    private lateinit var memberAdapter: StrategyMemberAdapter

    private var currentSnapshot: StrategyGroupSnapshot? = null
    private var snapshotReceivedAtMs: Long = 0L
    private var refreshJob: Job? = null
    private var actionVersion = 0L
    private var tickerJob: Job? = null
    private var groupNamesJob: Job? = null
    private var checkingNow = false
    private var pinUpdating = false
    private var activityVisible = false
    private var sortByLatency = true
    private var fallbackEditProfileId = 0L
    private var fallbackEditGroupId = 0L
    private var memberGroupNames: Map<Long, String> = emptyMap()
    private var loadedGroupProfileIds: Set<Long> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStrategyStatsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        fallbackEditProfileId = intent.getLongExtra(EXTRA_PROFILE_ID, 0L)
        fallbackEditGroupId = intent.getLongExtra(EXTRA_GROUP_ID, 0L)

        setSupportActionBar(binding.toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }

        ViewCompat.setOnApplyWindowInsetsListener(binding.strategyContent) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.updatePadding(left = navBars.left, right = navBars.right, bottom = navBars.bottom + dp2px(8))
            insets
        }

        val accent = getColorAttr(R.attr.colorPrimary)
        binding.locateIcon.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(accent, 22))
        }
        binding.btnCheckAll.backgroundTintList = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(ColorUtils.setAlphaComponent(accent, 12), ColorUtils.setAlphaComponent(accent, 32)),
        )
        // Keep the summary fixed unless a short window or large text leaves less than two rows.
        binding.summaryBar.addOnLayoutChangeListener { bar, _, _, _, _, _, _, _, _ ->
            val content = binding.strategyContent
            val room = content.height - content.paddingBottom - bar.height
            val params = binding.summaryCard.layoutParams as AppBarLayout.LayoutParams
            val flags = if (room < dp2px(104)) {
                AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL or AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
            } else 0
            if (params.scrollFlags != flags) {
                params.scrollFlags = flags
                binding.summaryCard.layoutParams = params
                if (flags == 0) binding.summaryBar.setExpanded(true, false)
            }
        }
        binding.locateMember.setOnClickListener { locateCurrentMember() }
        memberAdapter = StrategyMemberAdapter(::onMemberClicked)
        binding.recyclerStrategyMembers.apply {
            layoutManager = LinearLayoutManager(this@StrategyStatsActivity)
            adapter = memberAdapter
            itemAnimator = null
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) alignFirstRow(recyclerView)
                }
            })
        }

        sortByLatency = DataStore.getStrategyStatsSortByLatency()
        binding.btnToggleSort.setOnClickListener {
            if (currentSnapshot?.latencyOnly != false) return@setOnClickListener
            sortByLatency = !sortByLatency
            DataStore.setStrategyStatsSortByLatency(sortByLatency)
            updateSortButtonState()
            currentSnapshot?.let { renderMemberList(it) }
        }
        binding.btnCheckAll.setOnClickListener { triggerCheckAll() }
        binding.btnRestoreAuto.setOnClickListener { triggerRestoreAuto() }

        connection.connect(this, this)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.strategy_stats_menu, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val editItem = menu.findItem(R.id.action_edit_strategy)
        val snap = currentSnapshot
        val canEdit = (snap?.canEdit == true) || fallbackEditProfileId > 0L || fallbackEditGroupId > 0L
        editItem?.isVisible = canEdit
        editItem?.isEnabled = canEdit

        val clearItem = menu.findItem(R.id.action_clear_learned)
        val learnEnabled = snap?.learnEnabled == true
        clearItem?.isVisible = learnEnabled
        clearItem?.isEnabled = learnEnabled && (snap?.learnedSiteCount ?: 0) > 0
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_edit_strategy -> {
                openStrategyEditor()
                true
            }
            R.id.action_clear_learned -> {
                triggerClearLearned()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun openStrategyEditor() {
        val snap = currentSnapshot
        val profileId = snap?.editProfileId?.takeIf { it > 0L } ?: fallbackEditProfileId
        val groupId = snap?.editGroupId?.takeIf { it > 0L } ?: fallbackEditGroupId
        when {
            profileId > 0L -> startActivity(
                Intent(this, BalancerSettingsActivity::class.java)
                    .putExtra(ProfileSettingsActivity.EXTRA_PROFILE_ID, profileId)
            )

            groupId > 0L -> startActivity(
                Intent(this, GroupSettingsActivity::class.java)
                    .putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, groupId)
            )
        }
    }

    override fun onStart() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_STRATEGY_FOREGROUND)
        super.onStart()
    }

    override fun onResume() {
        super.onResume()
        activityVisible = true
        refreshSnapshot()
        startTicker()
    }

    override fun onPause() {
        activityVisible = false
        refreshJob?.cancel()
        tickerJob?.cancel()
        tickerJob = null
        super.onPause()
    }

    override fun onStop() {
        connection.updateConnectionId(SagerConnection.CONNECTION_ID_MAIN_ACTIVITY_BACKGROUND)
        super.onStop()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        groupNamesJob?.cancel()
        tickerJob = null
        connection.disconnect(this)
        super.onDestroy()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = lifecycleScope.launch {
            var tickCount = 0
            while (isActive && activityVisible) {
                delay(1000L)
                tickCount++
                if (checkingNow || pinUpdating) continue
                val snap = currentSnapshot
                val countdownHitZero = snap != null && snap.nextCheckSec > 0 && remainingNextCheckSec(snap) <= 0
                val coreChecking = snap?.checking == true
                if (coreChecking || tickCount % 3 == 0 || countdownHitZero) {
                    refreshSnapshot()
                } else if (snap != null) {
                    renderTimes(snap)
                    val itemCount = memberAdapter.itemCount
                    if (itemCount > 0) {
                        memberAdapter.notifyItemRangeChanged(0, itemCount, PAYLOAD_TIME)
                    }
                }
            }
        }
    }

    override fun onServiceConnected(service: ISagerNetService) {
        refreshSnapshot()
    }

    override fun onServiceDisconnected() {
        renderEmpty()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        if (state.started) {
            refreshSnapshot()
        } else {
            renderEmpty()
        }
    }

    override fun cbSelectorUpdate(id: Long) {
        refreshSnapshot()
    }

    private fun refreshSnapshot() {
        val service = connection.service
        if (service == null || !DataStore.serviceState.started) {
            renderEmpty()
            return
        }
        if (!activityVisible || checkingNow || pinUpdating || refreshJob?.isActive == true) return
        refreshJob = lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { service.getActiveStrategySnapshotJson() }.getOrNull()
            }
            if (raw == null && currentSnapshot != null) return@launch
            val snap = StrategySnapshot.parse(raw)
            if (snap == null) renderEmpty() else renderSnapshot(snap)
        }
    }

    private fun triggerCheckAll() {
        val service = connection.service ?: return
        val group = currentSnapshot ?: return
        if (checkingNow || group.checking || pinUpdating || !DataStore.serviceState.started) return
        refreshJob?.cancel()
        val version = ++actionVersion
        checkingNow = true
        updateCheckButtonState(coreChecking = true)
        lifecycleScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    StrategySnapshot.parse(runCatching { service.checkActiveStrategyNowJson() }.getOrNull())
                }
                // A later lock or a service change supersedes this check's snapshot.
                if (version != actionVersion || service !== connection.service) return@launch
                if (snap == null || snap.strategyKey != group.strategyKey) {
                    Toast.makeText(this@StrategyStatsActivity, R.string.strategy_check_failed, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                renderSnapshot(snap)
                if (!snap.checking) {
                    val total = snap.totalCount.coerceAtLeast(snap.members.size)
                    val result = getString(R.string.strategy_check_done, total, snap.availableCount.coerceIn(0, total))
                    Toast.makeText(this@StrategyStatsActivity, result, Toast.LENGTH_SHORT).show()
                }
            } finally {
                checkingNow = false
                updateCheckButtonState(coreChecking = currentSnapshot?.checking == true)
                if (version != actionVersion) refreshSnapshot()
            }
        }
    }

    private fun onMemberClicked(member: StrategyMemberSnapshot) {
        if (member.profileId <= 0L) {
            Toast.makeText(this, R.string.strategy_pin_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val group = currentSnapshot ?: return
        if (pinUpdating || group.pinnedProfileId == member.profileId) return
        if (group.members.none { it.profileId == member.profileId && it.tag == member.tag }) {
            Toast.makeText(this, R.string.strategy_missing_member, Toast.LENGTH_SHORT).show()
            return
        }
        updatePin(member.profileId, getString(R.string.strategy_pin_applied, member.name))
    }

    private fun triggerRestoreAuto() = updatePin(0L, getString(R.string.strategy_pin_restored))

    private fun triggerClearLearned() =
        updatePin(StrategySnapshotHelper.ACTION_CLEAR_LEARNED, getString(R.string.strategy_learned_cleared))

    private fun updatePin(profileId: Long, successMessage: String) {
        val service = connection.service ?: return
        val group = currentSnapshot ?: return
        if (pinUpdating || !DataStore.serviceState.started) return
        refreshJob?.cancel()
        val version = ++actionVersion
        pinUpdating = true
        binding.btnRestoreAuto.isEnabled = false
        updateCheckButtonState(group.checking)
        lifecycleScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    StrategySnapshot.parse(runCatching { service.pinActiveStrategyMember(profileId) }.getOrNull())
                }
                if (version != actionVersion || service !== connection.service) return@launch
                val confirmed = snap != null && snap.strategyKey == group.strategyKey && when (profileId) {
                    StrategySnapshotHelper.ACTION_CLEAR_LEARNED -> true
                    0L -> !snap.isPinned
                    else -> snap.pinnedProfileId == profileId
                }
                if (snap != null && snap.strategyKey == group.strategyKey) renderSnapshot(snap)
                if (confirmed && profileId > 0L) {
                    binding.summaryBar.setExpanded(true, true)
                    lifecycleScope.launch {
                        delay(700L)
                        if (version == actionVersion && activityVisible && !pinUpdating) {
                            refreshSnapshot()
                        }
                    }
                }
                val message = when {
                    confirmed -> successMessage
                    profileId > 0L -> getString(R.string.strategy_pin_failed)
                    else -> getString(R.string.strategy_action_unconfirmed)
                }
                Toast.makeText(this@StrategyStatsActivity, message, Toast.LENGTH_SHORT).show()
            } finally {
                pinUpdating = false
                binding.btnRestoreAuto.isEnabled = true
                updateCheckButtonState(currentSnapshot?.checking == true)
                if (version != actionVersion) refreshSnapshot()
            }
        }
    }

    private fun renderEmpty() {
        actionVersion++
        refreshJob?.cancel()
        currentSnapshot = null
        supportActionBar?.subtitle = null
        binding.strategyContent.isVisible = false
        binding.textStrategyEmpty.isVisible = true
        binding.textStrategyEmpty.setText(R.string.strategy_not_running)
        memberAdapter.submitList(emptyList())
        invalidateOptionsMenu()
    }

    private fun renderTimes(snap: StrategyGroupSnapshot) {
        val now = System.currentTimeMillis()
        val details = mutableListOf<String>()
        if (snap.lastSwitchMs > 0L) {
            val time = StrategySnapshot.formatRelativeTime(this, snap.lastSwitchMs, now)
            details += getString(R.string.strategy_switched, time)
        }
        if (snap.isPinned) {
            details += getString(R.string.strategy_auto_paused)
        } else if (snap.lastSwitchMs > 0L) {
            val reason = when (val raw = snap.switchReason.trim()) {
                "cached resume" -> getString(R.string.strategy_cached_resume)
                "auto resumed" -> getString(R.string.strategy_auto_resumed)
                "dial recovered" -> getString(R.string.strategy_dial_recovered)
                "best available" -> getString(R.string.strategy_best_available)
                "failover" -> getString(R.string.strategy_failed_over)
                else -> raw
            }
            if (reason.isNotBlank()) details += reason
        }
        if (snap.localOffline) details += getString(R.string.strategy_header_offline_suffix).trim()
        if (snap.learnEnabled) details += getString(R.string.strategy_meta_learned_sites, snap.learnedSiteCount)
        binding.textStrategySubtitle.isVisible = details.isNotEmpty()
        binding.textStrategySubtitle.text = details.joinToString(" · ")
        val last = StrategySnapshot.formatRelativeTime(this, snap.lastCheckMs, now)
        binding.lastCheck.text = getString(R.string.strategy_last_checked, last)
        val remaining = remainingNextCheckSec(snap)
        binding.nextCheck.text = when {
            snap.checking || checkingNow -> getString(R.string.strategy_checking)
            remaining > 0 -> getString(R.string.strategy_next_check, remaining)
            else -> getString(R.string.strategy_waiting)
        }
    }

    private fun remainingNextCheckSec(snap: StrategyGroupSnapshot): Int {
        val elapsed = (SystemClock.elapsedRealtime() - snapshotReceivedAtMs) / 1000L
        return (snap.nextCheckSec - elapsed).coerceAtLeast(0L).toInt()
    }

    private fun renderSnapshot(snap: StrategyGroupSnapshot) {
        snapshotReceivedAtMs = SystemClock.elapsedRealtime()
        currentSnapshot = snap
        supportActionBar?.subtitle = StrategySnapshot.formatToolbarSubtitle(this, snap.groupName)
        binding.strategyContent.isVisible = true
        binding.textStrategyEmpty.isVisible = false
        binding.btnRestoreAuto.isVisible = snap.isPinned
        binding.emptyMembers.isVisible = snap.members.isEmpty()
        binding.recyclerStrategyMembers.isVisible = snap.members.isNotEmpty()
        binding.textStrategyCounts.text = snap.countsText(this)
        binding.textStrategyMode.setText(if (snap.isPinned) R.string.strategy_manual_mode else R.string.strategy_auto_mode)

        val member = snap.displayedMember()
        val name = if (snap.isPinned) snap.pinnedName else snap.activeName
        val tag = if (snap.isPinned) snap.pinnedTag else snap.activeTag
        val display = name.ifBlank { member?.name.orEmpty() }.ifBlank { tag }.ifBlank {
            StrategySnapshot.formatStrategyLabel(this, snap.strategyType, snap.selectionMode, snap.balanceEnabled)
        }
        binding.textStrategyHeadline.text = display
        binding.currentDelay.isVisible = member != null
        binding.locateIcon.isVisible = member != null
        binding.locateMember.isEnabled = member != null
        updateSortButtonState()
        updateCheckButtonState(snap.checking)
        renderMemberList(snap)
        invalidateOptionsMenu()
    }

    private fun updateSortButtonState() {
        val snap = currentSnapshot ?: return
        val toggle = !snap.latencyOnly && snap.members.size > 1
        binding.btnToggleSort.isVisible = toggle
        binding.orderLabel.isVisible = !toggle
        binding.orderLabel.text = SpannableStringBuilder().apply {
            val title = getString(R.string.strategy_nodes)
            append(title)
            setSpan(StyleSpan(Typeface.BOLD), 0, length, 0)
            if (snap.latencyOnly) {
                append("  ").append(getString(R.string.strategy_latency_order))
                setSpan(ForegroundColorSpan(getColorAttr(android.R.attr.textColorSecondary)), title.length, length, 0)
            }
        }
        binding.btnToggleSort.setText(
            if (sortByLatency) R.string.strategy_sort_latency_asc else R.string.strategy_sort_default
        )
    }

    private fun renderMemberList(snap: StrategyGroupSnapshot) {
        ensureMemberGroupNamesLoaded(snap.members)
        val members = snap.membersForDisplay(sortByLatency)
        // Include the rank in the diff so a moved row never keeps its previous number.
        memberAdapter.submitList(members.withIndex().toList())
    }

    private fun alignFirstRow(list: RecyclerView) {
        if (!list.canScrollVertically(1)) return
        val first = list.getChildAt(0) ?: return
        if (first.top >= 0 || first.height >= list.height) return
        val offset = if (first.bottom < -first.top) first.bottom else first.top
        list.scrollBy(0, offset)
    }

    private fun locateCurrentMember() {
        val target = currentSnapshot?.displayedMember() ?: return
        val index = memberAdapter.currentList.indexOfFirst {
            it.value.tag == target.tag && it.value.profileId == target.profileId
        }
        if (index < 0) {
            Toast.makeText(this, R.string.strategy_missing_member, Toast.LENGTH_SHORT).show()
            return
        }
        val list = binding.recyclerStrategyMembers
        list.stopScroll()
        val manager = list.layoutManager as LinearLayoutManager
        fun centerAndHighlight() {
            val latest = memberAdapter.currentList.getOrNull(index)?.value ?: return
            if (latest.tag != target.tag || latest.profileId != target.profileId) return
            val row = list.findViewHolderForAdapterPosition(index)?.itemView ?: return
            val visible = Rect()
            if (!list.getLocalVisibleRect(visible)) return
            val offset = visible.top + ((visible.height() - row.height) / 2).coerceAtLeast(0)
            list.scrollBy(0, row.top - offset)
            if (visible.height() >= 2 * row.height) alignFirstRow(list)
            row.isPressed = true
            row.postDelayed({ row.isPressed = false }, 550L)
        }
        if (manager.findViewByPosition(index) != null) {
            centerAndHighlight()
        } else {
            // Measure the actual row before centering: long names can occupy multiple lines.
            list.doOnNextLayout { centerAndHighlight() }
            manager.scrollToPositionWithOffset(index, 0)
        }
    }

    private fun ensureMemberGroupNamesLoaded(members: List<StrategyMemberSnapshot>) {
        val profileIds = members.mapNotNull { it.profileId.takeIf { id -> id > 0L } }.toSet()
        if (profileIds.isEmpty() || loadedGroupProfileIds.containsAll(profileIds)) return
        groupNamesJob?.cancel()
        groupNamesJob = lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                val groupMap = runCatching { SagerDatabase.groupDao.allGroups() }
                    .getOrDefault(emptyList())
                    .filter { !it.ungrouped }
                    .associate { it.id to it.displayName() }
                val entities = runCatching {
                    profileIds.chunked(500).flatMap { SagerDatabase.proxyDao.getEntities(it) }
                }.getOrDefault(emptyList())
                buildMap<Long, String> {
                    for (entity in entities) {
                        val groupName = groupMap[entity.groupId]?.takeIf { it.isNotBlank() } ?: continue
                        put(entity.id, groupName)
                    }
                }
            }
            loadedGroupProfileIds = loadedGroupProfileIds + profileIds
            memberGroupNames = memberGroupNames + resolved
            memberAdapter.updateGroupNames(memberGroupNames)
        }
    }

    private fun updateCheckButtonState(coreChecking: Boolean) {
        val busy = checkingNow || coreChecking
        currentSnapshot?.let { snap ->
            renderTimes(snap)
            val display = binding.textStrategyHeadline.text
            binding.locateMember.contentDescription = snap.displayedMember()?.let { member ->
                bindLatency(binding.currentDelay, member, busy)
                getString(R.string.strategy_locate, display, binding.currentDelay.text)
            } ?: display
        }
        memberAdapter.checking = busy
        binding.btnCheckAll.isEnabled = DataStore.serviceState.started && !currentSnapshot?.members.isNullOrEmpty() && !busy && !pinUpdating
        binding.btnCheckAll.setText(if (busy) R.string.strategy_checking else R.string.strategy_check_all)
    }

    private class StrategyMemberAdapter(
        private val onClick: (StrategyMemberSnapshot) -> Unit,
    ) : ListAdapter<IndexedValue<StrategyMemberSnapshot>, StrategyMemberAdapter.ViewHolder>(DIFF_CALLBACK) {

        private var groupNameByProfileId: Map<Long, String> = emptyMap()
        var checking = false
            set(value) {
                if (field == value) return
                field = value
                if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
            }

        fun updateGroupNames(names: Map<Long, String>) {
            if (groupNameByProfileId == names) return
            groupNameByProfileId = names
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount)
            }
        }

        companion object {
            private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<IndexedValue<StrategyMemberSnapshot>>() {
                override fun areItemsTheSame(
                    oldItem: IndexedValue<StrategyMemberSnapshot>,
                    newItem: IndexedValue<StrategyMemberSnapshot>,
                ) = oldItem.value.tag == newItem.value.tag && oldItem.value.profileId == newItem.value.profileId

                override fun areContentsTheSame(
                    oldItem: IndexedValue<StrategyMemberSnapshot>,
                    newItem: IndexedValue<StrategyMemberSnapshot>,
                ) = oldItem == newItem
            }
        }

        inner class ViewHolder(
            val binding: ItemStrategyMemberBinding,
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(item: StrategyMemberSnapshot, position: Int) {
                val context = binding.root.context
                val primaryColor = context.getColorAttr(R.attr.colorPrimary)
                val textPrimaryColor = context.getColorAttr(android.R.attr.textColorPrimary)
                val textSecondaryColor = context.getColorAttr(android.R.attr.textColorSecondary)
                val redColor = context.getColour(R.color.material_red_500)

                val highlighted = item.pinned || item.active
                binding.root.setBackgroundColor(
                    if (highlighted) ColorUtils.setAlphaComponent(primaryColor, 16) else Color.TRANSPARENT
                )
                binding.currentStripe.isVisible = highlighted
                binding.memberDivider.isVisible = position > 0 && !highlighted
                binding.textMemberIndex.text = (position + 1).toString()
                binding.textMemberIndex.setTextColor(if (highlighted) primaryColor else textSecondaryColor)
                binding.textMemberName.text = item.name
                binding.textMemberName.setTypeface(null, if (highlighted) Typeface.BOLD else Typeface.NORMAL)
                binding.textMemberName.setTextColor(if (highlighted) primaryColor else textPrimaryColor)

                val subtitleKind = if (item.pinned && !item.isUnavailable && item.delay <= 0) {
                    // A pin without a check result does not prove that traffic is flowing.
                    StrategySnapshot.MemberSubtitleKind.NONE
                } else StrategySnapshot.resolveMemberSubtitleKind(item)
                val fluctuationText = if (StrategySnapshot.shouldShowPartialFailureWarning(item)) {
                    context.getString(R.string.strategy_role_frequent_fluctuations, item.checkCount, item.failCount)
                } else {
                    ""
                }
                val subtitleText = when (subtitleKind) {
                    StrategySnapshot.MemberSubtitleKind.CARRYING_TRAFFIC -> {
                        val base = context.getString(R.string.strategy_role_carrying_traffic)
                        if (fluctuationText.isNotEmpty()) "$base · $fluctuationText" else base
                    }
                    StrategySnapshot.MemberSubtitleKind.STANDBY -> {
                        val base = context.getString(R.string.strategy_role_standby)
                        if (fluctuationText.isNotEmpty()) "$base · $fluctuationText" else base
                    }
                    StrategySnapshot.MemberSubtitleKind.SUSPECT,
                    StrategySnapshot.MemberSubtitleKind.FAILED -> {
                        val readableError = StrategySnapshot.formatReadableError(context, item.error)
                        if (item.failCount > 0 && item.checkCount > 0) {
                            val ratioText = context.getString(
                                R.string.strategy_role_recent_failed_ratio,
                                item.checkCount,
                                item.failCount,
                            )
                            "$readableError ($ratioText)"
                        } else {
                            readableError
                        }
                    }
                    StrategySnapshot.MemberSubtitleKind.PARTIAL_FAILURES -> fluctuationText
                    StrategySnapshot.MemberSubtitleKind.NONE -> ""
                }
                val meta = SpannableStringBuilder(groupNameByProfileId[item.profileId].orEmpty())
                if (item.pinned) {
                    if (meta.isNotEmpty()) meta.append(" · ")
                    val start = meta.length
                    meta.append(context.getString(R.string.strategy_badge_pinned))
                    meta.setSpan(ForegroundColorSpan(primaryColor), start, meta.length, 0)
                    meta.setSpan(StyleSpan(Typeface.BOLD), start, meta.length, 0)
                }
                if (subtitleText.isNotBlank()) {
                    if (meta.isNotEmpty()) meta.append(" · ")
                    val start = meta.length
                    meta.append(subtitleText)
                    val color = when (subtitleKind) {
                        StrategySnapshot.MemberSubtitleKind.SUSPECT,
                        StrategySnapshot.MemberSubtitleKind.FAILED -> redColor
                        StrategySnapshot.MemberSubtitleKind.CARRYING_TRAFFIC -> primaryColor
                        else -> textSecondaryColor
                    }
                    meta.setSpan(ForegroundColorSpan(color), start, meta.length, 0)
                }
                binding.textMemberMeta.text = meta
                binding.textMemberMeta.isVisible = meta.isNotEmpty()
                bindLatency(binding.textMemberDelay, item, checking)
                bindTimeOnly(item)
                binding.root.setOnClickListener { onClick(item) }
            }

            fun bindTimeOnly(item: StrategyMemberSnapshot) {
                val context = binding.root.context
                binding.textMemberTime.text = when {
                    item.lastCheckMs <= 0L -> ""
                    item.isUnavailable || item.delay <= 0 -> StrategySnapshot.formatRelativeTime(context, item.lastCheckMs)
                    else -> context.getString(
                        R.string.strategy_checked_ok,
                        StrategySnapshot.formatRelativeTime(context, item.lastCheckMs),
                    )
                }
                binding.textMemberTime.isVisible = binding.textMemberTime.text.isNotEmpty()
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemStrategyMemberBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false,
            )
            // Distribute spare pixels over whole rows, keeping wrap_content for larger labels.
            val height = parent.height
            val minHeight = binding.root.minimumHeight
            if (minHeight > 0 && height >= 4 * minHeight) {
                binding.root.minimumHeight = (height.toFloat() / (height / minHeight)).roundToInt()
            }
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(getItem(position).value, position)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == PAYLOAD_TIME }) {
                holder.bindTimeOnly(getItem(position).value)
                return
            }
            super.onBindViewHolder(holder, position, payloads)
        }
    }
}
