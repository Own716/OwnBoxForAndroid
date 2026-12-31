package io.nekohasekai.sagernet.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.SparseIntArray
import android.util.TypedValue
import androidx.appcompat.widget.ActionMenuView
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.net.toUri
import androidx.core.view.MenuCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.size
import androidx.core.view.updatePaddingRelative
import androidx.core.view.GravityCompat
import android.view.Gravity
import androidx.core.widget.TextViewCompat
import androidx.core.widget.addTextChangedListener
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.utils.CountryFlagUtils
import kotlinx.coroutines.delay
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceDataStore
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.SimpleItemAnimator
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector
import libcore.Libcore
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.nekohasekai.sagernet.GroupOrder
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.SpeedTestDirection
import io.nekohasekai.sagernet.widget.ProfileCardMetrics
import io.nekohasekai.sagernet.widget.ProfileNameFitter
import io.nekohasekai.sagernet.widget.ProfileNameView
import io.nekohasekai.sagernet.SpeedTestOutcome
import io.nekohasekai.sagernet.aidl.TrafficData
import io.nekohasekai.sagernet.bg.ActiveOutboundTracker
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.StrategyGroupSnapshot
import io.nekohasekai.sagernet.bg.StrategySnapshot
import io.nekohasekai.sagernet.bg.proto.AndroidSpeedTestSession
import io.nekohasekai.sagernet.bg.proto.SpeedTestQueueRunner
import io.nekohasekai.sagernet.bg.proto.SpeedTestSnapshot
import io.nekohasekai.sagernet.bg.proto.UrlTest
import io.nekohasekai.sagernet.bg.proto.completedSpeedTestCount
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.HomeGroupState
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.preference.OnPreferenceDataStoreChangeListener
import io.nekohasekai.sagernet.databinding.LayoutProfileListBinding
import io.nekohasekai.sagernet.databinding.LayoutProgressListBinding
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.canShowNodeJson
import io.nekohasekai.sagernet.fmt.nodeJson
import io.nekohasekai.sagernet.fmt.internal.BalancerBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.internal.NodeSearchMatcher
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.fmt.v2ray.EncryptionHint
import io.nekohasekai.sagernet.fmt.v2ray.encryptionHint
import io.nekohasekai.sagernet.group.GroupUpdater
import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.ktx.FixedLinearLayoutManager
import io.nekohasekai.sagernet.ktx.FixedGridLayoutManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.alert
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.deduplicateProxies
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ktx.runOnLifecycleDispatcher
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.ktx.scrollTo
import io.nekohasekai.sagernet.ktx.showAllowingStateLoss
import io.nekohasekai.sagernet.ktx.snackbar
import io.nekohasekai.sagernet.ktx.safeSnackbar
import io.nekohasekai.sagernet.ktx.startFilesForResult
import io.nekohasekai.sagernet.ktx.tryToShow
import io.nekohasekai.sagernet.plugin.PluginManager
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import io.nekohasekai.sagernet.ui.profile.ChainSettingsActivity
import io.nekohasekai.sagernet.ui.profile.BalancerSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HttpSettingsActivity
import io.nekohasekai.sagernet.ui.profile.HysteriaSettingsActivity
import io.nekohasekai.sagernet.ui.profile.JuicitySettingsActivity
import io.nekohasekai.sagernet.ui.profile.MieruSettingsActivity
import io.nekohasekai.sagernet.ui.profile.NaiveSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SSHSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.ShadowsocksRSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SnellSettingsActivity
import io.nekohasekai.sagernet.ui.profile.SocksSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanGoSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TrojanSettingsActivity
import io.nekohasekai.sagernet.ui.profile.TuicSettingsActivity
import io.nekohasekai.sagernet.ui.profile.VMessSettingsActivity
import io.nekohasekai.sagernet.ui.profile.WireGuardSettingsActivity
import io.nekohasekai.sagernet.utils.ChainDisplayHelper
import io.nekohasekai.sagernet.widget.ChainDetailBottomSheet
import io.nekohasekai.sagernet.widget.QRCodeDialog
import io.nekohasekai.sagernet.widget.SmoothFastScrollMath
import io.nekohasekai.sagernet.widget.SmoothFastScrollRecyclerView
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.Protocols.getProtocolColor
import moe.matsuri.nb4a.proxy.anytls.AnyTLSSettingsActivity
import moe.matsuri.nb4a.proxy.config.ConfigSettingActivity
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSSettingsActivity
import moe.matsuri.nb4a.ui.ConnectionTestNotification
import okhttp3.internal.closeQuietly
import moe.matsuri.nb4a.utils.toBytesString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipInputStream
import kotlin.collections.set
import androidx.appcompat.app.AlertDialog
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.utils.UiScaleManager
import kotlin.math.abs

class ConfigurationFragment @JvmOverloads constructor(
    val select: Boolean = false,
    val selectedItem: ProxyEntity? = null,
    val titleRes: Int = 0,
    val multiSelect: Boolean = false,
    val initialSelectedIds: LongArray? = null,
    val excludedIds: LongArray? = null,
    val excludeBalancers: Boolean = false,
) : ToolbarFragment(R.layout.layout_group_list),
    PopupMenu.OnMenuItemClickListener,
    Toolbar.OnMenuItemClickListener,
    SearchView.OnQueryTextListener,
    OnPreferenceDataStoreChangeListener {

    interface SelectCallback {
        fun returnProfile(profileId: Long)
        fun onProfileToggled(profileId: Long, isSelected: Boolean, totalSelected: Int) {}
        fun onMultiSelectionChanged(selectedIds: Collection<Long>) {}
    }

    companion object {
        /** Synthetic ProxyGroup ID used for the "All Groups" tab. Must be negative and != RecyclerView.NO_ID (-1L). */
        const val ALL_GROUPS_SENTINEL_ID = -2L
        // Shared across recreated home fragments, just like the background test notification.
        // Only the main dispatcher changes the owner. A late completion must not unlock its successor.
        private var runningLatency: LatencyTest? = null
        private var displayedLatency: LatencyTest? = null

        private val TAB_TYPEFACE_NORMAL: Typeface by lazy {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val TAB_TYPEFACE_SELECTED: Typeface by lazy {
            Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        internal val SUB_UPLOAD_REGEX = Regex("upload=([0-9]+)", RegexOption.IGNORE_CASE)
        internal val SUB_DOWNLOAD_REGEX = Regex("download=([0-9]+)", RegexOption.IGNORE_CASE)
        internal val SUB_TOTAL_REGEX = Regex("total=([0-9]+)", RegexOption.IGNORE_CASE)
        internal val SUB_EXPIRE_REGEX = Regex("expire=([0-9]+)", RegexOption.IGNORE_CASE)
        internal val FALLBACK_EXPIRE_REGEX = Regex(".*(?:套餐到期|到期时间|过期时间|到期)[：:]\\s*([0-9]{4}[-/][0-9]{2}[-/][0-9]{2})", RegexOption.IGNORE_CASE)
        internal val FALLBACK_TRAFFIC_REGEX = Regex(".*(?:剩余流量|可用流量|剩余)[：:]\\s*([0-9.]+\\s*[KMGT]?B|无限|不限|不限量)", RegexOption.IGNORE_CASE)
        internal val FALLBACK_USED_REGEX = Regex(".*(?:已用流量|已用|已使用)[：:]\\s*([0-9.]+\\s*[KMGT]?B)", RegexOption.IGNORE_CASE)

        internal data class TabCapsuleMetrics(
            val outerHeightPx: Int,
            val innerGapPx: Int,
            val indicatorHeightPx: Int,
            val indicatorRadiusPx: Float,
            val fadingEdgePx: Int,
        )

        internal fun computeTabCapsuleMetrics(
            density: Float,
            tabFactor: Float,
        ): TabCapsuleMetrics {
            fun dp(v: Float) = (v * density + 0.5f).toInt()
            val outerH = (dp(38f) * tabFactor).toInt().coerceIn(dp(26f), dp(54f))
            val innerGap = (dp(3f) * tabFactor).toInt().coerceIn(dp(2f), dp(5f))
            val indicatorH = (outerH - innerGap * 2).coerceAtLeast(dp(20f))
            val fadingEdge = (dp(20f) * tabFactor).toInt().coerceIn(dp(14f), dp(28f))
            return TabCapsuleMetrics(
                outerHeightPx = outerH,
                innerGapPx = innerGap,
                indicatorHeightPx = indicatorH,
                indicatorRadiusPx = indicatorH * 0.5f,
                fadingEdgePx = fadingEdge,
            )
        }

        internal data class TabHorizontalPadding(val startPx: Int, val endPx: Int)

        internal fun computeAdaptiveScrollableTabPaddings(
            textWidthsPx: List<Int>,
            basePaddingPx: Int,
            innerMarginPx: Int,
            availableWidthPx: Int,
        ): List<TabHorizontalPadding> {
            val count = textWidthsPx.size
            if (count == 0) return emptyList()
            val totalMargins = if (count > 1) innerMarginPx * 2 * (count - 1) else 0
            val naturalTotal = textWidthsPx.sumOf { it + basePaddingPx * 2 } + totalMargins
            val leftover = availableWidthPx - naturalTotal
            if (leftover <= 0) {
                return List(count) { TabHorizontalPadding(basePaddingPx, basePaddingPx) }
            }
            val perTab = leftover / count
            val remainder = leftover % count
            return List(count) { i ->
                val extra = perTab + if (i < remainder) 1 else 0
                val extraStart = extra / 2
                val extraEnd = extra - extraStart
                TabHorizontalPadding(basePaddingPx + extraStart, basePaddingPx + extraEnd)
            }
        }

        internal fun computeFixedTabWeights(
            textWidthsPx: List<Int>,
            basePaddingPx: Int,
            availableWidthPx: Int,
        ): List<Float>? {
            val count = textWidthsPx.size
            if (count < 2 || availableWidthPx <= 0) return null
            if (count == 2) return listOf(1f, 1f)
            val naturalTabs = textWidthsPx.map { (it + basePaddingPx * 2).coerceAtLeast(1) }
            val naturalTotal = naturalTabs.sum()
            if (naturalTotal > availableWidthPx) return null
            val equalSlot = availableWidthPx / count
            val maxNatural = naturalTabs.maxOrNull() ?: 0
            if (maxNatural <= equalSlot) {
                return List(count) { 1f }
            }
            val leftover = (availableWidthPx - naturalTotal).coerceAtLeast(0)
            val extraPerTab = leftover.toFloat() / count.toFloat()
            return naturalTabs.map { (it.toFloat() + extraPerTab).coerceAtLeast(1f) }
        }
    }

    lateinit var adapter: GroupPagerAdapter
    var groupTabContainer: View? = null
    private var groupTabEdgeOverlay: TabCapsuleEdgeOverlayView? = null
    lateinit var tabLayout: TabLayout
    private var tabMediator: TabLayoutMediator? = null
    private val legacyTabScroll = android.view.ViewTreeObserver.OnScrollChangedListener { onTabScrolled() }

    private fun onTabScrolled() {
        if (tabLayout.tabMode == TabLayout.MODE_FIXED && tabLayout.scrollX != 0) {
            tabLayout.scrollTo(0, 0)
        }
        updateTabEdgeOverlayScrollState()
    }

    lateinit var groupPager: ViewPager2

    val alwaysShowAddress by lazy { DataStore.alwaysShowAddress }

    val multiSelectedIds = java.util.Collections.synchronizedSet(LinkedHashSet<Long>()).apply {
        if (initialSelectedIds != null) {
            addAll(initialSelectedIds.toList())
        }
    }

    fun toggleMultiSelected(profileId: Long) {
        val isNowSelected: Boolean
        val count: Int
        synchronized(multiSelectedIds) {
            if (multiSelectedIds.contains(profileId)) {
                multiSelectedIds.remove(profileId)
                isNowSelected = false
            } else {
                multiSelectedIds.add(profileId)
                isNowSelected = true
            }
            count = multiSelectedIds.size
        }
        if (::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { fragment ->
                fragment.adapter?.refreshProfileState(setOf(profileId))
            }
        }
        if (isBatchMode) {
            updateToolbarForBatchMode()
        }
        if (select && multiSelect) {
            refreshSelectUiState()
        }
        (activity as? SelectCallback)?.onProfileToggled(profileId, isNowSelected, count)
    }

    fun unselectMultiProfile(profileId: Long) {
        val removed: Boolean
        val count: Int
        synchronized(multiSelectedIds) {
            removed = multiSelectedIds.remove(profileId)
            count = multiSelectedIds.size
        }
        if (!removed) return
        if (::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { fragment ->
                fragment.adapter?.refreshProfileState(setOf(profileId))
            }
        }
        if (isBatchMode) {
            updateToolbarForBatchMode()
        }
        if (select && multiSelect) {
            refreshSelectUiState()
        }
        (activity as? SelectCallback)?.onProfileToggled(profileId, false, count)
    }

    fun clearMultiSelection() {
        val removedIds: Set<Long>
        synchronized(multiSelectedIds) {
            if (multiSelectedIds.isEmpty()) return
            removedIds = multiSelectedIds.toSet()
            multiSelectedIds.clear()
        }
        if (::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { fragment ->
                fragment.adapter?.refreshProfileState(removedIds)
            }
        }
        if (isBatchMode) {
            updateToolbarForBatchMode()
        }
        if (select && multiSelect) {
            refreshSelectUiState()
        }
    }

    @Volatile
    private var selectedProxySnapshot = selectedItem?.id ?: 0L

    var currentSearchQuery: String = ""
    private var showHiddenProfiles = false

    private fun refreshHiddenProfiles(show: Boolean = false) {
        showHiddenProfiles = show
        if (isToolbarInitialized) toolbar.menu.findItem(R.id.action_show_hidden_profiles)?.isChecked = show
        if (::adapter.isInitialized) adapter.groupFragments.values.toList().forEach { it.adapter?.reloadProfiles() }
    }

    var hideUnavailableInSelect: Boolean = false
        private set

    @Volatile
    var groupNameMap: Map<Long, String> = emptyMap()
        private set

    private var selectSearchPanel: View? = null
    private var selectSearchCard: MaterialCardView? = null
    private var selectSearchEdit: EditText? = null
    private var selectSearchClear: ImageButton? = null
    private var selectBatchActionsRow: View? = null
    private var selectHideUnavailableChip: MaterialCardView? = null
    private var selectHideUnavailableIcon: ImageView? = null
    private var selectHideUnavailableText: TextView? = null
    private var selectMatchCountText: TextView? = null
    private var btnSelectAllVisible: MaterialCardView? = null
    private var btnSelectAllVisibleText: TextView? = null

    private fun matchesActiveFilter(entity: ProxyEntity, tokens: List<String>): Boolean {
        return NodeSearchMatcher.matchesProfileSearch(
            entity = entity,
            tokens = tokens,
            nameOnly = select,
            hideUnavailable = select && hideUnavailableInSelect,
        )
    }

    internal fun clearSelectSearchQuery() {
        val edit = selectSearchEdit
        if (edit != null && edit.text?.isNotEmpty() == true) {
            edit.setText("")
        } else {
            applySelectSearchFilter("")
        }
    }

    internal fun handleSelectBackPressed(): Boolean {
        val edit = selectSearchEdit
        if (currentSearchQuery.isNotEmpty() || edit?.text?.isNotEmpty() == true) {
            clearSelectSearchQuery()
            edit?.clearFocus()
            hideSoftKeyboard(edit)
            return true
        }
        if (edit?.hasFocus() == true) {
            edit.clearFocus()
            hideSoftKeyboard(edit)
            return true
        }
        return false
    }

    internal fun hideSoftKeyboard(target: View? = selectSearchEdit) {
        val v = target ?: view ?: return
        val ctx = context ?: return
        val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(v.windowToken, 0)
    }

    private fun applySelectSearchFilter(query: String) {
        currentSearchQuery = query
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            if (query.isNotBlank()) {
                delay(120)
            }
            getCurrentGroupFragment()?.adapter?.search(query)
            refreshSelectUiState()
        }
    }

    private fun toggleSelectAllCurrentVisible() {
        hideSoftKeyboard()
        val visibleIds = getCurrentGroupFragment()?.adapter?.configurationIdList?.toList().orEmpty()
        if (visibleIds.isEmpty()) return

        val visibleSet = visibleIds.toHashSet()
        val selectedSnapshot: List<Long>
        synchronized(multiSelectedIds) {
            val allVisibleSelected = visibleIds.all { it in multiSelectedIds }
            if (allVisibleSelected) {
                multiSelectedIds.removeAll(visibleSet)
            } else {
                multiSelectedIds.addAll(visibleIds)
            }
            selectedSnapshot = ArrayList(multiSelectedIds)
        }

        if (::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { fragment ->
                fragment.adapter?.refreshProfileState(visibleSet)
            }
        }
        refreshSelectUiState()
        (activity as? SelectCallback)?.onMultiSelectionChanged(selectedSnapshot)
    }

    internal fun refreshSelectUiState() {
        if (!select) return
        val ctx = context ?: return
        selectSearchClear?.isVisible = currentSearchQuery.isNotEmpty() || (selectSearchEdit?.text?.isNotEmpty() == true)

        val primaryColor = ctx.getColorAttr(R.attr.colorPrimary)
        val secondaryColor = ctx.getColorAttr(android.R.attr.textColorSecondary)
        val strokeColor = ctx.getColour(R.color.card_stroke)
        val surfaceColor = ctx.getColorAttr(com.google.android.material.R.attr.colorSurface)

        selectHideUnavailableChip?.let { chip ->
            if (hideUnavailableInSelect) {
                chip.setCardBackgroundColor(ColorUtils.setAlphaComponent(primaryColor, 26))
                chip.strokeColor = primaryColor
                selectHideUnavailableIcon?.isVisible = true
                selectHideUnavailableIcon?.setColorFilter(primaryColor)
                selectHideUnavailableText?.setTextColor(primaryColor)
            } else {
                chip.setCardBackgroundColor(surfaceColor)
                chip.strokeColor = strokeColor
                selectHideUnavailableIcon?.isVisible = false
                selectHideUnavailableText?.setTextColor(secondaryColor)
            }
        }

        val currentIds = getCurrentGroupFragment()?.adapter?.configurationIdList ?: emptyList()
        val matchCount = currentIds.size
        selectMatchCountText?.text = getString(R.string.select_matched_count, matchCount)

        if (multiSelect) {
            val allSelected = matchCount > 0 && synchronized(multiSelectedIds) {
                currentIds.all { it in multiSelectedIds }
            }
            btnSelectAllVisibleText?.text = getString(
                if (allSelected) R.string.deselect_all_current else R.string.select_all_current,
                matchCount,
            )
            btnSelectAllVisible?.let { btn ->
                btn.isEnabled = matchCount > 0
                btn.isClickable = matchCount > 0
                btn.alpha = if (matchCount > 0) 1f else 0.45f
                if (allSelected) {
                    btn.setCardBackgroundColor(primaryColor)
                    btn.strokeColor = primaryColor
                    btnSelectAllVisibleText?.setTextColor(Theme.resolveOnPrimaryColor(ctx, primaryColor))
                } else {
                    btn.setCardBackgroundColor(ColorUtils.setAlphaComponent(primaryColor, 22))
                    btn.strokeColor = ColorUtils.setAlphaComponent(primaryColor, 140)
                    btnSelectAllVisibleText?.setTextColor(primaryColor)
                }
            }
        }
        getCurrentGroupFragment()?.updateEmptySearchState()
    }

    private fun initSelectSearchPanel(rootView: View) {
        selectSearchPanel = rootView.findViewById(R.id.select_search_panel)
        selectSearchCard = rootView.findViewById(R.id.select_search_card)
        selectSearchEdit = rootView.findViewById(R.id.select_search_edit)
        selectSearchClear = rootView.findViewById(R.id.select_search_clear)
        selectBatchActionsRow = rootView.findViewById(R.id.select_batch_actions_row)
        selectHideUnavailableChip = rootView.findViewById(R.id.select_hide_unavailable_chip)
        selectHideUnavailableIcon = rootView.findViewById(R.id.select_hide_unavailable_icon)
        selectHideUnavailableText = rootView.findViewById(R.id.select_hide_unavailable_text)
        selectMatchCountText = rootView.findViewById(R.id.select_match_count_text)
        btnSelectAllVisible = rootView.findViewById(R.id.btn_select_all_visible)
        btnSelectAllVisibleText = rootView.findViewById(R.id.btn_select_all_visible_text)

        if (!select) {
            selectSearchPanel?.isVisible = false
            return
        }

        selectSearchPanel?.isVisible = true
        selectBatchActionsRow?.isVisible = multiSelect

        val ctx = requireContext()
        val surfaceColor = ctx.getColorAttr(com.google.android.material.R.attr.colorSurface)
        val strokeColor = ctx.getColour(R.color.card_stroke)
        selectSearchCard?.setCardBackgroundColor(surfaceColor)
        selectSearchCard?.strokeColor = strokeColor

        selectSearchClear?.setOnClickListener {
            clearSelectSearchQuery()
        }
        selectSearchEdit?.addTextChangedListener { editable ->
            val q = editable?.toString().orEmpty()
            selectSearchClear?.isVisible = q.isNotEmpty()
            applySelectSearchFilter(q)
        }
        selectSearchEdit?.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideSoftKeyboard(v)
                true
            } else {
                false
            }
        }
        selectHideUnavailableChip?.setOnClickListener {
            hideUnavailableInSelect = !hideUnavailableInSelect
            applySelectSearchFilter(currentSearchQuery)
        }
        btnSelectAllVisible?.setOnClickListener {
            toggleSelectAllCurrentVisible()
        }
        refreshSelectUiState()
    }

    @Volatile
    private var currentProfileSnapshot = 0L

    @Volatile
    private var serviceStartedSnapshot = DataStore.serviceState.started

    private data class ProfileStateSnapshot(
        val selectedProxy: Long,
        val currentProfile: Long,
        val serviceStarted: Boolean,
    )

    private val profileStateRequests = Channel<Long>(Channel.CONFLATED)
    private val profileStateGeneration = AtomicLong()
    private val profileStateInitialized = CompletableDeferred<Unit>()
    private var pendingManualTest: Job? = null
    private var strategyNotice: com.google.android.material.snackbar.Snackbar? = null
    private var speedTestJob: Job? = null
    private var speedTestRunner: SpeedTestQueueRunner<ProxyEntity>? = null
    private var speedTestDialog: AlertDialog? = null
    private var speedTestNotification: ConnectionTestNotification? = null
    private var speedTestHidden = false

    private var cardStrategyStatus: MaterialCardView? = null
    private var strategyStatusIcon: ImageView? = null
    private var strategyStatusText: TextView? = null
    private var strategyStatusDelay: TextView? = null
    private var latestStrategySnapshot: StrategyGroupSnapshot? = null
    private var strategyStatusJob: Job? = null
    private var strategyTickerJob: Job? = null
    private val strategyStatusGeneration = AtomicLong(0L)
    private var lastSyncedStrategyProfileId: Long = 0L
    private var lastSyncedStrategyDelay: Int? = null

    internal fun liveStrategyDelayFor(profileId: Long): Int? {
        if (select || !DataStore.serviceState.started) return null
        return latestStrategySnapshot?.liveDelayForProfile(profileId)
    }

    private fun syncStrategyCardLatency(profileId: Long, liveDelay: Int?) {
        if (profileId == lastSyncedStrategyProfileId && liveDelay == lastSyncedStrategyDelay) return
        val changedIds = buildSet {
            if (lastSyncedStrategyProfileId > 0L) add(lastSyncedStrategyProfileId)
            if (profileId > 0L) add(profileId)
        }
        lastSyncedStrategyProfileId = profileId
        lastSyncedStrategyDelay = liveDelay
        if (changedIds.isNotEmpty() && ::adapter.isInitialized) {
            adapter.groupFragments.values.forEach { it.adapter?.refreshProfileState(changedIds) }
        }
    }

    fun refreshProfileState() {
        lifecycleScope.launch(Dispatchers.Main.immediate) {
            val generation = profileStateGeneration.incrementAndGet()
            profileStateRequests.trySend(generation)
            refreshStrategyStatus()
        }
    }

    private fun updateSelectedProxySnapshot(profileId: Long) {
        val generation = profileStateGeneration.incrementAndGet()
        updateProfileStateSnapshots(
            profileId,
            currentProfileSnapshot,
            DataStore.serviceState.started,
        )
        profileStateRequests.trySend(generation)
    }

    private fun startProfileStateActor() {
        lifecycleScope.launch(Dispatchers.Main.immediate) {
            for (generation in profileStateRequests) {
                val snapshot = try {
                    withContext(Dispatchers.IO) {
                        ProfileStateSnapshot(
                            selectedProxy = selectedItem?.id ?: DataStore.selectedProxy,
                            currentProfile = DataStore.currentProfile,
                            serviceStarted = DataStore.serviceState.started,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    if (generation == profileStateGeneration.get()) {
                        profileStateInitialized.complete(Unit)
                    }
                    continue
                }
                if (generation != profileStateGeneration.get()) continue
                updateProfileStateSnapshots(
                    snapshot.selectedProxy,
                    snapshot.currentProfile,
                    snapshot.serviceStarted,
                )
                profileStateInitialized.complete(Unit)
            }
        }
    }

    private fun updateProfileStateSnapshots(
        selectedProxy: Long,
        currentProfile: Long,
        serviceStarted: Boolean,
    ) {
        val changedIds = mutableSetOf<Long>()
        if (selectedProxySnapshot != selectedProxy) {
            changedIds.add(selectedProxySnapshot)
            changedIds.add(selectedProxy)
        }
        if (currentProfileSnapshot != currentProfile) {
            changedIds.add(currentProfileSnapshot)
            changedIds.add(currentProfile)
        }
        if (serviceStartedSnapshot != serviceStarted) {
            changedIds.add(selectedProxySnapshot)
            changedIds.add(currentProfileSnapshot)
            changedIds.add(selectedProxy)
            changedIds.add(currentProfile)
        }
        changedIds.removeAll { it <= 0L }

        selectedProxySnapshot = selectedProxy
        currentProfileSnapshot = currentProfile
        serviceStartedSnapshot = serviceStarted
        if (!serviceStarted) {
            hideStrategyStatusBanner()
        }

        if (changedIds.isEmpty() || !::adapter.isInitialized) return
        adapter.groupFragments.values.forEach { fragment ->
            fragment.adapter?.refreshProfileState(changedIds)
        }
    }

    fun isSelectedProfile(profileId: Long) = if (multiSelect || isBatchMode) multiSelectedIds.contains(profileId) else selectedProxySnapshot == profileId

    private fun isCurrentProfile(profileId: Long) = currentProfileSnapshot == profileId

    private fun isCurrentGroupPagerAdapter(candidate: GroupPagerAdapter): Boolean {
        return ::adapter.isInitialized && adapter === candidate
    }

    private fun registerGroupPage(groupId: Long, page: GroupFragment) {
        if (::adapter.isInitialized) adapter.groupFragments[groupId] = page
    }

    private fun shouldStartGroupPage(id: Long): Boolean =
        !::adapter.isInitialized || adapter.shouldStartPage(id)

    private fun onGroupListReady(page: GroupFragment) {
        if (::adapter.isInitialized) adapter.onListReady(page)
    }

    private fun unregisterGroupPage(id: Long, page: GroupFragment) {
        if (::adapter.isInitialized && adapter.groupFragments[id] === page) {
            adapter.groupFragments.remove(id)
        }
    }

    fun getCurrentGroupFragment(): GroupFragment? {
        return try {
            if (!::adapter.isInitialized) return null
            val pos = if (::groupPager.isInitialized) groupPager.currentItem else adapter.selectedGroupIndex
            val group = adapter.groupList.getOrNull(pos) ?: return null
            adapter.groupFragments[group.id]
                ?: (childFragmentManager.findFragmentByTag("f" + group.id) as? GroupFragment)
        } catch (e: Exception) {
            Logs.e(e)
            null
        }
    }

    fun refreshAllGroupFragmentsCardStyle() {
        adapter.groupFragments.values.forEach { fragment ->
            if (fragment.isAdded && fragment.view != null) {
                fragment.refreshCardStyle()
            }
        }
    }

    private var isUserInteractingWithPager = false
    private var isPageChangeCallbackRegistered = false
    private var pendingSelectedGroupSaveId: Long? = null
    private var homeRenderSnapshot: GroupFragment.ProfileRenderSnapshot? = null
    private var wallpaper: HomeWallpaper.Render? = null
    internal val wallpaperStyle get() = wallpaper?.style
    private var wallpaperLoad: Job? = null

    private fun refreshWallpaper() {
        if (select || multiSelect || activity !is MainActivity) return
        if (HomeWallpaper.disabled && wallpaper == null) return
        val root = view ?: return
        val context = root.context
        val base = context.getColorAttr(android.R.attr.colorBackground)
        val surface = context.getColorAttr(R.attr.colorSurface)
        if (wallpaper?.version == HomeWallpaper.version && wallpaper?.base == base && wallpaper?.surface == surface) return
        wallpaperLoad?.cancel()
        wallpaperLoad = viewLifecycleOwner.lifecycleScope.launch {
            val rendered = HomeWallpaper.cached?.takeIf { it.base == base && it.surface == surface }
                ?: withContext(Dispatchers.IO) { HomeWallpaper.load(context, base, surface) }
            if (rendered === wallpaper) return@launch
            wallpaper = rendered
            if (rendered != null) {
                root.background = WallpaperDrawable(rendered.bitmap, base, rendered.style, baked = true)
                root.findViewById<View>(R.id.appbar).setBackgroundColor(Color.TRANSPARENT)
                root.findViewById<View>(R.id.toolbar_container).setBackgroundColor(Color.TRANSPARENT)
            } else {
                root.setBackgroundColor(base)
                root.findViewById<View>(R.id.appbar).setBackgroundColor(base)
                root.findViewById<View>(R.id.toolbar_container).setBackgroundColor(base)
            }
            homeRenderSnapshot = null
            tabCapsuleStyleKey = null
            styleCapsuleTabLayout()
            applyTopBarIconTint(resolveTopBarIconTint(context))
            latestStrategySnapshot?.let { applyStrategyStatusSnapshot(it) }
            (activity as? MainActivity)?.syncStatsBarWallpaper()
            if (::adapter.isInitialized) adapter.groupFragments.values.forEach { page ->
                if (page.view != null) page.refreshCardStyle()
            }
        }
    }
    private var measuredTabWidth = -1
    private var measuredTabCount = 0

    private fun registerPageChangeCallbackIfNeeded() {
        if (!::groupPager.isInitialized || isPageChangeCallbackRegistered) return
        groupPager.registerOnPageChangeCallback(updateSelectedCallback)
        isPageChangeCallbackRegistered = true
    }

    private fun unregisterPageChangeCallbackIfNeeded() {
        if (!::groupPager.isInitialized || !isPageChangeCallbackRegistered) return
        groupPager.unregisterOnPageChangeCallback(updateSelectedCallback)
        isPageChangeCallbackRegistered = false
    }

    val updateSelectedCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageScrollStateChanged(state: Int) {
            isUserInteractingWithPager = (state == ViewPager2.SCROLL_STATE_DRAGGING || state == ViewPager2.SCROLL_STATE_SETTLING)
            if (state == ViewPager2.SCROLL_STATE_DRAGGING && select) {
                hideSoftKeyboard()
            }
            if (state == ViewPager2.SCROLL_STATE_IDLE) {
                val pendingId = pendingSelectedGroupSaveId
                if (pendingId != null) {
                    pendingSelectedGroupSaveId = null
                    if (!select) DataStore.saveHomeGroup(pendingId)
                }
                if (::groupPager.isInitialized && ::tabLayout.isInitialized) {
                    centerSelectedTab(groupPager.currentItem, smooth = true)
                }
            }
        }

        override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
            if (select || adapter.neighboursEnabled || positionOffset <= 0f) return
            // The target enters the viewport before onPageSelected on a drag.
            adapter.startPage(position)
            adapter.startPage(position + 1)
        }

        override fun onPageSelected(position: Int) {
            strategyNotice?.dismiss()
            if (isBatchMode) {
                exitBatchMode()
            }
            if (adapter.groupList.size > position) {
                val group = adapter.groupList[position]
                if (isReorderMode && reorderTarget?.proxyGroup?.id != group.id) cancelReorder()
                adapter.selectedGroupIndex = position
                if (!select && !adapter.neighboursEnabled) adapter.startPage(position)
                activeLatencyTest?.scheduleSort()
                updateToolbarMenuTitles()
                val page = getCurrentGroupFragment()
                page?.checkOrderMenu()
                if (!select) {
                    page?.adapter?.syncHomeSearch(currentSearchQuery)
                } else if (currentSearchQuery.isNotEmpty() || hideUnavailableInSelect) {
                    page?.adapter?.filter(currentSearchQuery)
                } else {
                    refreshSelectUiState()
                }
                if (select || group.id == ALL_GROUPS_SENTINEL_ID) {
                    pendingSelectedGroupSaveId = null
                    return
                }
                if (isUserInteractingWithPager) {
                    pendingSelectedGroupSaveId = group.id
                } else {
                    pendingSelectedGroupSaveId = null
                    DataStore.saveHomeGroup(group.id)
                }
            }
        }
    }

    internal fun canOpenDrawerFromList(x: Int, y: Int): Boolean {
        if (!::groupPager.isInitialized || !groupPager.isShown || select || multiSelect ||
            isReorderMode || isBatchMode || isSearchActive || currentSearchQuery.isNotBlank() ||
            groupPager.currentItem != 0 || !groupPager.isUserInputEnabled ||
            groupPager.scrollState != ViewPager2.SCROLL_STATE_IDLE) return false
        val bounds = android.graphics.Rect()
        return groupPager.getGlobalVisibleRect(bounds) && bounds.contains(x, y) &&
            !(::tabLayout.isInitialized && tabLayout.getGlobalVisibleRect(bounds) && bounds.contains(x, y))
    }

    val isSearchActive: Boolean
        get() {
            val searchItem = if (isToolbarInitialized) toolbar.menu.findItem(R.id.action_search) else null
            val searchView = (searchItem?.actionView as? SearchView) ?: (if (isToolbarInitialized) toolbar.findViewById<SearchView>(R.id.action_search) else null)
            return searchView != null && !searchView.isIconified
        }

    private var searchJob: Job? = null

    private fun clearHomeSearch() {
        searchJob?.cancel()
        searchJob = null
        currentSearchQuery = ""
        // A neighbouring page can have been filtered by a reload without ever being selected.
        if (::adapter.isInitialized) {
            adapter.groupFragments.values.toList().forEach { it.adapter?.syncHomeSearch("") }
        }
    }

    private fun runHomeSearch(query: String, delayMs: Long) {
        if (isCancelingSearch) return
        if (query.isBlank()) {
            clearHomeSearch()
            updateToolbarMenuTitles()
            return
        }
        val owner = viewLifecycleOwnerLiveData.value ?: return
        currentSearchQuery = query
        searchJob?.cancel()
        searchJob = owner.lifecycleScope.launch {
            if (delayMs > 0L) delay(delayMs)
            getCurrentGroupFragment()?.adapter?.search(query)
            updateToolbarMenuTitles()
        }
    }

    override fun onQueryTextChange(query: String): Boolean {
        runHomeSearch(query, delayMs = 180L)
        return true
    }

    override fun onQueryTextSubmit(query: String): Boolean {
        runHomeSearch(query, delayMs = 0L)
        return true
    }

    private var lastStyledSortMenu: Menu? = null
    private var lastStyledSortMenuColor: Int? = null

    fun styleSortAndLayoutHeaders(menu: Menu) {
        val ctx = context ?: return
        val primaryColor = ctx.getColorAttr(R.attr.colorPrimary)
        if (lastStyledSortMenu === menu && lastStyledSortMenuColor == primaryColor) return
        val headerIds = intArrayOf(
            R.id.action_header_order,
            R.id.action_header_layout,
            R.id.action_header_card_style,
            R.id.action_header_card_view_mode,
        )
        for (id in headerIds) {
            val item = menu.findItem(id) ?: continue
            item.isEnabled = true
            item.setOnMenuItemClickListener { true }
            val rawTitle = item.title?.toString() ?: continue
            val spannable = SpannableString(rawTitle).apply {
                setSpan(ForegroundColorSpan(primaryColor), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(StyleSpan(Typeface.BOLD), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.88f), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            item.title = spannable
        }
        lastStyledSortMenu = menu
        lastStyledSortMenuColor = primaryColor
    }

    private fun styleActionMiscMenu() {
        if (!isToolbarInitialized) return
        val sub = toolbar.menu.findItem(R.id.action_misc)?.subMenu ?: return
        MenuCompat.setGroupDividerEnabled(sub, true)
        for (i in 0 until sub.size()) {
            sub.getItem(i).icon = null
        }
        val ctx = context ?: return
        val isDark = Theme.isBlackTheme(ctx) || Theme.usingNightMode(ctx)
        styleDangerMenuItem(sub, R.id.action_clear_traffic_statistics, isDark)
    }

    private fun styleActionBatchMiscMenu() {
        if (!isToolbarInitialized) return
        val sub = toolbar.menu.findItem(R.id.action_batch_misc)?.subMenu ?: return
        MenuCompat.setGroupDividerEnabled(sub, true)
        for (i in 0 until sub.size()) {
            sub.getItem(i).icon = null
        }
        val count = synchronized(multiSelectedIds) { multiSelectedIds.size }
        sub.findItem(R.id.action_batch_export)?.title = if (count > 0) {
            getString(R.string.batch_export_selected_count, count)
        } else {
            getString(R.string.batch_export_selected)
        }
        val ctx = context ?: return
        val isDark = Theme.isBlackTheme(ctx) || Theme.usingNightMode(ctx)
        styleDangerMenuItem(sub, R.id.action_batch_clear_traffic, isDark)
        styleDangerMenuItem(sub, R.id.action_batch_delete, isDark)
    }

    private fun tintMenuIcons(menu: Menu, color: Int) {
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            item.icon?.let {
                val tinted = it.mutate()
                DrawableCompat.setTint(tinted, color)
                item.icon = tinted
            }
        }
    }

    private var isAdjustingMenuSpacing = false

    private val actionMenuLayoutListener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        if (v is ActionMenuView) {
            applyActionMenuSpacing(v)
            updateTopBarCapsulesBounds()
            (activity as? MainActivity)?.let { main ->
                moe.matsuri.nb4a.ui.MenuScrimHelper.hookActionMenuView(toolbar, v, main, this)
            }
        }
    }

    private fun getToolbarTitleText(): String {
        return when {
            titleRes != 0 -> getString(titleRes)
            select || activity is ProfileSelectActivity -> {
                val isMulti = multiSelect ||
                    activity?.intent?.getBooleanExtra(ProfileSelectActivity.EXTRA_MULTI_SELECT, false) == true
                getString(if (isMulti) R.string.select_multi_profile else R.string.select_profile)
            }
            else -> getString(R.string.app_name)
        }
    }

    private fun adjustToolbarActionButtons() {
        if (!isToolbarInitialized) return
        toolbar.contentInsetStartWithNavigation = 0
        toolbar.setContentInsetsRelative(0, 0)
        toolbar.title = null
        toolbar.setBackgroundColor(Color.TRANSPARENT)
        toolbar.clipChildren = false
        toolbar.clipToPadding = false

        val titleFactor = UiScaleManager.toolbarTitleFactor()
        val iconFactor = UiScaleManager.toolbarIconFactor()
        val tabFactor = UiScaleManager.tabBarFactor()
        val effectiveFactor = maxOf(tabFactor, iconFactor)

        val toolbarContainer = view?.findViewById<View>(R.id.toolbar_container)
        val scaledContainerHeight = (dp2px(38) * effectiveFactor).toInt().coerceIn(dp2px(26), dp2px(54)) + dp2px(10)
        toolbarContainer?.layoutParams = toolbarContainer?.layoutParams?.apply {
            if (height != scaledContainerHeight) {
                height = scaledContainerHeight
            }
        }

        val navScale = 0.9f * iconFactor
        val navSize = (dp2px(38) * effectiveFactor).toInt().coerceIn(dp2px(26), dp2px(54))

        val titleView = view?.findViewById<TextView>(R.id.toolbar_title_view)
        titleView?.let { tv ->
            tv.text = getToolbarTitleText()
            tv.visibility = View.VISIBLE
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f * titleFactor)
            tv.letterSpacing = -0.01f
            tv.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            tv.includeFontPadding = false
        }

        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child is android.widget.ImageButton) {
                child.minimumWidth = navSize
                child.minimumHeight = navSize
                child.setPadding(0, 0, 0, 0)
                child.scaleType = ImageView.ScaleType.CENTER_INSIDE
                child.scaleX = navScale
                child.scaleY = navScale
                io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                    child.attachSmoothPress(0.90f)
                }
            } else if (child is ActionMenuView) {
                child.clipChildren = false
                child.clipToPadding = false
                child.setPadding(0, 0, 0, 0)
                child.removeOnLayoutChangeListener(actionMenuLayoutListener)
                child.addOnLayoutChangeListener(actionMenuLayoutListener)
                applyActionMenuSpacing(child)
                (activity as? MainActivity)?.let { main ->
                    moe.matsuri.nb4a.ui.MenuScrimHelper.hookActionMenuView(toolbar, child, main, this)
                }
            }
        }
        toolbar.post {
            if (!isAdded || isDetached || !isToolbarInitialized) return@post
            toolbar.title = null
            toolbar.setBackgroundColor(Color.TRANSPARENT)
            for (i in 0 until toolbar.childCount) {
                val child = toolbar.getChildAt(i)
                if (child is android.widget.ImageButton) {
                    child.minimumWidth = navSize
                    child.minimumHeight = navSize
                    child.setPadding(0, 0, 0, 0)
                    child.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    child.scaleX = navScale
                    child.scaleY = navScale
                } else if (child is ActionMenuView) {
                    child.clipChildren = false
                    child.clipToPadding = false
                    child.setPadding(0, 0, 0, 0)
                    child.removeOnLayoutChangeListener(actionMenuLayoutListener)
                    child.addOnLayoutChangeListener(actionMenuLayoutListener)
                    applyActionMenuSpacing(child)
                    (activity as? MainActivity)?.let { main ->
                        moe.matsuri.nb4a.ui.MenuScrimHelper.hookActionMenuView(toolbar, child, main, this)
                    }
                }
            }
            updateTopBarCapsulesBounds()
        }
    }

    private val menuFields = mutableMapOf<Pair<Class<*>, String>, java.lang.reflect.Field?>()

    private fun setMenuField(view: View, name: String, value: Int) {
        val key = view.javaClass to name
        if (key !in menuFields) {
            menuFields[key] = runCatching { view.javaClass.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
        }
        runCatching { menuFields[key]?.setInt(view, value) }
    }

    private fun applyActionMenuSpacing(menuView: ActionMenuView) {
        if (isAdjustingMenuSpacing) return
        val iconFactor = UiScaleManager.toolbarIconFactor()
        val preferredWidth = if (resources.configuration.screenWidthDp >= 390) 39 else 35
        val minW = (dp2px(preferredWidth) * iconFactor).toInt().coerceIn(dp2px(28), dp2px(44))
        val gap = dp2px(2)
        val cardMargin = dp2px(8)
        val padH = dp2px(6)
        val endMargin = cardMargin + padH
        val iconScale = 0.94f * iconFactor

        menuView.clipChildren = false
        menuView.clipToPadding = false
        val minMenuWidth = minW * 5 + gap * 4 + endMargin
        if (menuView.minimumWidth != minMenuWidth) menuView.minimumWidth = minMenuWidth

        setMenuField(menuView, "mMinCellSize", minW)
        setMenuField(menuView, "mGeneratedItemPadding", 0)

        val searchItem = if (isToolbarInitialized) toolbar.menu.findItem(R.id.action_search) else null
        val sv = searchItem?.actionView as? SearchView
        val isSearching = sv != null && !sv.isIconified

        for (j in 0 until menuView.childCount) {
            val item = menuView.getChildAt(j)
            if (item is ViewGroup) {
                item.clipChildren = false
                item.clipToPadding = false
            }
            if (item is SearchView) {
                item.setPadding(0, 0, 0, 0)
                val sBar = item.findViewById<View>(androidx.appcompat.R.id.search_bar)
                (sBar as? ViewGroup)?.apply {
                    clipChildren = false
                    clipToPadding = false
                }
                sBar?.setPadding(0, 0, 0, 0)
                (sBar?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.leftMargin != 0 || lp.rightMargin != 0) {
                        lp.leftMargin = 0
                        lp.rightMargin = 0
                        sBar.layoutParams = lp
                    }
                }
                val sBtn = item.findViewById<ImageView>(androidx.appcompat.R.id.search_button)
                sBtn?.apply {
                    if (minimumWidth != minW) minimumWidth = minW
                    if (maxWidth != minW) maxWidth = minW
                    setPadding(0, 0, 0, 0)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    scaleX = iconScale
                    scaleY = iconScale
                    (layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                        if (lp.width != minW || lp.leftMargin != 0 || lp.rightMargin != 0) {
                            lp.width = minW
                            lp.leftMargin = 0
                            lp.rightMargin = 0
                            layoutParams = lp
                        }
                    }
                }
                if (!isSearching) {
                    if (item.minimumWidth != minW) item.minimumWidth = minW
                    if (item.maxWidth != minW) item.maxWidth = minW
                }
            } else {
                setMenuField(item, "mMinWidth", minW)
                if (item.minimumWidth != minW) item.minimumWidth = minW
                item.setPadding(0, 0, 0, 0)
                item.scaleX = iconScale
                item.scaleY = iconScale
            }
            (item.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.leftMargin != 0 || lp.rightMargin != 0) {
                    lp.leftMargin = 0
                    lp.rightMargin = 0
                    item.layoutParams = lp
                }
            }
        }

        if (!isSearching && menuView.width > 0 && menuView.height > 0) {
            isAdjustingMenuSpacing = true
            try {
                val visibleChildren = mutableListOf<View>()
                for (i in 0 until menuView.childCount) {
                    val child = menuView.getChildAt(i)
                    if (child.visibility != View.GONE) {
                        visibleChildren.add(child)
                    }
                }
                if (visibleChildren.isNotEmpty()) {
                    val wSpec = View.MeasureSpec.makeMeasureSpec(minW, View.MeasureSpec.EXACTLY)
                    val hSpec = View.MeasureSpec.makeMeasureSpec(menuView.height, View.MeasureSpec.EXACTLY)
                    var currentRight = menuView.width - endMargin
                    for (i in visibleChildren.size - 1 downTo 0) {
                        val child = visibleChildren[i]
                        val left = currentRight - minW
                        val top = 0
                        val bottom = menuView.height
                        child.measure(wSpec, hSpec)
                        child.layout(left, top, currentRight, bottom)
                        if (child is SearchView) {
                            val sBar = child.findViewById<View>(androidx.appcompat.R.id.search_bar)
                            val sBtn = child.findViewById<ImageView>(androidx.appcompat.R.id.search_button)
                            sBar?.layout(0, 0, minW, bottom)
                            sBtn?.layout(0, 0, minW, bottom)
                        }
                        currentRight = left - gap
                    }
                }
            } finally {
                isAdjustingMenuSpacing = false
            }
        }
    }

    private fun updateToolbarMenuTitles() {
        if (!isToolbarInitialized || isReorderMode || isBatchMode) return
        val isAll = isCurrentAllGroups()
        val isSearching = currentSearchQuery.isNotBlank()
        val exportItem = toolbar.menu.findItem(R.id.action_export)
        if (isSearching) {
            exportItem?.title = getString(R.string.msg_export_hits)
        } else if (isAll) {
            exportItem?.title = getString(R.string.msg_export_all)
        } else {
            exportItem?.title = getString(R.string.msg_export_group)
        }
        if (isAll) {
            toolbar.menu.findItem(R.id.action_update_subscription)?.setTitle(getString(R.string.msg_update_all))
            toolbar.menu.findItem(R.id.action_connection_url_test)?.setTitle(getString(R.string.msg_url_all))
            toolbar.menu.findItem(R.id.action_connection_tcp_ping)?.setTitle(getString(R.string.msg_tcp_all))
            toolbar.menu.findItem(R.id.action_speed_test_group)?.setTitle(getString(R.string.msg_speed_all))
            toolbar.menu.findItem(R.id.action_clear_traffic_statistics)?.setTitle(getString(R.string.msg_stats_all))
            toolbar.menu.findItem(R.id.action_remove_duplicate)?.setTitle(getString(R.string.msg_duplicates_all))
            toolbar.menu.findItem(R.id.action_connection_test_clear_results)?.setTitle(getString(R.string.msg_results_all))
            toolbar.menu.findItem(R.id.action_connection_test_delete_unavailable)?.setTitle(getString(R.string.msg_unavailable_all))
        } else {
            toolbar.menu.findItem(R.id.action_update_subscription)?.setTitle(R.string.update_current_subscription)
            toolbar.menu.findItem(R.id.action_connection_url_test)?.setTitle(R.string.connection_test_url_test)
            toolbar.menu.findItem(R.id.action_connection_tcp_ping)?.setTitle(R.string.connection_test_tcp_ping)
            toolbar.menu.findItem(R.id.action_speed_test_group)?.setTitle(R.string.speed_test_group)
            toolbar.menu.findItem(R.id.action_clear_traffic_statistics)?.setTitle(R.string.clear_traffic_statistics)
            toolbar.menu.findItem(R.id.action_remove_duplicate)?.setTitle(R.string.remove_duplicate)
            toolbar.menu.findItem(R.id.action_connection_test_clear_results)?.setTitle(R.string.connection_test_clear_results)
            toolbar.menu.findItem(R.id.action_connection_test_delete_unavailable)?.setTitle(R.string.connection_test_delete_unavailable)
        }
        styleActionMiscMenu()
    }

    private fun showSoftKeyboard(view: View?) {
        if (view == null) return
        view.post {
            view.requestFocus()
            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
            activity?.window?.let { win ->
                WindowCompat.getInsetsController(win, view).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private fun updateSearchMaxWidth(searchView: SearchView) {
        if (!isToolbarInitialized) return
        if (searchView.isIconified) {
            searchView.maxWidth = dp2px(32)
            return
        }
        val tbWidth = toolbar.width
        if (tbWidth > 0) {
            val maxW = (tbWidth - dp2px(112)).coerceAtLeast(dp2px(160))
            if (searchView.maxWidth != maxW) {
                searchView.maxWidth = maxW
            }
        } else {
            toolbar.post {
                if (isAdded && !isDetached && isToolbarInitialized) {
                    if (searchView.isIconified) {
                        searchView.maxWidth = dp2px(32)
                        return@post
                    }
                    val postW = toolbar.width
                    if (postW > 0) {
                        val maxW = (postW - dp2px(112)).coerceAtLeast(dp2px(160))
                        if (searchView.maxWidth != maxW) {
                            searchView.maxWidth = maxW
                        }
                    }
                }
            }
        }
    }

    private var pendingCenterTabRunnable: Runnable? = null

    private fun syncTabLayoutMode(useFixed: Boolean): Boolean {
        if (!::tabLayout.isInitialized) return false
        var changed = false
        if (useFixed) {
            if (tabLayout.tabMode != TabLayout.MODE_FIXED) {
                tabLayout.tabMode = TabLayout.MODE_FIXED
                changed = true
            }
            if (tabLayout.tabGravity != TabLayout.GRAVITY_FILL) {
                tabLayout.tabGravity = TabLayout.GRAVITY_FILL
                changed = true
            }
        } else {
            if (tabLayout.tabMode != TabLayout.MODE_SCROLLABLE) {
                tabLayout.tabMode = TabLayout.MODE_SCROLLABLE
                changed = true
            }
            if (tabLayout.tabGravity != TabLayout.GRAVITY_START) {
                tabLayout.tabGravity = TabLayout.GRAVITY_START
                changed = true
            }
        }
        return changed
    }

    private fun applyTabMargins() {
        measuredTabWidth = -1
        if (!::tabLayout.isInitialized) return
        val slidingTabIndicator = tabLayout.getChildAt(0) as? ViewGroup ?: return
        val count = slidingTabIndicator.childCount
        if (count == 0) return
        if (count == 2) {
            syncTabLayoutMode(useFixed = true)
        }
        val isFixedMode = count == 2 || tabLayout.tabMode == TabLayout.MODE_FIXED
        val innerMargin = if (isFixedMode) 0 else dp2px(2)
        val edgeMargin = 0
        val tabFactor = UiScaleManager.tabBarFactor()
        val applyScale = tabFactor != 1.0f
        val targetTextSizeSp = 13f * tabFactor
        val baseTabPadH = (dp2px(14) * tabFactor).toInt().coerceIn(dp2px(10), dp2px(18))
        val fixedPadH = (dp2px(8) * tabFactor).toInt().coerceIn(dp2px(4), dp2px(12))
        val blockFocus = !SagerNet.isTv
        val selectedPos = tabLayout.selectedTabPosition

        for (i in 0 until count) {
            val tabView = slidingTabIndicator.getChildAt(i)
            if (blockFocus) {
                if (tabView.isFocusable) tabView.isFocusable = false
                if (tabView.isFocusableInTouchMode) tabView.isFocusableInTouchMode = false
            }
            if (tabView.minimumWidth != 0) {
                tabView.minimumWidth = 0
            }
            val lp = tabView.layoutParams as? ViewGroup.MarginLayoutParams
            if (lp != null) {
                var lpChanged = false
                if (lp is LinearLayout.LayoutParams) {
                    val targetW = if (isFixedMode) 0 else ViewGroup.LayoutParams.WRAP_CONTENT
                    val targetWeight = if (isFixedMode) (lp.weight.takeIf { it > 0f } ?: 1f) else 0f
                    if (lp.width != targetW) {
                        lp.width = targetW
                        lpChanged = true
                    }
                    if (kotlin.math.abs(lp.weight - targetWeight) > 0.01f) {
                        lp.weight = targetWeight
                        lpChanged = true
                    }
                }
                val left = if (i == 0) edgeMargin else innerMargin
                val right = if (i == count - 1) edgeMargin else innerMargin
                if (lp.leftMargin != left || lp.rightMargin != right) {
                    lp.leftMargin = left
                    lp.rightMargin = right
                    lpChanged = true
                }
                if (lpChanged) {
                    tabView.layoutParams = lp
                }
            }
            if (isFixedMode) {
                if (tabView.paddingLeft != fixedPadH || tabView.paddingRight != fixedPadH) {
                    tabView.setPadding(fixedPadH, 0, fixedPadH, 0)
                }
            } else if (tabView.paddingLeft == 0 && tabView.paddingRight == 0) {
                tabView.setPadding(baseTabPadH, 0, baseTabPadH, 0)
            }
            if (tabView is ViewGroup) {
                val targetTypeface = if (selectedPos == i) TAB_TYPEFACE_SELECTED else TAB_TYPEFACE_NORMAL
                for (j in 0 until tabView.childCount) {
                    val child = tabView.getChildAt(j)
                    if (child is TextView) {
                        if (child.maxLines != 1 || child.transformationMethod !is android.text.method.SingleLineTransformationMethod) {
                            child.setSingleLine(true)
                            child.maxLines = 1
                        }
                        if (child.ellipsize != android.text.TextUtils.TruncateAt.END) {
                            child.ellipsize = android.text.TextUtils.TruncateAt.END
                        }
                        val maxLabelWidth = dp2px(136)
                        if (child.maxWidth != maxLabelWidth) {
                            child.maxWidth = maxLabelWidth
                        }
                        if (child.typeface !== targetTypeface) {
                            child.typeface = targetTypeface
                        }
                        if (applyScale) {
                            child.setTextSize(TypedValue.COMPLEX_UNIT_SP, targetTextSizeSp)
                        }
                    }
                }
            }
        }
    }

    private fun updateTabTypeface(tab: TabLayout.Tab?, isSelected: Boolean) {
        val tabView = tab?.view ?: return
        val targetTypeface = if (isSelected) TAB_TYPEFACE_SELECTED else TAB_TYPEFACE_NORMAL
        for (j in 0 until tabView.childCount) {
            val child = tabView.getChildAt(j)
            if (child is TextView && child.typeface !== targetTypeface) {
                child.typeface = targetTypeface
            }
        }
    }

    /**
     * Adaptive tab strip layout:
     * - 2+ tabs fitting within viewport: switch to MODE_FIXED + GRAVITY_FILL with equal or
     *   proportional weights, locking scrollX = 0 so repeated switching never leaves end gaps.
     * - 3+ tabs overflowing viewport: keep MODE_SCROLLABLE with base padding and clamped endpoint
     *   centering (index 0 flush left, last index flush right).
     */
    private fun updateTabBarCenteringPadding(): Boolean {
        if (!::tabLayout.isInitialized || isUserInteractingWithPager) return false
        val slidingTabIndicator = tabLayout.getChildAt(0) as? ViewGroup ?: return false
        val availableWidth = tabLayout.width - tabLayout.paddingLeft - tabLayout.paddingRight
        if (availableWidth <= 0) return false
        val count = slidingTabIndicator.childCount
        if (count == 0) return false

        // Labels are measured in the selected typeface, independent of the active tab.
        if (!select && measuredTabWidth == availableWidth && measuredTabCount == count) {
            updateTabEdgeOverlayScrollState()
            return false
        }
        measuredTabWidth = availableWidth
        measuredTabCount = count

        var changed = false
        if (slidingTabIndicator.paddingLeft != 0 || slidingTabIndicator.paddingRight != 0) {
            slidingTabIndicator.setPadding(
                0,
                slidingTabIndicator.paddingTop,
                0,
                slidingTabIndicator.paddingBottom
            )
            changed = true
        }

        val tabFactor = UiScaleManager.tabBarFactor()
        val baseTabPadH = (dp2px(14) * tabFactor).toInt().coerceIn(dp2px(10), dp2px(18))
        val fixedPadH = (dp2px(8) * tabFactor).toInt().coerceIn(dp2px(4), dp2px(12))
        val innerMargin = dp2px(2)
        val fallbackTextSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f * tabFactor,
            resources.displayMetrics
        )
        val measurePaint = android.text.TextPaint().apply {
            typeface = TAB_TYPEFACE_SELECTED
            textSize = fallbackTextSizePx
        }
        val textWidths = ArrayList<Int>(count)
        for (i in 0 until count) {
            val tabView = slidingTabIndicator.getChildAt(i) as? ViewGroup
            var childTv: TextView? = null
            if (tabView != null) {
                for (j in 0 until tabView.childCount) {
                    val c = tabView.getChildAt(j)
                    if (c is TextView) {
                        childTv = c
                        break
                    }
                }
            }
            val label = childTv?.text?.takeIf { it.isNotEmpty() }
                ?: tabLayout.getTabAt(i)?.text
                ?: ""
            measurePaint.textSize = childTv?.textSize ?: fallbackTextSizePx
            val w = kotlin.math.ceil(android.text.Layout.getDesiredWidth(label, measurePaint).toDouble()).toInt()
            textWidths.add(w.coerceAtLeast(1))
        }

        val fixedWeights = computeFixedTabWeights(textWidths, baseTabPadH, availableWidth)
        if (fixedWeights != null && fixedWeights.size == count) {
            if (syncTabLayoutMode(useFixed = true)) {
                changed = true
            }
            for (i in 0 until count) {
                val tabView = slidingTabIndicator.getChildAt(i)
                if (tabView.minimumWidth != 0) {
                    tabView.minimumWidth = 0
                    changed = true
                }
                if (tabView.paddingLeft != fixedPadH || tabView.paddingRight != fixedPadH) {
                    tabView.setPadding(fixedPadH, 0, fixedPadH, 0)
                    changed = true
                }
                val lp = tabView.layoutParams as? LinearLayout.LayoutParams
                val targetWeight = fixedWeights[i]
                if (lp != null && (lp.width != 0 || kotlin.math.abs(lp.weight - targetWeight) > 0.01f || lp.leftMargin != 0 || lp.rightMargin != 0)) {
                    lp.width = 0
                    lp.weight = targetWeight
                    lp.leftMargin = 0
                    lp.rightMargin = 0
                    tabView.layoutParams = lp
                    changed = true
                }
            }
            if (tabLayout.scrollX != 0) {
                tabLayout.scrollTo(0, 0)
            }
            updateTabEdgeOverlayScrollState()
            return changed
        }

        if (syncTabLayoutMode(useFixed = false)) {
            changed = true
        }
        for (i in 0 until count) {
            val tabView = slidingTabIndicator.getChildAt(i)
            if (tabView.minimumWidth != 0) {
                tabView.minimumWidth = 0
                changed = true
            }
            val lp = tabView.layoutParams as? LinearLayout.LayoutParams
            val leftM = if (i == 0) 0 else innerMargin
            val rightM = if (i == count - 1) 0 else innerMargin
            if (lp != null && (lp.width != ViewGroup.LayoutParams.WRAP_CONTENT || lp.weight != 0f || lp.leftMargin != leftM || lp.rightMargin != rightM)) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                lp.leftMargin = leftM
                lp.rightMargin = rightM
                tabView.layoutParams = lp
                changed = true
            }
            if (tabView.paddingLeft != baseTabPadH || tabView.paddingRight != baseTabPadH) {
                tabView.setPadding(baseTabPadH, 0, baseTabPadH, 0)
                changed = true
            }
        }
        if (changed) {
            tabLayout.post { updateTabEdgeOverlayScrollState() }
        } else {
            updateTabEdgeOverlayScrollState()
        }
        return changed
    }

    private fun updateTabEdgeOverlayScrollState() {
        if (!::tabLayout.isInitialized) return
        val overlay = groupTabEdgeOverlay
        if (tabLayout.tabMode == TabLayout.MODE_FIXED) {
            if (tabLayout.scrollX != 0) {
                tabLayout.scrollTo(0, 0)
            }
            overlay?.updateScrollState(0f, 0f)
            return
        }
        val strip = tabLayout.getChildAt(0)
        val contentW = strip?.width ?: 0
        val viewportW = (tabLayout.width - tabLayout.paddingLeft - tabLayout.paddingRight).coerceAtLeast(0)
        val maxScroll = (contentW - viewportW).coerceAtLeast(0)
        if (maxScroll <= dp2px(2)) {
            if (tabLayout.scrollX != 0) {
                tabLayout.scrollTo(0, 0)
            }
            overlay?.updateScrollState(0f, 0f)
            return
        }
        val ramp = (12f * resources.displayMetrics.density).coerceAtLeast(1f)
        val sx = tabLayout.scrollX.coerceIn(0, maxScroll)
        val leftFrac = (sx / ramp).coerceIn(0f, 1f)
        val rightFrac = ((maxScroll - sx) / ramp).coerceIn(0f, 1f)
        overlay?.updateScrollState(leftFrac, rightFrac)
    }

    private fun computeCenteredTabScrollX(position: Int): Int? {
        if (!::tabLayout.isInitialized) return null
        if (tabLayout.tabMode == TabLayout.MODE_FIXED) return 0
        val slidingTabIndicator = tabLayout.getChildAt(0) as? ViewGroup ?: return null
        val viewportWidth = tabLayout.width - tabLayout.paddingLeft - tabLayout.paddingRight
        if (viewportWidth <= 0) return null
        if (position !in 0 until slidingTabIndicator.childCount) return null
        val tabView = slidingTabIndicator.getChildAt(position) ?: return null
        val tabWidth = tabView.width
        if (tabWidth <= 0) return null
        val maxScrollX = (slidingTabIndicator.width - viewportWidth).coerceAtLeast(0)
        if (maxScrollX <= dp2px(2)) return 0
        if (position == 0) return 0
        if (position == slidingTabIndicator.childCount - 1) return maxScrollX
        val tabCenterX = tabView.left + tabWidth / 2
        return (tabCenterX - viewportWidth / 2).coerceIn(0, maxScrollX)
    }

    private fun centerSelectedTab(
        position: Int = if (::tabLayout.isInitialized) tabLayout.selectedTabPosition else -1,
        smooth: Boolean = true,
        afterLayout: Boolean = false,
    ) {
        if (!::tabLayout.isInitialized || !isAdded || view == null) return
        if (isUserInteractingWithPager && !afterLayout) return
        if (position < 0 || position >= tabLayout.tabCount) return
        pendingCenterTabRunnable?.let { tabLayout.removeCallbacks(it) }
        pendingCenterTabRunnable = null

        fun applyCenter() {
            if (!isAdded || view == null || !::tabLayout.isInitialized) return
            if (isUserInteractingWithPager && !afterLayout) return
            if (position < 0 || position >= tabLayout.tabCount) return
            val paddingChanged = updateTabBarCenteringPadding()
            if (tabLayout.tabMode == TabLayout.MODE_FIXED) {
                if (tabLayout.scrollX != 0) tabLayout.scrollTo(0, 0)
                return
            }
            if (paddingChanged) {
                val retry = Runnable {
                    pendingCenterTabRunnable = null
                    if (!isAdded || view == null || !::tabLayout.isInitialized || (isUserInteractingWithPager && !afterLayout)) return@Runnable
                    if (tabLayout.tabMode == TabLayout.MODE_FIXED) {
                        if (tabLayout.scrollX != 0) tabLayout.scrollTo(0, 0)
                        return@Runnable
                    }
                    val targetX = computeCenteredTabScrollX(position) ?: return@Runnable
                    if (abs(tabLayout.scrollX - targetX) > 1) {
                        if (smooth) tabLayout.smoothScrollTo(targetX, 0) else tabLayout.scrollTo(targetX, 0)
                    }
                }
                pendingCenterTabRunnable = retry
                tabLayout.post(retry)
                return
            }
            val targetX = computeCenteredTabScrollX(position) ?: return
            if (abs(tabLayout.scrollX - targetX) > 1) {
                if (smooth) tabLayout.smoothScrollTo(targetX, 0) else tabLayout.scrollTo(targetX, 0)
            }
        }

        if (afterLayout || tabLayout.width <= 0 || tabLayout.isLayoutRequested) {
            val runnable = Runnable {
                pendingCenterTabRunnable = null
                applyCenter()
            }
            pendingCenterTabRunnable = runnable
            tabLayout.post(runnable)
        } else {
            applyCenter()
        }
    }

    private var topBarCapsulesDrawable: DualFloatingCapsulesDrawable? = null
    private var topBarLayoutChangeListener: View.OnLayoutChangeListener? = null
    private var topBarContainerRef: View? = null
    private var topBarTitleViewRef: TextView? = null
    private var topBarToolbarLayoutTarget: View? = null

    private fun setupTopBarFloatingCapsules(
        fillColor: Int,
        strokeColor: Int,
        shadowBaseColor: Int,
        isDark: Boolean,
    ) {
        val rootView = view ?: return
        val toolbarContainer = rootView.findViewById<View>(R.id.toolbar_container) ?: return
        val capsulesBgView = rootView.findViewById<View>(R.id.toolbar_capsules_bg) ?: return

        topBarContainerRef = toolbarContainer
        topBarTitleViewRef = rootView.findViewById(R.id.toolbar_title_view)

        // 顶栏去外框胶囊：隐藏胶囊底托并清空背景，保留居中与防遮挡对齐监听
        topBarCapsulesDrawable = null
        capsulesBgView.background = null
        capsulesBgView.visibility = View.GONE

        if (topBarLayoutChangeListener == null || topBarToolbarLayoutTarget !== toolbar) {
            topBarLayoutChangeListener?.let { oldListener ->
                topBarContainerRef?.removeOnLayoutChangeListener(oldListener)
                topBarToolbarLayoutTarget?.removeOnLayoutChangeListener(oldListener)
            }
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                updateTopBarCapsulesBounds()
            }
            topBarLayoutChangeListener = listener
            toolbarContainer.addOnLayoutChangeListener(listener)
            if (isToolbarInitialized) {
                toolbar.addOnLayoutChangeListener(listener)
                topBarToolbarLayoutTarget = toolbar
            }
        }
        updateTopBarCapsulesBounds()
    }

    private fun updateTopBarCapsulesBounds() {
        val toolbarContainer = topBarContainerRef ?: view?.findViewById<View>(R.id.toolbar_container) ?: return
        val drawable = topBarCapsulesDrawable
        if (!isToolbarInitialized) return

        val cw = toolbarContainer.width
        val ch = toolbarContainer.height
        if (cw <= 0 || ch <= 0) return

        val density = resources.displayMetrics.density
        val iconFactor = UiScaleManager.toolbarIconFactor()
        val tabFactor = UiScaleManager.tabBarFactor()
        val effectiveFactor = maxOf(tabFactor, iconFactor)

        val capsuleH = (38f * density * effectiveFactor).coerceIn(
            26f * density,
            (ch - 6f * density).coerceAtLeast(26f * density)
        )
        val cy = ch * 0.5f
        val capTop = cy - capsuleH * 0.5f
        val capBottom = cy + capsuleH * 0.5f
        val capRadius = capsuleH * 0.5f

        val cardMargin = 8f * density

        var rightL = 0f
        var rightR = 0f
        var menuView: ActionMenuView? = null
        var navBtn: View? = null
        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            if (child is ActionMenuView && child.visibility == View.VISIBLE) {
                menuView = child
            } else if (child is android.widget.ImageButton && child.visibility == View.VISIBLE) {
                navBtn = child
            }
        }

        // Scheme 1: Left independent circular floating button around navigation icon [|],
        // perfectly centered in a circle of width capsuleH, anchored at cardMargin.
        val leftL = cardMargin
        var leftR = if (navBtn != null && navBtn.width > 0) {
            leftL + capsuleH
        } else {
            0f
        }

        // Accurately center the navBtn icon at (leftL + capsuleH * 0.5, cy)
        navBtn?.let { btn ->
            val targetCenterX = leftL + capsuleH * 0.5f
            val currentCenterX = toolbar.left + btn.left + btn.width * 0.5f
            val dx = targetCenterX - currentCenterX
            if (kotlin.math.abs(btn.translationX - dx) > 0.4f) {
                btn.translationX = dx
            }
            val targetCenterY = cy
            val currentCenterY = toolbar.top + btn.top + btn.height * 0.5f
            val dy = targetCenterY - currentCenterY
            if (kotlin.math.abs(btn.translationY - dy) > 0.4f) {
                btn.translationY = dy
            }
        }

        if (menuView != null && menuView.width > 0) {
            var minChildL = Int.MAX_VALUE
            var maxChildR = Int.MIN_VALUE
            for (j in 0 until menuView.childCount) {
                val item = menuView.getChildAt(j)
                if (item.visibility == View.VISIBLE && item.width > 0) {
                    if (item.left < minChildL) minChildL = item.left
                    if (item.right > maxChildR) maxChildR = item.right
                }
            }
            if (minChildL < maxChildR) {
                val baseOffset = (toolbar.left + menuView.left).toFloat()
                val rawL = baseOffset + minChildL
                val rawR = baseOffset + maxChildR
                val padH = 6f * density
                rightR = (rawR + padH).coerceAtMost(cw - cardMargin)
                rightL = (rawL - padH).coerceAtLeast(leftR + 8f * density)
                if (rightR - rightL < capsuleH) {
                    val mid = (rightL + rightR) * 0.5f
                    rightL = mid - capsuleH * 0.5f
                    rightR = mid + capsuleH * 0.5f
                }
            }
        }

        if (leftR > leftL && rightR > rightL) {
            leftR = leftR.coerceAtMost(rightL - 8f * density)
        }

        // Dynamic Title Positioning & Anti-Collision
        val titleView = topBarTitleViewRef ?: view?.findViewById<TextView>(R.id.toolbar_title_view)
        if (titleView != null && leftR > 0f) {
            val titleStart = (leftR + 8f * density).toInt()
            (titleView.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                if (lp.leftMargin != titleStart) {
                    lp.leftMargin = titleStart
                    titleView.layoutParams = lp
                }
            }
            val titleBoundR = if (rightL > leftR + 16f * density) rightL else cw - cardMargin
            val maxTitleW = (titleBoundR - titleStart - 8f * density).toInt().coerceAtLeast((30f * density).toInt())
            // Keep the brand between the navigation button and the action icons on narrow screens.
            if (titleView.text.toString() == titleView.context.getString(R.string.app_name)) {
                val basePx = 17.5f * UiScaleManager.toolbarTitleFactor() * resources.displayMetrics.scaledDensity
                val measured = titleView.paint.measureText(titleView.text.toString())
                if (measured > 0f) {
                    val size = minOf(basePx, titleView.textSize * (maxTitleW - 1) / measured)
                        .coerceAtLeast(12f * density)
                    if (kotlin.math.abs(titleView.textSize - size) > 0.5f) {
                        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                    }
                }
            }
            if (titleView.maxWidth != maxTitleW) {
                titleView.maxWidth = maxTitleW
            }
            if (titleView.ellipsize != android.text.TextUtils.TruncateAt.END) {
                titleView.ellipsize = android.text.TextUtils.TruncateAt.END
            }
            if (titleView.maxLines != 1) {
                titleView.isSingleLine = true
            }
        }

        drawable?.updateCapsules(
            leftL = if (leftR > leftL) leftL else 0f,
            leftT = if (leftR > leftL) capTop else 0f,
            leftR = if (leftR > leftL) leftR else 0f,
            leftB = if (leftR > leftL) capBottom else 0f,
            rightL = if (rightR > rightL) rightL else 0f,
            rightT = if (rightR > rightL) capTop else 0f,
            rightR = if (rightR > rightL) rightR else 0f,
            rightB = if (rightR > rightL) capBottom else 0f,
            radius = capRadius,
        )
    }

    private fun resolveTopBarIconTint(ctx: Context): Int {
        val isNight = Theme.usingNightMode(ctx)
        val isBlack = Theme.resolveEffectiveThemeId(DataStore.appTheme, isNight) == Theme.BLACK
        return when {
            wallpaper != null && (isBlack || isNight) -> Color.WHITE
            wallpaper != null -> 0xFF253145.toInt()
            isBlack -> Color.WHITE
            isNight -> Color.parseColor("#94A3B8")
            else -> Color.parseColor("#475569")
        }
    }

    private fun applyTopBarIconTint(iconColor: Int) {
        if (!isToolbarInitialized) return
        (toolbar as? com.google.android.material.appbar.MaterialToolbar)?.setNavigationIconTint(iconColor)
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            DrawableCompat.setTint(tinted, iconColor)
            toolbar.navigationIcon = tinted
        }
        toolbar.overflowIcon?.let {
            val tinted = it.mutate()
            DrawableCompat.setTint(tinted, iconColor)
            toolbar.overflowIcon = tinted
        }
        tintMenuIcons(toolbar.menu, iconColor)
        val searchItem = toolbar.menu.findItem(R.id.action_search)
        val sv = (searchItem?.actionView as? SearchView) ?: toolbar.findViewById<SearchView>(R.id.action_search)
        sv?.findViewById<ImageView>(androidx.appcompat.R.id.search_button)?.setColorFilter(iconColor)
        sv?.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon)?.setColorFilter(iconColor)
        sv?.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)?.setColorFilter(iconColor)
    }

    private var tabCapsuleDrawable: SingleFloatingCapsuleDrawable? = null
    private var tabCapsuleStyleKey: String? = null

    private fun styleCapsuleTabLayout() {
        if (!::tabLayout.isInitialized) return
        val ctx = context ?: return
        val isNight = Theme.usingNightMode(ctx)
        val effective = Theme.resolveEffectiveThemeId(DataStore.appTheme, isNight)
        val isBlack = effective == Theme.BLACK
        val isWhite = effective == Theme.WHITE
        val isLightGray = effective == Theme.LIGHT_GRAY
        val themeColor = Theme.primaryColorForTheme(ctx, effective)
        val tabFactor = UiScaleManager.tabBarFactor()
        val density = resources.displayMetrics.density
        val styleKey = "$isBlack|$isNight|$isWhite|$isLightGray|$themeColor|$tabFactor|$density"
        if (tabCapsuleStyleKey == styleKey &&
            tabCapsuleDrawable != null &&
            groupTabContainer?.background === tabCapsuleDrawable
        ) {
            return
        }

        measuredTabWidth = -1
        // 1. Style Outer Big Capsule Track (groupTabContainer) & Top Bar Floating Capsules
        val metrics = computeTabCapsuleMetrics(density, tabFactor)
        val containerRadius = metrics.outerHeightPx * 0.5f
        val innerGap = metrics.innerGapPx
        val containerBgColor: Int
        val containerStrokeColor: Int
        val shadowBaseColor: Int
        when {
            isBlack -> {
                containerBgColor = Color.parseColor("#141417")
                containerStrokeColor = Color.parseColor("#27272A")
                shadowBaseColor = Color.BLACK
            }
            isWhite -> {
                containerBgColor = Color.WHITE
                containerStrokeColor = Color.parseColor("#E4E8F0")
                shadowBaseColor = Color.BLACK
            }
            isLightGray -> {
                containerBgColor = Color.WHITE
                containerStrokeColor = Color.parseColor("#E2E8F0")
                shadowBaseColor = Color.BLACK
            }
            isNight -> {
                containerBgColor = ColorUtils.blendARGB(Color.parseColor("#18181B"), themeColor, 0.16f)
                containerStrokeColor = ColorUtils.blendARGB(Color.parseColor("#27272A"), themeColor, 0.38f)
                shadowBaseColor = Color.BLACK
            }
            else -> {
                containerBgColor = ColorUtils.blendARGB(Color.WHITE, themeColor, 0.09f)
                containerStrokeColor = ColorUtils.blendARGB(Color.WHITE, themeColor, 0.28f)
                shadowBaseColor = ColorUtils.blendARGB(Color.BLACK, themeColor, 0.35f)
            }
        }
        val padH = dp2px(8)
        val padV = dp2px(5)
        val glass = wallpaperStyle != null
        val trackFill = wallpaperStyle?.controlColor(containerBgColor) ?: containerBgColor
        val trackStroke = if (glass) Color.argb(if (isBlack || isNight) 52 else 100, 255, 255, 255) else containerStrokeColor
        val trackWidth = (if (glass) 0.5f else 0.9f) * density
        groupTabContainer?.let { container ->
            if (container.paddingLeft != padH || container.paddingTop != padV ||
                container.paddingRight != padH || container.paddingBottom != padV
            ) {
                container.setPadding(padH, padV, padH, padV)
            }
            container.clipToOutline = false
            (container as? ViewGroup)?.apply {
                clipChildren = false
                clipToPadding = false
            }
            val drawable = tabCapsuleDrawable?.apply {
                updateStyle(
                    fillColor = trackFill,
                    strokeColor = trackStroke,
                    strokeWidthPx = trackWidth,
                    cornerRadiusPx = containerRadius,
                    insetLeft = padH,
                    insetTop = padV,
                    insetRight = padH,
                    insetBottom = padV,
                    isDark = isBlack || isNight,
                    shadowBaseColor = shadowBaseColor,
                )
            } ?: SingleFloatingCapsuleDrawable(
                fillColor = trackFill,
                strokeColor = trackStroke,
                strokeWidthPx = trackWidth,
                cornerRadiusPx = containerRadius,
                insetLeft = padH,
                insetTop = padV,
                insetRight = padH,
                insetBottom = padV,
                isDark = isBlack || isNight,
                density = density,
                shadowBaseColor = shadowBaseColor,
            ).also { tabCapsuleDrawable = it }
            if (container.background !== drawable) {
                container.background = drawable
            }
        }
        tabLayout.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) {
                if (view.width > 0 && view.height > 0) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.height * 0.5f)
                }
            }
        }
        tabLayout.clipToOutline = true
        if (tabLayout.paddingLeft != innerGap || tabLayout.paddingRight != innerGap) {
            tabLayout.setPadding(innerGap, 0, innerGap, 0)
        }
        tabLayout.clipToPadding = true
        tabLayout.isHorizontalFadingEdgeEnabled = false
        // The opaque inset ring is only needed on solid tabs. Over wallpaper it reads
        // as a second, much thicker border. Keep just the translucent end fades.
        groupTabEdgeOverlay?.updateStyle(
            fillColor = trackFill,
            strokeColor = if (glass) Color.TRANSPARENT else containerStrokeColor,
            strokeWidthPx = if (glass) 0f else trackWidth,
            innerGapPx = if (glass) 0 else innerGap,
            fadingEdgePx = metrics.fadingEdgePx,
        )
        updateTabEdgeOverlayScrollState()
        setupTopBarFloatingCapsules(
            fillColor = containerBgColor,
            strokeColor = containerStrokeColor,
            shadowBaseColor = shadowBaseColor,
            isDark = isBlack || isNight,
        )
        applyTopBarIconTint(resolveTopBarIconTint(ctx))

        // 2. Style Inner Active Sliding Pill & Text colors
        val capsuleBg: Int
        val selectedText: Int
        val unselectedText: Int

        when {
            isBlack -> {
                capsuleBg = Color.parseColor("#2E2E35")
                selectedText = Color.WHITE
                unselectedText = Color.parseColor("#A1A1AA")
            }
            isWhite -> {
                capsuleBg = Color.parseColor("#E5E7EB")
                selectedText = Color.parseColor("#0F172A")
                unselectedText = Color.parseColor("#475569")
            }
            isLightGray -> {
                capsuleBg = Color.parseColor("#E2E8F0")
                selectedText = Color.parseColor("#0F172A")
                unselectedText = Color.parseColor("#475569")
            }
            isNight -> {
                capsuleBg = ColorUtils.setAlphaComponent(themeColor, 60)
                selectedText = ColorUtils.blendARGB(themeColor, Color.WHITE, 0.40f)
                unselectedText = Color.parseColor("#94A3B8")
            }
            else -> {
                capsuleBg = ColorUtils.setAlphaComponent(themeColor, 36)
                val lum = ColorUtils.calculateLuminance(themeColor)
                selectedText = if (lum > 0.45) {
                    ColorUtils.blendARGB(themeColor, Color.BLACK, 0.45f)
                } else {
                    themeColor
                }
                unselectedText = Color.parseColor("#475569")
            }
        }

        tabLayout.setBackgroundColor(Color.TRANSPARENT)
        val indicatorDrawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = metrics.indicatorRadiusPx
            setColor(Color.WHITE)
        }
        tabLayout.setSelectedTabIndicator(indicatorDrawable)
        @Suppress("DEPRECATION")
        tabLayout.setSelectedTabIndicatorHeight(metrics.indicatorHeightPx)
        tabLayout.setSelectedTabIndicatorColor(capsuleBg)
        val tabSurface = if (glass) WallpaperInk.backdrop(isBlack || isNight)
            else ctx.getColorAttr(com.google.android.material.R.attr.colorSurface)
        val selectedSurface = ColorUtils.compositeColors(capsuleBg, tabSurface)
        tabLayout.setTabTextColors(
            if (glass) WallpaperInk.secondary(isBlack || isNight) else unselectedText,
            Theme.resolveReadableThemeColor(ctx, selectedText, selectedSurface),
        )
        tabLayout.tabRippleColor = android.content.res.ColorStateList.valueOf(Color.TRANSPARENT)
        tabCapsuleStyleKey = styleKey
    }

    private fun styleSearchView(searchView: SearchView) {
        val ctx = context ?: return
        val textColor: Int
        val hintColor: Int
        when (Theme.resolveEffectiveThemeId(DataStore.appTheme, Theme.usingNightMode(ctx))) {
            Theme.BLACK -> {
                textColor = Color.WHITE
                hintColor = Color.parseColor("#CAC4D0")
            }
            Theme.WHITE -> {
                textColor = Color.parseColor("#212121")
                hintColor = Color.parseColor("#8A000000")
            }
            Theme.LIGHT_GRAY -> {
                textColor = Color.parseColor("#1F2937")
                hintColor = Color.parseColor("#6B7280")
            }
            else -> {
                textColor = ctx.getColorAttr(android.R.attr.textColorPrimary)
                hintColor = ctx.getColorAttr(android.R.attr.textColorSecondary)
            }
        }
        val editText = searchView.findViewById<SearchView.SearchAutoComplete>(androidx.appcompat.R.id.search_src_text)
        if (!select) searchView.queryHint = getString(R.string.ui_search_group)
        editText?.setTextColor(textColor)
        editText?.setHintTextColor(hintColor)
        editText?.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN

        searchView.setOnQueryTextFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                showSoftKeyboard(editText)
            }
        }
        editText?.setOnClickListener {
            showSoftKeyboard(editText)
        }

        val iconColor = resolveTopBarIconTint(ctx)
        val closeBtn = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)
        closeBtn?.setColorFilter(iconColor)

        // The toolbar back action exits search. Show clear only for an actual query.
        editText?.addTextChangedListener {
            if (!searchView.isIconified) {
                closeBtn?.isVisible = !editText?.text.isNullOrEmpty()
            }
        }

        closeBtn?.setOnClickListener {
            val text = editText?.text?.toString().orEmpty()
            if (text.isNotEmpty()) {
                // Use the same query-change callback as deleting the final character.
                searchView.setQuery("", false)
                closeBtn.post {
                    if (!searchView.isIconified) {
                        closeBtn.isVisible = !editText?.text.isNullOrEmpty()
                    }
                }
            } else {
                cancelSearch(searchView)
            }
        }

        val iconFactor = UiScaleManager.toolbarIconFactor()
        val btnW = (dp2px(33) * iconFactor).toInt().coerceIn(dp2px(22), dp2px(46))
        val iconScale = 0.88f * iconFactor
        searchView.clipChildren = false
        searchView.clipToPadding = false
        searchView.setPadding(0, 0, 0, 0)
        val searchBar = searchView.findViewById<View>(androidx.appcompat.R.id.search_bar)
        (searchBar as? ViewGroup)?.apply {
            clipChildren = false
            clipToPadding = false
        }
        searchBar?.setPadding(0, 0, 0, 0)
        (searchBar?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            lp.leftMargin = 0
            lp.rightMargin = 0
            searchBar.layoutParams = lp
        }
        val searchBtn = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_button)
        searchBtn?.setImageResource(R.drawable.ic_baseline_search_24)
        searchBtn?.setColorFilter(iconColor)
        searchBtn?.minimumWidth = btnW
        searchBtn?.maxWidth = btnW
        searchBtn?.setPadding(0, 0, 0, 0)
        searchBtn?.scaleType = ImageView.ScaleType.CENTER
        searchBtn?.scaleX = iconScale
        searchBtn?.scaleY = iconScale
        (searchBtn?.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            lp.width = btnW
            lp.leftMargin = 0
            lp.rightMargin = 0
            searchBtn.layoutParams = lp
        }
        val magBtn = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_mag_icon)
        magBtn?.setImageResource(R.drawable.ic_baseline_search_24)
        magBtn?.setColorFilter(iconColor)
    }

    @SuppressLint("DetachAndAttachSameFragment")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setHasOptionsMenu(true)
        startProfileStateActor()
        refreshProfileState()

        if (savedInstanceState != null) {
            parentFragmentManager.beginTransaction()
                .setReorderingAllowed(false)
                .detach(this)
                .attach(this)
                .commit()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        groupPager = view.findViewById(R.id.group_pager)
        groupTabContainer = view.findViewById(R.id.group_tab_container)
        groupTabEdgeOverlay = view.findViewById(R.id.group_tab_edge_overlay)
        tabLayout = view.findViewById(R.id.group_tab)
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            tabLayout.setOnScrollChangeListener { _, _, _, _, _ -> onTabScrolled() }
        } else {
            tabLayout.viewTreeObserver.addOnScrollChangedListener(legacyTabScroll)
        }
        tabLayout.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTabEdgeOverlayScrollState()
        }
        if (!SagerNet.isTv) {
            // Prevent HorizontalScrollView (TabLayout) from auto-scrolling to the last tab
            // when a button (e.g. subscription update) becomes disabled or focus shifts in touch mode.
            tabLayout.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            tabLayout.isFocusable = false
            tabLayout.isFocusableInTouchMode = false
        }
        cardStrategyStatus = view.findViewById(R.id.card_strategy_status)
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            cardStrategyStatus?.attachSmoothPress(isCompactButton = false)
        }
        strategyStatusIcon = view.findViewById(R.id.strategy_status_icon)
        strategyStatusText = view.findViewById(R.id.strategy_status_text)
        strategyStatusDelay = view.findViewById(R.id.strategy_status_delay)
        cardStrategyStatus?.setOnClickListener {
            val snap = latestStrategySnapshot
            startActivity(
                Intent(requireContext(), StrategyStatsActivity::class.java).apply {
                    if (snap != null) {
                        if (snap.editProfileId > 0L) {
                            putExtra(StrategyStatsActivity.EXTRA_PROFILE_ID, snap.editProfileId)
                        }
                        if (snap.editGroupId > 0L) {
                            putExtra(StrategyStatsActivity.EXTRA_GROUP_ID, snap.editGroupId)
                        }
                    }
                }
            )
        }
        adapter = GroupPagerAdapter()
        ProfileManager.addListener(adapter)
        GroupManager.addListener(adapter)

        groupPager.adapter = adapter
        groupPager.offscreenPageLimit = 2
        SmoothMotion.run {
            groupPager.attachSmoothPageTransformer()
            tabLayout.attachSmoothTabPop()
        }

        val primaryTextColor = requireContext().getColorAttr(android.R.attr.textColorPrimary)
        if (!select) {
            toolbar.inflateMenu(R.menu.add_profile_menu)
            styleSortAndLayoutHeaders(toolbar.menu)
            styleActionMiscMenu()
            styleActionBatchMiscMenu()
            toolbar.setOnMenuItemClickListener(this)
            tintMenuIcons(toolbar.menu, primaryTextColor)
            adjustToolbarActionButtons()
        } else {
            toolbar.title = null
            toolbar.inflateMenu(R.menu.menu_profile_select)
            toolbar.setOnMenuItemClickListener { item ->
                if (item.itemId == R.id.action_select_search) {
                    val edit = selectSearchEdit
                    if (edit != null) {
                        edit.requestFocus()
                        edit.setSelection(edit.text?.length ?: 0)
                        showSoftKeyboard(edit)
                    }
                    true
                } else {
                    false
                }
            }
            toolbar.setNavigationIcon(R.drawable.ic_navigation_close)
            toolbar.navigationIcon?.let {
                val tinted = it.mutate()
                DrawableCompat.setTint(tinted, primaryTextColor)
                toolbar.navigationIcon = tinted
            }
            toolbar.setNavigationOnClickListener {
                requireActivity().finish()
            }
            tintMenuIcons(toolbar.menu, primaryTextColor)
            adjustToolbarActionButtons()
        }

        val ctx = requireContext()
        val resolvedTitle = getToolbarTitleText()
        when (Theme.resolveEffectiveThemeId(DataStore.appTheme, Theme.usingNightMode(ctx))) {
            Theme.BLACK -> {
                val bg = Color.BLACK
                view.findViewById<View>(R.id.appbar)?.setBackgroundColor(bg)
                view.findViewById<View>(R.id.toolbar_container)?.setBackgroundColor(bg)
                toolbar.setBackgroundColor(Color.TRANSPARENT)
                toolbar.setTitleTextColor(Color.WHITE)
                val tv = view.findViewById<TextView>(R.id.toolbar_title_view)
                tv?.text = resolvedTitle
                tv?.visibility = View.VISIBLE
                tv?.setTextColor(Color.WHITE)
                toolbar.navigationIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, Color.WHITE)
                    toolbar.navigationIcon = tinted
                }
                toolbar.overflowIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, Color.WHITE)
                    toolbar.overflowIcon = tinted
                }
                tintMenuIcons(toolbar.menu, Color.WHITE)
            }
            Theme.WHITE -> {
                view.findViewById<View>(R.id.appbar)?.setBackgroundColor(Color.WHITE)
                view.findViewById<View>(R.id.toolbar_container)?.setBackgroundColor(Color.WHITE)
                toolbar.setBackgroundColor(Color.TRANSPARENT)
                toolbar.setTitleTextColor(Color.parseColor("#212121"))
                val tv = view.findViewById<TextView>(R.id.toolbar_title_view)
                tv?.text = resolvedTitle
                tv?.visibility = View.VISIBLE
                tv?.setTextColor(Color.parseColor("#212121"))
                toolbar.navigationIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, Color.parseColor("#212121"))
                    toolbar.navigationIcon = tinted
                }
                toolbar.overflowIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, Color.parseColor("#212121"))
                    toolbar.overflowIcon = tinted
                }
                tintMenuIcons(toolbar.menu, Color.parseColor("#212121"))
            }
            Theme.LIGHT_GRAY -> {
                val bg = Color.parseColor("#F5F5F7")
                val textPrimary = Color.parseColor("#1F2937")
                val textSecondary = Color.parseColor("#6B7280")
                view.findViewById<View>(R.id.appbar)?.setBackgroundColor(bg)
                view.findViewById<View>(R.id.toolbar_container)?.setBackgroundColor(bg)
                toolbar.setBackgroundColor(Color.TRANSPARENT)
                toolbar.setTitleTextColor(textPrimary)
                val tv = view.findViewById<TextView>(R.id.toolbar_title_view)
                tv?.text = resolvedTitle
                tv?.visibility = View.VISIBLE
                tv?.setTextColor(textPrimary)
                toolbar.navigationIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, textPrimary)
                    toolbar.navigationIcon = tinted
                }
                toolbar.overflowIcon?.let {
                    val tinted = it.mutate()
                    DrawableCompat.setTint(tinted, textPrimary)
                    toolbar.overflowIcon = tinted
                }
                tintMenuIcons(toolbar.menu, textPrimary)
            }
            else -> {
                val pageBg = ctx.getColorAttr(android.R.attr.colorBackground)
                val textColorPrimary = ctx.getColorAttr(android.R.attr.textColorPrimary)
                view.setBackgroundColor(pageBg)
                view.findViewById<View>(R.id.appbar)?.setBackgroundColor(pageBg)
                view.findViewById<View>(R.id.toolbar_container)?.setBackgroundColor(pageBg)
                toolbar.setBackgroundColor(Color.TRANSPARENT)
                val tv = view.findViewById<TextView>(R.id.toolbar_title_view)
                tv?.text = resolvedTitle
                tv?.visibility = View.VISIBLE
                tv?.setTextColor(textColorPrimary)
            }
        }
        styleCapsuleTabLayout()
        initSelectSearchPanel(view)

        val searchItem = toolbar.menu.findItem(R.id.action_search)
        val searchView = (searchItem?.actionView as? SearchView) ?: toolbar.findViewById<SearchView>(R.id.action_search)
        if (searchView != null) {
            styleSearchView(searchView)
            updateSearchMaxWidth(searchView)
            searchView.setOnQueryTextListener(this)

            searchView.setOnSearchClickListener {
                view.findViewById<View>(R.id.toolbar_title_view)?.visibility = View.GONE
                toolbar.menu.findItem(R.id.action_add)?.isVisible = false
                toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = false
                toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = false
                toolbar.title = null
                updateSearchMaxWidth(searchView)
                updateToolbarMenuTitles()

                // Show back navigation arrow on the toolbar for clear exit path
                if (!select) {
                    val searchContext = requireContext()
                    val iconTint = resolveTopBarIconTint(searchContext)
                    (toolbar as? com.google.android.material.appbar.MaterialToolbar)?.setNavigationIconTint(iconTint)
                    toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
                    toolbar.navigationIcon?.let {
                        val tinted = it.mutate()
                        DrawableCompat.setTint(tinted, iconTint)
                        toolbar.navigationIcon = tinted
                    }
                    toolbar.setNavigationOnClickListener {
                        cancelSearch(searchView)
                    }
                }

                val editText = searchView.findViewById<SearchView.SearchAutoComplete>(androidx.appcompat.R.id.search_src_text)
                val closeBtn = searchView.findViewById<ImageView>(androidx.appcompat.R.id.search_close_btn)
                closeBtn?.isVisible = !editText?.text.isNullOrEmpty()
                showSoftKeyboard(editText)
            }

            searchView.setOnCloseListener {
                if (!isCancelingSearch) {
                    cancelSearch(searchView)
                }
                false
            }
        }

        toolbar.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newWidth = right - left
            val oldWidth = oldRight - oldLeft
            if (newWidth != oldWidth && newWidth > 0) {
                val sItem = toolbar.menu.findItem(R.id.action_search)
                val sv = (sItem?.actionView as? SearchView) ?: toolbar.findViewById<SearchView>(R.id.action_search)
                if (sv != null) {
                    if (!sv.isIconified) {
                        val targetW = (newWidth - dp2px(112)).coerceAtLeast(dp2px(160))
                        if (sv.maxWidth != targetW) {
                            sv.maxWidth = targetW
                        }
                    } else {
                        sv.maxWidth = dp2px(32)
                    }
                }
            }
        }

        val tabFactor = UiScaleManager.tabBarFactor()
        val scaledTabHeight = computeTabCapsuleMetrics(resources.displayMetrics.density, tabFactor).outerHeightPx + dp2px(10)
        groupTabContainer?.layoutParams = groupTabContainer?.layoutParams?.apply {
            if (height != scaledTabHeight) {
                height = scaledTabHeight
            }
        }

        val touchSlop = ViewConfiguration.get(requireContext()).scaledTouchSlop
        tabMediator = TabLayoutMediator(tabLayout, groupPager) { tab, position ->
            if (adapter.groupList.size > position) {
                tab.text = adapter.groupList[position].groupLabel(tabLayout.context)
            }
            if (!SagerNet.isTv) {
                tab.view.isFocusable = false
                tab.view.isFocusableInTouchMode = false
            }
            tab.view.setOnLongClickListener { // clear toast
                true
            }

            var downX = 0f
            var downY = 0f
            var longPressRunnable: Runnable? = null

            tab.view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        longPressRunnable?.let { v.removeCallbacks(it) }

                        val runnable = Runnable {
                            if (!isAdded || isDetached) return@Runnable
                            val pos = tab.position
                            if (pos in 0 until adapter.groupList.size) {
                                val group = adapter.groupList[pos]
                                if (group.id > 0L && group.id != ALL_GROUPS_SENTINEL_ID) {
                                    if (DataStore.hapticFeedback) {
                                        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                    }
                                    val ctx = context ?: return@Runnable
                                    startActivity(Intent(ctx, GroupSettingsActivity::class.java).apply {
                                        putExtra(GroupSettingsActivity.EXTRA_GROUP_ID, group.id)
                                    })
                                }
                            }
                        }
                        longPressRunnable = runnable
                        v.postDelayed(runnable, 900L) // 800ms ~ 1000ms 黄金时阈
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = Math.abs(event.rawX - downX)
                        val dy = Math.abs(event.rawY - downY)
                        if (dx > touchSlop || dy > touchSlop) {
                            longPressRunnable?.let { v.removeCallbacks(it) }
                            longPressRunnable = null
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        longPressRunnable?.let { v.removeCallbacks(it) }
                        longPressRunnable = null
                    }
                }
                false
            }
        }.also { it.attach() }
        applyTabMargins()
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                updateTabTypeface(tab, true)
                val pos = tab?.position ?: -1
                if (pos >= 0 && !isUserInteractingWithPager) {
                    centerSelectedTab(pos, smooth = true)
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {
                updateTabTypeface(tab, false)
            }
            override fun onTabReselected(tab: TabLayout.Tab?) {
                updateTabTypeface(tab, true)
                val pos = tab?.position ?: -1
                if (pos >= 0) {
                    centerSelectedTab(pos, smooth = true)
                }
            }
        })
        val layoutListener = View.OnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            val newWidth = right - left
            val oldWidth = oldRight - oldLeft
            if (newWidth != oldWidth && newWidth > 0) {
                val pos = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: adapter.selectedGroupIndex
                centerSelectedTab(pos, smooth = false, afterLayout = true)
            }
        }
        tabLayoutChangeListener?.let { tabLayout.removeOnLayoutChangeListener(it) }
        tabLayoutChangeListener = layoutListener
        tabLayout.addOnLayoutChangeListener(layoutListener)
        centerSelectedTab(
            tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: adapter.selectedGroupIndex,
            smooth = false,
            afterLayout = true,
        )

        DataStore.profileCacheStore.registerChangeListener(this)
        DataStore.configurationStore.registerChangeListener(this)
        if (!select) {
            (runningLatency ?: displayedLatency)?.attach(this)
        }
    }

    fun locateActiveProfile() {
        runOnDefaultDispatcher {
            val targetId = when {
                select && selectedItem != null -> selectedItem.id
                DataStore.serviceState.started && DataStore.currentProfile > 0L -> DataStore.currentProfile
                DataStore.selectedProxy > 0L -> DataStore.selectedProxy
                DataStore.currentProfile > 0L -> DataStore.currentProfile
                else -> 0L
            }

            if (targetId <= 0L) {
                onMainDispatcher {
                    safeSnackbar(R.string.no_active_profile_found)
                }
                return@runOnDefaultDispatcher
            }

            val targetEntity = SagerDatabase.proxyDao.getById(targetId)
            if (targetEntity == null) {
                onMainDispatcher {
                    safeSnackbar(R.string.no_active_profile_found)
                }
                return@runOnDefaultDispatcher
            }

            if (DataStore.isGroupDisabled(targetEntity.groupId)) {
                onMainDispatcher {
                    safeSnackbar(R.string.active_profile_group_disabled)
                }
                return@runOnDefaultDispatcher
            }

            val targetGroupId = targetEntity.groupId
            val displayName = targetEntity.displayName()

            onMainDispatcher {
                if (!isAdded || view == null || !::adapter.isInitialized || !::groupPager.isInitialized) return@onMainDispatcher

                var targetPageIndex = adapter.groupList.indexOfFirst { it.id == targetGroupId }
                if (targetPageIndex < 0) {
                    targetPageIndex = adapter.groupList.indexOfFirst { it.id == ALL_GROUPS_SENTINEL_ID }
                }

                if (targetPageIndex >= 0 && groupPager.currentItem != targetPageIndex) {
                    val useSmooth = abs(targetPageIndex - groupPager.currentItem) <= 1
                    groupPager.setCurrentItem(targetPageIndex, useSmooth)
                    centerSelectedTab(targetPageIndex, smooth = true, afterLayout = true)
                    groupPager.postDelayed({
                        val targetFrag = adapter.groupFragments[targetGroupId]
                            ?: adapter.groupFragments[ALL_GROUPS_SENTINEL_ID]
                            ?: getCurrentGroupFragment()
                        targetFrag?.locateProfile(targetId, true)
                    }, if (useSmooth) 280L else 60L)
                } else {
                    if (targetPageIndex >= 0) {
                        centerSelectedTab(targetPageIndex, smooth = true)
                    }
                    val currentFrag = getCurrentGroupFragment()
                        ?: adapter.groupFragments[targetGroupId]
                    currentFrag?.locateProfile(targetId, true)
                }

                safeSnackbar(getString(R.string.located_active_profile, displayName))
            }
        }
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        menu.findItem(R.id.action_hide_unavailable)?.isChecked = DataStore.hideUnavailableProfiles
        menu.findItem(R.id.action_show_hidden_profiles)?.isChecked = showHiddenProfiles
        updateToolbarMenuTitles()
        getCurrentGroupFragment()?.checkOrderMenu()
        super.onPrepareOptionsMenu(menu)
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        runOnMainDispatcher {
            if (view == null) return@runOnMainDispatcher
            if (!select && store === DataStore.configurationStore) {
                when (key) {
                    Key.UI_TAB_BAR_SCALE -> measuredTabWidth = -1
                    Key.COMPACT_PROFILE_ROWS, Key.PROFILE_VIEW_MODE, Key.GROUP_LAYOUT_MODE,
                    Key.PROFILE_CARD_STYLE, Key.UI_PROFILE_CARD_SCALE,
                    Key.SHOW_BALANCER_SUMMARY, Key.SHOW_CHAIN_SUMMARY,
                    Key.SHOW_PROFILE_TRAFFIC -> homeRenderSnapshot = null
                }
            }
            // 只响应外部设置显式更改 editingGroup 的事件，阻断 configurationStore 的自触发，且用户正在拖拽时不打断
            if (store === DataStore.profileCacheStore && key == Key.PROFILE_GROUP) {
                if (isUserInteractingWithPager) return@runOnMainDispatcher
                val targetId = DataStore.editingGroup
                if (targetId > 0 && targetId != DataStore.selectedGroup) {
                    DataStore.selectedGroup = targetId
                    val targetIndex = adapter.groupList.indexOfFirst { it.id == targetId }
                    if (targetIndex >= 0) {
                        adapter.selectedGroupIndex = targetIndex
                        groupPager.setCurrentItem(targetIndex, false)
                        centerSelectedTab(targetIndex, smooth = false, afterLayout = true)
                    } else {
                        adapter.reload()
                    }
                }
            } else if (key == Key.HIDE_UNAVAILABLE_PROFILES) {
                refreshHiddenProfiles()
            } else if (key == "activeLeafProfileName" || key == "activeBalancerId") {
                refreshProfileState()
                val activeIds = setOf(
                    currentProfileSnapshot,
                    selectedProxySnapshot,
                    DataStore.activeBalancerId,
                ).filter { it > 0L }.toSet()
                if (activeIds.isNotEmpty() && ::adapter.isInitialized) {
                    adapter.groupFragments.values.forEach { it.adapter?.refreshProfileState(activeIds) }
                }
            } else if (key == Key.SHOW_CHAIN_SUMMARY || key == Key.SHOW_BALANCER_SUMMARY || key == Key.SHOW_PROFILE_TRAFFIC) {
                if (::adapter.isInitialized) {
                    if (select) {
                        adapter.groupFragments.values.forEach { it.adapter?.notifyDataSetChanged() }
                    } else {
                        refreshAllGroupFragmentsCardStyle()
                    }
                }
            }
        }
    }

    private var tabLayoutChangeListener: View.OnLayoutChangeListener? = null
    private var switchProfileDebounceJob: Job? = null

    internal fun scheduleSwitchProfile(profileId: Long) {
        switchProfileDebounceJob?.cancel()
        switchProfileDebounceJob = runOnDefaultDispatcher {
            delay(180L)
            if (DataStore.serviceState != BaseService.State.Stopped && DataStore.selectedProxy == profileId) {
                SagerNet.switchProfileService(profileId)
            }
        }
    }

    override fun onDestroyView() {
        searchJob?.cancel()
        searchJob = null
        if (!select) currentSearchQuery = ""
        if (android.os.Build.VERSION.SDK_INT < 23 && ::tabLayout.isInitialized) {
            tabLayout.viewTreeObserver.takeIf { it.isAlive }?.removeOnScrollChangedListener(legacyTabScroll)
        }
        pendingManualTest?.cancel()
        pendingManualTest = null
        strategyNotice?.dismiss()
        strategyNotice = null
        val preserveCompleted = activity?.isChangingConfigurations == true
        activeLatencyTest?.detach(this, preserveCompleted = preserveCompleted)
        switchProfileDebounceJob?.cancel()
        switchProfileDebounceJob = null
        stopStrategyTicker()
        strategyStatusJob?.cancel()
        strategyStatusJob = null
        latestStrategySnapshot = null
        cardStrategyStatus = null
        strategyStatusIcon = null
        strategyStatusText = null
        strategyStatusDelay = null
        unregisterPageChangeCallbackIfNeeded()
        // A recreated view gets a new adapter even when the fragment survives.
        DataStore.profileCacheStore.unregisterChangeListener(this)
        DataStore.configurationStore.unregisterChangeListener(this)
        if (::adapter.isInitialized) {
            GroupManager.removeListener(adapter)
            ProfileManager.removeListener(adapter)
            adapter.groupFragments.clear()
        }
        tabMediator?.detach()
        tabMediator = null
        if (::groupPager.isInitialized) groupPager.adapter = null
        groupTabContainer = null
        pendingSelectedGroupSaveId = null
        if (::tabLayout.isInitialized) {
            pendingCenterTabRunnable?.let { tabLayout.removeCallbacks(it) }
            tabLayoutChangeListener?.let { tabLayout.removeOnLayoutChangeListener(it) }
        }
        pendingCenterTabRunnable = null
        tabLayoutChangeListener = null
        topBarLayoutChangeListener?.let { listener ->
            topBarContainerRef?.removeOnLayoutChangeListener(listener)
            topBarToolbarLayoutTarget?.removeOnLayoutChangeListener(listener)
        }
        topBarLayoutChangeListener = null
        topBarContainerRef = null
        topBarTitleViewRef = null
        topBarToolbarLayoutTarget = null
        topBarCapsulesDrawable = null
        groupTabEdgeOverlay = null
        tabCapsuleDrawable = null
        wallpaper = null
        wallpaperLoad = null
        tabCapsuleStyleKey = null
        measuredTabWidth = -1
        homeRenderSnapshot = null
        lastStyledSortMenu = null
        lastStyledSortMenuColor = null
        super.onDestroyView()
    }

    override fun onDestroy() {
        if (speedTestJob != null) {
            speedTestRunner?.cancel()
            speedTestJob?.cancel()
            speedTestNotification?.updateNotification(0, 0, true)
            speedTestNotification = null
            speedTestDialog?.dismiss()
            speedTestDialog = null
            speedTestHidden = false
            speedTestRunner = null
            speedTestJob = null
            DataStore.runningTest = false
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        refreshWallpaper()
        if (speedTestHidden && speedTestJob != null) {
            speedTestHidden = false
            speedTestNotification?.updateNotification(0, 0, true)
            speedTestNotification = null
            speedTestDialog?.show()
        }
        // The desktop picker can change the selection while this list is paused.
        refreshProfileState()
        startStrategyTicker()
    }

    override fun onPause() {
        homeRenderSnapshot = null
        stopStrategyTicker()
        super.onPause()
    }

    private fun startStrategyTicker() {
        if (select || !isAdded || view == null) return
        strategyTickerJob?.cancel()
        strategyTickerJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                delay(3000L)
                refreshStrategyStatus()
            }
        }
    }

    private fun stopStrategyTicker() {
        strategyTickerJob?.cancel()
        strategyTickerJob = null
    }

    private fun hideStrategyStatusBanner() {
        latestStrategySnapshot = null
        strategyStatusJob?.cancel()
        strategyStatusJob = null
        cardStrategyStatus?.visibility = View.GONE
        syncStrategyCardLatency(0L, null)
    }

    internal fun refreshStrategyStatus() {
        if (select || !isAdded || view == null) return
        if (!DataStore.serviceState.started) {
            hideStrategyStatusBanner()
            return
        }
        val service = (activity as? MainActivity)?.connection?.service
        if (service == null) {
            hideStrategyStatusBanner()
            return
        }
        val gen = strategyStatusGeneration.incrementAndGet()
        strategyStatusJob?.cancel()
        strategyStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching { service.getActiveStrategySnapshotJson() }.getOrNull().orEmpty()
            }
            if (!isAdded || view == null || gen != strategyStatusGeneration.get()) {
                return@launch
            }
            if (!DataStore.serviceState.started) {
                hideStrategyStatusBanner()
                return@launch
            }
            applyStrategyStatusSnapshot(StrategySnapshot.parse(raw))
        }
    }

    private fun applyStrategyStatusSnapshot(snap: StrategyGroupSnapshot?) {
        val card = cardStrategyStatus ?: return
        val context = context ?: return
        if (snap == null || !snap.active || select || !DataStore.serviceState.started) {
            latestStrategySnapshot = null
            card.visibility = View.GONE
            syncStrategyCardLatency(0L, null)
            return
        }
        latestStrategySnapshot = snap
        val syncedId = if (snap.strategyKind == "balancer") {
            snap.editProfileId.takeIf { it > 0L } ?: snap.strategyId
        } else 0L
        syncStrategyCardLatency(syncedId, snap.liveDelayForProfile(syncedId))
        card.visibility = View.VISIBLE
        val style = wallpaperStyle
        val solidBg = when {
            Theme.isBlackTheme(context) -> Color.parseColor("#18181D")
            Theme.usingNightMode(context) -> Color.parseColor("#24262D")
            else -> Color.parseColor("#EDEFF3")
        }
        val surface = context.getColorAttr(R.attr.colorSurface)
        val dark = style != null && ColorUtils.calculateLuminance(surface) < .45
        val contrastSurface = WallpaperInk.backdrop(dark)
        fun readable(color: Int) = if (style == null) color
            else Theme.resolveReadableThemeColor(context, color, contrastSurface)

        card.strokeWidth = 0
        card.applyWallpaperGlass(
            surface = style?.controlColor(surface) ?: solidBg,
            enabled = style != null,
        )

        val currentMember = snap.members.firstOrNull { it.pinned }
            ?: snap.members.firstOrNull { it.active }
        val delayMs = currentMember?.delay ?: snap.activeDelay
        val unavailable = currentMember?.isUnavailable == true
        val pinnedUnavailable = snap.isPinned && unavailable

        val primaryColor = context.getColorAttr(R.attr.colorPrimary)
        val iconTint = when {
            pinnedUnavailable -> readable(context.getColour(R.color.material_red_500))
            style != null -> {
                val night = Theme.usingNightMode(context)
                val effective = Theme.resolveEffectiveThemeId(DataStore.appTheme, night)
                val neutral = effective == Theme.BLACK || effective == Theme.LIGHT_GRAY || effective == Theme.WHITE
                if (neutral) {
                    if (dark) 0xFFA5CFFF.toInt() else 0xFF475E94.toInt()
                } else {
                    Theme.resolveReadableThemeColor(
                        context,
                        Theme.primaryColorForTheme(context, effective),
                        contrastSurface,
                        3.0,
                    )
                }
            }
            else -> primaryColor
        }
        strategyStatusIcon?.apply {
            setImageResource(
                if (snap.isPinned) R.drawable.ic_baseline_lock_24 else R.drawable.ic_baseline_speed_24
            )
            setColorFilter(iconTint)
        }

        val modeLabel = StrategySnapshot.formatStrategyLabel(
            context,
            snap.strategyType,
            snap.selectionMode,
            snap.balanceEnabled,
        )
        val activeDisplay = snap.pinnedName.takeIf { snap.isPinned && it.isNotBlank() } ?: snap.activeName
        strategyStatusText?.text = when {
            snap.isPinned -> getString(R.string.strategy_status_pinned, activeDisplay.ifBlank { snap.pinnedTag })
            activeDisplay.isNotBlank() -> getString(R.string.strategy_status_running, modeLabel, activeDisplay)
            else -> getString(R.string.strategy_status_running_no_node, modeLabel)
        }

        strategyStatusDelay?.apply {
            when {
                unavailable -> {
                    visibility = View.VISIBLE
                    setText(R.string.unavailable)
                    setTextColor(
                        readable(
                            if (pinnedUnavailable) {
                                context.getColour(R.color.material_red_500)
                            } else {
                                context.getColorAttr(android.R.attr.textColorSecondary)
                            }
                        )
                    )
                }

                delayMs > 0 -> {
                    visibility = View.VISIBLE
                    text = getString(R.string.strategy_latency_ms, delayMs)
                    setTextColor(readable(StrategySnapshot.resolveLatencyColor(context, delayMs)))
                }

                else -> {
                    visibility = View.GONE
                }
            }
        }
    }

    override fun onBackPressed(): Boolean {
        if (activeLatencyTest?.onBack() == true) return true
        if (isBatchMode) {
            exitBatchMode()
            return true
        }
        if (isReorderMode) {
            cancelReorder()
            return true
        }
        val searchItem = toolbar.menu.findItem(R.id.action_search)
        val searchView = (searchItem?.actionView as? SearchView) ?: toolbar.findViewById<SearchView>(R.id.action_search)
        if (searchView != null && !searchView.isIconified) {
            cancelSearch(searchView)
            return true
        }
        return super.onBackPressed()
    }

    var isReorderMode: Boolean = false
        private set
    private var reorderTarget: GroupFragment? = null

    fun enterReorderMode() {
        if (isBatchMode) {
            exitBatchMode()
        }
        if (isSearchActive || currentSearchQuery.isNotBlank()) {
            safeSnackbar(getString(R.string.msg_sort_search))
            return
        }
        val currentFrag = getCurrentGroupFragment() ?: return
        if (currentFrag.isAllGroupsTab) {
            safeSnackbar(R.string.reorder_all_groups_not_supported)
            return
        }
        val ad = currentFrag.adapter ?: return
        if (ad.configurationIdList.size <= 1) {
            return
        }

        isReorderMode = true
        if (::groupPager.isInitialized) {
            groupPager.isUserInputEnabled = false
        }

        // A drag is a preview. Until Save, neither the sort mode nor any entity changes.
        reorderTarget = currentFrag
        ad.snapshotIds = ad.configurationIdList.toList()
        ad.isReorderMode = true

        currentFrag.view?.findViewById<MaterialButton>(R.id.btn_save_reorder)?.let { saveBtn ->
            applySaveReorderButtonColors(saveBtn)
            saveBtn.isVisible = true
        }
        (activity as? MainActivity)?.binding?.fab?.hide()
        (activity as? MainActivity)?.binding?.fab?.hideProgress(false)
        ad.notifyDataSetChanged()
        updateToolbarForReorderMode()
    }

    internal fun applySaveReorderButtonColors(button: MaterialButton?) {
        val btn = button ?: return
        val ctx = btn.context
        val bgColor = ctx.getColorAttr(R.attr.colorPrimary)
        val fgColor = Theme.resolveOnPrimaryColor(ctx, bgColor)
        btn.backgroundTintList = ColorStateList.valueOf(bgColor)
        btn.setTextColor(fgColor)
        btn.iconTint = ColorStateList.valueOf(fgColor)
    }

    fun saveReorder() {
        val page = reorderTarget ?: return
        val groupId = page.proxyGroup.id
        val previousSort = page.proxyGroup.order
        val displayed = page.adapter?.configurationIdList?.toList() ?: return cancelReorder()
        exitReorderMode()
        persistOrder(groupId, GroupOrder.ORIGIN, { manualProfileOrder(it, displayed) }) { previous ->
            val act = activity as? MainActivity ?: return@persistOrder
            act.snackbar(getString(R.string.reorder_saved_toast))
                .setAction(R.string.undo) {
                    if (isAdded && view != null && !isReorderMode) {
                        persistOrder(groupId, previousSort, { manualProfileOrder(it, previous) })
                    }
                }
                .show()
        }
    }

    fun cancelReorder() {
        if (!isReorderMode) return
        reorderTarget?.adapter?.cancelMove()
        exitReorderMode()
        safeSnackbar(R.string.reorder_cancelled_toast)
    }

    private fun exitReorderMode() {
        isReorderMode = false
        if (::groupPager.isInitialized) groupPager.isUserInputEnabled = true
        val page = reorderTarget
        reorderTarget = null
        page?.view?.findViewById<View>(R.id.btn_save_reorder)?.isGone = true
        (activity as? MainActivity)?.binding?.fab?.show()
        page?.adapter?.let { ad ->
            ad.isReorderMode = false
            ad.snapshotIds = emptyList()
            ad.notifyDataSetChanged()
            if (ad.reloadAfterReorder) {
                ad.reloadAfterReorder = false
                ad.reloadProfiles()
            }
        }
        restoreToolbarFromReorderMode()
        getCurrentGroupFragment()?.checkOrderMenu()
    }

    fun resetToDefaultOrder() {
        val currentFrag = getCurrentGroupFragment() ?: return
        if (currentFrag.isAllGroupsTab) {
            safeSnackbar(R.string.reorder_all_groups_not_supported)
            return
        }
        val groupId = currentFrag.proxyGroup.id
        MaterialAlertDialogBuilder(context ?: return)
            .setTitle(R.string.reset_order_confirm_title)
            .setMessage(R.string.reset_order_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                persistOrder(groupId, GroupOrder.ORIGIN, { it.sorted() }) {
                    safeSnackbar(R.string.reset_order_done_toast)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Room's serial executor preserves tap order. Restrict writes to the touched columns
    // and the original group, including when Undo is tapped from a different tab.
    private fun persistOrder(
        groupId: Long,
        sort: Int,
        arrange: ((List<Long>) -> List<Long>)? = null,
        saved: (List<Long>) -> Unit = {},
    ) {
        if (groupId <= 0L) return
        val db = SagerDatabase.instance
        db.transactionExecutor.execute {
            var previous = emptyList<Long>()
            try {
                db.runInTransaction {
                    if (arrange != null) {
                        previous = SagerDatabase.proxyDao.getIdsByGroup(groupId)
                        arrange(previous).forEachIndexed { index, id ->
                            SagerDatabase.proxyDao.updateUserOrder(groupId, id, index + 1L)
                        }
                    }
                    SagerDatabase.groupDao.updateSortOrder(groupId, sort)
                }
            } catch (e: Exception) {
                Logs.e(e)
                runOnMainDispatcher {
                    if (!isAdded || view == null) return@runOnMainDispatcher
                    adapter.groupFragments[groupId]?.adapter?.reloadProfiles()
                    safeSnackbar(R.string.group_order_save_failed)
                }
                return@execute
            }
            runOnMainDispatcher {
                if (!isAdded || view == null || !::adapter.isInitialized) return@runOnMainDispatcher
                val group = adapter.groupList.firstOrNull { it.id == groupId } ?: return@runOnMainDispatcher
                group.order = sort
                val page = adapter.groupFragments[groupId]
                    ?: (childFragmentManager.findFragmentByTag("f$groupId") as? GroupFragment)
                if (page != null && page.view != null) {
                    page.proxyGroup.order = sort
                    page.checkOrderMenu()
                    page.adapter?.reloadProfiles(resetPosition = arrange == null)
                }
                saved(previous)
            }
        }
    }

    private fun updateToolbarForReorderMode() {
        if (!isToolbarInitialized) return
        val customTitle = view?.findViewById<TextView>(R.id.toolbar_title_view)
        customTitle?.text = getString(R.string.reorder_mode_title)

        toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
        val iconColor = resolveTopBarIconTint(requireContext())
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
            toolbar.navigationIcon = tinted
        }
        toolbar.setNavigationOnClickListener {
            cancelReorder()
        }

        toolbar.menu.findItem(R.id.action_search)?.isVisible = false
        toolbar.menu.findItem(R.id.action_add)?.isVisible = false
        toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = false
        toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = false
        toolbar.menu.findItem(R.id.action_misc)?.isVisible = false
        toolbar.menu.findItem(R.id.action_batch_select_all)?.isVisible = false
        toolbar.menu.findItem(R.id.action_batch_misc)?.isVisible = false

        toolbar.menu.findItem(R.id.action_reorder_save)?.let {
            it.isVisible = true
            it.icon?.let { icon ->
                val tinted = icon.mutate()
                androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
                it.icon = tinted
            }
        }
    }

    private fun restoreToolbarFromReorderMode() {
        if (!isToolbarInitialized) return
        val customTitle = view?.findViewById<TextView>(R.id.toolbar_title_view)
        customTitle?.text = getString(R.string.app_name)

        toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
        val iconColor = resolveTopBarIconTint(requireContext())
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
            toolbar.navigationIcon = tinted
        }
        toolbar.setNavigationOnClickListener {
            (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(GravityCompat.START)
        }

        toolbar.menu.findItem(R.id.action_search)?.isVisible = true
        toolbar.menu.findItem(R.id.action_add)?.isVisible = true
        toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = true
        toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = true
        toolbar.menu.findItem(R.id.action_misc)?.isVisible = true

        toolbar.menu.findItem(R.id.action_reorder_save)?.isVisible = false
    }

    var isBatchMode: Boolean = false
        private set

    fun enterBatchMode() {
        if (isReorderMode) {
            cancelReorder()
        }
        val searchItem = if (isToolbarInitialized) toolbar.menu.findItem(R.id.action_search) else null
        val searchView = (searchItem?.actionView as? SearchView) ?: (if (isToolbarInitialized) toolbar.findViewById<SearchView>(R.id.action_search) else null)
        if (searchView != null && !searchView.isIconified) {
            cancelSearch(searchView)
        }

        val currentFrag = getCurrentGroupFragment()
        val ad = currentFrag?.adapter
        if (ad == null || ad.configurationIdList.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }

        isBatchMode = true
        if (::groupPager.isInitialized) {
            groupPager.isUserInputEnabled = false
        }
        synchronized(multiSelectedIds) {
            multiSelectedIds.clear()
        }

        (activity as? MainActivity)?.binding?.fab?.hide()
        (activity as? MainActivity)?.binding?.fab?.hideProgress(false)

        currentFrag.adapter?.notifyDataSetChanged()
        updateToolbarForBatchMode()
        adjustToolbarActionButtons()
    }

    fun exitBatchMode() {
        if (!isBatchMode) return
        isBatchMode = false
        if (::groupPager.isInitialized) {
            groupPager.isUserInputEnabled = true
        }

        synchronized(multiSelectedIds) {
            multiSelectedIds.clear()
        }

        (activity as? MainActivity)?.binding?.fab?.show()

        getCurrentGroupFragment()?.adapter?.notifyDataSetChanged()
        moe.matsuri.nb4a.ui.MenuScrimHelper.dismissActive()
        restoreToolbarFromBatchMode()
        adjustToolbarActionButtons()
        updateToolbarMenuTitles()
    }

    fun invertSelectionInBatchMode() {
        if (!isBatchMode) return
        val currentFrag = getCurrentGroupFragment() ?: return
        val allIds = currentFrag.adapter?.configurationIdList ?: emptyList()
        if (allIds.isEmpty()) return

        synchronized(multiSelectedIds) {
            val currentlySelected = multiSelectedIds.toSet()
            multiSelectedIds.clear()
            for (id in allIds) {
                if (id !in currentlySelected) {
                    multiSelectedIds.add(id)
                }
            }
        }
        currentFrag.adapter?.notifyDataSetChanged()
        updateToolbarForBatchMode()
    }

    fun toggleSelectAllInBatchMode() {
        invertSelectionInBatchMode()
    }

    fun batchUrlTest() {
        if (!isBatchMode) return
        val selected = synchronized(multiSelectedIds) { multiSelectedIds.toSet() }
        if (selected.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        urlTest(selected)
    }

    fun batchSpeedTest() {
        if (!isBatchMode) return
        val selected = synchronized(multiSelectedIds) { multiSelectedIds.toSet() }
        if (selected.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        confirmSpeedTest(selected)
    }

    fun batchTcpPing() {
        if (!isBatchMode) return
        val selected = synchronized(multiSelectedIds) { multiSelectedIds.toSet() }
        if (selected.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        tcpPingTest(selected)
    }

    private fun getSelectedIdsInDisplayOrder(): List<Long> {
        val selected = synchronized(multiSelectedIds) { multiSelectedIds.toList() }
        if (selected.isEmpty()) return emptyList()
        val selectedSet = selected.toSet()
        val visibleOrder = getCurrentGroupFragment()?.adapter?.configurationIdList?.toList().orEmpty()
        val visibleSet = visibleOrder.toSet()
        return visibleOrder.filter { it in selectedSet } + selected.filter { it !in visibleSet }
    }

    fun batchExportClipboard() {
        if (!isBatchMode) return
        val orderedIds = getSelectedIdsInDisplayOrder()
        if (orderedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        runOnDefaultDispatcher {
            val profiles = orderedIds.mapNotNull { SagerDatabase.proxyDao.getById(it) }
            if (profiles.isEmpty()) {
                onMainDispatcher { safeSnackbar(R.string.batch_no_selection_hint) }
                return@runOnDefaultDispatcher
            }
            val linksList = profiles.mapNotNull { p ->
                runCatching { p.toStdLink(compact = true) }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            if (linksList.isEmpty()) {
                onMainDispatcher { safeSnackbar(getString(R.string.msg_no_standard)) }
                return@runOnDefaultDispatcher
            }
            val links = linksList.joinToString("\n")
            onMainDispatcher {
                SagerNet.trySetPrimaryClip(links)
                safeSnackbar(getString(R.string.msg_copied_selected, linksList.size))
            }
        }
    }

    fun batchExportFile() {
        if (!isBatchMode) return
        val orderedIds = getSelectedIdsInDisplayOrder()
        if (orderedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        runOnDefaultDispatcher {
            val profiles = orderedIds.mapNotNull { SagerDatabase.proxyDao.getById(it) }
            if (profiles.isEmpty()) {
                onMainDispatcher { safeSnackbar(R.string.batch_no_selection_hint) }
                return@runOnDefaultDispatcher
            }
            val linksList = profiles.mapNotNull { p ->
                runCatching { p.toStdLink(compact = true) }.getOrNull()?.takeIf { it.isNotBlank() }
            }
            if (linksList.isEmpty()) {
                onMainDispatcher { safeSnackbar(getString(R.string.msg_no_standard)) }
                return@runOnDefaultDispatcher
            }
            pendingExportProfilesText = linksList.joinToString("\n")
            onMainDispatcher {
                startFilesForResult(exportProfilesToFile, "profiles_selected_${linksList.size}.txt")
            }
        }
    }

    fun batchExportQr() {
        if (!isBatchMode) return
        val orderedIds = getSelectedIdsInDisplayOrder()
        if (orderedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        runOnDefaultDispatcher {
            val profiles = orderedIds.mapNotNull { SagerDatabase.proxyDao.getById(it) }
            if (profiles.isEmpty()) {
                onMainDispatcher { safeSnackbar(R.string.batch_no_selection_hint) }
                return@runOnDefaultDispatcher
            }
            val validProfiles = profiles.filter { it.haveStandardLink() || it.haveLink() }
            if (validProfiles.isEmpty()) {
                onMainDispatcher { safeSnackbar(getString(R.string.msg_no_qr)) }
                return@runOnDefaultDispatcher
            }
            val first = validProfiles.first()
            val hasStd = first.haveStandardLink()
            val stdLink = if (hasStd) runCatching { first.toStdLink() }.getOrNull() else null
            val universalLink = if (first.haveLink()) runCatching { first.requireBean().toUniversalLink() }.getOrNull() else null
            val title = first.displayName() ?: ""
            onMainDispatcher {
                if (validProfiles.size > 1) {
                    safeSnackbar(getString(R.string.msg_first_qr, validProfiles.size))
                }
                QRCodeDialog(
                    stdLink = stdLink,
                    universalLink = universalLink,
                    displayName = title,
                    displayType = first.displayType(),
                    typeInt = first.type,
                    initialIsSn = false,
                ).showAllowingStateLoss(parentFragmentManager)
            }
        }
    }

    fun batchClearTestResults() {
        if (!isBatchMode) return
        val selectedIds = synchronized(multiSelectedIds) { multiSelectedIds.toList() }
        if (selectedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        runOnDefaultDispatcher {
            selectedIds.chunked(500).forEach { chunk ->
                SagerDatabase.proxyDao.clearTestResultsByIds(chunk.toLongArray())
            }
            DataStore.restoreTestResults(selectedIds.toSet())
            onMainDispatcher {
                adapter.groupFragments.values.forEach { it.adapter?.clearTestResults() }
                safeSnackbar(getString(R.string.batch_clear_results_completed, selectedIds.size))
            }
        }
    }

    fun batchClearTrafficStatistics() {
        if (!isBatchMode) return
        val selectedIds = synchronized(multiSelectedIds) { multiSelectedIds.toList() }
        if (selectedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }
        val trafficService = (activity as? MainActivity)?.connection?.service
        runOnDefaultDispatcher {
            val profiles = selectedIds.mapNotNull { SagerDatabase.proxyDao.getById(it) }
            if (profiles.isEmpty()) {
                onMainDispatcher { safeSnackbar(R.string.batch_no_selection_hint) }
                return@runOnDefaultDispatcher
            }
            val toClear = mutableListOf<ProxyEntity>()
            for (profile in profiles) {
                if (profile.tx != 0L || profile.rx != 0L) {
                    profile.tx = 0
                    profile.rx = 0
                    toClear.add(profile)
                }
            }
            if (toClear.isNotEmpty()) {
                ProfileManager.updateProfile(toClear)
            }
            profiles.map { it.id }.chunked(500).forEach { chunk ->
                try {
                    trafficService?.resetTraffic(chunk.toLongArray())
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }
            val clearedIds = profiles.mapTo(HashSet()) { it.id }
            onMainDispatcher {
                adapter.groupFragments.values.forEach { it.adapter?.clearTrafficStatistics(clearedIds) }
                safeSnackbar(getString(R.string.batch_clear_traffic_completed, profiles.size))
            }
        }
    }

    fun batchDelete() {
        if (!isBatchMode) return
        val selectedIds = synchronized(multiSelectedIds) { multiSelectedIds.toList() }
        if (selectedIds.isEmpty()) {
            safeSnackbar(R.string.batch_no_selection_hint)
            return
        }

        val ctx = context ?: MessageStore.getCurrentActivity() ?: return
        runOnDefaultDispatcher {
            val allSelectedProfiles = selectedIds.mapNotNull { SagerDatabase.proxyDao.getById(it) }
            if (allSelectedProfiles.isEmpty()) return@runOnDefaultDispatcher

            val serviceStarted = DataStore.serviceState.started
            val activeProfileId = DataStore.currentProfile
            val toDelete = mutableListOf<ProxyEntity>()
            var skippedActive = false

            for (p in allSelectedProfiles) {
                if (serviceStarted && p.id == activeProfileId) {
                    skippedActive = true
                } else {
                    toDelete.add(p)
                }
            }

            if (toDelete.isEmpty()) {
                onMainDispatcher {
                    safeSnackbar(R.string.batch_skip_active_profile)
                }
                return@runOnDefaultDispatcher
            }

            onMainDispatcher {
                val title = getString(R.string.batch_delete_confirm_title, toDelete.size)
                var message = getString(R.string.batch_delete_confirm_message, toDelete.size)
                if (skippedActive) {
                    message += "\n\n" + getString(R.string.batch_skip_active_profile)
                }

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        runOnDefaultDispatcher {
                            for (profile in toDelete) {
                                ProfileManager.deleteProfile2(profile.groupId, profile.id)
                            }
                            onMainDispatcher {
                                exitBatchMode()
                                if (isCurrentAllGroups()) {
                                    adapter.groupFragments.values.forEach { it.adapter?.reloadProfiles() }
                                } else {
                                    val currentGroup = DataStore.currentGroup()
                                    GroupManager.postReload(currentGroup.id)
                                    getCurrentGroupFragment()?.adapter?.reloadProfiles()
                                }
                                var doneMsg = getString(R.string.batch_delete_completed, toDelete.size)
                                if (skippedActive) {
                                    doneMsg += " · " + getString(R.string.batch_skip_active_profile)
                                }
                                safeSnackbar(doneMsg)
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    fun updateToolbarForBatchMode() {
        if (!isToolbarInitialized) return
        val count = multiSelectedIds.size
        val customTitle = view?.findViewById<TextView>(R.id.toolbar_title_view)
        customTitle?.text = if (count > 0) getString(R.string.batch_selected_count, count) else getString(R.string.action_batch_multiselect)

        toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
        val iconColor = resolveTopBarIconTint(requireContext())
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
            toolbar.navigationIcon = tinted
        }
        toolbar.setNavigationOnClickListener {
            exitBatchMode()
        }

        toolbar.menu.findItem(R.id.action_search)?.isVisible = false
        toolbar.menu.findItem(R.id.action_add)?.isVisible = false
        toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = false
        toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = false
        toolbar.menu.findItem(R.id.action_misc)?.isVisible = false
        toolbar.menu.findItem(R.id.action_reorder_save)?.isVisible = false

        val currentFrag = getCurrentGroupFragment()
        val allIds = currentFrag?.adapter?.configurationIdList ?: emptyList()
        val isAllSelected = allIds.isNotEmpty() && multiSelectedIds.containsAll(allIds)

        listOf(
            R.id.action_batch_select_all,
            R.id.action_batch_misc,
        ).forEach { id ->
            toolbar.menu.findItem(id)?.let { item ->
                item.isVisible = true
                if (id == R.id.action_batch_select_all) {
                    item.title = getString(R.string.invert_selection)
                }
                item.icon?.let { icon ->
                    val tinted = icon.mutate()
                    androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
                    item.icon = tinted
                }
            }
        }
        styleActionBatchMiscMenu()
    }

    private fun restoreToolbarFromBatchMode() {
        if (!isToolbarInitialized) return
        val customTitle = view?.findViewById<TextView>(R.id.toolbar_title_view)
        customTitle?.text = getString(R.string.app_name)

        toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
        val iconColor = resolveTopBarIconTint(requireContext())
        toolbar.navigationIcon?.let {
            val tinted = it.mutate()
            androidx.core.graphics.drawable.DrawableCompat.setTint(tinted, iconColor)
            toolbar.navigationIcon = tinted
        }
        toolbar.setNavigationOnClickListener {
            (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(GravityCompat.START)
        }

        toolbar.menu.findItem(R.id.action_search)?.isVisible = true
        toolbar.menu.findItem(R.id.action_add)?.isVisible = true
        toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = true
        toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = true
        toolbar.menu.findItem(R.id.action_misc)?.isVisible = true

        listOf(
            R.id.action_batch_select_all,
            R.id.action_batch_misc,
            R.id.action_reorder_save,
        ).forEach { id ->
            toolbar.menu.findItem(id)?.isVisible = false
        }
    }

    override fun onKeyDown(ketCode: Int, event: KeyEvent): Boolean {
        val searchItem = if (isToolbarInitialized) toolbar.menu.findItem(R.id.action_search) else null
        val searchView = (searchItem?.actionView as? SearchView) ?: (if (isToolbarInitialized) toolbar.findViewById<SearchView>(R.id.action_search) else null)
        if (searchView != null && (!searchView.isIconified || searchView.hasFocus())) {
            return false
        }
        if (ketCode == KeyEvent.KEYCODE_DPAD_UP || ketCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            val fragment = getCurrentGroupFragment()
            fragment?.configurationListView?.apply {
                if (!hasFocus()) requestFocus()
            }
        }
        return super.onKeyDown(ketCode, event)
    }

    private val importFile =
        registerForActivityResult(ActivityResultContracts.GetContent()) { file ->
            if (file != null) runOnDefaultDispatcher {
                try {
                    val fileName =
                        requireContext().contentResolver.query(file, null, null, null, null)
                            ?.use { cursor ->
                                cursor.moveToFirst()
                                cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)
                                    .let(cursor::getString)
                            }
                    val proxies = mutableListOf<AbstractBean>()
                    if (fileName != null && fileName.endsWith(".zip")) {
                        // try parse wireguard zip
                        val zip =
                            ZipInputStream(requireContext().contentResolver.openInputStream(file)!!)
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val fileText = zip.bufferedReader().readText()
                            RawUpdater.parseRaw(fileText, entry.name)
                                ?.let { pl -> proxies.addAll(pl) }
                            zip.closeEntry()
                        }
                        zip.closeQuietly()
                    } else {
                        val fileText =
                            requireContext().contentResolver.openInputStream(file)!!.use {
                                it.bufferedReader().readText()
                            }
                        RawUpdater.parseRaw(fileText, fileName ?: "")
                            ?.let { pl -> proxies.addAll(pl) }
                    }
                    if (proxies.isEmpty()) onMainDispatcher {
                        safeSnackbar(R.string.no_proxies_found_in_file)
                    } else import(proxies)
                } catch (e: SubscriptionFoundException) {
                    ((activity as? MainActivity) ?: (MessageStore.getCurrentActivity() as? MainActivity))?.importSubscription(e.link.toUri())
                } catch (e: Exception) {
                    Logs.w(e)
                    onMainDispatcher {
                        safeSnackbar(e.readableMessage)
                    }
                }
            }
        }

    suspend fun import(proxies: List<AbstractBean>) {
        val currentGroup = DataStore.currentGroup()
        val targetId = DataStore.selectedGroupForImport()
        val targetGroup = SagerDatabase.groupDao.getById(targetId)
        val shouldDeduplicate = (targetGroup?.subscription?.deduplication == true) || (currentGroup.subscription?.deduplication == true)
        val finalProxies = if (shouldDeduplicate) proxies.deduplicateProxies() else proxies
        for (proxy in finalProxies) {
            ProfileManager.createProfile(targetId, proxy)
        }
        onMainDispatcher {
            DataStore.editingGroup = targetId
            val res = (context ?: SagerNet.application).resources
            val msg = res.getQuantityString(R.plurals.added, finalProxies.size, finalProxies.size)
            safeSnackbar(msg)
        }

    }

    fun isCurrentAllGroups(): Boolean {
        if (!::adapter.isInitialized) return false
        val pos = if (::groupPager.isInitialized) groupPager.currentItem else adapter.selectedGroupIndex
        val group = adapter.groupList.getOrNull(pos) ?: return false
        return group.id == ALL_GROUPS_SENTINEL_ID
    }

    private fun showUnavailableCleanup(groupId: Long) {
        val allGroups = groupId == ALL_GROUPS_SENTINEL_ID
        viewLifecycleOwner.lifecycleScope.launch {
            val failed = withContext(Dispatchers.IO) {
                val profiles = if (allGroups) {
                    ProfileManager.getEnabledProfiles()
                } else SagerDatabase.proxyDao.getByGroup(groupId)
                profiles.filter { it.supportsManualTest && (it.status == 2 || it.status == 3) }
                    .associate { it.id to it.groupId }
            }
            if (failed.isEmpty()) {
                safeSnackbar(R.string.cleanup_none)
                return@launch
            }
            val title = getString(if (allGroups) R.string.cleanup_found_all else R.string.cleanup_found, failed.size)
            val builder = MaterialAlertDialogBuilder(requireContext())
            val actions = if (DataStore.hideUnavailableProfiles) {
                // Keep the explanation outside the action list so it cannot be tapped.
                val header = LayoutInflater.from(builder.context)
                    .inflate(R.layout.dialog_cleanup_auto_hidden_title, null)
                header.findViewById<TextView>(R.id.cleanup_title).text = title
                builder.setCustomTitle(header)
                listOf(R.string.cleanup_delete)
            } else {
                builder.setTitle(title)
                listOf(R.string.cleanup_hide, R.string.cleanup_delete)
            }
            builder
                .setItems(actions.map { getString(it) }.toTypedArray()) { _, which ->
                    if (!isAdded || view == null) return@setItems
                    when (actions[which]) {
                        R.string.cleanup_hide -> hideFailedProfiles(failed.keys)
                        R.string.cleanup_delete -> confirmFailedDeletion(failed, allGroups)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun hideFailedProfiles(failed: Set<Long>) {
        runOnDefaultDispatcher {
            val added = if (DataStore.hideUnavailableProfiles) emptySet() else DataStore.hideFailedTests(failed)
            onMainDispatcher {
                if (!isAdded || view == null) return@onMainDispatcher
                refreshHiddenProfiles()
                if (added.isEmpty()) {
                    safeSnackbar(R.string.already_hidden_profiles)
                } else {
                    snackbar(getString(R.string.hidden_profiles_count, added.size))
                        .setAction(R.string.undo) {
                            runOnDefaultDispatcher {
                                DataStore.restoreTestResults(added)
                                onMainDispatcher { if (isAdded && view != null) refreshHiddenProfiles() }
                            }
                        }.show()
                }
            }
        }
    }

    private fun confirmFailedDeletion(failed: Map<Long, Long>, allGroups: Boolean) {
        val candidates = failed - ProfileManager.protectedCleanupIds()
        if (candidates.isEmpty()) {
            safeSnackbar(R.string.batch_skip_active_profile)
            return
        }
        val skippedActive = candidates.size < failed.size
        val protection = if (skippedActive) "\n\n" + getString(R.string.batch_skip_active_profile) else ""
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.batch_delete_confirm_title, candidates.size))
            .setMessage(getString(R.string.cleanup_delete_message) + protection)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                runOnDefaultDispatcher {
                    val (count, newlyActive) = try {
                        ProfileManager.deleteFailedProfiles(candidates, allGroups)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher { if (isAdded && view != null) safeSnackbar(R.string.cleanup_error) }
                        return@runOnDefaultDispatcher
                    }
                    onMainDispatcher {
                        if (!isAdded || view == null) return@onMainDispatcher
                        refreshHiddenProfiles()
                        var message = getString(R.string.batch_delete_completed, count)
                        if (skippedActive || newlyActive) message += " · " + getString(R.string.batch_skip_active_profile)
                        safeSnackbar(message)
                    }
                }
            }
            .show()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_scan_qr_code -> {
                startActivity(Intent(context, ScannerActivity::class.java))
            }

            R.id.action_import_clipboard -> {
                val text = SagerNet.getClipboardText()
                if (text.isBlank()) {
                    snackbar(getString(R.string.clipboard_empty)).show()
                } else runOnDefaultDispatcher {
                    try {
                        val rawProxies = RawUpdater.parseRaw(text)
                        val currentGroup = DataStore.currentGroup()
                        val targetId = DataStore.selectedGroupForImport()
                        val targetGroup = SagerDatabase.groupDao.getById(targetId)
                        val shouldDeduplicate = (targetGroup?.subscription?.deduplication == true) || (currentGroup.subscription?.deduplication == true)
                        val proxies = if (shouldDeduplicate) rawProxies?.deduplicateProxies() else rawProxies
                        if (proxies.isNullOrEmpty()) {
                            onMainDispatcher {
                                safeSnackbar(R.string.no_proxies_found_in_clipboard)
                            }
                        } else {
                            onMainDispatcher {
                                val previewList = proxies.take(8).joinToString("\n") {
                                    val proto = it.javaClass.simpleName.removeSuffix("Bean")
                                    "• [$proto] ${it.displayName()}"
                                } + if (proxies.size > 8) "\n... (+${proxies.size - 8})" else ""

                                val ctx = context ?: MessageStore.getCurrentActivity()
                                if (ctx != null) {
                                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                                        .setTitle(ctx.getString(R.string.import_preview_title, proxies.size))
                                        .setMessage(previewList)
                                        .setPositiveButton(R.string.import_preview_confirm) { _, _ ->
                                            runOnDefaultDispatcher {
                                                import(proxies)
                                            }
                                        }
                                        .setNegativeButton(android.R.string.cancel, null)
                                        .show()
                                }
                            }
                        }
                    } catch (e: SubscriptionFoundException) {
                        onMainDispatcher {
                            if (e.link.startsWith("sn://")) {
                                ((activity as? MainActivity) ?: (MessageStore.getCurrentActivity() as? MainActivity))?.importSubscription(e.link.toUri())
                            } else {
                                val subscriptionLink = Uri.parse(e.link).getQueryParameter("url") ?: e.link

                                val group = ProxyGroup(type = GroupType.SUBSCRIPTION)
                                val subscription = SubscriptionBean()
                                group.subscription = subscription
                                subscription.link = subscriptionLink
                                subscription.autoUpdate = false
                                group.name = ""
                                val ctx = context ?: MessageStore.getCurrentActivity() ?: SagerNet.application
                                ctx.startActivity(Intent(ctx, GroupSettingsActivity::class.java).apply {
                                    putExtra(GroupSettingsActivity.EXTRA_FROM_CLIPBOARD, true)
                                    putExtra(GroupSettingsActivity.EXTRA_GROUP_SUBSCRIPTION_LINK, subscriptionLink)
                                    if (ctx == SagerNet.application) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                })
                            }
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                        onMainDispatcher {
                            safeSnackbar(e.readableMessage)
                        }
                    }
                }
            }

            R.id.action_import_file -> {
                startFilesForResult(importFile, "*/*")
            }

            R.id.action_new_socks -> {
                startActivity(Intent(requireActivity(), SocksSettingsActivity::class.java))
            }

            R.id.action_new_http -> {
                startActivity(Intent(requireActivity(), HttpSettingsActivity::class.java))
            }

            R.id.action_new_ss -> {
                startActivity(Intent(requireActivity(), ShadowsocksSettingsActivity::class.java))
            }

            R.id.action_new_ssr -> {
                startActivity(Intent(requireActivity(), ShadowsocksRSettingsActivity::class.java))
            }

            R.id.action_new_vmess -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java))
            }

            R.id.action_new_vless -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                })
            }

            R.id.action_new_xhttp -> {
                startActivity(Intent(requireActivity(), VMessSettingsActivity::class.java).apply {
                    putExtra("vless", true)
                    putExtra("xhttp", true)
                })
            }

            R.id.action_new_trojan -> {
                startActivity(Intent(requireActivity(), TrojanSettingsActivity::class.java))
            }

            R.id.action_new_trojan_go -> {
                startActivity(Intent(requireActivity(), TrojanGoSettingsActivity::class.java))
            }

            R.id.action_new_mieru -> {
                startActivity(Intent(requireActivity(), MieruSettingsActivity::class.java))
            }

            R.id.action_new_naive -> {
                startActivity(Intent(requireActivity(), NaiveSettingsActivity::class.java))
            }

            R.id.action_new_hysteria -> {
                startActivity(Intent(requireActivity(), HysteriaSettingsActivity::class.java))
            }

            R.id.action_new_tuic -> {
                startActivity(Intent(requireActivity(), TuicSettingsActivity::class.java))
            }

            R.id.action_new_juicity -> {
                startActivity(Intent(requireActivity(), JuicitySettingsActivity::class.java))
            }

            R.id.action_new_ssh -> {
                startActivity(Intent(requireActivity(), SSHSettingsActivity::class.java))
            }

            R.id.action_new_snell -> {
                startActivity(Intent(requireActivity(), SnellSettingsActivity::class.java))
            }

            R.id.action_new_wg -> {
                startActivity(Intent(requireActivity(), WireGuardSettingsActivity::class.java))
            }

            R.id.action_new_shadowtls -> {
                startActivity(Intent(requireActivity(), ShadowTLSSettingsActivity::class.java))
            }

            R.id.action_new_anytls -> {
                startActivity(Intent(requireActivity(), AnyTLSSettingsActivity::class.java))
            }

            R.id.action_new_config -> {
                startActivity(Intent(requireActivity(), ConfigSettingActivity::class.java))
            }

            R.id.action_new_chain -> {
                startActivity(Intent(requireActivity(), ChainSettingsActivity::class.java))
            }

            R.id.action_new_balancer -> {
                startActivity(Intent(requireActivity(), BalancerSettingsActivity::class.java))
            }

            R.id.action_update_subscription -> {
                val isAll = isCurrentAllGroups()
                if (isAll) {
                    runOnLifecycleDispatcher {
                        val subGroups = SagerDatabase.groupDao.allGroups().filter { it.type == GroupType.SUBSCRIPTION }
                        if (subGroups.isEmpty()) {
                            safeSnackbar(getString(R.string.msg_no_updates))
                        } else {
                            subGroups.forEach { GroupUpdater.startUpdate(it, true) }
                            safeSnackbar(getString(R.string.msg_updating_all, subGroups.size))
                        }
                    }
                } else {
                    val group = DataStore.currentGroup()
                    if (group.type != GroupType.SUBSCRIPTION) {
                        snackbar(R.string.group_not_subscription).show()
                        Logs.e("onMenuItemClick: Group(${group.displayName()}) is not subscription")
                    } else {
                        runOnLifecycleDispatcher {
                            GroupUpdater.startUpdate(group, true)
                        }
                    }
                }
            }

            R.id.action_clear_traffic_statistics -> {
                val trafficService = (activity as? MainActivity)?.connection?.service
                val isAll = isCurrentAllGroups()
                runOnDefaultDispatcher {
                    val profiles = if (isAll) {
                        ProfileManager.getEnabledProfiles()
                    } else {
                        SagerDatabase.proxyDao.getByGroup(DataStore.currentGroupId())
                    }
                    val toClear = mutableListOf<ProxyEntity>()
                    if (profiles.isNotEmpty()) for (profile in profiles) {
                        if (profile.tx != 0L || profile.rx != 0L) {
                            profile.tx = 0
                            profile.rx = 0
                            toClear.add(profile)
                        }
                    }
                    if (toClear.isNotEmpty()) {
                        ProfileManager.updateProfile(toClear)
                    }
                    try {
                        trafficService?.resetTraffic(profiles.map { it.id }.toLongArray())
                    } catch (e: Exception) {
                        Logs.w(e)
                    }
                    onMainDispatcher {
                        adapter.groupFragments.values.forEach { it.adapter?.clearTrafficStatistics() }
                    }
                }
            }

            R.id.action_connection_test_clear_results -> {
                val isAll = isCurrentAllGroups()
                runOnDefaultDispatcher {
                    if (isAll) {
                        SagerDatabase.proxyDao.clearAllTestResults()
                    } else {
                        SagerDatabase.proxyDao.clearTestResults(DataStore.currentGroupId())
                    }
                    DataStore.restoreTestResults()
                    onMainDispatcher {
                        adapter.groupFragments.values.forEach { it.adapter?.clearTestResults() }
                    }
                }
            }

            R.id.action_connection_test_delete_unavailable -> {
                val pos = if (::groupPager.isInitialized) groupPager.currentItem else adapter.selectedGroupIndex
                val groupId = adapter.groupList.getOrNull(pos)?.id ?: return true
                showUnavailableCleanup(groupId)
            }

            R.id.action_remove_duplicate -> {
                val isAll = isCurrentAllGroups()
                runOnDefaultDispatcher {
                    val targetGroupId = if (isAll) ALL_GROUPS_SENTINEL_ID else (DataStore.selectedGroup.takeIf { it > 0 } ?: DataStore.currentGroupId())
                    val profiles = if (isAll) {
                        ProfileManager.getEnabledProfiles()
                    } else {
                        SagerDatabase.proxyDao.getByGroup(targetGroupId)
                    }
                    val grouped = profiles.groupBy { pf ->
                        runCatching {
                            Protocols.Deduplication(pf.requireBean(), pf.displayType()).hash()
                        }.getOrElse { "id_${pf.id}" }
                    }
                    val toClear = mutableListOf<ProxyEntity>()
                    val keptMapping = mutableMapOf<Long, Long>()

                    for ((_, group) in grouped) {
                        if (group.size > 1) {
                            // 保留首个节点；若当前选中的节点也在该重复组内，则优先保留当前选中节点
                            val kept = group.find { it.id == DataStore.selectedProxy } ?: group.first()
                            for (pf in group) {
                                if (pf.id != kept.id) {
                                    toClear.add(pf)
                                    keptMapping[pf.id] = kept.id
                                }
                            }
                        }
                    }

                    onMainDispatcher {
                        if (toClear.isEmpty()) {
                            safeSnackbar(R.string.no_duplicate_profiles)
                        } else {
                            val ctx = context ?: MessageStore.getCurrentActivity()
                            if (ctx != null) {
                                val promptHeader = getString(R.string.msg_remove_duplicates, toClear.size) + "\n"
                                MaterialAlertDialogBuilder(ctx).setTitle(R.string.confirm)
                                    .setMessage(
                                        promptHeader +
                                                toClear.mapIndexedNotNull { index, proxyEntity ->
                                                    if (index < 20) {
                                                        proxyEntity.displayName()
                                                    } else if (index == 20) {
                                                        "......"
                                                    } else {
                                                        null
                                                    }
                                                }.joinToString("\n")
                                    )
                                    .setPositiveButton(R.string.yes) { _, _ ->
                                        val count = toClear.size
                                        runOnDefaultDispatcher {
                                            // 平滑迁移选中项：若当前选中的节点在删除列表中，无缝迁移至保留节点
                                            val currentSelected = DataStore.selectedProxy
                                            if (keptMapping.containsKey(currentSelected)) {
                                                DataStore.selectedProxy = keptMapping[currentSelected] ?: 0L
                                            }

                                            SagerDatabase.proxyDao.deleteProxy(toClear)
                                            val affectedGroupIds = toClear.map { it.groupId }.distinct().filter { it > 0L }
                                            if (isAll) {
                                                affectedGroupIds.forEach { gid ->
                                                    GroupManager.rearrange(gid)
                                                    GroupManager.postReload(gid)
                                                }
                                            } else {
                                                GroupManager.rearrange(targetGroupId)
                                                GroupManager.postReload(targetGroupId)
                                            }

                                            onMainDispatcher {
                                                adapter.groupFragments.values.forEach { it.adapter?.reloadProfiles() }
                                                val res = (context ?: SagerNet.application).resources
                                                safeSnackbar(res.getString(R.string.duplicate_profiles_removed, count))
                                            }
                                        }
                                    }
                                    .setNegativeButton(R.string.no, null)
                                    .show()
                            }
                        }
                    }
                }
                return true
            }

            R.id.action_export_clipboard -> {
                val isSearching = currentSearchQuery.isNotBlank()
                val isAll = isCurrentAllGroups()
                runOnDefaultDispatcher {
                    val (profiles, _) = getProfilesForExport()
                    if (profiles.isEmpty()) {
                        onMainDispatcher {
                            if (isSearching) safeSnackbar(getString(R.string.msg_no_search)) else safeSnackbar(R.string.no_proxies_found_in_subscription)
                        }
                        return@runOnDefaultDispatcher
                    }
                    val links = profiles.mapNotNull { p ->
                        runCatching { p.toStdLink(compact = true) }.getOrNull()?.takeIf { it.isNotBlank() }
                    }.joinToString("\n")

                    if (links.isBlank()) {
                        onMainDispatcher {
                            safeSnackbar(getString(R.string.msg_no_standard))
                        }
                        return@runOnDefaultDispatcher
                    }

                    onMainDispatcher {
                        SagerNet.trySetPrimaryClip(links)
                        val count = profiles.size
                        val msg = if (isSearching) {
                            getString(R.string.msg_copied_results, count)
                        } else if (isAll) {
                            getString(R.string.msg_copied_all, count)
                        } else {
                            getString(R.string.msg_copied_group, count)
                        }
                        safeSnackbar(msg)
                    }
                }
                return true
            }

            R.id.action_export_file -> {
                val isSearching = currentSearchQuery.isNotBlank()
                val isAll = isCurrentAllGroups()
                runOnDefaultDispatcher {
                    val (profiles, name) = getProfilesForExport()
                    if (profiles.isEmpty()) {
                        onMainDispatcher {
                            if (isSearching) safeSnackbar(getString(R.string.msg_no_search)) else safeSnackbar(R.string.no_proxies_found_in_subscription)
                        }
                        return@runOnDefaultDispatcher
                    }
                    val links = profiles.mapNotNull { p ->
                        runCatching { p.toStdLink(compact = true) }.getOrNull()?.takeIf { it.isNotBlank() }
                    }.joinToString("\n")

                    if (links.isBlank()) {
                        onMainDispatcher {
                            safeSnackbar(getString(R.string.msg_no_standard))
                        }
                        return@runOnDefaultDispatcher
                    }

                    pendingExportProfilesText = links
                    onMainDispatcher {
                        startFilesForResult(exportProfilesToFile, "profiles_${name}.txt")
                    }
                }
                return true
            }

            R.id.action_export_qr -> {
                val isSearching = currentSearchQuery.isNotBlank()
                runOnDefaultDispatcher {
                    val (profiles, _) = getProfilesForExport()
                    if (profiles.isEmpty()) {
                        onMainDispatcher {
                            if (isSearching) safeSnackbar(getString(R.string.msg_no_search)) else safeSnackbar(R.string.no_proxies_found_in_subscription)
                        }
                        return@runOnDefaultDispatcher
                    }
                    val validProfiles = profiles.filter { it.haveStandardLink() || it.haveLink() }
                    if (validProfiles.isEmpty()) {
                        onMainDispatcher {
                            safeSnackbar(getString(R.string.msg_no_qr))
                        }
                        return@runOnDefaultDispatcher
                    }
                    val first = validProfiles.first()
                    val hasStd = first.haveStandardLink()
                    val stdLink = if (hasStd) runCatching { first.toStdLink() }.getOrNull() else null
                    val universalLink = if (first.haveLink()) runCatching { first.requireBean().toUniversalLink() }.getOrNull() else null
                    val title = first.displayName() ?: ""
                    onMainDispatcher {
                        if (validProfiles.size > 1) {
                            safeSnackbar(getString(R.string.msg_first_qr, validProfiles.size))
                        }
                        QRCodeDialog(
                            stdLink = stdLink,
                            universalLink = universalLink,
                            displayName = title,
                            displayType = first.displayType(),
                            typeInt = first.type,
                            initialIsSn = false
                        ).showAllowingStateLoss(parentFragmentManager)
                    }
                }
                return true
            }

            R.id.action_locate_active_profile -> {
                locateActiveProfile()
                return true
            }

            R.id.action_speed_test_group -> {
                confirmSpeedTest()
            }

            R.id.action_connection_url_test -> {
                urlTest()
            }

            R.id.action_connection_tcp_ping -> {
                tcpPingTest()
            }

            R.id.action_show_hidden_profiles -> {
                refreshHiddenProfiles(!showHiddenProfiles)
                return true
            }

            R.id.action_hide_unavailable -> {
                item.isChecked = !item.isChecked
                DataStore.hideUnavailableProfiles = item.isChecked
                refreshHiddenProfiles()
                return true
            }

            R.id.action_reorder_profiles -> {
                enterReorderMode()
                return true
            }

            R.id.action_reset_profiles_order -> {
                resetToDefaultOrder()
                return true
            }

            R.id.action_reorder_save -> {
                saveReorder()
                return true
            }

            R.id.action_batch_multiselect -> {
                enterBatchMode()
                return true
            }

            R.id.action_batch_select_all -> {
                invertSelectionInBatchMode()
                return true
            }

            R.id.action_batch_url_test -> {
                batchUrlTest()
                return true
            }

            R.id.action_batch_speed_test -> {
                batchSpeedTest()
                return true
            }

            R.id.action_batch_delete -> {
                batchDelete()
                return true
            }

            R.id.action_batch_export_clipboard -> {
                batchExportClipboard()
                return true
            }

            R.id.action_batch_export_file -> {
                batchExportFile()
                return true
            }

            R.id.action_batch_export_qr -> {
                batchExportQr()
                return true
            }

            R.id.action_batch_tcp_ping -> {
                batchTcpPing()
                return true
            }

            R.id.action_batch_clear_results -> {
                batchClearTestResults()
                return true
            }

            R.id.action_batch_clear_traffic -> {
                batchClearTrafficStatistics()
                return true
            }

            else -> return false
        }
        return true
    }

    private fun showStrategyNotice(speed: Boolean) {
        val main = activity as? MainActivity ?: return
        if (runningLatency == null) displayedLatency?.dismiss(animated = false)
        strategyNotice?.dismiss()
        strategyNotice = main.strategyTestNotice(speed).also { it.show() }
    }

    // Decide from the full scope before replacing a running test or asking to consume data.
    private fun prepareManualTest(
        groupId: Long,
        ids: Set<Long>?,
        tcp: Boolean = false,
        speed: Boolean = false,
        onReady: (ManualTestTargets) -> Unit,
    ) {
        pendingManualTest?.cancel()
        strategyNotice?.dismiss()
        pendingManualTest = viewLifecycleOwner.lifecycleScope.launch {
            val selection = try {
                withContext(Dispatchers.IO) { LatencyTest.loadTargets(groupId, ids, tcp) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                safeSnackbar(R.string.latency_panel_failed)
                return@launch
            }
            if (!isAdded || view == null) return@launch
            if (selection.onlyStrategies) {
                showStrategyNotice(speed)
            } else {
                onReady(selection)
            }
        }
    }

    fun confirmSpeedTest(targetProfileIds: Set<Long>? = null) {
        if (DataStore.runningTest || !isAdded || view == null) return
        val group = adapter.groupList.getOrNull(groupPager.currentItem) ?: DataStore.currentGroup()
        prepareManualTest(group.id, targetProfileIds, speed = true) { selection ->
            if (DataStore.runningTest) return@prepareManualTest
            if (selection.profiles.isEmpty()) {
                safeSnackbar(R.string.latency_panel_empty)
                return@prepareManualTest
            }
            val count = targetProfileIds?.let { selection.profiles.size }
            val title = if (count != null) getString(R.string.batch_speed_test_confirm_title, count) else getString(R.string.speed_test_confirm_title)
            val msg = if (count != null) getString(R.string.batch_speed_test_confirm_message, count) else getString(R.string.speed_test_confirm_message)
            val notice = if (selection.strategies > 0) {
                "\n\n" + getString(R.string.strategy_test_skipped, selection.strategies)
            } else ""
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(title)
                .setMessage(msg + notice)
                .setPositiveButton(R.string.speed_test_group) { _, _ -> speedTest(targetProfileIds, group) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun speedTest(targetProfileIds: Set<Long>?, group: ProxyGroup) {
        if (DataStore.runningTest || !isAdded || view == null) return
        DataStore.runningTest = true
        val isAll = group.id == ALL_GROUPS_SENTINEL_ID
        val baseName = if (isAll) getString(R.string.group_tab_all) else group.groupLabel(requireContext())
        var displayName = baseName
        val binding = LayoutProgressListBinding.inflate(layoutInflater)
        binding.progressCircular.isGone = true
        binding.progressLinear.isVisible = true
        binding.progressLinear.max = 1
        binding.progressLinear.setProgressCompat(0, false)
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.speed_test_group)
            .setView(binding.root)
            .setPositiveButton(R.string.minimize, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setCancelable(false)
        val dialog = builder.show()
        speedTestDialog = dialog

        val runner = SpeedTestQueueRunner(
            sessionFactory = ::AndroidSpeedTestSession,
            failureSnapshot = { profile, error ->
                SpeedTestSnapshot(
                    profileId = profile.id,
                    profileName = profile.displayName(),
                    mode = DataStore.speedTestMode,
                    stage = SpeedTestQueueRunner.STAGE_ERROR,
                    error = error.readableMessage,
                    done = true,
                )
            },
        )
        speedTestRunner = runner

        fun stop() {
            runner.cancel()
            speedTestJob?.cancel()
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            speedTestHidden = true
            speedTestNotification = ConnectionTestNotification(
                dialog.context,
                "[$displayName] ${getString(R.string.speed_test_group)}",
            )
            dialog.hide()
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            stop()
            dialog.dismiss()
        }

        speedTestJob = runOnDefaultDispatcher {
            try {
                // Recheck after confirmation in case a subscription changed with the dialog open.
                val selection = LatencyTest.loadTargets(group.id, targetProfileIds)
                val profiles = selection.profiles
                if (profiles.isEmpty()) {
                    onMainDispatcher {
                        dialog.dismiss()
                        if (selection.onlyStrategies && isAdded && view != null) showStrategyNotice(speed = true)
                    }
                    return@runOnDefaultDispatcher
                }
                onMainDispatcher {
                    if (targetProfileIds != null) displayName = "$baseName (${profiles.size})"
                    binding.progressLinear.max = profiles.size
                    binding.progressLinear.setProgressCompat(0, false)
                    binding.progress.text = "0 / ${profiles.size}"
                }
                runner.run(profiles) { index, total, sample ->
                    val rxBytes = sample.downloadBitsPerSecond / 8
                    val txBytes = sample.uploadBitsPerSecond / 8
                    runOnMainDispatcher {
                        (activity as? MainActivity)?.binding?.stats?.updateSpeed(txBytes, rxBytes)
                        try {
                            (activity as? MainActivity)?.connection?.service?.postNotificationSpeed(
                                io.nekohasekai.sagernet.aidl.SpeedDisplayData(
                                    txRateProxy = txBytes,
                                    rxRateProxy = rxBytes,
                                    txTotal = sample.uploadBytes,
                                    rxTotal = sample.downloadBytes,
                                )
                            )
                        } catch (_: Exception) {}
                        adapter.groupFragments.values.forEach { fragment ->
                            fragment.adapter?.updateSpeedTestLive(sample.profileId, sample)
                        }
                    }
                    val outcome = SpeedTestOutcome.completedOrNull(
                        mode = sample.mode,
                        stage = sample.stage,
                        done = sample.done,
                        cancelled = sample.cancelled,
                        error = sample.error,
                        downloadBitsPerSecond = sample.downloadBitsPerSecond,
                        uploadBitsPerSecond = sample.uploadBitsPerSecond,
                    )
                    if (outcome != null) {
                        DataStore.recordProfileSpeedTestTimestamp(sample.profileId)
                        if (SagerDatabase.proxyDao.updateSpeedTestResult(
                                proxyId = sample.profileId,
                                mode = outcome.mode,
                                downloadBitsPerSecond = outcome.downloadBitsPerSecond,
                                uploadBitsPerSecond = outcome.uploadBitsPerSecond,
                            ) > 0
                        ) {
                            runOnMainDispatcher {
                                adapter.groupFragments.values.forEach { fragment ->
                                    fragment.adapter?.updateSpeedTestResult(sample.profileId, outcome)
                                }
                            }
                        }
                    } else if (sample.done && sample.error.isNotBlank()) {
                        runOnDefaultDispatcher {
                            val p = SagerDatabase.proxyDao.getById(sample.profileId)
                            if (p != null) {
                                p.status = 3
                                p.error = sample.error
                                SagerDatabase.proxyDao.updateProxy(p)
                                ProfileManager.postUpdate(sample.profileId)
                            }
                        }
                    }
                    runOnMainDispatcher {
                        val detail = formatSpeedTestSnapshot(sample)
                        speedTestNotification?.updateNotification(index + 1, total, false, detail)
                        if (!speedTestHidden && isAdded) {
                            val completed = completedSpeedTestCount(index, total, sample.done)
                            binding.nowTesting.text = detail
                            binding.progress.text = "$completed / $total"
                            binding.progressLinear.setProgressCompat(completed, true)
                        }
                    }
                }
                onMainDispatcher {
                    dialog.dismiss()
                }
            } catch (_: CancellationException) {
                runOnMainDispatcher {
                    if (!speedTestHidden && isAdded) {
                        binding.nowTesting.text = getString(R.string.speed_test_stage_cancelled)
                    }
                }
            } finally {
                runOnMainDispatcher {
                    (activity as? MainActivity)?.binding?.stats?.updateSpeed(0, 0)
                    try {
                        (activity as? MainActivity)?.connection?.service?.postNotificationSpeed(
                            io.nekohasekai.sagernet.aidl.SpeedDisplayData(0, 0, 0, 0, 0, 0)
                        )
                    } catch (_: Exception) {}
                    adapter.groupFragments.values.forEach { fragment ->
                        fragment.adapter?.clearSpeedTestLive()
                        fragment.adapter?.reloadProfiles()
                    }
                }
                speedTestNotification?.updateNotification(0, 0, true)
                speedTestNotification = null
                speedTestDialog = null
                speedTestHidden = false
                speedTestRunner = null
                speedTestJob = null
                DataStore.runningTest = false
            }
        }
    }

    fun speedTestSingle(profile: ProxyEntity) {
        if (!profile.supportsManualTest) return showStrategyNotice(speed = true)
        if (DataStore.runningTest) return else DataStore.runningTest = true
        val binding = LayoutProgressListBinding.inflate(layoutInflater)
        binding.progressCircular.isGone = true
        binding.progressLinear.isVisible = true
        binding.progressLinear.max = 1
        binding.progressLinear.setProgressCompat(0, false)
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.action_test_profile_speed)
            .setView(binding.root)
            .setPositiveButton(R.string.minimize, null)
            .setNegativeButton(android.R.string.cancel, null)
            .setCancelable(false)
        val dialog = builder.show()
        speedTestDialog = dialog

        val runner = SpeedTestQueueRunner(
            sessionFactory = ::AndroidSpeedTestSession,
            failureSnapshot = { p, error ->
                SpeedTestSnapshot(
                    profileId = p.id,
                    profileName = p.displayName(),
                    mode = DataStore.speedTestMode,
                    stage = SpeedTestQueueRunner.STAGE_ERROR,
                    error = error.readableMessage,
                    done = true,
                )
            },
        )
        speedTestRunner = runner

        fun stop() {
            runner.cancel()
            speedTestJob?.cancel()
        }

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            speedTestHidden = true
            speedTestNotification = ConnectionTestNotification(
                dialog.context,
                "[${profile.displayName()}] ${getString(R.string.action_test_profile_speed)}",
            )
            dialog.hide()
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            stop()
            dialog.dismiss()
        }

        speedTestJob = runOnDefaultDispatcher {
            try {
                val profiles = listOf(profile)
                onMainDispatcher {
                    binding.progressLinear.max = 1
                    binding.progressLinear.setProgressCompat(0, false)
                    binding.progress.text = "0 / 1"
                }
                runner.run(profiles) { index, total, sample ->
                    val rxBytes = sample.downloadBitsPerSecond / 8
                    val txBytes = sample.uploadBitsPerSecond / 8
                    runOnMainDispatcher {
                        (activity as? MainActivity)?.binding?.stats?.updateSpeed(txBytes, rxBytes)
                        try {
                            (activity as? MainActivity)?.connection?.service?.postNotificationSpeed(
                                io.nekohasekai.sagernet.aidl.SpeedDisplayData(
                                    txRateProxy = txBytes,
                                    rxRateProxy = rxBytes,
                                    txTotal = sample.uploadBytes,
                                    rxTotal = sample.downloadBytes,
                                )
                            )
                        } catch (_: Exception) {}
                        adapter.groupFragments.values.forEach { fragment ->
                            fragment.adapter?.updateSpeedTestLive(sample.profileId, sample)
                        }
                    }
                    val outcome = SpeedTestOutcome.completedOrNull(
                        mode = sample.mode,
                        stage = sample.stage,
                        done = sample.done,
                        cancelled = sample.cancelled,
                        error = sample.error,
                        downloadBitsPerSecond = sample.downloadBitsPerSecond,
                        uploadBitsPerSecond = sample.uploadBitsPerSecond,
                    )
                    if (outcome != null) {
                        DataStore.recordProfileSpeedTestTimestamp(sample.profileId)
                        if (SagerDatabase.proxyDao.updateSpeedTestResult(
                                proxyId = sample.profileId,
                                mode = outcome.mode,
                                downloadBitsPerSecond = outcome.downloadBitsPerSecond,
                                uploadBitsPerSecond = outcome.uploadBitsPerSecond,
                            ) > 0
                        ) {
                            runOnMainDispatcher {
                                adapter.groupFragments.values.forEach { fragment ->
                                    fragment.adapter?.updateSpeedTestResult(sample.profileId, outcome)
                                }
                            }
                        }
                    } else if (sample.done && sample.error.isNotBlank()) {
                        runOnDefaultDispatcher {
                            val p = SagerDatabase.proxyDao.getById(sample.profileId)
                            if (p != null) {
                                p.status = 3
                                p.error = sample.error
                                SagerDatabase.proxyDao.updateProxy(p)
                                ProfileManager.postUpdate(sample.profileId)
                            }
                        }
                    }
                    runOnMainDispatcher {
                        val detail = formatSpeedTestSnapshot(sample)
                        speedTestNotification?.updateNotification(index + 1, total, false, detail)
                        if (!speedTestHidden && isAdded) {
                            val completed = completedSpeedTestCount(index, total, sample.done)
                            binding.nowTesting.text = detail
                            binding.progress.text = "$completed / $total"
                            binding.progressLinear.setProgressCompat(completed, true)
                        }
                    }
                }
                onMainDispatcher {
                    dialog.dismiss()
                }
            } catch (_: CancellationException) {
                runOnMainDispatcher {
                    dialog.dismiss()
                }
            } catch (e: Exception) {
                Logs.w(e)
                runOnMainDispatcher {
                    snackbar(e.readableMessage).show()
                    dialog.dismiss()
                }
            } finally {
                runOnMainDispatcher {
                    (activity as? MainActivity)?.binding?.stats?.updateSpeed(0, 0)
                    try {
                        (activity as? MainActivity)?.connection?.service?.postNotificationSpeed(
                            io.nekohasekai.sagernet.aidl.SpeedDisplayData(0, 0, 0, 0, 0, 0)
                        )
                    } catch (_: Exception) {}
                    adapter.groupFragments.values.forEach { fragment ->
                        fragment.adapter?.clearSpeedTestLive()
                        fragment.adapter?.reloadProfiles()
                    }
                    if (speedTestDialog === dialog) {
                        speedTestDialog = null
                    }
                    speedTestNotification?.updateNotification(0, 0, true)
                    speedTestNotification?.cancel()
                    speedTestNotification = null
                    speedTestHidden = false
                }
                speedTestRunner = null
                speedTestJob = null
                DataStore.runningTest = false
            }
        }
    }

    private fun formatSpeedTestSnapshot(snapshot: SpeedTestSnapshot): String {
        val stage = when (snapshot.stage) {
            SpeedTestQueueRunner.STAGE_DISCOVERY -> getString(R.string.speed_test_stage_discovery)
            SpeedTestQueueRunner.STAGE_LATENCY -> getString(R.string.speed_test_stage_latency)
            SpeedTestQueueRunner.STAGE_DOWNLOAD -> getString(R.string.speed_test_stage_download)
            SpeedTestQueueRunner.STAGE_UPLOAD -> getString(R.string.speed_test_stage_upload)
            SpeedTestQueueRunner.STAGE_COMPLETE -> getString(R.string.speed_test_stage_complete)
            SpeedTestQueueRunner.STAGE_CANCELLED -> getString(R.string.speed_test_stage_cancelled)
            SpeedTestQueueRunner.STAGE_ERROR -> getString(R.string.speed_test_stage_error)
            else -> getString(R.string.speed_test_stage_pending)
        }
        return buildString {
            append(snapshot.profileName).append(" — ").append(stage)
            if (snapshot.downloadBitsPerSecond > 0) append('\n').append(
                getString(
                    R.string.speed_test_download_format,
                    getString(R.string.speed_test_rate_mbps, snapshot.downloadBitsPerSecond / 1_000_000.0),
                    Formatter.formatFileSize(requireContext(), snapshot.downloadBytes),
                )
            )
            if (snapshot.uploadBitsPerSecond > 0) append('\n').append(
                getString(
                    R.string.speed_test_upload_format,
                    getString(R.string.speed_test_rate_mbps, snapshot.uploadBitsPerSecond / 1_000_000.0),
                    Formatter.formatFileSize(requireContext(), snapshot.uploadBytes),
                )
            )
            if (snapshot.latencyMs > 0) append('\n').append(
                getString(R.string.speed_test_latency_format, snapshot.latencyMs)
            )
            val server = listOf(snapshot.serverName, snapshot.serverCountry)
                .filter { it.isNotBlank() }
                .joinToString(", ")
            if (server.isNotBlank()) append('\n').append(getString(R.string.speed_test_server_format, server))
            if (snapshot.error.isNotBlank()) append('\n').append(snapshot.error)
        }
    }

    private var activeLatencyTest: LatencyTest? = null

    private fun hasInitializedAdapter() = ::adapter.isInitialized

    private fun reloadAfterLatencyTest(groupId: Long, all: Boolean, error: Boolean) {
        if (!isAdded || view == null || !::adapter.isInitialized) return
        if (showHiddenProfiles) refreshHiddenProfiles()
        adapter.groupFragments.values.toList().forEach { page ->
            if (page.isAdded && page.view != null && (all || page.isAllGroupsTab ||
                    page.proxyGroup.id == groupId)) {
                page.adapter?.reloadProfiles(afterLatencyTest = true)
            }
        }
        if (error) safeSnackbar(R.string.latency_panel_failed)
    }

    private class LatencyTest(
        private val groupId: Long,
        private val tcp: Boolean,
        private val targets: Set<Long>?,
        private val scopeName: String,
        private val targetUrl: String?,
        private val retry: Boolean,
        initiallyExpanded: Boolean,
    ) {
        companion object {
            fun loadTargets(groupId: Long, ids: Set<Long>?, tcp: Boolean = false): ManualTestTargets {
                val candidates = when {
                    groupId == ALL_GROUPS_SENTINEL_ID -> ProfileManager.getEnabledProfiles()
                    DataStore.isGroupDisabled(groupId) -> emptyList()
                    else -> SagerDatabase.proxyDao.getByGroup(groupId)
                }
                return manualTestTargets(candidates, ids, tcp)
            }
        }

        private val order = LiveLatencyOrder()
        private var host: ConfigurationFragment? = null
        private var pendingSort: Job? = null
        private var resultsChanged = false
        private val stats = LatencyBatch(android.os.SystemClock.elapsedRealtime())
        private val title = (if (tcp) "TCP Ping" else "URLTest") + " · " +
            (if (retry) SagerNet.application.getString(R.string.latency_panel_retry_scope, scopeName) else scopeName)
        private var panel: LatencyPanel? = null
        private var notification: ConnectionTestNotification? = null
        private lateinit var job: Job
        private var stopped = false
        private var expanded = initiallyExpanded
        private var backgrounded = false
        private var dismissed = false
        private var pendingCompletionReload = false
        private val all get() = groupId == ALL_GROUPS_SENTINEL_ID

        val isExpanded get() = panel?.expanded ?: expanded
        val isPanelShown get() = panel != null
        fun onBack() = panel?.onBack() == true

        fun attach(fragment: ConfigurationFragment) {
            if (stopped || dismissed) return
            if (host !== fragment) {
                panel?.let {
                    expanded = it.expanded
                    it.dismiss(false)
                }
                panel = null
                pendingSort?.cancel()
                pendingSort = null
                host?.let { previousHost ->
                    if (previousHost.activeLatencyTest === this) previousHost.activeLatencyTest = null
                }
            }
            host = fragment
            fragment.activeLatencyTest = this
            if (pendingCompletionReload && fragment.isAdded && fragment.view != null && fragment.hasInitializedAdapter()) {
                pendingCompletionReload = false
                fragment.reloadAfterLatencyTest(groupId, all, error = false)
            }
            if (!backgrounded && panel == null) {
                showPanel(animateEnter = false)
            }
            if (!stats.complete && resultsChanged) {
                scheduleSort()
            }
        }

        fun detach(fragment: ConfigurationFragment, preserveCompleted: Boolean) {
            if (host !== fragment) return
            panel?.let { expanded = it.expanded }
            pendingSort?.cancel()
            pendingSort = null
            panel?.dismiss(false)
            panel = null
            host = null
            if (fragment.activeLatencyTest === this) fragment.activeLatencyTest = null
            if (stats.complete && !preserveCompleted && displayedLatency === this) {
                displayedLatency = null
            }
        }

        private fun release() {
            if (runningLatency !== this) return
            runningLatency = null
            DataStore.runningTest = false
            notification?.cancel()
            notification = null
        }

        fun stop(animated: Boolean) {
            if (stopped || stats.complete) return
            stopped = true
            dismissed = true
            pendingSort?.cancel()
            pendingSort = null
            dismiss(animated)
            release()
            if (::job.isInitialized) job.cancel()
        }

        fun matches(group: Long, useTcp: Boolean, ids: Set<Long>?) =
            groupId == group && useTcp == tcp && targets == ids

        fun revealPanel() {
            if (panel != null) {
                host?.safeSnackbar(title + " · " + SagerNet.application.getString(R.string.connection_test_testing))
                return
            }
            showPanel(animateEnter = true)
        }

        fun showPanel(animateEnter: Boolean = true) {
            val currentHost = host ?: return
            if (!currentHost.isAdded || currentHost.view == null || panel != null) return
            backgrounded = false
            notification?.cancel()
            notification = null
            val hostLayout = currentHost.view?.findViewById<android.widget.FrameLayout>(R.id.latency_host) ?: return
            val anchor = (currentHost.activity as? MainActivity)?.binding?.snackbarAnchor
            panel = LatencyPanel(hostLayout, anchor, stats, title, expanded, ::action, animateEnter = animateEnter)
        }

        fun dismiss(animated: Boolean = true) {
            dismissed = true
            panel?.let { expanded = it.expanded }
            panel?.dismiss(animated)
            panel = null
            if (displayedLatency === this) displayedLatency = null
            host?.let { currentHost ->
                if (currentHost.activeLatencyTest === this) currentHost.activeLatencyTest = null
            }
        }

        private fun action(action: LatencyPanel.Action) {
            val currentHost = host ?: return
            if (currentHost.activeLatencyTest !== this || panel == null || stopped) return
            when (action) {
                LatencyPanel.Action.DISMISS -> dismiss()
                LatencyPanel.Action.STOP -> stop(true)
                LatencyPanel.Action.BACKGROUND -> {
                    panel?.let { expanded = it.expanded }
                    backgrounded = true
                    panel?.dismiss(true)
                    panel = null
                    notification = ConnectionTestNotification(SagerNet.application, title).also {
                        it.updateNotification(stats.finished, stats.total, false)
                    }
                }
                LatencyPanel.Action.RETRY -> {
                    if (DataStore.runningTest || stats.failures.isEmpty()) return
                    currentHost.startLatencyTest(tcp, stats.failures.toSet(), groupId, scopeName, targetUrl)
                }
                LatencyPanel.Action.FASTEST -> {
                    val hit = stats.fastest.firstOrNull() ?: return
                    val owner = currentHost.viewLifecycleOwnerLiveData.value ?: return
                    owner.lifecycleScope.launch {
                        val candidate = withContext(Dispatchers.IO) {
                            SagerDatabase.proxyDao.getById(hit.id)?.takeIf {
                                (all || it.groupId == groupId) && !DataStore.isGroupDisabled(it.groupId)
                            }
                        }
                        if (host !== currentHost || !currentHost.isAdded || currentHost.view == null) return@launch
                        if (candidate == null) currentHost.safeSnackbar(R.string.latency_panel_unavailable)
                        else if (candidate.id != DataStore.selectedProxy) currentHost.selectNode(candidate.id, false)
                    }
                }
                LatencyPanel.Action.SORT -> {
                    if (!currentHost.hasInitializedAdapter() || currentHost.isReorderMode) return
                    val index = currentHost.adapter.groupList.indexOfFirst { it.id == groupId }
                    if (index < 0) return
                    if (currentHost.isBatchMode) currentHost.exitBatchMode()
                    if (currentHost.groupPager.currentItem != index) currentHost.groupPager.setCurrentItem(index, false)
                    // A one-off action must never change the sort preference of this or another group.
                    currentHost.groupPager.post {
                        if (host !== currentHost || !currentHost.isAdded || currentHost.view == null) return@post
                        val page = currentHost.getCurrentGroupFragment() ?: return@post
                        if (page.isAdded && page.view != null && page.proxyGroup.id == groupId) {
                            page.adapter?.reloadProfiles(sortOnceByDelay = true)
                        }
                    }
                }
            }
        }

        fun start(fragment: ConfigurationFragment, selection: ManualTestTargets) {
            stats.total = selection.total
            stats.strategySkipped = selection.strategies
            stats.skipUnsupportedTcp(selection.unsupportedTcp)
            host = fragment
            fragment.activeLatencyTest = this
            showPanel(animateEnter = true)
            val service = (fragment.activity as? MainActivity)?.connection?.service
            runningLatency = this
            DataStore.runningTest = true
            job = runOnMainDispatcher {
                var error = false
                try {
                    val candidates = selection.profiles
                    val queue = ConcurrentLinkedQueue(candidates)
                    val ping = if (tcp) io.nekohasekai.sagernet.bg.proto.TcpPing() else null
                    val networkSnapshot = if (tcp) null else NetworkIPv6Detector.inspectDefaultPhysicalNetwork()
                    val testedTimestamps = ConcurrentHashMap<Long, Long>()
                    val concurrency = DataStore.connectionTestConcurrent.coerceAtLeast(1)
                    try {
                        kotlinx.coroutines.coroutineScope {
                            repeat(minOf(concurrency, candidates.size)) {
                                launch(Dispatchers.IO) {
                                    val urlTest = if (tcp) null else UrlTest(targetUrl, service, networkSnapshot)
                                    while (isActive) {
                                        val profile = queue.poll() ?: break
                                        var failure: LatencyBatch.Failure? = null
                                        try {
                                            profile.ping = if (ping != null) ping.doTest(profile) else {
                                                val test = checkNotNull(urlTest)
                                                kotlinx.coroutines.withTimeoutOrNull(test.totalTimeoutMillis(profile)) {
                                                    test.doTest(profile)
                                                } ?: throw java.util.concurrent.TimeoutException("URL test timeout")
                                            }
                                            profile.status = 1
                                            profile.error = null
                                        } catch (e: Exception) {
                                            if (!isActive) break
                                            failure = LatencyBatch.classify(e)
                                            profile.status = if (e is PluginManager.PluginNotFoundException) 2 else 3
                                            profile.ping = 0
                                            profile.error = e.readableMessage
                                            Logs.w(e)
                                        }
                                        if (!isActive) break
                                        val saved = try {
                                            SagerDatabase.proxyDao.updatePingResult(profile.id, profile.status, profile.ping, profile.error) > 0
                                        } catch (e: Exception) {
                                            Logs.w(e)
                                            false
                                        }
                                        if (!isActive) break
                                        if (saved) {
                                            try {
                                                val testedAt = DataStore.recordProfileTestTimestampInMemory(profile.id)
                                                if (testedAt > 0L) testedTimestamps[profile.id] = testedAt
                                                if (profile.id == DataStore.selectedProxy) {
                                                    io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(SagerNet.application)
                                                }
                                                ProfileManager.postUpdate(profile, false)
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                Logs.w(e)
                                            }
                                        }
                                        onMainDispatcher {
                                            if (runningLatency !== this@LatencyTest) return@onMainDispatcher
                                            when {
                                                !saved -> stats.skip()
                                                failure != null -> stats.fail(profile.id, failure)
                                                else -> stats.record(profile.id, profile.displayName(), profile.ping)
                                            }
                                            if (saved) {
                                                order.record(profile.id, profile.status, profile.ping)
                                                scheduleSort()
                                            }
                                            panel?.refresh()
                                            notification?.updateNotification(stats.finished, stats.total, false)
                                        }
                                    }
                                }
                            }
                        }
                    } finally {
                        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                            DataStore.flushProfileTestTimestamps(testedTimestamps)
                            if (!tcp) {
                                runCatching { Libcore.forceGc() }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = true
                    Logs.w(e)
                } finally {
                    pendingSort?.cancel()
                    pendingSort = null
                    try {
                        withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                            DataStore.restoreTestResults()
                        }
                    } catch (e: Exception) {
                        Logs.w(e)
                    } finally {
                        stats.finishedAt = android.os.SystemClock.elapsedRealtime()
                        release()
                        stats.complete = true
                        val currentHost = host
                        if (!stopped && currentHost != null && currentHost.isAdded && currentHost.view != null && currentHost.hasInitializedAdapter()) {
                            currentHost.reloadAfterLatencyTest(groupId, all, error)
                        } else if (!stopped && !error) {
                            pendingCompletionReload = true
                        }
                        if (stopped || error || backgrounded) {
                            dismiss(animated = true)
                        } else if (panel != null) {
                            panel?.completed()
                        }
                    }
                }
            }
        }

        // Test results arrive on the main dispatcher. Coalesce them without waiting
        // for a quiet period, even when workers are continuously completing.
        fun scheduleSort() {
            val currentHost = host ?: return
            if (currentHost.activeLatencyTest !== this || stats.complete || stopped) return
            resultsChanged = true
            if (pendingSort?.isActive == true) return
            val owner = currentHost.viewLifecycleOwnerLiveData.value ?: return
            pendingSort = owner.lifecycleScope.launch {
                while (resultsChanged && isActive && host === currentHost) {
                    delay(80)
                    if (host !== currentHost || !currentHost.isAdded || currentHost.view == null) break
                    val page = currentHost.getCurrentGroupFragment() ?: break
                    if (!page.isAdded || page.view == null) break
                    if (page.proxyGroup.id != groupId && !page.isAllGroupsTab &&
                        groupId != ALL_GROUPS_SENTINEL_ID) break
                    val list = page.adapter ?: break
                    if (!list.usesDelayOrder()) break
                    if (!page.canReorderAfterTest()) continue
                    resultsChanged = false
                    if (!list.applyLiveOrder(order.snapshot())) resultsChanged = true
                }
            }
        }

    }

    fun urlTestSingle(profile: ProxyEntity) {
        if (!profile.supportsManualTest) return showStrategyNotice(speed = false)
        val targetUrl = DataStore.groupUrlTestUrl(profile.groupId).takeIf { it.isNotBlank() } ?: DataStore.connectionTestURL
        val urlTest = UrlTest(targetUrl, (activity as? MainActivity)?.connection?.service)
        runOnDefaultDispatcher {
            profile.status = 0
            ProfileManager.postUpdate(profile, false)
            try {
                val result = kotlinx.coroutines.withTimeoutOrNull(urlTest.totalTimeoutMillis(profile)) {
                    urlTest.doTest(profile)
                } ?: throw java.util.concurrent.TimeoutException("URL test timeout")
                profile.status = 1
                profile.ping = result
                profile.error = null
            } catch (e: PluginManager.PluginNotFoundException) {
                profile.status = 2
                profile.ping = 0
                profile.error = e.readableMessage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                profile.status = 3
                profile.ping = 0
                profile.error = e.readableMessage
            }
            try {
                SagerDatabase.proxyDao.updatePingResult(profile.id, profile.status, profile.ping, profile.error)
                DataStore.recordProfileTestTimestamp(profile.id)
                if (profile.id == DataStore.selectedProxy) {
                    io.nekohasekai.sagernet.widget.OwnBoxWidgetProvider.updateWidgets(SagerNet.application)
                }
                DataStore.restoreTestResults()
                ProfileManager.postUpdate(profile, false)
                val hidden = (profile.status == 2 || profile.status == 3) &&
                    (DataStore.hideUnavailableProfiles || profile.id in DataStore.manuallyHiddenIds())
                onMainDispatcher {
                    if (!isAdded || view == null || !::adapter.isInitialized) return@onMainDispatcher
                    // postUpdate already rebinds this row. Only reconcile lists whose order or
                    // membership can change, without locating the selected node or the first row.
                    adapter.groupFragments.values.toList().forEach { page ->
                        val list = page.adapter ?: return@forEach
                        if (!page.isAdded || page.view == null) return@forEach
                        if (!page.isAllGroupsTab && page.proxyGroup.id != profile.groupId) return@forEach
                        val visible = profile.id in list.configurationList
                        val shouldShow = showHiddenProfiles || !hidden
                        if (list.usesDelayOrder() || visible != shouldShow) {
                            list.reloadProfiles(afterLatencyTest = true)
                        }
                    }
                }
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    fun urlTest(targetProfileIds: Set<Long>? = null) = startLatencyTest(false, targetProfileIds)

    fun tcpPingTest(targetProfileIds: Set<Long>? = null) = startLatencyTest(true, targetProfileIds)

    private fun startLatencyTest(
        tcp: Boolean,
        ids: Set<Long>?,
        retryGroup: Long? = null,
        retryScope: String? = null,
        retryUrl: String? = null,
    ) {
        if (view == null || !isAdded) return
        val previous = runningLatency
        if (DataStore.runningTest && previous == null) {
            safeSnackbar(R.string.latency_panel_speed_running)
            return
        }
        val keepExpanded = retryGroup != null && activeLatencyTest?.isExpanded == true
        val group = adapter.groupList.getOrNull(groupPager.currentItem) ?: DataStore.currentGroup()
        val groupId = retryGroup ?: group.id
        if (previous != null && previous.matches(groupId, tcp, ids)) {
            pendingManualTest?.cancel()
            strategyNotice?.dismiss()
            if (activeLatencyTest !== previous) {
                previous.attach(this)
                if (previous.isPanelShown) return
            }
            previous.revealPanel()
            return
        }
        val all = groupId == ALL_GROUPS_SENTINEL_ID
        val name = if (all) getString(R.string.group_tab_all) else group.groupLabel(requireContext())
        val url = when {
            tcp -> null
            retryUrl != null -> retryUrl
            all -> DataStore.connectionTestURL
            else -> DataStore.groupUrlTestUrl(groupId)
        }
        prepareManualTest(groupId, ids, tcp) { selection ->
            if (DataStore.runningTest && runningLatency == null) {
                safeSnackbar(R.string.latency_panel_speed_running)
                return@prepareManualTest
            }
            val scope = retryScope ?: if (ids == null) name else "$name (${selection.total})"
            runningLatency?.stop(animated = false)
            displayedLatency?.dismiss(animated = false)
            val test = LatencyTest(groupId, tcp, ids, scope, url, retryGroup != null, keepExpanded)
            displayedLatency = test
            activeLatencyTest = test
            test.start(this, selection)
        }
    }

    private val profileAccess = Mutex()

    private fun selectNode(id: Long, toggleIfSelected: Boolean) {
        runOnDefaultDispatcher {
            profileAccess.withLock {
                val previous = DataStore.selectedProxy
                if (id != previous) {
                    DataStore.selectedProxy = id
                    onMainDispatcher { updateSelectedProxySnapshot(id) }
                    ProfileManager.postUpdate(previous, noTraffic = true)
                    if (DataStore.serviceState != BaseService.State.Stopped) scheduleSwitchProfile(id)
                } else if (toggleIfSelected && SagerNet.isTv) {
                    if (DataStore.serviceState.started) SagerNet.stopService() else SagerNet.startService()
                }
            }
        }
    }

    inner class GroupPagerAdapter : FragmentStateAdapter(this),
        ProfileManager.Listener,
        GroupManager.Listener {

        var selectedGroupIndex = 0
        var groupList: ArrayList<ProxyGroup> = ArrayList()
        var groupFragments: HashMap<Long, GroupFragment> = HashMap()
        private val reloadGeneration = AtomicLong()
        private var hasInitializedTabs = false
        private val pageScope = this@ConfigurationFragment.viewLifecycleOwner.lifecycleScope
        private val firstPage = ConfigurationFirstPage(select)
        val neighboursEnabled get() = firstPage.neighboursEnabled

        fun shouldStartPage(id: Long): Boolean = firstPage.startImmediately(
            id, groupList.getOrNull(groupPager.currentItem)?.id, isUserInteractingWithPager,
        )

        fun startPage(position: Int) {
            val group = groupList.getOrNull(position) ?: return
            groupFragments[group.id]?.ensureInitialLoad()
        }

        fun onListReady(page: GroupFragment) {
            if (neighboursEnabled || getCurrentGroupFragment() !== page) return
            val pager = groupPager
            pager.doOnPreDraw {
                // Run after this frame, including when the result is an empty group.
                pager.post {
                    if (!isCurrentGroupPagerAdapter(this@GroupPagerAdapter) || view == null) return@post
                    if (!firstPage.afterDraw(getCurrentGroupFragment()?.adapter?.hasLoadedOnce == true)) return@post
                    groupFragments.values.toList().forEach { it.ensureInitialLoad() }
                }
            }
        }

        fun reload(now: Boolean = false) {
            val generation = reloadGeneration.incrementAndGet()
            val isSwitchPopup = select && (activity is SwitchActivity)

            pageScope.launch(Dispatchers.Default) loadGroups@{
                val allInDb = SagerDatabase.groupDao.allGroups()
                if (!isActive || generation != reloadGeneration.get()) return@loadGroups
                val names = allInDb.filter { !it.ungrouped }.associate { it.id to it.displayName() }
                var newGroupList = ArrayList(allInDb)
                // 彻底过滤已禁用的分组，绝不在主界面顶部 Tab 栏与轮播列表中展示
                newGroupList.removeAll { !it.ungrouped && DataStore.isGroupDisabled(it.id) }
                // 若存在其他有效分组且未分组中没有配置，不在主界面顶部 Tab 中冗余展示空未分组
                if (newGroupList.size > 1) {
                    newGroupList.removeAll { it.ungrouped && SagerDatabase.proxyDao.countByGroup(it.id) == 0L }
                }

                if (!isActive || generation != reloadGeneration.get()) return@loadGroups

                val activeSelectedGroupId = when {
                    selectedItem != null -> selectedItem.groupId
                    isSwitchPopup && DataStore.selectedProxy > 0L ->
                        SagerDatabase.proxyDao.getById(DataStore.selectedProxy)?.groupId
                            ?: DataStore.selectedGroup.takeIf { it > 0L }
                    else -> null
                }

                val currentSnapshot = groupList.toList()
                val browsingGroupId = if (selectedGroupIndex in currentSnapshot.indices) {
                    currentSnapshot[selectedGroupIndex].id
                } else if (!hasInitializedTabs) {
                    0L
                } else {
                    if (select && !isSwitchPopup) ALL_GROUPS_SENTINEL_ID else DataStore.selectedGroup
                }
                val wasOnAllGroupsTab = browsingGroupId == ALL_GROUPS_SENTINEL_ID
                var selectedGroup = if (browsingGroupId > 0L && newGroupList.any { it.id == browsingGroupId }) {
                    browsingGroupId
                } else if (select) {
                    activeSelectedGroupId?.takeIf { gid -> newGroupList.any { it.id == gid } }
                        ?: DataStore.selectedGroup.takeIf { gid -> isSwitchPopup && gid > 0L && newGroupList.any { it.id == gid } }
                        ?: newGroupList.firstOrNull { it.id > 0L }?.id
                        ?: 0L
                } else {
                    selectedItem?.groupId?.takeIf { gid -> newGroupList.any { it.id == gid } }
                        ?: DataStore.selectedGroup.takeIf { gid -> gid > 0L && newGroupList.any { it.id == gid } }
                        ?: newGroupList.firstOrNull { it.id > 0L }?.id
                        ?: 0L
                }
                if (newGroupList.none { it.id == selectedGroup }) {
                    selectedGroup = newGroupList.firstOrNull()?.id ?: 0L
                }
                if (!select && DataStore.selectedGroup != selectedGroup) {
                    DataStore.selectedGroup = selectedGroup
                }
                var newSelectedGroupIndex: Int? = null
                if (selectedGroup > 0L) {
                    newSelectedGroupIndex = newGroupList.indexOfFirst { it.id == selectedGroup }.takeIf { it >= 0 }
                } else if (newGroupList.isNotEmpty()) {
                    selectedGroup = newGroupList[0].id
                    if (!select && DataStore.selectedGroup != selectedGroup) {
                        DataStore.selectedGroup = selectedGroup
                    }
                    newSelectedGroupIndex = 0
                }

                // 校验当前选中节点是否属于已禁用的分组；若属于，则平滑降级切换至首个未禁用的可用节点
                if (!select && DataStore.selectedProxy > 0L) {
                    val currentProxy = SagerDatabase.proxyDao.getById(DataStore.selectedProxy)
                    if (currentProxy != null && DataStore.isGroupDisabled(currentProxy.groupId)) {
                        val fallback = SagerDatabase.proxyDao.getAll().firstOrNull { !DataStore.isGroupDisabled(it.groupId) }
                        DataStore.selectedProxy = fallback?.id ?: 0L
                    }
                }

                // Inject "All" tab sentinel at position 0 in node-picker mode or when user setting enables it
                val shouldShowAllGroupsTab = if (isSwitchPopup) {
                    DataStore.showAllGroupsTab
                } else {
                    select || DataStore.showAllGroupsTab
                }
                if (shouldShowAllGroupsTab && newGroupList.isNotEmpty()) {
                    val sentinelGroup = ProxyGroup().apply {
                        id = ALL_GROUPS_SENTINEL_ID
                        name = (this@ConfigurationFragment.context ?: app).getString(R.string.group_tab_all)
                    }
                    newGroupList.add(0, sentinelGroup)
                    val preferAllDefault = select && !isSwitchPopup && (multiSelect || selectedItem == null) && !hasInitializedTabs
                    if (wasOnAllGroupsTab || preferAllDefault) {
                        newSelectedGroupIndex = 0
                    } else if (newSelectedGroupIndex != null && newSelectedGroupIndex!! >= 0) {
                        // Shift the real-group index by 1 to account for sentinel at 0
                        newSelectedGroupIndex = newSelectedGroupIndex!! + 1
                    }
                }

                if (!isActive || generation != reloadGeneration.get()) return@loadGroups
                val runFunc = if (now) activity?.let { it::runOnUiThread } else groupPager::post
                if (runFunc != null) {
                    val reloadAdapter = this@GroupPagerAdapter
                    runFunc {
                        val viewOwner = viewLifecycleOwnerLiveData.value
                        if (generation == reloadGeneration.get() && viewOwner != null &&
                            isCurrentGroupPagerAdapter(reloadAdapter)
                        ) {
                            viewOwner.lifecycleScope.launch(Dispatchers.Main.immediate) {
                                profileStateInitialized.await()
                                if (generation != reloadGeneration.get() ||
                                    viewLifecycleOwnerLiveData.value !== viewOwner ||
                                    !isCurrentGroupPagerAdapter(reloadAdapter)
                                ) {
                                    return@launch
                                }
                                groupNameMap = names
                                refreshProfileState()

                                val oldList = groupList
                                val sameStructure = hasInitializedTabs &&
                                    oldList.size == newGroupList.size &&
                                    oldList.indices.all { oldList[it].id == newGroupList[it].id }
                                val sameNames = sameStructure &&
                                    oldList.indices.all { oldList[it].displayName() == newGroupList[it].displayName() }

                                val realGroupCount = newGroupList.count { it.id != ALL_GROUPS_SENTINEL_ID }
                                val hideTab = realGroupCount < 2

                                if (sameStructure && sameNames) {
                                    // 分组结构与名称完全未变（如订阅更新、测速、重排）：
                                    // 仅同步内存元数据，绝不触发 notifyDataSetChanged() 重建 Tab 栏，杜绝抖动与滚飞。
                                    groupList = newGroupList
                                    if (groupTabContainer?.isGone != hideTab) {
                                        groupTabContainer?.isGone = hideTab
                                    }
                                    if (tabLayout.isGone != hideTab) {
                                        tabLayout.isGone = hideTab
                                    }
                                    val targetElev = if (hideTab) 0F else dp2px(4).toFloat()
                                    if (toolbar.elevation != targetElev) {
                                        toolbar.elevation = targetElev
                                    }
                                    registerPageChangeCallbackIfNeeded()
                                    return@launch
                                }

                                if (sameStructure) {
                                    // 仅分组名称变化：原地更新对应 Tab 文案，不拆重建 Tab。
                                    groupList = newGroupList
                                    for (i in newGroupList.indices) {
                                        val newName = newGroupList[i].groupLabel(tabLayout.context)
                                        val tab = tabLayout.getTabAt(i)
                                        if (tab != null && tab.text?.toString() != newName) {
                                            tab.text = newName
                                        }
                                    }
                                    if (groupTabContainer?.isGone != hideTab) {
                                        groupTabContainer?.isGone = hideTab
                                    }
                                    if (tabLayout.isGone != hideTab) {
                                        tabLayout.isGone = hideTab
                                    }
                                    toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()
                                    if (!hideTab) {
                                        applyTabMargins()
                                        val activePos = tabLayout.selectedTabPosition.takeIf { it >= 0 } ?: selectedGroupIndex
                                        centerSelectedTab(activePos, smooth = false, afterLayout = true)
                                    }
                                    registerPageChangeCallbackIfNeeded()
                                    return@launch
                                }

                                unregisterPageChangeCallbackIfNeeded()
                                newSelectedGroupIndex?.let { selectedGroupIndex = it }
                                groupList = newGroupList
                                hasInitializedTabs = true
                                notifyDataSetChanged()
                                applyTabMargins()
                                if (!isUserInteractingWithPager && newSelectedGroupIndex != null && groupPager.currentItem != selectedGroupIndex) {
                                    groupPager.setCurrentItem(selectedGroupIndex, false)
                                }
                                // Show tab if there are ≥2 real groups (or ≥3 items including sentinel)
                                groupTabContainer?.isGone = hideTab
                                tabLayout.isGone = hideTab
                                toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()
                                if (!hideTab) {
                                    styleCapsuleTabLayout()
                                    centerSelectedTab(selectedGroupIndex, smooth = false, afterLayout = true)
                                }
                                registerPageChangeCallbackIfNeeded()
                                if (select) {
                                    refreshSelectUiState()
                                }
                            }
                        }
                    }
                }
            }
        }

        init {
            reload(true)
        }

        override fun getItemCount(): Int {
            return groupList.size
        }

        override fun createFragment(position: Int): Fragment {
            return GroupFragment().apply {
                proxyGroup = groupList[position]
                isAllGroupsTab = (proxyGroup.id == ALL_GROUPS_SENTINEL_ID)
                groupFragments[proxyGroup.id] = this
                if (position == selectedGroupIndex) {
                    selected = true
                }
            }
        }

        override fun getItemId(position: Int): Long {
            return groupList[position].id
        }

        override fun containsItem(itemId: Long): Boolean {
            return groupList.any { it.id == itemId }
        }

        override suspend fun groupAdd(group: ProxyGroup) {
            if (!group.ungrouped && DataStore.isGroupDisabled(group.id)) return
            tabLayout.post {
                if (!isAdded || view == null || !::tabLayout.isInitialized || !::groupPager.isInitialized) return@post
                if (!isCurrentGroupPagerAdapter(this@GroupPagerAdapter) || groupList.any { it.id == group.id }) return@post
                groupList.add(group)
                val newIndex = groupList.size - 1
                val realGroupCount = groupList.count { it.id != ALL_GROUPS_SENTINEL_ID }
                val hideTab = realGroupCount < 2
                groupTabContainer?.isGone = hideTab
                tabLayout.isGone = hideTab
                toolbar.elevation = if (hideTab) 0F else dp2px(4).toFloat()

                notifyItemInserted(newIndex)
                applyTabMargins()
                if (!hideTab) {
                    styleCapsuleTabLayout()
                }
                selectedGroupIndex = newIndex
                tabLayout.getTabAt(newIndex)?.select()
                if (!hideTab) {
                    centerSelectedTab(newIndex, smooth = true, afterLayout = true)
                }
            }
        }

        override suspend fun groupRemoved(groupId: Long) {
            reload()
        }

        override suspend fun groupUpdated(group: ProxyGroup) {
            reload()
        }

        override suspend fun groupUpdated(groupId: Long) {
            reload()
        }

        override suspend fun onAdd(profile: ProxyEntity) {
            if (groupList.find { it.id == profile.groupId } == null) {
                if (!select) {
                    DataStore.selectedGroup = profile.groupId
                }
                reload()
            }
        }

        override suspend fun onUpdated(data: List<TrafficData>) = Unit

        override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) = Unit

        override suspend fun onRemoved(groupId: Long, profileId: Long) {
            val group = groupList.find { it.id == groupId } ?: return
            if (group.ungrouped && SagerDatabase.proxyDao.countByGroup(groupId) == 0L) {
                reload()
            }
        }
    }

    class GroupFragment : Fragment() {

        lateinit var proxyGroup: ProxyGroup
        var selected = false
        /** True when this fragment represents the synthetic "All Groups" tab. */
        var isAllGroupsTab = false

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
        ): View {
            return LayoutProfileListBinding.inflate(inflater).root
        }

        lateinit var undoManager: UndoSnackbarManager<ProxyEntity>
        var adapter: ConfigurationAdapter? = null
        var pendingLocateProfileId: Long? = null

        fun locateProfile(profileId: Long, highlight: Boolean = true) {
            val ad = adapter
            if (ad == null || !::configurationListView.isInitialized) {
                pendingLocateProfileId = profileId
                return
            }
            val index = ad.configurationIdList.indexOf(profileId)
            if (index == -1) {
                pendingLocateProfileId = profileId
                return
            }
            pendingLocateProfileId = null
            scrollToAndHighlight(index, highlight)
        }

        fun scrollToAndHighlight(index: Int, highlight: Boolean = true) {
            if (!::configurationListView.isInitialized) return
            val lm = layoutManager
            var alreadyVisible = false
            if (lm is LinearLayoutManager) {
                val first = lm.findFirstCompletelyVisibleItemPosition()
                val last = lm.findLastCompletelyVisibleItemPosition()
                if (index in first..last) {
                    alreadyVisible = true
                }
            }

            if (!alreadyVisible) {
                val ctx = context
                if (ctx != null) {
                    try {
                        val scroller = object : LinearSmoothScroller(ctx) {
                            override fun getVerticalSnapPreference(): Int = SNAP_TO_START
                            override fun calculateDtToFit(
                                viewStart: Int, viewEnd: Int, boxStart: Int, boxEnd: Int, snapPreference: Int
                            ): Int {
                                val topOffset = dp2px(48)
                                return (boxStart + topOffset) - viewStart
                            }
                        }
                        scroller.targetPosition = index
                        lm.startSmoothScroll(scroller)
                    } catch (e: Exception) {
                        configurationListView.scrollToPosition(index)
                    }
                } else {
                    configurationListView.scrollToPosition(index)
                }
            }

            if (highlight) {
                val delay = if (alreadyVisible) 60L else 320L
                configurationListView.postDelayed({
                    highlightCard(index)
                }, delay)
            }
        }

        private fun highlightCard(index: Int) {
            if (!isAdded || view == null) return
            val holder = configurationListView.findViewHolderForAdapterPosition(index) as? ConfigurationHolder
            val cardView = holder?.itemView ?: return

            if (DataStore.hapticFeedback) {
                cardView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }

            cardView.animate()
                .scaleX(1.025f)
                .scaleY(1.025f)
                .setDuration(160)
                .withEndAction {
                    cardView.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(200)
                        .start()
                }
                .start()
        }

        override fun onSaveInstanceState(outState: Bundle) {
            super.onSaveInstanceState(outState)

            if (::proxyGroup.isInitialized) {
                outState.putParcelable("proxyGroup", proxyGroup)
            }
        }

        private val isEnabled: Boolean
            get() {
                return DataStore.serviceState.let { it.canStop || it == BaseService.State.Stopped }
            }

        lateinit var layoutManager: RecyclerView.LayoutManager
        lateinit var itemTouchHelper: ItemTouchHelper
        private val alwaysShowAddress: Boolean
            get() = (parentFragment as? ConfigurationFragment)?.alwaysShowAddress == true

        private fun setupItemTouchHelper() {
            if (select) return
            
            if (::itemTouchHelper.isInitialized) {
                itemTouchHelper.attachToRecyclerView(null)
            }
            
            itemTouchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, 0) {
                override fun getMovementFlags(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder
                ): Int {
                    val dragFlags = if (layoutManager is FixedGridLayoutManager) {
                        ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                    } else {
                        ItemTouchHelper.UP or ItemTouchHelper.DOWN
                    }
                    return makeMovementFlags(dragFlags, 0) // No swipe flags
                }

                override fun isLongPressDragEnabled(): Boolean = adapter?.isReorderMode == true

                override fun getSwipeDirs(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                ): Int {
                    return 0
                }

                override fun getDragDirs(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                ): Int {
                    return if (isEnabled) {
                        if (layoutManager is FixedGridLayoutManager) {
                            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                        } else {
                            ItemTouchHelper.UP or ItemTouchHelper.DOWN
                        }
                    } else 0
                }

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                }

                override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                    super.onSelectedChanged(viewHolder, actionState)
                    if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
                        viewHolder.itemView.animate().scaleX(1.03f).scaleY(1.03f).setDuration(150).start()
                    }
                }

                override fun onMove(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
                ): Boolean {
                    val fromPosition = viewHolder.bindingAdapterPosition
                    val toPosition = target.bindingAdapterPosition
                    
                    if (fromPosition == RecyclerView.NO_POSITION || toPosition == RecyclerView.NO_POSITION) {
                        return false
                    }
                    
                    adapter?.move(fromPosition, toPosition)
                    return true
                }

                override fun clearView(
                    recyclerView: RecyclerView,
                    viewHolder: RecyclerView.ViewHolder,
                ) {
                    super.clearView(recyclerView, viewHolder)
                    viewHolder.itemView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(150).start()
                }

            })
            itemTouchHelper.attachToRecyclerView(configurationListView)
        }
        lateinit var configurationListView: SmoothFastScrollRecyclerView
        private var frost: WallpaperFrost? = null

        private fun syncFrost() {
            val home = parentFragment as? ConfigurationFragment
            val render = home?.wallpaper?.takeIf { it.frost != null }
            if (frost?.render === render) return
            frost?.detach()
            frost = null
            val root = home?.view ?: return
            if (render != null) {
                frost = WallpaperFrost(root, configurationListView, render).also { it.attach() }
            }
        }

        internal data class ProfileRenderSnapshot(
            val glass: Boolean,
            val hasBakedFrost: Boolean,
            val controlColor: Int,
            val glassAccent: Int,
            val glassDark: Boolean,
            val compactProfileRows: Boolean,
            val profileViewMode: Int,
            val groupLayoutMode: Int,
            val profileCardStyle: Int,
            val profileCardFactor: Float,
            val showBalancerSummary: Boolean,
            val showChainSummary: Boolean,
            val showProfileTraffic: Boolean,
            val surfaceColor: Int,
            val primaryColor: Int,
            val secondaryTextColor: Int,
            val greenColor: Int,
            val redColor: Int,
            val amberColor: Int,
            val softStrokeColor: Int,
            val selectedStrokeWidthPx: Int,
            val unselectedStrokeWidthPx: Int,
            val classicElevationPx: Float,
            val density: Float,
            val dp1: Int,
            val dp2: Int,
            val dp4: Int,
            val dp6: Int,
            val dp8: Int,
            val dp10: Int,
            val dp12: Int,
            val checkPadPx: Int,
            val checkStrokePx: Int,
        )

        private var renderSnapshot: ProfileRenderSnapshot? = null
        private val protocolColorCache = SparseIntArray()
        private val homeState by lazy { HomeGroupState(proxyGroup.id) }

        private fun refreshRenderSnapshot(ctx: Context? = context): ProfileRenderSnapshot? {
            val safeCtx = ctx ?: return renderSnapshot
            val home = (parentFragment as? ConfigurationFragment)?.takeUnless { it.select }
            // Cache only the global base. A page's overrides must never reach its neighbours.
            val base = home?.homeRenderSnapshot ?: globalRenderSnapshot(safeCtx).also {
                home?.homeRenderSnapshot = it
            }
            val local = if (home != null) homeState.appearance else null
            val snapshot = if (local == null || local == HomeGroupState.Appearance()) base else base.copy(
                groupLayoutMode = local.layout ?: base.groupLayoutMode,
                profileCardStyle = local.card ?: base.profileCardStyle,
                profileViewMode = local.display ?: base.profileViewMode,
            )
            if (renderSnapshot != snapshot) {
                renderSnapshot = snapshot
                protocolColorCache.clear()
            }
            return renderSnapshot
        }

        private fun globalRenderSnapshot(safeCtx: Context): ProfileRenderSnapshot {
            val density = safeCtx.resources.displayMetrics.density
            fun d(dp: Int) = (dp * density).toInt()
            val wallpaperRender = (parentFragment as? ConfigurationFragment)?.wallpaper
            val wallpaper = wallpaperRender?.style
            val primary = safeCtx.getColorAttr(R.attr.colorPrimary)
            val surface = safeCtx.getColorAttr(R.attr.colorSurface)
            val dark = wallpaper != null && ColorUtils.calculateLuminance(surface) < .45
            val contrastSurface = WallpaperInk.backdrop(dark)
            fun readable(color: Int) = if (wallpaper == null) color
                else Theme.resolveReadableThemeColor(safeCtx, color, contrastSurface)
            val night = Theme.usingNightMode(safeCtx)
            val effective = Theme.resolveEffectiveThemeId(DataStore.appTheme, night)
            val neutral = effective == Theme.BLACK || effective == Theme.LIGHT_GRAY || effective == Theme.WHITE
            // Older backups can encode Simple as Detailed with totals hidden.
            val showTraffic = DataStore.showProfileTraffic
            return ProfileRenderSnapshot(
                glass = wallpaper != null,
                // Cached across pages, so never depend on another page's decoration lifecycle.
                hasBakedFrost = wallpaperRender?.frost != null,
                controlColor = wallpaper?.controlColor(surface) ?: surface,
                glassDark = dark,
                glassAccent = when {
                    wallpaper == null -> primary
                    neutral -> if (dark) 0xFFA5CFFF.toInt() else 0xFF475E94.toInt()
                    else -> Theme.resolveReadableThemeColor(safeCtx, Theme.primaryColorForTheme(safeCtx, effective), contrastSurface, 3.0)
                },
                compactProfileRows = DataStore.compactProfileRows,
                profileViewMode = if (showTraffic) DataStore.profileViewMode else 1,
                groupLayoutMode = DataStore.groupLayoutMode,
                profileCardStyle = DataStore.profileCardStyle,
                profileCardFactor = UiScaleManager.profileCardFactor(),
                showBalancerSummary = DataStore.showBalancerSummary,
                showChainSummary = DataStore.showChainSummary,
                showProfileTraffic = showTraffic,
                surfaceColor = wallpaper?.cardColor(surface) ?: surface,
                primaryColor = primary,
                secondaryTextColor = if (wallpaper != null) WallpaperInk.secondary(dark)
                    else safeCtx.getColorAttr(android.R.attr.textColorSecondary),
                greenColor = readable(safeCtx.getColour(R.color.material_green_500)),
                redColor = readable(safeCtx.getColour(R.color.material_red_500)),
                amberColor = readable(Color.parseColor("#FFA000")),
                softStrokeColor = when {
                    effective == Theme.BLACK || night -> Color.parseColor("#18FFFFFF")
                    effective == Theme.WHITE -> Color.parseColor("#14000000")
                    else -> Color.parseColor("#0F000000")
                },
                selectedStrokeWidthPx = safeCtx.resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected),
                unselectedStrokeWidthPx = (0.7f * density).toInt().coerceAtLeast(1),
                classicElevationPx = if (wallpaper != null) 0f
                    else safeCtx.resources.getDimension(R.dimen.profile_card_elevation_classic),
                density = density,
                dp1 = d(1),
                dp2 = d(2),
                dp4 = d(4),
                dp6 = d(6),
                dp8 = d(8),
                dp10 = d(10),
                dp12 = d(12),
                checkPadPx = (3f * density + 0.5f).toInt(),
                checkStrokePx = (1.5f * density + 0.5f).toInt().coerceAtLeast(1),
            )
        }

        private fun getCachedProtocolColor(ctx: Context, type: Int): Int {
            val idx = protocolColorCache.indexOfKey(type)
            if (idx >= 0) return protocolColorCache.valueAt(idx)
            val snap = renderSnapshot
            val raw = ctx.getProtocolColor(type)
            val resolved = if (snap?.glass == true) {
                val background = if (snap.glassDark) 0xFF474B54.toInt() else 0xFFC9CDD5.toInt()
                Theme.resolveReadableThemeColor(ctx, raw, background, minimumContrast = 5.0)
            } else raw
            protocolColorCache.put(type, resolved)
            return resolved
        }

        private fun styleEmptyLabels(root: View, snap: ProfileRenderSnapshot) {
            root.findViewById<TextView>(R.id.empty_profiles_text)?.setTextColor(snap.secondaryTextColor)
            root.findViewById<TextView>(R.id.empty_search_text)?.setTextColor(snap.secondaryTextColor)
        }

        fun refreshCardStyle() {
            if (::configurationListView.isInitialized) syncFrost()
            val previous = renderSnapshot
            val current = refreshRenderSnapshot() ?: return
            if (previous == current) return
            if (current.glass || previous?.glass == true) view?.let { styleEmptyLabels(it, current) }
            view?.findViewById<MaterialCardView>(R.id.card_subscription_info)?.let {
                applySubscriptionSurface(it, current)
            }
            val layoutChanged = previous?.groupLayoutMode != current.groupLayoutMode
            val rowsChanged = previous?.compactProfileRows != current.compactProfileRows
            val anchor = if (layoutChanged || rowsChanged) visibleAnchor() else null
            if (layoutChanged) {
                setupLayoutManager()
                configurationListView.layoutManager = layoutManager
            }
            if (rowsChanged) configurationListView.adapter = adapter
            else adapter?.notifyDataSetChanged()
            restoreAnchor(anchor)
        }

        val select by lazy {
            try {
                (parentFragment as ConfigurationFragment).select
            } catch (e: Exception) {
                Logs.e(e)
                false
            }
        }
        val selectedItem by lazy {
            try {
                (parentFragment as ConfigurationFragment).selectedItem
            } catch (e: Exception) {
                Logs.e(e)
                null
            }
        }

        internal fun ensureInitialLoad() {
            val list = adapter ?: return
            if (!list.hasLoadedOnce && !list.hasTriggeredLoad) list.reloadProfiles()
        }

        override fun onResume() {
            super.onResume()
            if (!::configurationListView.isInitialized || adapter == null) return
            refreshCardStyle()
            ensureInitialLoad()
            val pf = parentFragment as? ConfigurationFragment
            if (pf != null && !select) adapter?.syncHomeSearch(pf.currentSearchQuery)
            checkOrderMenu()
            // Initial list commit refreshes the card using the same group of profiles.
            if (adapter?.hasLoadedOnce == true) {
                pf?.onGroupListReady(this)
                if (subscriptionCardJob?.isActive != true) updateSubscriptionInfoCard()
            } else if (select || isAllGroupsTab) {
                updateSubscriptionInfoCard()
            }
            if (pf == null || (!pf.isSearchActive && pf.currentSearchQuery.isBlank())) {
                configurationListView.requestFocus()
            }
        }

        fun checkOrderMenu() {
            val pf = parentFragment as? ConfigurationFragment ?: return
            if (pf.select || !pf.isToolbarInitialized || pf.getCurrentGroupFragment() !== this ||
                view == null || !::proxyGroup.isInitialized) return
            val snap = renderSnapshot ?: return
            val menu = pf.toolbar.menu
            pf.styleSortAndLayoutHeaders(menu)
            menu.findItem(R.id.action_hide_unavailable)?.isChecked = DataStore.hideUnavailableProfiles
            menu.findItem(R.id.action_reorder_profiles)?.isVisible = !isAllGroupsTab
            menu.findItem(R.id.action_reset_profiles_order)?.isVisible = !isAllGroupsTab
            menu.findItem(R.id.action_batch_multiselect)?.isVisible = true
            val sort = if (isAllGroupsTab) DataStore.allGroupsOrder else proxyGroup.order
            val local = homeState.appearance

            fun bind(id: Int, checked: Boolean = false, action: () -> Unit) {
                val item = menu.findItem(id) ?: return
                if (checked) item.isChecked = true
                item.setOnMenuItemClickListener {
                    // The popup may dispatch one frame after a tab switch.
                    if (view != null && pf.getCurrentGroupFragment() === this) action()
                    true
                }
            }
            fun appearance(value: HomeGroupState.Appearance) {
                homeState.appearance = value
                refreshCardStyle()
                checkOrderMenu()
            }
            bind(R.id.action_order_origin, sort == GroupOrder.ORIGIN) { setSortOrder(GroupOrder.ORIGIN) }
            bind(R.id.action_order_by_name, sort == GroupOrder.BY_NAME) { setSortOrder(GroupOrder.BY_NAME) }
            bind(R.id.action_order_by_delay, sort == GroupOrder.BY_DELAY) { setSortOrder(GroupOrder.BY_DELAY) }
            bind(R.id.action_layout_single, snap.groupLayoutMode == 0) { appearance(local.copy(layout = 0)) }
            bind(R.id.action_layout_double, snap.groupLayoutMode == 1) { appearance(local.copy(layout = 1)) }
            bind(R.id.action_card_style_classic, snap.profileCardStyle == 0) { appearance(local.copy(card = 0)) }
            bind(R.id.action_card_style_stroke, snap.profileCardStyle == 1) { appearance(local.copy(card = 1)) }
            bind(R.id.action_view_mode_detailed, snap.profileViewMode == 0) { appearance(local.copy(display = 0)) }
            bind(R.id.action_view_mode_compact, snap.profileViewMode == 1) { appearance(local.copy(display = 1)) }
            menu.findItem(R.id.action_follow_global_appearance)?.isVisible = local != HomeGroupState.Appearance()
            bind(R.id.action_follow_global_appearance) { appearance(HomeGroupState.Appearance()) }
            bind(R.id.action_reorder_profiles) { pf.enterReorderMode() }
            bind(R.id.action_reset_profiles_order) { pf.resetToDefaultOrder() }
            bind(R.id.action_batch_multiselect) { pf.enterBatchMode() }
        }

        private fun setSortOrder(order: Int) {
            if (isAllGroupsTab) {
                DataStore.allGroupsOrder = order
                checkOrderMenu()
                adapter?.reloadProfiles(resetPosition = true)
            } else {
                (parentFragment as? ConfigurationFragment)?.persistOrder(proxyGroup.id, order)
            }
        }

        private fun setupLayoutManager() {
            val mode = renderSnapshot?.groupLayoutMode ?: DataStore.groupLayoutMode
            layoutManager = if (mode == 1) {
                FixedGridLayoutManager(configurationListView, 2)
            } else {
                FixedLinearLayoutManager(configurationListView)
            }
        }
        
        private fun visibleAnchor(): HomeGroupState.Anchor? {
            val manager = layoutManager as? LinearLayoutManager ?: return null
            val index = manager.findFirstVisibleItemPosition()
            val row = manager.findViewByPosition(index) ?: return null
            val id = configurationListView.getChildViewHolder(row).itemId
            if (id <= 0L) return null
            return HomeGroupState.Anchor(id, manager.getDecoratedTop(row) - configurationListView.paddingTop)
        }

        private fun restoreAnchor(anchor: HomeGroupState.Anchor?): Boolean {
            if (anchor == null) return false
            val position = adapter?.configurationIdList?.indexOf(anchor.nodeId) ?: return false
            if (position < 0) return false
            val manager = layoutManager as? LinearLayoutManager ?: return false
            manager.scrollToPositionWithOffset(position, anchor.offset)
            return true
        }

        private fun rememberPosition() {
            val pf = parentFragment as? ConfigurationFragment ?: return
            if (pf.select || pf.isSearchActive || pf.currentSearchQuery.isNotBlank() || pendingLocateProfileId != null ||
                adapter?.isReorderMode != false || adapter?.hasLoadedOnce != true ||
                !::configurationListView.isInitialized || !configurationListView.isLaidOut) return
            visibleAnchor()?.let { homeState.anchor = it }
        }

        override fun onPause() {
            rememberPosition()
            super.onPause()
        }

        private val subscriptionCardGeneration = AtomicLong(0L)
        private var subscriptionCardJob: Job? = null
        private var pendingUpdateId: Long? = null
        private var successfulUpdateId: Long? = null

        private data class SubscriptionCardSnapshot(
            val currentGroup: ProxyGroup,
            val usedBytes: Long,
            val totalBytes: Long,
            val expireMillis: Long,
            val fallbackExpireStr: String?,
            val fallbackTrafficStr: String?,
            val fallbackUsedStr: String?,
            val isUnlimited: Boolean,
        )

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            if (!::proxyGroup.isInitialized) {
                proxyGroup = savedInstanceState?.getParcelable<ProxyGroup>("proxyGroup") ?: return
                isAllGroupsTab = proxyGroup.id == ALL_GROUPS_SENTINEL_ID
            }
            val parent = parentFragment as? ConfigurationFragment
            parent?.registerGroupPage(proxyGroup.id, this)

            configurationListView = view.findViewById(R.id.configuration_list)
            syncFrost()
            refreshRenderSnapshot(view.context)?.let {
                if (it.glass) styleEmptyLabels(view, it)
                val card = view.findViewById<MaterialCardView>(R.id.card_subscription_info)
                if (card != null && it.glass) applySubscriptionSurface(card, it)
            }
            configurationListView.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            configurationListView.setHasFixedSize(true)
            setupLayoutManager()
            configurationListView.layoutManager = layoutManager
            adapter = ConfigurationAdapter()
            ProfileManager.addListener(adapter!!)
            GroupManager.addListener(adapter!!)
            configurationListView.adapter = adapter
            (configurationListView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
            configurationListView.setItemViewCacheSize(20)
            if (parent?.shouldStartGroupPage(proxyGroup.id) != false) ensureInitialLoad()
            io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                configurationListView.attachSmoothOverscroll()
            }
            configurationListView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                        adapter?.flushPendingTrafficUpdates()
                        if (isResumed) rememberPosition()
                    } else if (newState == RecyclerView.SCROLL_STATE_DRAGGING && select) {
                        (parentFragment as? ConfigurationFragment)?.hideSoftKeyboard()
                    }
                }
            })

            view.findViewById<View>(R.id.btn_empty_clear_search)?.setOnClickListener {
                (parentFragment as? ConfigurationFragment)?.clearSelectSearchQuery()
            }
            view.findViewById<View>(R.id.btn_empty_import_sub)?.setOnClickListener {
                startActivity(Intent(requireContext(), GroupSettingsActivity::class.java))
            }
            view.findViewById<View>(R.id.btn_empty_add_node)?.setOnClickListener {
                val pf = parentFragment as? ConfigurationFragment ?: return@setOnClickListener
                if (pf.isToolbarInitialized) {
                    pf.toolbar.findViewById<View>(R.id.action_add)?.performClick()
                        ?: pf.toolbar.menu.performIdentifierAction(R.id.action_add, 0)
                }
            }

            if (!select) {
                undoManager = UndoSnackbarManager(activity as MainActivity, adapter!!)
                setupItemTouchHelper()
                setupBottomBarScrollDriver()
            }
            view.findViewById<MaterialButton>(R.id.btn_save_reorder)?.let { saveBtn ->
                (parentFragment as? ConfigurationFragment)?.applySaveReorderButtonColors(saveBtn)
                saveBtn.setOnClickListener {
                    (parentFragment as? ConfigurationFragment)?.saveReorder()
                }
            }
        }

        fun updateEmptySearchState() {
            val root = view ?: return
            val emptyContainer = root.findViewById<View>(R.id.empty_search_container)
            val emptyProfilesContainer = root.findViewById<View>(R.id.empty_profiles_container)
            val ad = adapter
            if (ad == null || !ad.hasLoadedOnce) {
                emptyContainer?.isGone = true
                emptyProfilesContainer?.isGone = true
                return
            }
            val pf = parentFragment as? ConfigurationFragment ?: return
            val query = if (select) pf.currentSearchQuery.trim() else ad.appliedSearchQuery.trim()
            val allHidden = !select && ad.hiddenProfileCount > 0 && ad.allConfigurationIdList.isEmpty() && query.isEmpty()
            val showSearchEmpty = allHidden || (ad.configurationIdList.isEmpty() && (query.isNotEmpty() || (select && pf.hideUnavailableInSelect)))
            val showProfileEmpty = !select && !showSearchEmpty && ad.configurationIdList.isEmpty()
            emptyContainer?.isVisible = showSearchEmpty
            emptyProfilesContainer?.isVisible = showProfileEmpty
            configurationListView.isVisible = !(showSearchEmpty || showProfileEmpty)
            if (showSearchEmpty) {
                val emptyText = root.findViewById<TextView>(R.id.empty_search_text)
                val clearBtn = root.findViewById<TextView>(R.id.btn_empty_clear_search)
                if (allHidden) {
                    emptyText?.text = getString(R.string.all_profiles_hidden, ad.hiddenProfileCount)
                    clearBtn?.isVisible = true
                    clearBtn?.setText(R.string.connection_test_url_test)
                    clearBtn?.setOnClickListener { pf.urlTest() }
                } else if (query.isNotEmpty()) {
                    emptyText?.text = getString(R.string.select_empty_search_title, query)
                    clearBtn?.isVisible = select
                } else {
                    emptyText?.setText(R.string.select_empty_available_title)
                    clearBtn?.isVisible = false
                }
            }
        }

        fun updateSubscriptionInfoCard(targetView: View? = this.view) {
            val root = targetView ?: return
            val card = root.findViewById<MaterialCardView>(R.id.card_subscription_info) ?: return

            subscriptionCardJob?.cancel()
            subscriptionCardJob = null
            if (select || !::proxyGroup.isInitialized || !DataStore.showSubscriptionInfoCard) {
                subscriptionCardGeneration.incrementAndGet()
                card.isGone = true
                return
            }

            if (isAllGroupsTab) {
                subscriptionCardGeneration.incrementAndGet()
                bindNonSubscriptionCard(root, card, proxyGroup)
                return
            }

            val viewOwner = viewLifecycleOwnerLiveData.value ?: return
            val generation = subscriptionCardGeneration.incrementAndGet()
            val groupId = proxyGroup.id
            val fallbackGroup = proxyGroup
            subscriptionCardJob = viewOwner.lifecycleScope.launch {
                val snapshot = withContext(Dispatchers.IO) {
                    val currentGroup = SagerDatabase.groupDao.getById(groupId) ?: fallbackGroup
                    val sub = currentGroup.subscription
                    if (currentGroup.type != GroupType.SUBSCRIPTION || sub == null) {
                        return@withContext SubscriptionCardSnapshot(
                            currentGroup = currentGroup,
                            usedBytes = 0L,
                            totalBytes = 0L,
                            expireMillis = 0L,
                            fallbackExpireStr = null,
                            fallbackTrafficStr = null,
                            fallbackUsedStr = null,
                            isUnlimited = false,
                        )
                    }

                    var usedBytes = 0L
                    var totalBytes = 0L
                    var expireMillis = 0L

                    if (!sub.subscriptionUserinfo.isNullOrBlank()) {
                        val info = sub.subscriptionUserinfo
                        fun extract(regex: Regex): Long {
                            return regex.find(info)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                        }
                        val up = extract(SUB_UPLOAD_REGEX)
                        val down = extract(SUB_DOWNLOAD_REGEX)
                        usedBytes = up + down
                        totalBytes = extract(SUB_TOTAL_REGEX)
                        val exp = extract(SUB_EXPIRE_REGEX)
                        if (exp > 0L) {
                            expireMillis = if (exp > 100_000_000_000L) exp else exp * 1000L
                        }
                    } else if (sub.bytesUsed != null || sub.bytesRemaining != null) {
                        usedBytes = sub.bytesUsed ?: 0L
                        totalBytes = (sub.bytesUsed ?: 0L) + (sub.bytesRemaining ?: 0L)
                        if (sub.expiryDate != null && sub.expiryDate > 0) {
                            val exp = sub.expiryDate.toLong()
                            expireMillis = if (exp > 100_000_000_000L) exp else exp * 1000L
                        }
                    }

                    // 仅在完全没有提取到任何流量信息时，尝试从节点名称回退（全部在后台线程执行）
                    var fallbackExpireStr: String? = null
                    var fallbackTrafficStr: String? = null
                    var fallbackUsedStr: String? = null
                    var isUnlimited = false
                    if (usedBytes == 0L && totalBytes == 0L && expireMillis <= 0L) {
                        // Only the name fallback needs a list snapshot. The adapter
                        // can replace or update its map on the main thread.
                        val cachedProfiles = withContext(Dispatchers.Main.immediate) {
                            adapter?.configurationList?.values?.toList().orEmpty()
                        }
                        val allGroupProfiles = cachedProfiles.ifEmpty {
                            SagerDatabase.proxyDao.getByGroup(currentGroup.id)
                        }
                        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
                        for (p in allGroupProfiles) {
                            val name = p.displayName()
                            if (expireMillis <= 0L && fallbackExpireStr == null) {
                                val m = FALLBACK_EXPIRE_REGEX.find(name)
                                if (m != null) {
                                    fallbackExpireStr = m.groupValues[1]
                                    try {
                                        expireMillis = sdf.parse(fallbackExpireStr.replace('/', '-'))?.time ?: 0L
                                    } catch (_: Throwable) {}
                                }
                            }
                            if (fallbackTrafficStr == null) {
                                val m = FALLBACK_TRAFFIC_REGEX.find(name)
                                if (m != null) {
                                    val candidate = m.groupValues[1].trim()
                                    if (candidate.contains("无限") || candidate.contains("不限")) {
                                        isUnlimited = true
                                    } else {
                                        fallbackTrafficStr = candidate
                                    }
                                }
                            }
                            if (fallbackUsedStr == null) {
                                val m = FALLBACK_USED_REGEX.find(name)
                                if (m != null) {
                                    fallbackUsedStr = m.groupValues[1].trim()
                                }
                            }
                            if ((expireMillis > 0L || fallbackExpireStr != null) &&
                                (fallbackTrafficStr != null || isUnlimited) &&
                                fallbackUsedStr != null
                            ) {
                                break
                            }
                        }
                    }

                    SubscriptionCardSnapshot(
                        currentGroup = currentGroup,
                        usedBytes = usedBytes,
                        totalBytes = totalBytes,
                        expireMillis = expireMillis,
                        fallbackExpireStr = fallbackExpireStr,
                        fallbackTrafficStr = fallbackTrafficStr,
                        fallbackUsedStr = fallbackUsedStr,
                        isUnlimited = isUnlimited,
                    )
                }

                if (generation != subscriptionCardGeneration.get() || !isAdded || view !== root) return@launch
                val liveRoot = view ?: root
                val liveCard = liveRoot.findViewById<MaterialCardView>(R.id.card_subscription_info) ?: return@launch
                if (!DataStore.showSubscriptionInfoCard) {
                    liveCard.isGone = true
                    return@launch
                }
                proxyGroup = snapshot.currentGroup
                bindSubscriptionCardSnapshot(liveRoot, liveCard, snapshot)
            }
        }

        private fun applySubscriptionSurface(card: MaterialCardView, snap: ProfileRenderSnapshot?) {
            if (snap == null) return
            card.applyWallpaperGlass(snap.controlColor, snap.glass)
            val cloud = card.findViewById<ImageView>(R.id.wallpaper_subscription_icon)
            if (snap.glass) cloud?.setColorFilter(snap.glassAccent) else cloud?.clearColorFilter()
            card.findViewById<TextView>(R.id.tv_node_count)?.setTextColor(snap.secondaryTextColor)
            card.findViewById<TextView>(R.id.tv_last_updated)?.setTextColor(snap.secondaryTextColor)
            if (!snap.glass) {
                val dark = Theme.isBlackTheme(card.context) || Theme.usingNightMode(card.context)
                card.strokeWidth = snap.unselectedStrokeWidthPx
                card.strokeColor = if (dark) 0x1AFFFFFF else 0x12000000
            }
        }

        private fun bindNodeCount(root: View, count: Int = adapter?.configurationIdList?.size ?: 0) {
            val list = adapter
            val hasStrategy = list != null && list.configurationIdList.any {
                list.configurationList[it]?.type == ProxyEntity.TYPE_BALANCER
            }
            val label = when {
                !hasStrategy || list == null -> R.string.msg_total_nodes
                list.configurationIdList.all { list.configurationList[it]?.type == ProxyEntity.TYPE_BALANCER } ->
                    R.string.strategy_group_count
                else -> R.string.strategy_mixed_count
            }
            root.findViewById<TextView>(R.id.tv_node_count)?.text = getString(label, count)
        }

        private fun bindNonSubscriptionCard(root: View, card: MaterialCardView, currentGroup: ProxyGroup) {
            applySubscriptionSurface(card, renderSnapshot)

            val tvTitle = root.findViewById<TextView>(R.id.tv_subscription_title)
            val tvExpire = root.findViewById<TextView>(R.id.tv_expire_date)
            val layoutTraffic = root.findViewById<View>(R.id.layout_traffic_details)
            val tvLastUpdated = root.findViewById<TextView>(R.id.tv_last_updated)
            val btnUpdate = root.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_card_update)

            val groupName = if (isAllGroupsTab) {
                getString(R.string.group_tab_all)
            } else {
                currentGroup.groupLabel(root.context)
            }
            tvTitle?.text = groupName
            tvExpire?.isGone = true
            layoutTraffic?.isGone = true
            tvLastUpdated?.isGone = true
            btnUpdate?.isGone = true
            bindNodeCount(root)
            card.isVisible = true
        }

        private fun bindSubscriptionCardSnapshot(
            root: View,
            card: MaterialCardView,
            snapshot: SubscriptionCardSnapshot,
        ) {
            val currentGroup = snapshot.currentGroup
            val sub = currentGroup.subscription
            if (isAllGroupsTab || currentGroup.type != GroupType.SUBSCRIPTION || sub == null) {
                bindNonSubscriptionCard(root, card, currentGroup)
                return
            }
            applySubscriptionSurface(card, renderSnapshot)

            val tvTitle = root.findViewById<TextView>(R.id.tv_subscription_title)
            val tvExpire = root.findViewById<TextView>(R.id.tv_expire_date)
            val layoutTraffic = root.findViewById<View>(R.id.layout_traffic_details)
            val tvTrafficStatLabel = root.findViewById<TextView>(R.id.tv_traffic_stat_label)
            val tvTrafficStat = root.findViewById<TextView>(R.id.tv_traffic_stat)
            val tvTrafficRemaining = root.findViewById<TextView>(R.id.tv_traffic_remaining)
            val progressTraffic = root.findViewById<com.google.android.material.progressindicator.LinearProgressIndicator>(R.id.progress_traffic)
            val tvLastUpdated = root.findViewById<TextView>(R.id.tv_last_updated)
            val btnUpdate = root.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_card_update)

            layoutTraffic?.isVisible = true
            tvTitle?.text = currentGroup.groupLabel(root.context)

            val cardScaleFactor = UiScaleManager.profileCardFactor()
            val scaledIconSize = (dp2px(14) * cardScaleFactor).toInt().coerceAtLeast(dp2px(10))
            btnUpdate?.iconSize = scaledIconSize
            btnUpdate?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp2px(11) * cardScaleFactor)

            btnUpdate?.let { button ->
                button.isVisible = true
                fun renderButton() {
                    val busy = pendingUpdateId == currentGroup.id || GroupUpdater.updating.contains(currentGroup.id)
                    val success = !busy && successfulUpdateId == currentGroup.id
                    val color = if (success) 0xFF10B981.toInt() else root.context.getColorAttr(android.R.attr.textColorSecondary)
                    button.iconTint = android.content.res.ColorStateList.valueOf(color)
                    button.setTextColor(color)
                    button.isEnabled = !busy && !success
                    if (busy) {
                        button.text = ""
                        button.setIconResource(R.drawable.avd_solar_cloud_download)
                        (button.icon as? android.graphics.drawable.Animatable)?.start()
                    } else {
                        button.setIconResource(if (success) R.drawable.solar_checklist_minimalistic_linear else R.drawable.solar_cloud_download_linear)
                        button.setText(if (success) R.string.msg_updated else R.string.group_update)
                    }
                }
                renderButton()
                button.setOnClickListener {
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val groupId = currentGroup.id
                    pendingUpdateId = groupId
                    successfulUpdateId = null
                    renderButton()
                    val update = GroupUpdater.startUpdate(currentGroup, true)
                    viewLifecycleOwner.lifecycleScope.launch {
                        val success = update.await()
                        if (pendingUpdateId != groupId) return@launch
                        pendingUpdateId = null
                        if (proxyGroup.id != groupId) return@launch
                        if (!success || GroupUpdater.updating.contains(groupId)) {
                            renderButton()
                            return@launch
                        }
                        successfulUpdateId = groupId
                        if (DataStore.hapticFeedback) button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        renderButton()
                        delay(1800)
                        if (successfulUpdateId != groupId) return@launch
                        successfulUpdateId = null
                        if (proxyGroup.id == groupId) renderButton()
                    }
                }
            }

            val usedBytes = snapshot.usedBytes
            val totalBytes = snapshot.totalBytes
            val expireMillis = snapshot.expireMillis
            val fallbackExpireStr = snapshot.fallbackExpireStr
            val fallbackTrafficStr = snapshot.fallbackTrafficStr
            val fallbackUsedStr = snapshot.fallbackUsedStr

            if (totalBytes > 0L) {
                val remainBytes = (totalBytes - usedBytes).coerceAtLeast(0L)
                tvTrafficStatLabel?.text = getString(R.string.msg_remaining)
                tvTrafficStatLabel?.isVisible = true
                tvTrafficStat?.text = remainBytes.toBytesString()
                tvTrafficRemaining?.text = getString(R.string.msg_quota_used, usedBytes.toBytesString(), totalBytes.toBytesString())
                tvTrafficRemaining?.isVisible = true
                progressTraffic?.isVisible = true
                val percent = ((usedBytes.toDouble() / totalBytes.toDouble()) * 100).toInt().coerceIn(0, 100)
                progressTraffic?.progress = percent
                val isExpired = expireMillis > 0L && System.currentTimeMillis() > expireMillis
                if (isExpired || percent >= 90) {
                    progressTraffic?.setIndicatorColor(Color.parseColor("#E53935"))
                } else {
                    progressTraffic?.setIndicatorColor(root.context.getColorAttr(R.attr.colorPrimary))
                }
            } else if (usedBytes > 0L) {
                tvTrafficStatLabel?.text = getString(R.string.msg_used)
                tvTrafficStatLabel?.isVisible = true
                tvTrafficStat?.text = usedBytes.toBytesString()
                tvTrafficRemaining?.text = getString(R.string.msg_no_limit)
                tvTrafficRemaining?.isVisible = true
                progressTraffic?.isGone = true
            } else if (fallbackTrafficStr != null) {
                tvTrafficStatLabel?.text = getString(R.string.msg_available)
                tvTrafficStatLabel?.isVisible = true
                tvTrafficStat?.text = fallbackTrafficStr
                if (fallbackUsedStr != null) {
                    tvTrafficRemaining?.text = getString(R.string.msg_unlimited_used, fallbackUsedStr)
                    tvTrafficRemaining?.isVisible = true
                } else {
                    tvTrafficRemaining?.text = getString(R.string.msg_no_limit)
                    tvTrafficRemaining?.isVisible = true
                }
                progressTraffic?.isGone = true
            } else {
                tvTrafficStatLabel?.text = getString(R.string.msg_quota)
                tvTrafficStatLabel?.isVisible = true
                tvTrafficStat?.text = getString(R.string.msg_unlimited)
                tvTrafficRemaining?.isGone = true
                progressTraffic?.isGone = true
            }

            if (expireMillis > 0L) {
                val isExpired = System.currentTimeMillis() > expireMillis
                val dateStr = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0] ?: Locale.getDefault()).format(Date(expireMillis))
                if (isExpired) {
                    tvExpire?.text = getString(R.string.msg_expired, dateStr)
                    tvExpire?.setTextColor(Color.parseColor("#E53935"))
                } else {
                    tvExpire?.text = getString(R.string.msg_expiry, dateStr)
                    tvExpire?.setTextColor(root.context.getColorAttr(android.R.attr.textColorSecondary))
                }
                tvExpire?.isVisible = true
            } else if (fallbackExpireStr != null) {
                tvExpire?.text = getString(R.string.msg_expiry, fallbackExpireStr)
                tvExpire?.setTextColor(root.context.getColorAttr(android.R.attr.textColorSecondary))
                tvExpire?.isVisible = true
            } else {
                tvExpire?.text = getString(R.string.msg_never_expires)
                tvExpire?.setTextColor(root.context.getColorAttr(android.R.attr.textColorSecondary))
                tvExpire?.isVisible = true
            }

            bindNodeCount(root)

            if (sub.lastUpdated != null && sub.lastUpdated > 0) {
                val seconds = sub.lastUpdated.toLong()
                val diffSec = (System.currentTimeMillis() / 1000L) - seconds
                val timeStr = when {
                    diffSec < 60L -> getString(R.string.msg_updated_now)
                    diffSec < 3600L -> getString(R.string.msg_updated_min, diffSec / 60)
                    diffSec < 86400L -> getString(R.string.msg_updated_hour, diffSec / 3600)
                    diffSec < 30L * 86400L -> getString(R.string.msg_updated_day, diffSec / 86400)
                    else -> getString(R.string.msg_updated_date) + " " + SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(seconds * 1000L))
                }
                tvLastUpdated?.text = " · $timeStr"
                tvLastUpdated?.isVisible = true
            } else {
                tvLastUpdated?.isGone = true
            }

            card.isVisible = true
        }

        private fun setupBottomBarScrollDriver() {
            val mainActivity = activity as? MainActivity ?: return
            configurationListView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy != 0 && !(recyclerView as? SmoothFastScrollRecyclerView)?.isFastScrolling.let { it == true }) {
                        mainActivity.driveBottomBar(dy)
                    }
                }
            })

            val touchSlop = ViewConfiguration.get(requireContext()).scaledTouchSlop
            var lastRawY = 0f
            configurationListView.setOnTouchListener { recyclerView, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> lastRawY = event.rawY
                    MotionEvent.ACTION_MOVE -> {
                        val cannotScroll = !recyclerView.canScrollVertically(-1) &&
                                !recyclerView.canScrollVertically(1)
                        if (cannotScroll) {
                            val fingerDy = event.rawY - lastRawY
                            if (abs(fingerDy) >= touchSlop) {
                                mainActivity.driveBottomBar(-fingerDy.toInt())
                                lastRawY = event.rawY
                            }
                        }
                    }
                }
                false
            }
        }

        private var activeNodePopupMenu: PopupMenu? = null

        fun canReorderAfterTest(): Boolean {
            val parent = parentFragment as? ConfigurationFragment ?: return false
            if (!::configurationListView.isInitialized || parent.isReorderMode ||
                parent.isUserInteractingWithPager || activeNodePopupMenu != null) return false
            return with(configurationListView) {
                !hasActiveTouch && !isFastScrolling && !isComputingLayout &&
                    scrollState == RecyclerView.SCROLL_STATE_IDLE &&
                    (!isShown || !isResumed || hasWindowFocus())
            }
        }

        override fun onDestroyView() {
            subscriptionCardGeneration.incrementAndGet()
            subscriptionCardJob?.cancel()
            subscriptionCardJob = null
            if (::proxyGroup.isInitialized) {
                (parentFragment as? ConfigurationFragment)?.unregisterGroupPage(proxyGroup.id, this)
            }
            if (::itemTouchHelper.isInitialized) itemTouchHelper.attachToRecyclerView(null)
            pendingUpdateId = null
            successfulUpdateId = null
            activeNodePopupMenu?.dismiss()
            activeNodePopupMenu = null
            adapter?.let {
                ProfileManager.removeListener(it)
                GroupManager.removeListener(it)
            }
            if (::configurationListView.isInitialized) {
                frost?.detach()
                frost = null
                configurationListView.clearOnScrollListeners()
                configurationListView.adapter = null
            }
            adapter = null
            super.onDestroyView()
        }

        override fun onDestroy() {
            super.onDestroy()

            if (!::undoManager.isInitialized) return
            undoManager.flush()
        }


        inner class ConfigurationAdapter : RecyclerView.Adapter<ConfigurationHolder>(),
            ProfileManager.Listener,
            GroupManager.Listener,
            UndoSnackbarManager.Interface<ProxyEntity>,
            SmoothFastScrollRecyclerView.PopupTextProvider {

            @Volatile
            private var cachedGroupOrder: Int = GroupOrder.ORIGIN

            override fun getPopupText(position: Int, itemCount: Int): String {
                val id = configurationIdList.getOrNull(position) ?: return ""
                val entity = configurationList[id]
                val order = if (isAllGroupsTab) cachedGroupOrder else proxyGroup.order
                return SmoothFastScrollMath.formatProfilePopupText(
                    position = position,
                    itemCount = itemCount,
                    sortByName = (order == GroupOrder.BY_NAME),
                    displayName = entity?.displayName(),
                )
            }

            init {
                setHasStableIds(true)
            }

            private var beforeSearchAnchor: HomeGroupState.Anchor? = null
            private val pageScope = this@GroupFragment.viewLifecycleOwner.lifecycleScope
            private val searchResults = GroupSearchResults(::onFilterChanged)
            val appliedSearchQuery get() = searchResults.appliedQuery
            var configurationIdList by searchResults::visibleIds
            val allConfigurationIdList = searchResults.availableIds
            var configurationList = HashMap<Long, ProxyEntity>()
                private set
            var nameIndex = ProfileNameFitter.Index()
                private set

            private fun updateNameIndex(old: ProxyEntity?, current: ProxyEntity): Boolean {
                val before = old?.displayName()
                val after = current.displayName()
                if (before == after) return false
                if (before != null) nameIndex.remove(before)
                nameIndex.add(after)
                return true
            }

            private val chainSnapshotCache = ConcurrentHashMap<Long, ChainDisplayHelper.ChainSnapshot>()
            private val chainDepsByChainId = ConcurrentHashMap<Long, Set<Long>>()
            private val chainReverseDeps = ConcurrentHashMap<Long, MutableSet<Long>>()
            private val chainDepsLock = Any()
            private val pendingTrafficUpdates = HashSet<Long>()
            private val profileStatePayload = Any()

            var isReorderMode: Boolean = false
            var snapshotIds: List<Long> = emptyList()
            var reloadAfterReorder = false

            fun cancelMove() {
                if (snapshotIds.isEmpty()) return
                configurationIdList = manualProfileOrder(configurationIdList, snapshotIds).toMutableList()
            }

            private fun getItem(profileId: Long): ProxyEntity {
                var profile = configurationList[profileId]
                if (profile == null) {
                    profile = ProfileManager.getProfile(profileId)
                    if (profile != null) {
                        configurationList[profileId] = profile
                    }
                }
                return profile!!
            }

            private fun getItemAt(index: Int) = getItem(configurationIdList[index])

            private fun rebuildChainReverseDeps() {
                synchronized(chainDepsLock) {
                    chainReverseDeps.clear()
                    for ((chainId, deps) in chainDepsByChainId) {
                        for (depId in deps) {
                            chainReverseDeps.getOrPut(depId) { HashSet() }.add(chainId)
                        }
                    }
                }
            }

            private fun buildChainSnapshotsOffMain(
                chains: List<ProxyEntity>,
                groupNames: Map<Long, String>,
            ): Pair<Map<Long, ChainDisplayHelper.ChainSnapshot>, Map<Long, Set<Long>>> {
                if (chains.isEmpty()) return emptyMap<Long, ChainDisplayHelper.ChainSnapshot>() to emptyMap()

                val chainPairs = chains.map { chain ->
                    val proxies = chain.chainBean?.proxies
                        ?: (chain.requireBean() as? ChainBean)?.proxies
                        ?: emptyList()
                    chain.id to proxies
                }

                val nodeMap = ChainDisplayHelper.collectReferencedIds(
                    chains = chainPairs,
                ) { batchIds ->
                    val fetched = ArrayList<ProxyEntity>()
                    batchIds.distinct().chunked(500).forEach { chunk ->
                        runCatching { fetched.addAll(SagerDatabase.proxyDao.getEntities(chunk)) }
                    }
                    fetched.associate { entity ->
                        val nested = if (entity.type == ProxyEntity.TYPE_CHAIN) {
                            entity.chainBean?.proxies ?: (entity.requireBean() as? ChainBean)?.proxies
                        } else {
                            null
                        }
                        entity.id to ChainDisplayHelper.ChainNodeMeta(
                            id = entity.id,
                            name = entity.displayName(),
                            type = entity.type,
                            protocolLabel = entity.typeLabel(this@GroupFragment.context ?: app),
                            groupId = entity.groupId,
                            groupName = groupNames[entity.groupId].orEmpty(),
                            ping = entity.ping,
                            status = entity.status,
                            nestedChainProxies = nested,
                        )
                    }
                }

                val missingLabel = (this@GroupFragment.context ?: app).getString(R.string.chain_hop_missing)
                val cycleLabel = (this@GroupFragment.context ?: app).getString(R.string.chain_hop_cycle)
                val snapshots = HashMap<Long, ChainDisplayHelper.ChainSnapshot>(chainPairs.size)
                val depsByChain = HashMap<Long, Set<Long>>(chainPairs.size)

                for ((chainId, rawIds) in chainPairs) {
                    val snapshot = ChainDisplayHelper.resolveHops(
                        chainId = chainId,
                        rawProxyIds = rawIds,
                        nodeLookup = { nodeMap[it] },
                        balancerTypeInt = ProxyEntity.TYPE_BALANCER,
                        chainTypeInt = ProxyEntity.TYPE_CHAIN,
                        missingLabel = missingLabel,
                        cycleLabel = cycleLabel,
                    )
                    snapshots[chainId] = snapshot
                    depsByChain[chainId] = ChainDisplayHelper.collectDependencyIds(
                        chainId = chainId,
                        rawProxyIds = rawIds,
                        nodeLookup = { nodeMap[it] },
                        chainTypeInt = ProxyEntity.TYPE_CHAIN,
                    )
                }

                return snapshots to depsByChain
            }

            private fun refreshChainSnapshotsAsync(targetChainIds: Set<Long>) {
                if (targetChainIds.isEmpty()) return
                val pf = parentFragment as? ConfigurationFragment
                val groupNamesSnapshot = HashMap(pf?.groupNameMap.orEmpty())
                pageScope.launch(Dispatchers.Default) {
                    val fetchedChains = ArrayList<ProxyEntity>()
                    targetChainIds.filter { it > 0L }.distinct().chunked(500).forEach { chunk ->
                        runCatching { fetchedChains.addAll(SagerDatabase.proxyDao.getEntities(chunk)) }
                    }
                    val existingChains = fetchedChains.filter { it.type == ProxyEntity.TYPE_CHAIN }

                    val effectiveGroupNames = if (groupNamesSnapshot.isNotEmpty()) {
                        groupNamesSnapshot
                    } else {
                        runCatching {
                            SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
                        }.getOrDefault(emptyMap())
                    }
                    val (updatedSnapshots, updatedDepsByChain) = buildChainSnapshotsOffMain(
                        existingChains,
                        effectiveGroupNames,
                    )

                    if (!isActive) return@launch
                    val removedIds = targetChainIds - updatedSnapshots.keys
                    for (removedId in removedIds) {
                        chainSnapshotCache.remove(removedId)
                        chainDepsByChainId.remove(removedId)
                    }
                    chainSnapshotCache.putAll(updatedSnapshots)
                    chainDepsByChainId.putAll(updatedDepsByChain)
                    rebuildChainReverseDeps()

                    if (updatedSnapshots.isEmpty()) return@launch

                    onMainDispatcher {
                        if (adapter !== this@ConfigurationAdapter || !isAdded || view == null ||
                            !::configurationListView.isInitialized) return@onMainDispatcher
                        for (chainId in updatedSnapshots.keys) {
                            val index = configurationIdList.indexOf(chainId)
                            if (index >= 0) {
                                notifyItemChanged(index)
                                refreshSameRowNeighbours(index)
                            }
                        }
                    }
                }
            }

            fun resolveChainDisplay(p: ProxyEntity): String {
                if (!(renderSnapshot?.showChainSummary ?: DataStore.showChainSummary)) return ""
                val baseSnapshot = chainSnapshotCache[p.id] ?: return ""

                val pf = parentFragment as? ConfigurationFragment
                val isSelected = pf?.isSelectedProfile(p.id) == true
                val isConnected = DataStore.serviceState.started && (
                    p.id == DataStore.activeBalancerId ||
                    p.id == DataStore.currentProfile ||
                    p.id == DataStore.selectedProxy ||
                    (isSelected && pf?.isCurrentProfile(p.id) == true)
                )

                val effectiveSnapshot = if (isConnected && baseSnapshot.hops.any { it.isBalancer }) {
                    val activeBalancerId = DataStore.activeBalancerId
                    val liveLeaf = DataStore.activeLeafProfileName.takeIf { it.isNotBlank() }
                        ?: ActiveOutboundTracker.activeLeafProfileName.takeIf { it.isNotBlank() }
                    ChainDisplayHelper.withActiveBalancerLeaf(baseSnapshot) { balancerId ->
                        if (activeBalancerId == 0L || activeBalancerId == balancerId) liveLeaf else null
                    }
                } else {
                    baseSnapshot
                }

                val isNarrow = layoutManager is FixedGridLayoutManager
                return ChainDisplayHelper.formatSummary(
                    snapshot = effectiveSnapshot,
                    isNarrow = isNarrow,
                    hopsCountFormatter = { count -> getString(R.string.chain_hop_count_suffix, count) },
                )
            }

            fun resolveBalancerDisplay(p: ProxyEntity, bean: BalancerBean?): String {
                if (!(renderSnapshot?.showBalancerSummary ?: DataStore.showBalancerSummary)) return ""
                val b = bean ?: (p.requireBean() as? BalancerBean) ?: return ""

                val pf = parentFragment as? ConfigurationFragment
                val isSelected = pf?.isSelectedProfile(p.id) == true
                val isConnected = DataStore.serviceState.started && (
                    p.id == DataStore.activeBalancerId ||
                    p.id == DataStore.currentProfile ||
                    p.id == DataStore.selectedProxy ||
                    (isSelected && pf?.isCurrentProfile(p.id) == true)
                )

                val groupCount = b.targetGroupIds?.size?.takeIf { it > 0 }
                    ?: if (b.targetGroupId > 0) 1 else 0
                val nodeCount = b.proxies?.size ?: 0
                val summary = when (b.balancerType) {
                    BalancerBean.TYPE_GROUP -> getString(R.string.msg_group_count, groupCount)
                    BalancerBean.TYPE_MIXED -> getString(R.string.msg_group_mixed, groupCount, nodeCount)
                    else -> getString(R.string.msg_node_count, nodeCount)
                }
                if (isConnected) {
                    val activeLeaf = DataStore.activeLeafProfileName.takeIf { it.isNotBlank() }
                        ?: ActiveOutboundTracker.getActiveLeafNodeDisplay(p)
                    if (!activeLeaf.isNullOrBlank()) {
                        return "$summary · ${activeLeaf.trim()}"
                    }
                }

                return summary
            }

            fun resolveProfileMiddleText(p: ProxyEntity, bean: AbstractBean = p.requireBean()): String {
                if (p.type == ProxyEntity.TYPE_BALANCER) {
                    return resolveBalancerDisplay(p, bean as? BalancerBean)
                }
                val pf = parentFragment as? ConfigurationFragment
                val groupLabel = if (isAllGroupsTab) {
                    pf?.groupNameMap?.get(p.groupId)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                if (p.type == ProxyEntity.TYPE_CHAIN) {
                    val chainText = resolveChainDisplay(p)
                    return when {
                        groupLabel != null && chainText.isNotBlank() -> "$groupLabel · $chainText"
                        groupLabel != null -> groupLabel
                        else -> chainText
                    }
                }
                val serverAddr = if (alwaysShowAddress && bean.name.isNotBlank()) {
                    bean.displayAddress()
                } else {
                    ""
                }
                return when {
                    groupLabel != null && serverAddr.isNotBlank() -> "$groupLabel · $serverAddr"
                    groupLabel != null -> groupLabel
                    else -> serverAddr
                }
            }

            private fun hasMiddleRow(p: ProxyEntity): Boolean {
                val snap = renderSnapshot
                if (snap?.compactProfileRows ?: DataStore.compactProfileRows) return false
                val detailed = (snap?.profileViewMode ?: DataStore.profileViewMode) == 0
                val grid = (snap?.groupLayoutMode ?: DataStore.groupLayoutMode) == 1
                val showTraffic = snap?.showProfileTraffic ?: DataStore.showProfileTraffic
                return (detailed && ((grid && showTraffic) || alwaysShowAddress || isAllGroupsTab)) ||
                    resolveProfileMiddleText(p).isNotBlank()
            }

            fun neighbourHasMiddleRow(position: Int): Boolean {
                if (position == RecyclerView.NO_POSITION) return false
                val lm = (layoutManager as? FixedGridLayoutManager) ?: return false
                val spanCount = lm.spanCount
                val rowCount = lm.rowIndexOf(position)
                var rowMax = (rowCount + 1) * spanCount - 1
                if (rowMax >= itemCount) rowMax = itemCount - 1
                var rowStart = rowCount * spanCount
                if (rowStart < 0) rowStart = 0
                for (i in rowStart..rowMax) {
                    if (i == position) continue
                    if (try {
                            hasMiddleRow(getItemAt(i))
                        } catch (e: Exception) {
                            false
                        }
                    ) return true
                }
                return false
            }

            override fun getItemViewType(position: Int): Int {
                return if (renderSnapshot?.compactProfileRows ?: DataStore.compactProfileRows) 1 else 0
            }

            override fun onCreateViewHolder(
                parent: ViewGroup,
                viewType: Int,
            ): ConfigurationHolder {
                val layoutRes = if (viewType == 1) R.layout.layout_profile_compact else R.layout.layout_profile
                return ConfigurationHolder(
                    LayoutInflater.from(parent.context)
                        .inflate(layoutRes, parent, false)
                )
            }

            override fun getItemId(position: Int): Long {
                return configurationIdList[position]
            }

            override fun onBindViewHolder(holder: ConfigurationHolder, position: Int) {
                try {
                    holder.bind(getItemAt(position))
                } catch (ignored: NullPointerException) { // when group deleted
                }
            }

            override fun onBindViewHolder(
                holder: ConfigurationHolder,
                position: Int,
                payloads: List<Any>,
            ) {
                if (payloads.isNotEmpty() && payloads.all { it === profileStatePayload }) {
                    try {
                        holder.bindProfileState(getItemAt(position))
                    } catch (ignored: NullPointerException) { // when group deleted
                    }
                } else {
                    onBindViewHolder(holder, position)
                }
            }

            override fun onViewRecycled(holder: ConfigurationHolder) {
                super.onViewRecycled(holder)
                io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                    holder.itemView.resetSmoothPressState()
                }
                holder.lastSelfHasMiddleRow = null
                holder.lastBoundTx = Long.MIN_VALUE
                holder.lastBoundRx = Long.MIN_VALUE
            }

            override fun onViewDetachedFromWindow(holder: ConfigurationHolder) {
                super.onViewDetachedFromWindow(holder)
                io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                    holder.itemView.resetSmoothPressState()
                }
            }

            override fun onViewAttachedToWindow(holder: ConfigurationHolder) {
                super.onViewAttachedToWindow(holder)
                val profileId = holder.itemId
                val cached = configurationList[profileId] ?: return
                if (holder.lastBoundTx == cached.tx && holder.lastBoundRx == cached.rx) return
                if (configurationListView.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                    pendingTrafficUpdates.add(profileId)
                    return
                }
                updateVisibleTraffic(profileId, holder)
            }

            private fun updateVisibleTraffic(
                profileId: Long,
                visibleHolder: ConfigurationHolder? = null,
            ) {
                val cached = configurationList[profileId] ?: return
                val holder = if (visibleHolder != null) {
                    visibleHolder
                } else {
                    configurationListView.findViewHolderForItemId(profileId)
                        as? ConfigurationHolder ?: return
                }
                if (holder.lastBoundTx == cached.tx && holder.lastBoundRx == cached.rx) return

                val index = holder.bindingAdapterPosition
                val previousHasMiddleRow = holder.lastSelfHasMiddleRow
                val previouslyShowedTraffic = holder.lastBoundTx != Long.MIN_VALUE &&
                        holder.lastBoundRx != Long.MIN_VALUE &&
                        holder.lastBoundTx + holder.lastBoundRx != 0L
                val showTraffic = cached.tx + cached.rx != 0L

                if (previousHasMiddleRow == null || previouslyShowedTraffic != showTraffic) {
                    holder.bind(cached)
                } else if (showTraffic) {
                    holder.bindTraffic(cached)
                }

                if (index != RecyclerView.NO_POSITION && previousHasMiddleRow != null &&
                    previousHasMiddleRow != holder.lastSelfHasMiddleRow
                ) {
                    refreshSameRowNeighbours(index)
                }
            }

            fun flushPendingTrafficUpdates() {
                if (pendingTrafficUpdates.isEmpty()) return
                for (index in 0 until configurationListView.childCount) {
                    val holder = configurationListView.getChildViewHolder(
                        configurationListView.getChildAt(index)
                    ) as? ConfigurationHolder ?: continue
                    val profileId = holder.itemId
                    if (profileId in pendingTrafficUpdates) {
                        updateVisibleTraffic(profileId, holder)
                    }
                }
                pendingTrafficUpdates.clear()
            }

            fun refreshSameRowNeighbours(position: Int) {
                if (position == RecyclerView.NO_POSITION) return
                val lm = (layoutManager as? FixedGridLayoutManager) ?: return
                val spanCount = lm.spanCount
                val rowCount = lm.rowIndexOf(position)
                var rowMax = (rowCount + 1) * spanCount - 1
                if (rowMax >= itemCount) rowMax = itemCount - 1
                var rowStart = rowCount * spanCount
                if (rowStart < 0) rowStart = 0
                configurationListView.post {
                    for (i in rowStart..rowMax) {
                        if (i == position) continue
                        val holder = layoutManager.findViewByPosition(i)
                            ?.let { configurationListView.getChildViewHolder(it) } as? ConfigurationHolder
                        if (holder != null) {
                            val ent = try { getItemAt(i) } catch (_: Exception) { null }
                            if (ent != null) {
                                val middle = holder.itemView.findViewById<LinearLayout>(R.id.profile_middle_row)
                                val hasSelf = hasMiddleRow(ent)
                                middle?.visibility = when {
                                    hasSelf -> View.VISIBLE
                                    neighbourHasMiddleRow(i) -> View.INVISIBLE
                                    else -> View.GONE
                                }
                            }
                        } else {
                            notifyItemChanged(i)
                        }
                    }
                }
            }

            fun refreshFromPosition(startPosition: Int) {
                if (layoutManager !is FixedGridLayoutManager) return
                val start = startPosition.coerceAtLeast(0)
                if (start >= itemCount) return
                val count = itemCount - start
                configurationListView.post {
                    notifyItemRangeChanged(start, count)
                }
            }

            override fun getItemCount(): Int {
                return configurationIdList.size
            }

            fun refreshProfileState(profileIds: Set<Long>) {
                profileIds.forEach { profileId ->
                    val index = configurationIdList.indexOf(profileId)
                    if (index >= 0) notifyItemChanged(index, profileStatePayload)
                }
            }


            fun syncHomeSearch(query: String) {
                if (select || !hasLoadedOnce || query == appliedSearchQuery) return
                if (configurationListView.isComputingLayout) {
                    configurationListView.post {
                        val host = parentFragment as? ConfigurationFragment ?: return@post
                        if (adapter === this) syncHomeSearch(host.currentSearchQuery)
                    }
                    return
                }
                searchResults.syncHomeQuery(query, ::filter)
            }

            suspend fun search(query: String) {
                val pf = parentFragment as? ConfigurationFragment ?: return
                val hideUnavailable = select && pf.hideUnavailableInSelect
                val tokens = NodeSearchMatcher.tokenizeQuery(query)
                if (tokens.isEmpty() && !hideUnavailable) {
                    searchResults.show(query, allConfigurationIdList)
                    return
                }
                // Snapshot on the main thread before matching. The adapter's map mutates on reload.
                val profiles = allConfigurationIdList.mapNotNull(configurationList::get)
                val generation = reloadGeneration.get()
                val snapshot = searchResults.revision
                val matched = withContext(Dispatchers.Default) {
                    profiles.mapNotNull {
                        if (NodeSearchMatcher.matchesProfileSearch(it, tokens, select, hideUnavailable)) it.id else null
                    }
                }
                if (adapter === this && generation == reloadGeneration.get() && pf.currentSearchQuery == query) {
                    searchResults.showIfUnchanged(snapshot, query, matched)
                }
            }

            private fun onFilterChanged(previousQuery: String, count: Int) {
                if (adapter !== this || view == null) return
                if (!select && hasLoadedOnce && previousQuery.isBlank() && appliedSearchQuery.isNotBlank()) {
                    // The attached rows still have their pre-search stable IDs until notifyDataSetChanged.
                    beforeSearchAnchor = visibleAnchor() ?: homeState.anchor
                }
                (parentFragment as? ConfigurationFragment)?.activeLatencyTest?.scheduleSort()
                notifyDataSetChanged()
                updateEmptySearchState()
                if (select) {
                    (parentFragment as? ConfigurationFragment)?.refreshSelectUiState()
                } else {
                    view?.let { bindNodeCount(it, count) }
                    if (previousQuery.isNotBlank() && appliedSearchQuery.isBlank()) {
                        if (pendingLocateProfileId == null) restoreAnchor(beforeSearchAnchor)
                        beforeSearchAnchor = null
                    }
                }
            }

            fun filter(name: String) {
                val pf = parentFragment as? ConfigurationFragment
                val tokens = NodeSearchMatcher.tokenizeQuery(name)
                val hideUnavailable = select && pf?.hideUnavailableInSelect == true
                val matched = if (tokens.isEmpty() && !hideUnavailable) allConfigurationIdList else {
                    allConfigurationIdList.filter { id ->
                        val entity = configurationList[id] ?: return@filter false
                        pf?.matchesActiveFilter(entity, tokens) ?: true
                    }
                }
                searchResults.show(name, matched)
            }

            fun move(from: Int, to: Int) {
                if (!isReorderMode || from == to ||
                    from !in configurationIdList.indices || to !in configurationIdList.indices) return
                configurationIdList.add(to, configurationIdList.removeAt(from))
                notifyItemMoved(from, to)
            }

            fun clearTrafficStatistics(profileIds: Set<Long>? = null) {
                for ((id, profile) in configurationList) {
                    if (profileIds != null && id !in profileIds) continue
                    if (profile.tx != 0L || profile.rx != 0L) {
                        profile.tx = 0
                        profile.rx = 0
                    }
                }
                notifyDataSetChanged()
            }

            fun clearTestResults() {
                reloadProfiles()
            }

            val liveSpeedTests = HashMap<Long, SpeedTestSnapshot>()

            fun updateSpeedTestLive(profileId: Long, sample: SpeedTestSnapshot) {
                liveSpeedTests[profileId] = sample
                val index = configurationIdList.indexOf(profileId)
                if (index >= 0) notifyItemChanged(index)
            }

            fun clearSpeedTestLive() {
                liveSpeedTests.clear()
                notifyDataSetChanged()
            }

            fun updateSpeedTestResult(profileId: Long, outcome: SpeedTestOutcome) {
                liveSpeedTests.remove(profileId)
                val profile = configurationList[profileId] ?: ProfileManager.getProfile(profileId) ?: return
                configurationList[profileId] = profile
                profile.speedTestMode = outcome.mode
                profile.speedTestDownloadBitsPerSecond = outcome.downloadBitsPerSecond
                profile.speedTestUploadBitsPerSecond = outcome.uploadBitsPerSecond
                val index = configurationIdList.indexOf(profileId)
                if (index >= 0) notifyItemChanged(index)
            }

            fun remove(pos: Int) {
                if (pos < 0) return
                val removed = configurationIdList.removeAt(pos)
                allConfigurationIdList.remove(removed)
                notifyItemRemoved(pos)
                updateEmptySearchState()
                refreshFromPosition(pos - 1)
                updateSubscriptionInfoCard()
            }

            override fun undo(actions: List<Pair<Int, ProxyEntity>>) {
                for ((index, item) in actions) {
                    configurationListView.post {
                        configurationList[item.id] = item
                        val insertAt = index.coerceIn(0, configurationIdList.size)
                        val before = configurationIdList.getOrNull(insertAt)
                        val backingIndex = before?.let { allConfigurationIdList.indexOf(it) } ?: -1
                        allConfigurationIdList.add(if (backingIndex < 0) allConfigurationIdList.size else backingIndex, item.id)
                        configurationIdList.add(insertAt, item.id)
                        notifyItemInserted(insertAt)
                        updateEmptySearchState()
                        refreshFromPosition(index - 1)
                        updateSubscriptionInfoCard()
                    }
                }
            }

            override fun commit(actions: List<Pair<Int, ProxyEntity>>) {
                val profiles = actions.map { it.second }
                runOnDefaultDispatcher {
                    for (entity in profiles) {
                        ProfileManager.deleteProfile(entity.groupId, entity.id)
                    }
                }
            }

            override suspend fun onAdd(profile: ProxyEntity) {
                chainReverseDeps[profile.id]?.takeIf { it.isNotEmpty() }?.let { deps ->
                    refreshChainSnapshotsAsync(deps.toSet())
                }
                if (profile.groupId != proxyGroup.id && !configurationIdList.contains(profile.id)) return

                if (profile.type == ProxyEntity.TYPE_CHAIN) {
                    refreshChainSnapshotsAsync(setOf(profile.id))
                }

                configurationListView.post {
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    updateNameIndex(configurationList[profile.id], profile)
                    if (configurationIdList.contains(profile.id)) {
                        configurationList[profile.id] = profile
                        val index = configurationIdList.indexOf(profile.id)
                        notifyItemChanged(index)
                        return@post
                    }
                    val pos = itemCount
                    configurationList[profile.id] = profile
                    if (!allConfigurationIdList.contains(profile.id)) allConfigurationIdList.add(profile.id)
                    val host = parentFragment as? ConfigurationFragment
                    if (!host?.currentSearchQuery.isNullOrBlank() || select) {
                        filter(host?.currentSearchQuery.orEmpty())
                        updateSubscriptionInfoCard()
                        return@post
                    }
                    configurationIdList.add(profile.id)
                    updateEmptySearchState()
                    notifyItemInserted(pos)
                    refreshFromPosition(pos - 1)
                    updateSubscriptionInfoCard()
                }
            }

            override suspend fun onUpdated(profile: ProxyEntity, noTraffic: Boolean) {
                chainReverseDeps[profile.id]?.takeIf { it.isNotEmpty() }?.let { deps ->
                    refreshChainSnapshotsAsync(deps.toSet())
                }
                if (profile.groupId != proxyGroup.id && !isAllGroupsTab) return
                if (noTraffic) {
                    (parentFragment as? ConfigurationFragment)?.refreshProfileState()
                }
                if (profile.type == ProxyEntity.TYPE_CHAIN) {
                    refreshChainSnapshotsAsync(setOf(profile.id))
                }
                configurationListView.post {
                    val index = configurationIdList.indexOf(profile.id)
                    if (index < 0 && !configurationList.containsKey(profile.id)) return@post
                    if (::undoManager.isInitialized) {
                        undoManager.flush()
                    }
                    val cachedProfile = configurationList[profile.id]
                    val updatedProfile = if (noTraffic && cachedProfile != null) {
                        profile.copy(
                            tx = cachedProfile.tx,
                            rx = cachedProfile.rx,
                        ).also { it.dirty = profile.dirty }
                    } else {
                        profile
                    }
                    val renamed = updateNameIndex(cachedProfile, updatedProfile)
                    val contentChanged = !noTraffic ||
                            cachedProfile == null ||
                            cachedProfile != updatedProfile ||
                            cachedProfile.dirty != updatedProfile.dirty ||
                            renamed
                    configurationList[profile.id] = updatedProfile
                    if (index < 0 || (noTraffic && !contentChanged)) return@post

                    val newHasMiddleRow = hasMiddleRow(updatedProfile)
                    val holder = layoutManager.findViewByPosition(index)
                        ?.let { configurationListView.getChildViewHolder(it) } as? ConfigurationHolder
                    val previous = holder?.lastSelfHasMiddleRow
                    if (noTraffic && !renamed) {
                        notifyItemChanged(index, profileStatePayload)
                    } else {
                        notifyItemChanged(index)
                        if (previous != null && previous != newHasMiddleRow) {
                            refreshSameRowNeighbours(index)
                        }
                    }
                }
            }

            override suspend fun onUpdated(data: List<TrafficData>) {
                try {
                    onMainDispatcher {
                        for (update in data) {
                            val cached = configurationList[update.id] ?: continue
                            if (cached.tx == update.tx && cached.rx == update.rx) continue

                            cached.tx = update.tx
                            cached.rx = update.rx
                            if (configurationListView.scrollState != RecyclerView.SCROLL_STATE_IDLE) {
                                pendingTrafficUpdates.add(update.id)
                            } else {
                                updateVisibleTraffic(update.id)
                            }
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }

            override suspend fun onRemoved(groupId: Long, profileId: Long) {
                chainReverseDeps[profileId]?.takeIf { it.isNotEmpty() }?.let { deps ->
                    refreshChainSnapshotsAsync(deps.toSet())
                }
                if (groupId != proxyGroup.id && !isAllGroupsTab) return
                configurationListView.post {
                    allConfigurationIdList.remove(profileId)
                    configurationList.remove(profileId)?.let { nameIndex.remove(it.displayName()) }
                    val index = configurationIdList.indexOf(profileId)
                    if (index < 0) return@post
                    configurationIdList.removeAt(index)
                    updateEmptySearchState()
                    chainSnapshotCache.remove(profileId)
                    if (chainDepsByChainId.remove(profileId) != null) {
                        rebuildChainReverseDeps()
                    }
                    notifyItemRemoved(index)
                    refreshFromPosition(index - 1)
                    updateSubscriptionInfoCard()
                }
            }

            override suspend fun groupAdd(group: ProxyGroup) = Unit
            override suspend fun groupRemoved(groupId: Long) = Unit

            @Volatile
            var hiddenProfileCount = 0
            var hasLoadedOnce: Boolean = false
            @Volatile
            var hasTriggeredLoad: Boolean = false
            private val reloadGeneration = AtomicLong(0L)

            override suspend fun groupUpdated(group: ProxyGroup) {
                if (isAllGroupsTab) {
                    reloadProfiles()
                    return
                }
                if (group.id != proxyGroup.id) return
                proxyGroup = group
                onMainDispatcher { checkOrderMenu() }
                reloadProfiles()
            }

            override suspend fun groupUpdated(groupId: Long) {
                if (isAllGroupsTab) {
                    if (!GroupUpdater.updating.contains(groupId)) {
                        reloadProfiles()
                    }
                    return
                }
                if (groupId != proxyGroup.id) {
                    if (!GroupUpdater.updating.contains(groupId) && chainSnapshotCache.isNotEmpty()) {
                        refreshChainSnapshotsAsync(chainSnapshotCache.keys.toSet())
                    }
                    return
                }
                if (GroupUpdater.updating.contains(groupId) && hasLoadedOnce) {
                    onMainDispatcher {
                        if (isAdded && view != null) {
                            updateSubscriptionInfoCard()
                        }
                    }
                    return
                }
                proxyGroup = SagerDatabase.groupDao.getById(groupId) ?: return
                onMainDispatcher { checkOrderMenu() }
                reloadProfiles()
            }

            fun usesDelayOrder(): Boolean = !isReorderMode &&
                (if (isAllGroupsTab) cachedGroupOrder else proxyGroup.order) == GroupOrder.BY_DELAY

            suspend fun applyLiveOrder(results: Map<Long, Int>): Boolean {
                val before = configurationIdList.toList()
                if (before.size < 2 || results.isEmpty()) return true
                // Native probes can occupy the Default pool for the entire timeout.
                // Keep small lists immediate and queue larger lists away from the UI.
                val sorted = if (before.size <= 512) {
                    LiveLatencyOrder.sorted(before, results)
                } else {
                    withContext(Dispatchers.IO) { LiveLatencyOrder.sorted(before, results) }
                }
                val parent = parentFragment as? ConfigurationFragment ?: return true
                if (view == null || adapter !== this || parent.getCurrentGroupFragment() !== this@GroupFragment ||
                    !usesDelayOrder()) return true
                if (before != configurationIdList || !canReorderAfterTest()) return false
                val first = before.indices.firstOrNull { before[it] != sorted[it] } ?: return true
                val last = before.indices.last { before[it] != sorted[it] }
                val lm = layoutManager as? LinearLayoutManager
                val wasAtTop = lm != null && !configurationListView.canScrollVertically(-1)
                // Only replace the visible (possibly filtered) ID order. Keep the backing
                // search set and manual order intact. Include both cells of changed grid rows.
                configurationIdList = sorted.toMutableList()
                if (lm != null && lm !is FixedGridLayoutManager && before.size <= 512) {
                    val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                        override fun getOldListSize(): Int = before.size
                        override fun getNewListSize(): Int = sorted.size
                        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                            before[oldItemPosition] == sorted[newItemPosition]
                        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean = true
                    }, true)
                    diff.dispatchUpdatesTo(this)
                    if (wasAtTop) {
                        lm.scrollToPositionWithOffset(0, 0)
                    }
                } else {
                    val span = (layoutManager as? FixedGridLayoutManager)?.spanCount ?: 1
                    val start = first - first % span
                    val end = minOf(itemCount, (last / span + 1) * span)
                    notifyItemRangeChanged(start, end - start)
                }
                return true
            }

            fun reloadProfiles(
                afterLatencyTest: Boolean = false,
                sortOnceByDelay: Boolean = false,
                resetPosition: Boolean = false,
            ) {
                if (!::proxyGroup.isInitialized) return
                hasTriggeredLoad = true
                val generation = reloadGeneration.incrementAndGet()
                val isAll = isAllGroupsTab
                val groupSnapshot = proxyGroup
                val pf = parentFragment as? ConfigurationFragment
                val excludeSet = pf?.excludedIds?.takeIf { it.isNotEmpty() }?.toSet()
                val isMultiSelect = pf?.multiSelect == true
                val firstMultiSelected = if (isMultiSelect) pf?.multiSelectedIds?.firstOrNull() else null
                val selectedItemId = selectedItem?.id
                val shouldScrollToSelected = selected
                val revealHidden = pf?.showHiddenProfiles == true
                val initialHome = !select && !hasLoadedOnce
                val previousOrder = if (initialHome) (activity as? MainActivity)?.lastHomeOrder else null

                pageScope.launch(Dispatchers.Default) loadProfiles@{
                    var newProfiles = if (isAll) {
                        // All-groups tab: fetch every profile from non-disabled groups
                        ProfileManager.getEnabledProfiles()
                    } else {
                        if (!groupSnapshot.ungrouped && DataStore.isGroupDisabled(groupSnapshot.id)) {
                            emptyList()
                        } else {
                            SagerDatabase.proxyDao.getByGroup(groupSnapshot.id)
                        }
                    }
                    if (!isActive || generation != reloadGeneration.get()) return@loadProfiles

                    val excludeSet = pf?.excludedIds?.takeIf { it.isNotEmpty() }?.toSet()
                    val excludeBalancers = pf?.excludeBalancers == true
                    if (excludeSet != null || excludeBalancers) {
                        newProfiles = newProfiles.filter { entity ->
                            (excludeSet == null || entity.id !in excludeSet) &&
                                (!excludeBalancers || entity.type != ProxyEntity.TYPE_BALANCER)
                        }
                    }
                    val currentOrder = if (isAll) DataStore.allGroupsOrder else groupSnapshot.order
                    cachedGroupOrder = currentOrder
                    when (if (sortOnceByDelay) GroupOrder.BY_DELAY else currentOrder) {
                        GroupOrder.ORIGIN -> {
                            newProfiles = if (isAll) {
                                newProfiles.sortedBy { it.id }
                            } else {
                                newProfiles.sortedBy { it.userOrder }
                            }
                        }

                        GroupOrder.BY_NAME -> {
                            newProfiles = newProfiles.sortedBy { it.displayName() }
                        }

                        GroupOrder.BY_DELAY -> {
                            newProfiles = newProfiles.sortedWith(
                                compareBy(
                                    { if (it.supportsManualTest && it.status == 1 && it.ping > 0) 0 else 1 },
                                    { if (it.supportsManualTest && it.status == 1 && it.ping > 0) it.ping else Int.MAX_VALUE },
                                    { it.displayName() }
                                )
                            )
                        }
                    }

                    val totalBeforeHiding = newProfiles.size
                    if (!select && !revealHidden) {
                        val automatic = DataStore.hideUnavailableProfiles
                        val manual = if (automatic) emptySet() else DataStore.manuallyHiddenIds()
                        newProfiles = newProfiles.filterNot {
                            it.supportsManualTest && (it.status == 2 || it.status == 3) && (automatic || it.id in manual)
                        }
                    }
                    val hiddenCount = totalBeforeHiding - newProfiles.size

                    if (!isActive || generation != reloadGeneration.get()) return@loadProfiles

                    // associateBy keeps the same first-occurrence ID order as distinct().
                    val newProfileMap = newProfiles.associateBy { it.id }
                    // Index this page on the existing background loader, never during layout or scrolling.
                    val nextNames = ProfileNameFitter.Index()
                    for (entity in newProfileMap.values) nextNames.add(entity.displayName())
                    val newProfileIds = previousOrder?.matchingIds(groupSnapshot.id, newProfiles.size) {
                        newProfiles[it].id
                    } ?: newProfileMap.keys.toList()
                    // Hand off a new, private map only on initial home load.
                    val initialMap = if (initialHome) HashMap(newProfileMap) else null

                    val chainProfiles = newProfiles.filter { it.type == ProxyEntity.TYPE_CHAIN }
                    val groupNamesForChains = if (chainProfiles.isEmpty()) {
                        emptyMap()
                    } else {
                        pf?.groupNameMap?.takeIf { it.isNotEmpty() }?.let(::HashMap)
                            ?: runCatching {
                                SagerDatabase.groupDao.allGroups().associate { it.id to it.displayName() }
                            }.getOrDefault(emptyMap())
                    }
                    val (newChainSnapshots, newChainDepsByChain) = buildChainSnapshotsOffMain(
                        chainProfiles,
                        groupNamesForChains,
                    )

                    if (!isActive || generation != reloadGeneration.get()) return@loadProfiles

                    var selectedProfileIndex = -1
                    if (shouldScrollToSelected && !sortOnceByDelay) {
                        if (isMultiSelect) {
                            if (firstMultiSelected != null) {
                                selectedProfileIndex = newProfileIds.indexOf(firstMultiSelected)
                            }
                        } else {
                            val selectedProxy = selectedItemId ?: DataStore.selectedProxy
                            selectedProfileIndex = newProfileIds.indexOf(selectedProxy)
                        }
                    }

                    onMainDispatcher {
                        if (generation != reloadGeneration.get() || !isAdded || view == null || !::configurationListView.isInitialized) {
                            return@onMainDispatcher
                        }
                        fun applyProfiles() {
                            if (isReorderMode) {
                                reloadAfterReorder = true
                                return
                            }
                            val anchor = when {
                                select || afterLatencyTest || sortOnceByDelay || resetPosition ||
                                    pf?.isSearchActive == true || !pf?.currentSearchQuery.isNullOrBlank() -> null
                                hasLoadedOnce -> visibleAnchor()
                                else -> homeState.anchor
                            }
                            hiddenProfileCount = hiddenCount
                            nameIndex = nextNames
                            if (initialMap != null && !hasLoadedOnce) {
                                configurationList = initialMap
                            } else {
                                configurationList.clear()
                                configurationList.putAll(newProfileMap)
                            }
                            hasLoadedOnce = true
                            chainSnapshotCache.clear()
                            chainSnapshotCache.putAll(newChainSnapshots)
                            chainDepsByChainId.clear()
                            chainDepsByChainId.putAll(newChainDepsByChain)
                            rebuildChainReverseDeps()
                            allConfigurationIdList.clear()
                            allConfigurationIdList.addAll(newProfileIds)

                            val pfRef = parentFragment as? ConfigurationFragment
                            filter(pfRef?.currentSearchQuery.orEmpty())

                            val pendingId = pendingLocateProfileId
                            if (pendingId != null && pendingId > 0L) {
                                val pendingIndex = configurationIdList.indexOf(pendingId)
                                if (pendingIndex != -1) {
                                    pendingLocateProfileId = null
                                    scrollToAndHighlight(pendingIndex, true)
                                } else if (selectedProfileIndex != -1 && selectedProfileIndex < configurationIdList.size) {
                                    configurationListView.scrollTo(selectedProfileIndex, true)
                                } else if (configurationIdList.isNotEmpty()) {
                                    configurationListView.scrollTo(0, true)
                                }
                            } else if (!afterLatencyTest && !restoreAnchor(anchor) && configurationIdList.isNotEmpty()) {
                                // If the remembered node disappeared, fall back to the selection or the top.
                                val fallback = selectedProfileIndex.takeIf { it in configurationIdList.indices } ?: 0
                                configurationListView.scrollTo(fallback, true)
                            }
                            if (!select && pfRef?.getCurrentGroupFragment() === this@GroupFragment) {
                                (activity as? MainActivity)?.lastHomeOrder =
                                    HomeProfileOrder.remember(groupSnapshot.id, newProfileIds)
                            }
                            pfRef?.onGroupListReady(this@GroupFragment)
                            updateSubscriptionInfoCard()
                        }
                        val applyResult = object : Runnable {
                            override fun run() {
                                if (generation != reloadGeneration.get() || !isAdded || view == null ||
                                    adapter !== this@ConfigurationAdapter) return
                                if (afterLatencyTest && !canReorderAfterTest()) {
                                    configurationListView.postDelayed(this, 150)
                                    return
                                }
                                applyProfiles()
                            }
                        }
                        if (configurationListView.isComputingLayout) {
                            configurationListView.post(applyResult)
                        } else {
                            applyResult.run()
                        }
                    }
                }
            }

        }

        val reloadAccess = Mutex()

        inner class ConfigurationHolder(val view: View) : RecyclerView.ViewHolder(view),
            PopupMenu.OnMenuItemClickListener {

            lateinit var entity: ProxyEntity

            var lastSelfHasMiddleRow: Boolean? = null
            var lastBoundTx = Long.MIN_VALUE
            var lastBoundRx = Long.MIN_VALUE
            private fun showNodeCascadingMenu(anchor: View, proxyEntity: ProxyEntity) {
                if (select) return
                activeNodePopupMenu?.dismiss()
                val ctx = requireContext()
                var effectiveAnchor = anchor
                var gravity = Gravity.END
                if (anchor === itemView) {
                    val loc = IntArray(2)
                    anchor.getLocationOnScreen(loc)
                    val screenH = anchor.resources.displayMetrics.heightPixels
                    if (loc[1] + anchor.height + dp2px(260) > screenH - dp2px(96)) {
                        effectiveAnchor = itemView.findViewById<View>(R.id.container) ?: anchor
                        gravity = Gravity.END or Gravity.TOP
                    }
                }
                val popup = PopupMenu(ctx, effectiveAnchor, gravity)
                activeNodePopupMenu = popup
                popup.menuInflater.inflate(R.menu.profile_share_menu, popup.menu)
                if (!proxyEntity.supportsManualTest) {
                    popup.menu.findItem(R.id.action_urltest)?.isVisible = false
                    popup.menu.findItem(R.id.action_test_profile_speed)?.isVisible = false
                }
                if (!proxyEntity.canShowNodeJson()) {
                    popup.menu.findItem(R.id.action_group_configuration)?.subMenu?.removeItem(R.id.action_node_json)
                }
                MenuCompat.setGroupDividerEnabled(popup.menu, true)
                for (i in 0 until popup.menu.size()) {
                    popup.menu.getItem(i).icon = null
                }

                val hasStd = proxyEntity.haveStandardLink()
                val hasLink = proxyEntity.haveLink()

                if (proxyEntity.type != ProxyEntity.TYPE_CHAIN) {
                    popup.menu.removeItem(R.id.action_view_chain)
                }

                if (!hasStd) {
                    popup.menu.findItem(R.id.action_group_qr)?.subMenu?.removeItem(R.id.action_standard_qr)
                    popup.menu.findItem(R.id.action_group_clipboard)?.subMenu?.removeItem(
                        R.id.action_standard_clipboard
                    )
                }

                if (!hasLink) {
                    popup.menu.removeItem(R.id.action_group_qr)
                    popup.menu.removeItem(R.id.action_group_clipboard)
                }

                if (select) {
                    popup.menu.removeItem(R.id.action_delete)
                } else {
                    val isDark = Theme.isBlackTheme(ctx) || Theme.usingNightMode(ctx)
                    styleDangerMenuItem(popup.menu, R.id.action_delete, isDark)
                }

                val topologyProfileId = proxyEntity.id
                var menuDismissed = false
                var openTopology = false
                fun showTopologyAfterMenu() {
                    if (!menuDismissed || !openTopology) return
                    openTopology = false
                    val host = activity as? MainActivity ?: return
                    // Wait until both menu implementations release their popup window.
                    host.window.decorView.post {
                        if (isAdded && activity === host) {
                            NodeTopologyPopup.show(host, topologyProfileId)
                        }
                    }
                }

                val itemListener = PopupMenu.OnMenuItemClickListener { item ->
                    if (item.itemId == R.id.action_node_topology) {
                        openTopology = true
                        showTopologyAfterMenu()
                        true
                    } else {
                        onMenuItemClick(item)
                    }
                }
                popup.setOnMenuItemClickListener(itemListener)
                moe.matsuri.nb4a.ui.MenuScrimHelper.showPopupMenuWithScrim(
                    popup = popup,
                    activity = activity,
                    anchor = effectiveAnchor,
                    gravity = gravity,
                    onItemSelected = itemListener,
                ) {
                    if (activeNodePopupMenu === popup) {
                        activeNodePopupMenu = null
                    }
                    menuDismissed = true
                    showTopologyAfterMenu()
                }
            }

            val profileName: ProfileNameView = view.findViewById(R.id.profile_name)
            val profileBottomRow: LinearLayout? = view.findViewById(R.id.profile_bottom_row)
            val profileType: TextView = view.findViewById(R.id.profile_type)
            val profileAddress: TextView = view.findViewById(R.id.profile_address)
            val profileStatus: TextView = view.findViewById(R.id.profile_status)

            val trafficText: TextView = view.findViewById(R.id.traffic_text)
            private val card = view as MaterialCardView
            private val selectedIndicator: View = view.findViewById(R.id.selected_indicator)
            private val selectCheckIcon: ImageView? = view.findViewById(R.id.select_check_icon)
            val editButton: ImageView = view.findViewById(R.id.edit)
            val doubleColumnMenuButton: ImageView = view.findViewById(R.id.double_column_menu)
            val dragHandle: ImageView = view.findViewById(R.id.drag_handle)
            val shareLayout: LinearLayout = view.findViewById(R.id.share)
            val shareLayer: LinearLayout = view.findViewById(R.id.share_layer)
            val shareButton: ImageView = view.findViewById(R.id.shareIcon)
            val removeButton: ImageView = view.findViewById(R.id.remove)

            private val defaultNameColors = profileName.textColors
            private val baseNameTextSizePx = profileName.textSize
            private val baseTypeTextSizePx = profileType.textSize
            private val baseAddressTextSizePx = profileAddress.textSize
            private val baseStatusTextSizePx = profileStatus.textSize
            private val baseTrafficTextSizePx = trafficText.textSize

            private val typeChipBg = GradientDrawable()
            private var lastTypeChipColor = Int.MIN_VALUE
            private var lastTypeChipRadius = -1f
            private val detailLineHeight: Int
            private var lastBottomHPad = -1
            private var lastTypeHPad = -1
            private var lastTypeVPad = -1
            private var lastStatusMarginStart = -1
            private var lastAppliedSelected: Boolean? = null
            private var lastAppliedStyle: Int = -1
            private var lastAppliedShowCheck: Boolean? = null
            private var lastAppliedSnapshot: ProfileRenderSnapshot? = null

            private fun currentRenderSnapshot(): ProfileRenderSnapshot {
                return renderSnapshot ?: refreshRenderSnapshot(view.context)!!
            }

            private val middleRow = view.findViewById<LinearLayout>(R.id.profile_middle_row)

            private val rateText: TextView? = view.findViewById(R.id.profile_rate)
            private var measuredCardWidth = 0

            private fun sizeResultFields(contentWidth: Int) {
                if (contentWidth <= 0 || measuredCardWidth == contentWidth) return
                measuredCardWidth = contentWidth
                // A long error or a live transfer must never displace the node name.
                val snap = currentRenderSnapshot()
                val grid = snap.groupLayoutMode == 1
                profileStatus.maxWidth = when {
                    snap.compactProfileRows -> contentWidth / 2
                    grid -> contentWidth * 2 / 5
                    else -> contentWidth / 4
                }
                val nameSize = baseNameTextSizePx * snap.profileCardFactor
                val narrow = grid && contentWidth < dp2px(165)
                profileName.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (narrow) minOf(nameSize, dp2px(11).toFloat()) else nameSize)
                rateText?.maxWidth = if (grid) contentWidth * 3 / 5 else contentWidth * 2 / 5
            }

            private fun configureDetailRows(snap: ProfileRenderSnapshot, hasAddress: Boolean) {
                val grid = snap.groupLayoutMode == 1
                val detailed = snap.profileViewMode == 0
                val title = profileName.parent as LinearLayout
                val bottom = profileBottomRow ?: return
                val rate = rateText ?: return
                // The latency view is always the last child of the title. Only the
                // two secondary fields change rows on a column switch.
                if (grid != (rate.parent === bottom)) {
                    (rate.parent as LinearLayout).removeView(rate)
                    (trafficText.parent as LinearLayout).removeView(trafficText)
                    if (grid) {
                        bottom.addView(rate)
                        middleRow.addView(trafficText)
                    } else {
                        title.addView(rate, title.indexOfChild(profileStatus))
                        bottom.addView(trafficText, LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f,
                        ).apply { marginStart = snap.dp4 })
                    }
                    measuredCardWidth = 0
                }
                val pad = if (grid) snap.dp10 else snap.dp12
                title.updatePaddingRelative(start = pad, end = pad)
                middleRow.updatePaddingRelative(start = pad, end = pad)
                val width = configurationListView.width.takeIf { it > 0 } ?: view.resources.displayMetrics.widthPixels
                sizeResultFields(width / (if (grid) 2 else 1) - 2 * pad)
                val stack = grid && detailed && snap.showProfileTraffic && (hasAddress || alwaysShowAddress || isAllGroupsTab)
                middleRow.orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                val middleHeight = if (stack) detailLineHeight * 2 else detailLineHeight
                if (middleRow.minimumHeight != middleHeight) middleRow.minimumHeight = middleHeight
                val addressParams = profileAddress.layoutParams as LinearLayout.LayoutParams
                val addressWidth = if (stack) ViewGroup.LayoutParams.MATCH_PARENT else 0
                if (addressParams.width != addressWidth) {
                    addressParams.width = addressWidth
                    addressParams.weight = if (stack) 0f else 1f
                    profileAddress.layoutParams = addressParams
                }
                if (grid) {
                    val params = trafficText.layoutParams as LinearLayout.LayoutParams
                    if (params.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                        params.width = ViewGroup.LayoutParams.MATCH_PARENT
                        params.weight = 0f
                        params.marginStart = 0
                        trafficText.layoutParams = params
                    }
                }
            }

            private fun fitResult(field: TextView, minimumDp: Int) {
                val maximum = field.textSize.toInt().coerceAtLeast(2)
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    field, dp2px(minimumDp).coerceIn(1, maximum - 1), maximum, 1, TypedValue.COMPLEX_UNIT_PX,
                )
            }

            private fun applyCardScale() {
                val factor = currentRenderSnapshot().profileCardFactor
                profileName.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseNameTextSizePx * factor)
                profileType.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseTypeTextSizePx * factor)
                profileAddress.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseAddressTextSizePx * factor)
                profileStatus.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseStatusTextSizePx * factor)
                trafficText.setTextSize(TypedValue.COMPLEX_UNIT_PX, baseTrafficTextSizePx * factor)
                doubleColumnMenuButton.scaleX = factor
                doubleColumnMenuButton.scaleY = factor
                dragHandle.scaleX = factor
                dragHandle.scaleY = factor
                editButton.scaleX = factor
                editButton.scaleY = factor
                shareButton.scaleX = factor
                shareButton.scaleY = factor
                removeButton.scaleX = factor
                removeButton.scaleY = factor
                val snap = currentRenderSnapshot()
                val hPad = (snap.dp8 * factor).toInt().coerceAtLeast(snap.dp4)
                val vPad = (snap.dp2 * factor).toInt().coerceAtLeast(snap.dp1)
                lastTypeHPad = hPad
                lastTypeVPad = vPad
                profileType.setPadding(hPad, vPad, hPad, vPad)
            }

            init {
                applyCardScale()
                // Include space for CJK and flags in the line itself instead of padding between rows.
                detailLineHeight = maxOf(profileName.lineHeight, (profileName.textSize * 1.5f).toInt())
                if (!currentRenderSnapshot().compactProfileRows) {
                    profileName.maxLines = 1
                    profileName.minHeight = detailLineHeight
                    profileName.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    profileName.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    profileAddress.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    profileAddress.minHeight = detailLineHeight
                    (profileName.parent as View).updatePaddingRelative(bottom = 0)
                    profileBottomRow?.let { it.minimumHeight = detailLineHeight + it.paddingBottom }
                    middleRow.apply {
                        isBaselineAligned = false
                        gravity = Gravity.TOP or Gravity.START
                        updatePaddingRelative(bottom = 0)
                    }
                    trafficText.gravity = Gravity.CENTER_VERTICAL or Gravity.END
                    trafficText.maxLines = 1
                    trafficText.minHeight = detailLineHeight
                    trafficText.textDirection = View.TEXT_DIRECTION_LTR
                    fitResult(trafficText, 8)
                    fitResult(profileStatus, 10)
                    profileType.setHorizontallyScrolling(false)
                    fitResult(profileType, 8)
                    rateText?.let {
                        it.setTextSize(TypedValue.COMPLEX_UNIT_PX, it.textSize * currentRenderSnapshot().profileCardFactor)
                        fitResult(it, 8)
                    }
                } else {
                    profileStatus.setHorizontallyScrolling(false)
                    profileStatus.maxLines = 1
                    fitResult(profileStatus, 9)
                }
                io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
                    card.attachSmoothPress(isCompactButton = false)
                    editButton.attachSmoothPress(isCompactButton = true)
                    removeButton.attachSmoothPress(isCompactButton = true)
                    doubleColumnMenuButton.attachSmoothPress(isCompactButton = true)
                }
                dragHandle.setOnTouchListener { v, event ->
                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                        if (DataStore.hapticFeedback) v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        itemTouchHelper.startDrag(this)
                    }
                    false
                }
                view.setOnClickListener {
                    if (adapter?.isReorderMode == true) return@setOnClickListener
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val proxyEntity = entity
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        pf.toggleMultiSelected(proxyEntity.id)
                        return@setOnClickListener
                    }
                    if (select) {
                        if (pf?.multiSelect == true) {
                            pf.toggleMultiSelected(proxyEntity.id)
                        } else {
                            (requireActivity() as SelectCallback).returnProfile(proxyEntity.id)
                        }
                    } else {
                        selectProfile(proxyEntity)
                    }
                }
                profileStatus.setOnClickListener {
                    val proxyEntity = entity
                    if (proxyEntity.supportsManualTest && proxyEntity.status == 3) {
                        val error = proxyEntity.error ?: "<?>"
                        val hint = proxyEntity.vmessBean?.encryptionHint(error)
                        alert(if (hint == null) error else "${getString(hint.message)}\n\n$error").tryToShow()
                    }
                }
                profileStatus.isFocusable = false
                editButton.setOnClickListener {
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        pf.toggleMultiSelected(entity.id)
                        return@setOnClickListener
                    }
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    showNodeCascadingMenu(it, entity)
                }
                removeButton.setOnClickListener {
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        pf.toggleMultiSelected(entity.id)
                        return@setOnClickListener
                    }
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    removeProfile(entity)
                }
                doubleColumnMenuButton.setOnClickListener {
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        pf.toggleMultiSelected(entity.id)
                        return@setOnClickListener
                    }
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    showNodeCascadingMenu(it, entity)
                }
                shareLayout.setOnClickListener {
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        pf.toggleMultiSelected(entity.id)
                        return@setOnClickListener
                    }
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    val proxyEntity = entity
                    if (!select && proxyEntity.type != ProxyEntity.TYPE_CHAIN && proxyEntity.type != ProxyEntity.TYPE_BALANCER) {
                        showNodeCascadingMenu(it, proxyEntity)
                    }
                }
                view.isLongClickable = true
                view.setOnLongClickListener {
                    if (adapter?.isReorderMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        itemTouchHelper.startDrag(this)
                        return@setOnLongClickListener true
                    }
                    val pf = parentFragment as? ConfigurationFragment
                    if (pf?.isBatchMode == true) {
                        if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        pf.toggleMultiSelected(entity.id)
                        return@setOnLongClickListener true
                    }
                    if (DataStore.hapticFeedback) it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    val proxyEntity = entity
                    if (!select) {
                        showNodeCascadingMenu(it, proxyEntity)
                        true
                    } else {
                        false
                    }
                }
            }



            private fun selectProfile(proxyEntity: ProxyEntity) {
                val fragment = parentFragment as? ConfigurationFragment ?: return
                if (proxyEntity.vmessBean?.encryptionHint(null) == EncryptionHint.VLESS_ENCRYPTION) {
                    fragment.safeSnackbar(R.string.vless_encryption_unsupported)
                }
                fragment.selectNode(proxyEntity.id, true)
            }

            private fun removeProfile(proxyEntity: ProxyEntity) {
                if (select) return
                val pf = parentFragment as? ConfigurationFragment
                val isSelected = pf?.isSelectedProfile(proxyEntity.id) == true
                val isConnected = DataStore.serviceState.started && (proxyEntity.id == DataStore.currentProfile || (isSelected && pf?.isCurrentProfile(proxyEntity.id) == true))
                if (isConnected) {
                    alert(getString(R.string.cannot_delete_active_profile)).tryToShow()
                    return
                }
                val currentAdapter = adapter ?: return
                val index = currentAdapter.configurationIdList.indexOf(proxyEntity.id)
                if (index < 0) return
                val removeAction = {
                    currentAdapter.remove(index)
                    undoManager.remove(index to proxyEntity)
                }
                if (DataStore.confirmProfileDelete) {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.delete)
                        .setMessage(R.string.delete_confirm_prompt)
                        .setPositiveButton(R.string.yes) { _, _ -> removeAction() }
                        .setNegativeButton(R.string.no, null)
                        .let { builder ->
                            io.nekohasekai.sagernet.ui.motion.SmoothMotion.run { builder.showSmooth() }
                        }
                } else {
                    removeAction()
                }
            }

            private fun showDoubleColumnMenu(anchor: View, proxyEntity: ProxyEntity) {
                val popup = PopupMenu(requireContext(), anchor)
                popup.menuInflater.inflate(R.menu.double_column_item_menu, popup.menu)
                if (select) popup.menu.removeItem(R.id.action_delete)
                val listener = PopupMenu.OnMenuItemClickListener { menuItem ->
                    when (menuItem.itemId) {
                        R.id.action_edit -> {
                            anchor.context.startActivity(
                                proxyEntity.settingIntent(
                                    anchor.context, proxyGroup.type == GroupType.SUBSCRIPTION
                                )
                            )
                            true
                        }
                        R.id.action_share -> {
                            showNodeCascadingMenu(anchor, proxyEntity)
                            true
                        }
                        R.id.action_delete -> {
                            removeProfile(proxyEntity)
                            true
                        }
                        else -> false
                    }
                }
                popup.setOnMenuItemClickListener(listener)
                moe.matsuri.nb4a.ui.MenuScrimHelper.showPopupMenuWithScrim(
                    popup = popup,
                    activity = activity,
                    anchor = anchor,
                    gravity = Gravity.END,
                    onItemSelected = listener,
                )
            }

            private fun applySelected(selected: Boolean) {
                val snap = currentRenderSnapshot()
                val snapshotChanged = lastAppliedSnapshot !== snap
                val pf = parentFragment as? ConfigurationFragment
                val showCheck = pf != null && (pf.multiSelect || pf.isBatchMode)

                if (snapshotChanged || lastAppliedSelected != selected || lastAppliedStyle != snap.profileCardStyle) {
                    val mark = ProfileCardMark.resolve(selected, snap.profileCardStyle)
                    if (snapshotChanged) {
                        if (snap.glass) profileName.setTextColor(WallpaperInk.primary(snap.glassDark))
                        else if (lastAppliedSnapshot?.glass == true) profileName.setTextColor(defaultNameColors)
                        trafficText.setTextColor(snap.secondaryTextColor)
                        rateText?.setTextColor(snap.secondaryTextColor)
                        selectedIndicator.backgroundTintList =
                            if (snap.glass) ColorStateList.valueOf(snap.glassAccent) else null
                    }
                    selectedIndicator.isVisible = mark == ProfileCardMark.SIDE_BAR
                    if (snapshotChanged || snap.glass) {
                        card.applyWallpaperGlass(
                            snap.surfaceColor,
                            snap.glass,
                            mark.glassStroke(snap.glassAccent),
                            bakedFrost = snap.hasBakedFrost,
                        )
                    }
                    if (!snap.glass && snap.profileCardStyle == 1) {
                        card.cardElevation = 0f
                        if (mark == ProfileCardMark.OUTLINE) {
                            card.strokeWidth = snap.selectedStrokeWidthPx
                            card.strokeColor = snap.primaryColor
                        } else {
                            card.strokeWidth = snap.unselectedStrokeWidthPx
                            card.strokeColor = snap.softStrokeColor
                        }
                    } else if (!snap.glass) {
                        card.strokeWidth = 0
                        card.cardElevation = snap.classicElevationPx
                    }
                }

                selectCheckIcon?.let { icon ->
                    if (snapshotChanged || lastAppliedShowCheck != showCheck || (showCheck && lastAppliedSelected != selected)) {
                        icon.isVisible = showCheck
                        if (showCheck) {
                            if (selected) {
                                icon.background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(snap.primaryColor)
                                }
                                icon.setImageResource(R.drawable.ic_baseline_check_24)
                                icon.setColorFilter(Color.WHITE)
                                icon.setPadding(snap.checkPadPx, snap.checkPadPx, snap.checkPadPx, snap.checkPadPx)
                            } else {
                                icon.background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(Color.TRANSPARENT)
                                    setStroke(
                                        snap.checkStrokePx,
                                        ColorUtils.setAlphaComponent(snap.secondaryTextColor, 115),
                                    )
                                }
                                icon.setImageDrawable(null)
                                icon.setPadding(0, 0, 0, 0)
                            }
                        }
                    }
                }

                lastAppliedSnapshot = snap
                lastAppliedSelected = selected
                lastAppliedStyle = snap.profileCardStyle
                lastAppliedShowCheck = showCheck
            }

            private fun speedTestResultText(profile: ProxyEntity): String? {
                if (!profile.supportsManualTest) return null
                val live = adapter?.liveSpeedTests?.get(profile.id)
                if (live != null && !live.done) {
                    return when (live.stage) {
                        SpeedTestQueueRunner.STAGE_DOWNLOAD -> ProfileCardMetrics.rates(0L, live.downloadBitsPerSecond)
                        SpeedTestQueueRunner.STAGE_UPLOAD -> ProfileCardMetrics.rates(live.uploadBitsPerSecond, 0L)
                        else -> null
                    }
                }
                if (profile.speedTestDownloadBitsPerSecond <= 0L && profile.speedTestUploadBitsPerSecond <= 0L) return null
                val rates = SpeedTestOutcome(
                    mode = profile.speedTestMode,
                    downloadBitsPerSecond = profile.speedTestDownloadBitsPerSecond,
                    uploadBitsPerSecond = profile.speedTestUploadBitsPerSecond,
                ).rates()
                return ProfileCardMetrics.rates(
                    rates.firstOrNull { it.direction == SpeedTestDirection.UPLOAD }?.bitsPerSecond ?: 0L,
                    rates.firstOrNull { it.direction == SpeedTestDirection.DOWNLOAD }?.bitsPerSecond ?: 0L,
                )
            }

            private fun showTraffic(profile: ProxyEntity, detailed: Boolean) {
                val traffic = if (detailed) ProfileCardMetrics.traffic(profile.tx, profile.rx) {
                    Formatter.formatFileSize(view.context, it)
                } else null
                trafficText.isVisible = traffic != null
                if (trafficText.text.toString() != traffic.orEmpty()) trafficText.text = traffic
            }

            private fun bindTestResult(
                proxyEntity: ProxyEntity,
                speedTestText: String?,
                snap: ProfileRenderSnapshot = currentRenderSnapshot(),
            ) {
                val isCompact = snap.compactProfileRows || snap.profileViewMode == 1
                val secondary = snap.secondaryTextColor
                val autoEof = proxyEntity.status == 3 &&
                    proxyEntity.vmessBean?.encryptionHint(proxyEntity.error) == EncryptionHint.VMESS_AUTO_EOF
                val liveStrategyDelay = (parentFragment as? ConfigurationFragment)?.liveStrategyDelayFor(proxyEntity.id)

                rateText?.apply {
                    text = speedTestText
                    isVisible = !speedTestText.isNullOrEmpty()
                }
                // A connected member has live telemetry. Never fall back to a saved group probe.
                if (!proxyEntity.supportsManualTest && liveStrategyDelay == null) {
                    profileStatus.text = ""
                    profileStatus.isVisible = false
                    return
                }
                val text = SpannableStringBuilder()
                fun appendPart(value: CharSequence?, color: Int) {
                    if (value.isNullOrEmpty()) return
                    if (text.isNotEmpty()) text.append(' ')
                    val start = text.length
                    text.append(value)
                    text.setSpan(ForegroundColorSpan(color), start, text.length, SPAN_EXCLUSIVE_EXCLUSIVE)
                }

                if (liveStrategyDelay != null) {
                    if (liveStrategyDelay < 0) {
                        appendPart(getString(R.string.unavailable), snap.redColor)
                    } else {
                        appendPart(
                            if (isCompact) "$liveStrategyDelay ms" else getString(R.string.strategy_latency_ms, liveStrategyDelay),
                            StrategySnapshot.resolveLatencyColor(view.context, liveStrategyDelay),
                        )
                    }
                } else when (proxyEntity.status) {
                    1 -> appendPart(
                        if (isCompact) "${proxyEntity.ping} ms" else getString(R.string.available, proxyEntity.ping),
                        when {
                            isCompact && proxyEntity.ping <= 0 -> secondary
                            proxyEntity.ping >= 300 -> snap.amberColor
                            else -> snap.greenColor
                        },
                    )

                    2 -> appendPart(
                        getString(R.string.unavailable),
                        snap.redColor,
                    )

                    3 -> {
                        val error = proxyEntity.error ?: "<?>"
                        val friendly = when {
                            autoEof -> getString(R.string.vmess_auto_eof)
                            snap.compactProfileRows -> getString(R.string.unavailable)
                            else -> Protocols.genFriendlyMsg(error)
                        }
                        appendPart(
                            if (friendly.isNotBlank()) friendly else getString(R.string.unavailable),
                            snap.redColor,
                        )
                    }
                }
                profileStatus.text = text
                profileStatus.isVisible = text.isNotEmpty()
            }

            fun bind(proxyEntity: ProxyEntity) {
                val pf = parentFragment as? ConfigurationFragment ?: return
                val snap = currentRenderSnapshot()

                entity = proxyEntity
                val bean = proxyEntity.requireBean()

                val isCompactRow = snap.compactProfileRows
                val raw = bean.displayName()
                val hint = if (bean.name.isNullOrBlank()) -1 else adapter?.nameIndex?.hint(raw) ?: 0
                val groupLabel = if (isCompactRow && isAllGroupsTab) {
                    pf.groupNameMap[proxyEntity.groupId]?.takeIf { it.isNotBlank() }
                } else null
                profileName.bindName(raw, hint, groupLabel, snap.secondaryTextColor)
                if (isCompactRow) {
                    val width = configurationListView.width.takeIf { it > 0 } ?: view.resources.displayMetrics.widthPixels
                    sizeResultFields(width / (if (snap.groupLayoutMode == 1) 2 else 1))
                    val inset = if (snap.groupLayoutMode == 1) snap.dp8 else snap.dp12
                    profileName.updatePaddingRelative(start = inset, end = snap.dp2)
                    profileStatus.updatePaddingRelative(start = 0, end = inset)
                    profileName.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    profileType.isGone = true
                    profileAddress.isGone = true
                    trafficText.isGone = true
                    middleRow.isGone = true
                    lastSelfHasMiddleRow = false
                    editButton.isGone = true
                    shareLayout.isGone = true
                    removeButton.isGone = true
                    doubleColumnMenuButton.isGone = true
                    dragHandle.isVisible = adapter?.isReorderMode == true

                    // The one-line option is explicitly name and latency only.
                    bindTestResult(proxyEntity, null, snap)

                    val selected = pf.isSelectedProfile(proxyEntity.id)
                    val started = selected && DataStore.serviceState.started && pf.isCurrentProfile(proxyEntity.id)
                    editButton.isEnabled = !started
                    removeButton.isEnabled = !started
                    applySelected(selected)

                    lastBoundTx = proxyEntity.tx
                    lastBoundRx = proxyEntity.rx
                    return
                }
                profileType.text = proxyEntity.typeLabel(view.context)
                val protocolColor = getCachedProtocolColor(view.context, proxyEntity.type)
                val chipRadius = snap.dp6.toFloat()
                if (lastTypeChipRadius != chipRadius) {
                    typeChipBg.cornerRadius = chipRadius
                    lastTypeChipRadius = chipRadius
                }
                val chipColor = if (snap.glass) {
                    val neutral = if (snap.glassDark) 0xFF0F1420.toInt() else Color.WHITE
                    ColorUtils.setAlphaComponent(ColorUtils.blendARGB(neutral, protocolColor, .12f), 104)
                } else ColorUtils.setAlphaComponent(protocolColor, 31)
                if (lastTypeChipColor != chipColor) {
                    typeChipBg.setColor(chipColor)
                    lastTypeChipColor = chipColor
                }
                if (profileType.background !== typeChipBg) {
                    profileType.background = typeChipBg
                }
                profileType.setTextColor(protocolColor)

                val isCompact = snap.profileViewMode == 1
                val isDoubleColumn = snap.groupLayoutMode == 1
                val cardFactor = snap.profileCardFactor
                val bottomHPad = if (isDoubleColumn) snap.dp10 else snap.dp12
                if (lastBottomHPad != bottomHPad) {
                    lastBottomHPad = bottomHPad
                    profileBottomRow?.setPadding(bottomHPad, 0, bottomHPad, snap.dp6)
                }
                val typeHPad = ((if (isDoubleColumn) snap.dp4 else snap.dp8) * cardFactor).toInt().coerceAtLeast(snap.dp4)
                val typeVPad = (snap.dp2 * cardFactor).toInt().coerceAtLeast(snap.dp1)
                if (lastTypeHPad != typeHPad || lastTypeVPad != typeVPad) {
                    lastTypeHPad = typeHPad
                    lastTypeVPad = typeVPad
                    profileType.setPadding(typeHPad, typeVPad, typeHPad, typeVPad)
                }
                val statusMarginStart = if (isDoubleColumn) snap.dp4 else snap.dp8
                if (lastStatusMarginStart != statusMarginStart) {
                    lastStatusMarginStart = statusMarginStart
                    (profileStatus.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        if (lp.marginStart != statusMarginStart) {
                            lp.marginStart = statusMarginStart
                            profileStatus.layoutParams = lp
                        }
                    }
                }

                val rx = proxyEntity.rx
                val tx = proxyEntity.tx
                val speedTestText = speedTestResultText(proxyEntity)
                showTraffic(proxyEntity, !isCompact && snap.showProfileTraffic)

                val address = adapter?.resolveProfileMiddleText(proxyEntity, bean) ?: ""
                profileAddress.text = address
                profileAddress.setTextColor(snap.secondaryTextColor)

                val hasAddress = address.isNotBlank()
                val hasDetails = hasAddress || (!isCompact && ((isDoubleColumn && snap.showProfileTraffic) || alwaysShowAddress || isAllGroupsTab))
                configureDetailRows(snap, hasAddress)
                middleRow.visibility = when {
                    hasDetails -> View.VISIBLE
                    adapter?.neighbourHasMiddleRow(bindingAdapterPosition) == true -> View.INVISIBLE
                    else -> View.GONE
                }
                lastSelfHasMiddleRow = hasDetails

                bindTestResult(proxyEntity, speedTestText, snap)

                editButton.isGone = true
                shareLayout.isGone = true
                removeButton.isGone = true
                doubleColumnMenuButton.isGone = true
                dragHandle.isVisible = adapter?.isReorderMode == true

                val selected = pf.isSelectedProfile(proxyEntity.id)
                val started =
                    selected && DataStore.serviceState.started && pf.isCurrentProfile(proxyEntity.id)
                editButton.isEnabled = !started
                removeButton.isEnabled = !started
                applySelected(selected)

                lastBoundTx = tx
                lastBoundRx = rx

            }

            fun bindProfileState(proxyEntity: ProxyEntity) {
                if (!::entity.isInitialized || entity.id != proxyEntity.id) {
                    bind(proxyEntity)
                    return
                }
                val pf = parentFragment as? ConfigurationFragment ?: return
                val selected = pf.isSelectedProfile(proxyEntity.id)
                val started = selected && DataStore.serviceState.started &&
                        pf.isCurrentProfile(proxyEntity.id)
                editButton.isEnabled = !started
                removeButton.isEnabled = !started
                applySelected(selected)

                if (proxyEntity.type == ProxyEntity.TYPE_BALANCER || proxyEntity.type == ProxyEntity.TYPE_CHAIN) {
                    val newAddress = adapter?.resolveProfileMiddleText(proxyEntity) ?: ""
                    if (profileAddress.text?.toString() != newAddress) {
                        if (profileAddress.text.isBlank() != newAddress.isBlank()) {
                            bind(proxyEntity)
                            return
                        }
                        profileAddress.text = newAddress
                    }
                    val snap = currentRenderSnapshot()
                    bindTestResult(proxyEntity, if (snap.compactProfileRows) null else speedTestResultText(proxyEntity), snap)
                }
            }

            fun bindTraffic(proxyEntity: ProxyEntity) {
                if (entity.id != proxyEntity.id) {
                    bind(proxyEntity)
                    return
                }

                if (proxyEntity.type == ProxyEntity.TYPE_BALANCER || proxyEntity.type == ProxyEntity.TYPE_CHAIN) {
                    val newAddress = adapter?.resolveProfileMiddleText(proxyEntity) ?: ""
                    if (profileAddress.text?.toString() != newAddress) {
                        if (profileAddress.text.isBlank() != newAddress.isBlank()) {
                            bind(proxyEntity)
                            return
                        }
                        profileAddress.text = newAddress
                    }
                }

                val snap = currentRenderSnapshot()
                showTraffic(proxyEntity, snap.showProfileTraffic && !snap.compactProfileRows && snap.profileViewMode == 0)
                lastBoundTx = proxyEntity.tx
                lastBoundRx = proxyEntity.rx
            }

            fun export(link: String) {
                val success = SagerNet.trySetPrimaryClip(link)
                safeSnackbar(if (success) R.string.action_export_msg else R.string.action_export_err)
            }

            fun openChainDetailSheet(proxyEntity: ProxyEntity, isConnected: Boolean) {
                val hostActivity = activity ?: return
                val canEdit = !isConnected && !select
                ChainDetailBottomSheet.show(
                    activity = hostActivity,
                    chainEntity = proxyEntity,
                    isConnected = isConnected,
                    onEditClick = if (canEdit) {
                        {
                            view.context.startActivity(
                                proxyEntity.settingIntent(
                                    view.context,
                                    proxyGroup.type == GroupType.SUBSCRIPTION,
                                )
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            override fun onMenuItemClick(item: MenuItem): Boolean {
                try {
                    when (item.itemId) {
                        R.id.action_test_profile_speed -> {
                            (parentFragment as? ConfigurationFragment)?.speedTestSingle(entity)
                        }
                        R.id.action_urltest -> {
                            (parentFragment as? ConfigurationFragment)?.urlTestSingle(entity)
                        }
                        R.id.action_view_chain -> {
                            val pf = parentFragment as? ConfigurationFragment
                            val isSelected = pf?.isSelectedProfile(entity.id) == true
                            val isConnected = DataStore.serviceState.started && (
                                entity.id == DataStore.currentProfile ||
                                (isSelected && pf?.isCurrentProfile(entity.id) == true)
                            )
                            openChainDetailSheet(entity, isConnected)
                        }
                        R.id.action_edit -> {
                            val pf = parentFragment as? ConfigurationFragment
                            val isSelected = pf?.isSelectedProfile(entity.id) == true
                            val isConnected = DataStore.serviceState.started && (entity.id == DataStore.currentProfile || (isSelected && pf?.isCurrentProfile(entity.id) == true))
                            if (isConnected) {
                                if (entity.type == ProxyEntity.TYPE_CHAIN) {
                                    val builder = MaterialAlertDialogBuilder(requireContext())
                                        .setTitle(R.string.error_title)
                                        .setMessage(R.string.cannot_edit_active_profile)
                                        .setPositiveButton(android.R.string.ok, null)
                                        .setNeutralButton(R.string.action_view_chain) { _, _ ->
                                            openChainDetailSheet(entity, isConnected = true)
                                        }
                                    io.nekohasekai.sagernet.ui.motion.SmoothMotion.run { builder.showSmooth() }
                                } else {
                                    alert(getString(R.string.cannot_edit_active_profile)).tryToShow()
                                }
                            } else {
                                view.context.startActivity(
                                    entity.settingIntent(
                                        view.context, proxyGroup.type == GroupType.SUBSCRIPTION
                                    )
                                )
                            }
                        }
                        R.id.action_delete -> {
                            removeProfile(entity)
                        }
                        R.id.action_standard_qr, R.id.action_universal_qr -> {
                            QRCodeDialog(
                                stdLink = if (entity.haveStandardLink()) entity.toStdLink() else null,
                                universalLink = if (entity.haveLink()) entity.requireBean().toUniversalLink() else null,
                                displayName = entity.displayName().orEmpty(),
                                displayType = entity.displayType(),
                                typeInt = entity.type,
                                initialIsSn = item.itemId == R.id.action_universal_qr
                            ).showAllowingStateLoss(parentFragmentManager)
                        }
                        R.id.action_standard_clipboard -> export(entity.toStdLink())
                        R.id.action_universal_clipboard -> export(
                            entity.requireBean().toUniversalLink()
                        )

                        R.id.action_node_json -> {
                            val profile = entity
                            viewLifecycleOwner.lifecycleScope.launch {
                                try {
                                    val json = withContext(Dispatchers.Default) { profile.nodeJson() }
                                    showNodeJson(requireContext(), profile.displayName().orEmpty(), json)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    safeSnackbar(R.string.node_json_error)
                                }
                            }
                        }
                        R.id.action_config_export_clipboard, R.id.action_config_export_file -> {
                            val profile = entity
                            val toFile = item.itemId == R.id.action_config_export_file
                            viewLifecycleOwner.lifecycleScope.launch {
                                try {
                                    val (text, name) = withContext(Dispatchers.IO) { profile.exportConfig() }
                                    if (toFile) {
                                        val parent = parentFragment as? ConfigurationFragment ?: return@launch
                                        DataStore.serverConfig = text
                                        startFilesForResult(parent.exportConfig, name)
                                    } else export(text)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Logs.w(e)
                                    safeSnackbar(e.readableMessage)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Logs.w(e)
                    safeSnackbar(e.readableMessage)
                    return true
                }
                return true
            }
        }

    }

    internal val exportConfig =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { data ->
            if (data != null) {
                runOnDefaultDispatcher {
                    try {
                        val resolver = (context ?: MessageStore.getCurrentActivity() ?: SagerNet.application).contentResolver
                        resolver.openOutputStream(data)!!
                            .bufferedWriter()
                            .use {
                                it.write(DataStore.serverConfig)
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

    private var pendingExportProfilesText: String? = null

    private val exportProfilesToFile =
        registerForActivityResult(ActivityResultContracts.CreateDocument()) { uri ->
            val text = pendingExportProfilesText
            pendingExportProfilesText = null
            if (uri != null && !text.isNullOrEmpty()) {
                runOnDefaultDispatcher {
                    try {
                        val resolver = (context ?: MessageStore.getCurrentActivity() ?: SagerNet.application).contentResolver
                        resolver.openOutputStream(uri)!!.bufferedWriter().use {
                            it.write(text)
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

    private fun getProfilesForExport(): Pair<List<ProxyEntity>, String> {
        val isAll = isCurrentAllGroups()
        val isSearching = currentSearchQuery.isNotBlank()
        val currentFragment = getCurrentGroupFragment()

        if (isSearching && currentFragment?.adapter != null) {
            val ad = currentFragment.adapter!!
            val list = ad.configurationIdList.mapNotNull { id ->
                ad.configurationList[id] ?: ProfileManager.getProfile(id)
            }
            return Pair(list, "search_${currentSearchQuery.trim()}")
        }

        if (isAll) {
            val list = ProfileManager.getEnabledProfiles()
            return Pair(list, "all")
        }

        val groupId = DataStore.selectedGroup.takeIf { it > 0 } ?: DataStore.currentGroupId()
        val group = SagerDatabase.groupDao.getById(groupId)
        val list = if (DataStore.isGroupDisabled(groupId)) emptyList() else SagerDatabase.proxyDao.getByGroup(groupId)
        return Pair(list, group?.displayName() ?: "group_$groupId")
    }

    private var isCancelingSearch = false

    private fun cancelSearch(searchView: SearchView) {
        if (isCancelingSearch) return
        isCancelingSearch = true
        try {
            clearHomeSearch()

            searchView.setQuery("", false)
            searchView.onActionViewCollapsed()
            val searchItem = toolbar.menu.findItem(R.id.action_search)
            searchItem?.collapseActionView()
            searchView.clearFocus()
            searchView.maxWidth = dp2px(32)

            val cancelContext = requireContext()
            val primaryColor = when {
                Theme.isBlackTheme(cancelContext) -> Color.WHITE
                Theme.isWhiteTheme(cancelContext) -> Color.parseColor("#212121")
                Theme.isLightGrayTheme(cancelContext) -> Color.parseColor("#1F2937")
                else -> cancelContext.getColorAttr(android.R.attr.textColorPrimary)
            }

            view?.findViewById<View>(R.id.toolbar_title_view)?.let { tv ->
                tv.visibility = View.VISIBLE
                (tv as? TextView)?.text = getToolbarTitleText()
                (tv as? TextView)?.setTextColor(primaryColor)
            }
            toolbar.menu.findItem(R.id.action_add)?.isVisible = true
            toolbar.menu.findItem(R.id.action_connection_url_test)?.isVisible = true
            toolbar.menu.findItem(R.id.action_locate_active_profile)?.isVisible = true
            toolbar.title = null

            if (!select) {
                toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
                toolbar.setNavigationOnClickListener {
                    (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(GravityCompat.START)
                }
            }

            applyTopBarIconTint(resolveTopBarIconTint(cancelContext))
            adjustToolbarActionButtons()

            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(searchView.windowToken, 0)
            updateToolbarMenuTitles()
            toolbar.post {
                toolbar.requestLayout()
                adjustToolbarActionButtons()
            }
        } finally {
            isCancelingSearch = false
        }
    }

}

private fun styleDangerMenuItem(menu: Menu, itemId: Int, isDark: Boolean) {
    val item = menu.findItem(itemId) ?: return
    item.icon = null
    val rawTitle = item.title?.toString() ?: return
    val dangerColor = Color.parseColor(if (isDark) "#FF6B6B" else "#E03838")
    item.title = SpannableString(rawTitle).apply {
        setSpan(ForegroundColorSpan(dangerColor), 0, length, SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
