package io.nekohasekai.sagernet.ui

import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.TextUtils
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.core.animation.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.databinding.LayoutEmptyRouteBinding
import io.nekohasekai.sagernet.databinding.LayoutRouteItemBinding
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.route.GeositeResolver
import moe.matsuri.nb4a.utils.listByLineOrComma
import io.nekohasekai.sagernet.route.GoogleRoutePreset
import io.nekohasekai.sagernet.route.GoogleRoutePreset.Result as PresetResult
import io.nekohasekai.sagernet.route.RuleSets
import io.nekohasekai.sagernet.route.RuleSetCatalog
import io.nekohasekai.sagernet.ui.route.*
import io.nekohasekai.sagernet.widget.ListListener
import io.nekohasekai.sagernet.route.RouteTarget
import io.nekohasekai.sagernet.route.referencesProfile
import io.nekohasekai.sagernet.widget.UndoSnackbarManager
import kotlinx.coroutines.*

internal fun reorderRuleItems(ruleList: MutableList<RuleEntity>, from: Int, to: Int): List<RuleEntity> {
    if (from == to || from <= 0 || to <= 0) return emptyList()
    val fromIdx = from - 1
    val toIdx = to - 1
    if (fromIdx !in ruleList.indices || toIdx !in ruleList.indices) return emptyList()

    val first = ruleList[fromIdx]
    var previousOrder = first.userOrder
    val (step, range) = if (from < to) Pair(1, fromIdx until toIdx) else Pair(-1, fromIdx downTo to)
    val changed = ArrayList<RuleEntity>(kotlin.math.abs(to - from) + 1)
    for (i in range) {
        val next = ruleList[i + step]
        val order = next.userOrder
        next.userOrder = previousOrder
        previousOrder = order
        ruleList[i] = next
        changed.add(next)
    }
    first.userOrder = previousOrder
    ruleList[toIdx] = first
    changed.add(first)
    return changed
}

class RouteFragment : ToolbarFragment(R.layout.layout_route), Toolbar.OnMenuItemClickListener {

    companion object {
        val CN_APPS = setOf(
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.eg.android.AlipayGphone",
            "com.taobao.taobao",
            "com.jingdong.app.mall",
            "tv.danmaku.bili",
            "com.ss.android.ugc.aweme",
            "com.netease.cloudmusic",
            "com.autonavi.minimap",
            "com.baidu.BaiduMap",
            "com.xunmeng.pinduoduo",
            "com.sankuai.meituan",
            "com.zhihu.android",
            "com.sina.weibo",
            "com.coolapk.market",
        )

        val FOREIGN_APPS = setOf(
            "org.telegram.messenger",
            "org.thunderdog.challegram",
            "com.google.android.youtube",
            "com.twitter.android",
            "com.android.chrome",
            "com.google.android.gms",
            "com.android.vending",
            "com.discord",
            "com.whatsapp",
            "com.instagram.android",
            "com.zhiliaoapp.musically",
            "com.openai.chatgpt",
            "com.netflix.mediaclient",
            "com.spotify.music",
        )
    }

    lateinit var activity: MainActivity
    lateinit var ruleListView: RecyclerView
    lateinit var ruleAdapter: RuleAdapter
    lateinit var undoManager: UndoSnackbarManager<RuleEntity>
    private var updatingRules = false
    private var modeBanner: View? = null
    private var modeBannerText: android.widget.TextView? = null
    private var modeBannerAction: View? = null

    fun autoReloadServiceIfStarted() {
        if (DataStore.serviceState.started) {
            runOnDefaultDispatcher {
                try {
                    SagerNet.reloadService()
                } catch (e: Exception) {
                    Logs.w(e)
                }
            }
        }
    }

    private var categoryCheck: Job? = null
    private var categoryHints = emptyMap<String, Pair<Int, String>>()
    private var rulesLoaded = false

    // The rule database can be replaced while this screen is in the back stack.
    // Resolve on a worker, once per unique code, never during scrolling.
    private fun updateModeBanner() {
        if (view == null) return
        val text = modeBannerText ?: return
        val global = DataStore.globalMode
        val smart = !global && DataStore.smartMode
        val country = DataStore.smartRouteCountry.lowercase().ifBlank { "cn" }
        val region = java.util.Locale("", country.uppercase()).getDisplayCountry(androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0] ?: java.util.Locale.getDefault())
        val title = getString(R.string.route_smart_country, region)
        val enabledCount = if (rulesLoaded && ::ruleAdapter.isInitialized) {
            ruleAdapter.ruleList.count { it.enabled }
        } else -1
        modeBanner?.isVisible = true
        modeBannerAction?.isVisible = global || smart
        text.text = when {
            global -> getString(R.string.route_banner_global_mode)
            smart -> title + "\n" + getString(R.string.route_inactive)
            enabledCount == 0 -> getString(R.string.route_custom_empty)
            else -> getString(R.string.route_custom_active)
        }
        if (::activity.isInitialized && enabledCount >= 0) {
            activity.refreshProxyModeCard(enabledCount)
        }
        categoryCheck?.cancel()
        if (!::ruleAdapter.isInitialized) return
        val domains = ruleAdapter.ruleList.map { it.domains }.distinct()
        categoryCheck = viewLifecycleOwner.lifecycleScope.launch {
            val (available, hints) = withContext(Dispatchers.IO) {
                val geosite = GeositeResolver.current()
                val covered = !smart || geosite.resolve(country) != null
                val notes = buildMap<String, Pair<Int, String>> {
                    for (domain in domains) {
                        ensureActive()
                        val codes = domain.listByLineOrComma().filter { it.startsWith("geosite:") }
                            .map { it.substringAfter(':') }.distinct()
                        val missing = codes.filter { geosite.resolve(it) == null }
                        if (missing.isNotEmpty()) {
                            put(domain, R.string.route_geosite_missing to missing.joinToString(", ") { "geosite:$it" })
                        } else {
                            val aliases = codes.map { "geosite:$it" }.mapNotNull { entry ->
                                geosite.resolveLegacy(entry).takeIf { it != entry }
                            }
                            if (aliases.isNotEmpty()) put(domain, R.string.route_geosite_alias to aliases.joinToString(", "))
                        }
                    }
                }
                covered to notes
            }
            if (!available) text.append("\n" + getString(R.string.route_country_missing))
            if (hints != categoryHints) {
                val previous = categoryHints
                categoryHints = hints
                ruleAdapter.ruleList.forEachIndexed { index, rule ->
                    if (previous[rule.domains] != hints[rule.domains]) ruleAdapter.notifyItemChanged(index + 1)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateModeBanner()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        activity = requireActivity() as MainActivity

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_route)
        toolbar.inflateMenu(R.menu.add_route_menu)
        toolbar.setOnMenuItemClickListener(this)

        modeBanner = view.findViewById(R.id.route_mode_banner)
        modeBannerText = view.findViewById(R.id.route_mode_banner_text)
        modeBannerAction = view.findViewById(R.id.route_mode_banner_action)
        modeBannerAction?.setOnClickListener {
            DataStore.smartMode = false
            DataStore.globalMode = false
            activity.refreshProxyModeCard()
            updateModeBanner()
            autoReloadServiceIfStarted()
        }
        updateModeBanner()

        ruleListView = view.findViewById(R.id.route_list)
        updateBottomPadding()
        ruleListView.layoutManager = FixedLinearLayoutManager(ruleListView)
        ruleAdapter = RuleAdapter()
        ProfileManager.addListener(ruleAdapter)
        ruleListView.adapter = ruleAdapter
        io.nekohasekai.sagernet.ui.motion.SmoothMotion.run {
            ruleListView.attachSmoothOverscroll()
        }
        undoManager = UndoSnackbarManager(activity, ruleAdapter)

        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.START) {

            override fun getSwipeDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getSwipeDirs(recyclerView, viewHolder)
            }

            override fun getDragDirs(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) = if (viewHolder is RuleAdapter.DocumentHolder) {
                0
            } else {
                super.getDragDirs(recyclerView, viewHolder)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val index = viewHolder.bindingAdapterPosition
                ruleAdapter.remove(index)
                undoManager.remove(index to (viewHolder as RuleAdapter.RuleHolder).rule)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder,
            ): Boolean {
                return if (target is RuleAdapter.DocumentHolder) {
                    false
                } else {
                    ruleAdapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
                    true
                }
            }

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    viewHolder?.itemView?.animate()?.scaleX(0.98f)?.scaleY(0.98f)?.setDuration(140)?.start()
                }
            }

            override fun onChildDraw(
                canvas: android.graphics.Canvas, recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
                dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean,
            ) {
                super.onChildDraw(canvas, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                    val view = viewHolder.itemView
                    view.alpha = 1f - 0.55f * (kotlin.math.abs(dX) / view.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                }
            }

            override fun clearView(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
            ) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.alpha = 1f
                viewHolder.itemView.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                ruleAdapter.commitMove()
            }
        }).attachToRecyclerView(ruleListView)
    }

    fun updateBottomPadding() {
        if (!::ruleListView.isInitialized) return
        ruleListView.clipToPadding = false
        ruleListView.updatePadding(bottom = dp2px(if (DataStore.showBottomBar) 80 else 4))
    }

    override fun onDestroy() {
        if (::ruleAdapter.isInitialized) {
            ProfileManager.removeListener(ruleAdapter)
        }
        super.onDestroy()
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_new_route -> {
                startActivity(Intent(context, RouteSettingsActivity::class.java))
            }
            R.id.action_update_rule_sets -> {
                if (updatingRules) return true
                updatingRules = true
                android.widget.Toast.makeText(
                    requireContext(),
                    R.string.route_rule_sets_running,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        // Updating the catalog is a separate action in the picker.
                        val service = if (DataStore.serviceState.started) {
                            requireNotNull(activity.connection.service) { "VPN unavailable" }
                        } else null
                        val (updated, errors) = withContext(Dispatchers.IO) {
                            RuleSetCatalog.refreshUsedRuleSets(service)
                        }
                        if (errors.isEmpty()) {
                            val message = if (updated == 0) getString(R.string.route_rule_sets_none)
                                else getString(R.string.route_rule_sets_update_done, updated)
                            snackbar(message).show()
                        } else {
                            MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.route_update_rule_sets)
                                .setMessage(getString(R.string.route_rule_sets_update_partial, updated, errors.joinToString("\n")))
                                .setPositiveButton(android.R.string.ok, null)
                                .show()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        snackbar(e.readableMessage).show()
                    } finally {
                        updatingRules = false
                    }
                }
            }
            R.id.action_ruleset_auto_update -> {
                io.nekohasekai.sagernet.ui.route.RuleSetAutoUpdateDialog.show(requireContext()) { interval ->
                    val label = io.nekohasekai.sagernet.route.RuleSets.formatUpdateInterval(requireContext(), interval)
                    snackbar(getString(R.string.rule_set_auto_update_saved, label)).show()
                }
            }
            R.id.action_reset_route -> {
                MaterialAlertDialogBuilder(activity).setTitle(R.string.confirm)
                    .setMessage(R.string.clear_profiles_message)
                    .setPositiveButton(R.string.yes) { _, _ ->
                        runOnDefaultDispatcher {
                            SagerDatabase.rulesDao.reset()
                            DataStore.rulesFirstCreate = false
                            ruleAdapter.reload()
                            autoReloadServiceIfStarted()
                        }
                    }
                    .setNegativeButton(R.string.no, null)
                    .show()
            }
            R.id.action_manage_assets -> {
                startActivity(Intent(requireContext(), AssetsActivity::class.java))
            }
            R.id.action_preset_routes -> {
                undoManager.flush()
                val playName = getString(R.string.google_preset_play)
                val fcmName = getString(R.string.google_preset_fcm)
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.route_preset_title)
                    .setAdapter(PresetAdapter()) { _, which ->
                        when (which) {
                            3 -> return@setAdapter addGooglePreset(GoogleRoutePreset.PLAY, playName)
                            4 -> return@setAdapter addGooglePreset(GoogleRoutePreset.FCM, fcmName)
                        }
                        runOnDefaultDispatcher {
                            when (which) {
                                0 -> {
                                    val rule = RuleEntity(
                                        name = getString(R.string.preset_bypass_cn_apps),
                                        packages = CN_APPS,
                                        outbound = -1L,
                                        enabled = true
                                    )
                                    ProfileManager.createRule(rule)
                                }
                                1 -> {
                                    val rule = RuleEntity(
                                        name = getString(R.string.preset_proxy_foreign_apps),
                                        packages = FOREIGN_APPS,
                                        outbound = 0L,
                                        enabled = true
                                    )
                                    ProfileManager.createRule(rule)
                                }
                                2 -> {
                                    val rule = RuleEntity(
                                        name = getString(R.string.route_opt_block_ads),
                                        domains = "domain:adservice.google.com\ndomain:admob.com\ndomain:doubleclick.net\ndomain:pangolin-sdk-toutiao.com",
                                        ruleset = "geosite-category-ads-all",
                                        outbound = -2L,
                                        enabled = true
                                    )
                                    ProfileManager.createRule(rule)
                                }
                            }
                            autoReloadServiceIfStarted()
                            onMainDispatcher {
                                snackbar(R.string.preset_applied_toast).show()
                            }
                            ruleAdapter.reload()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
        return true
    }

    private fun addGooglePreset(preset: GoogleRoutePreset, name: String, confirmed: RuleEntity? = null) {
        viewLifecycleOwner.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    SagerDatabase.instance.runInTransaction(java.util.concurrent.Callable {
                        val dao = SagerDatabase.rulesDao
                        val result = preset.plan(name, dao.allRules(), confirmed)
                        if (result is PresetResult.Add) dao.createRule(result.rule)
                        result
                    }).also {
                        if (it is PresetResult.Add && !DataStore.smartMode && !DataStore.globalMode) {
                            autoReloadServiceIfStarted()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                snackbar(R.string.google_preset_failed).show()
                return@launch
            }
            when (result) {
                is PresetResult.Conflict -> MaterialAlertDialogBuilder(requireContext())
                    .setTitle(name)
                    .setMessage(getString(R.string.google_preset_overlap, result.rule.displayName()))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.google_preset_prepend) { _, _ ->
                        addGooglePreset(preset, name, result.rule)
                    }
                    .show()
                is PresetResult.Existing -> {
                    ruleAdapter.focusRule(result.rule.id)
                    snackbar(if (result.rule.enabled) R.string.google_preset_exists else R.string.google_preset_disabled).show()
                }
                is PresetResult.Add -> {
                    withContext(Dispatchers.IO) { ruleAdapter.reload() }
                    ruleListView.post { ruleListView.scrollToPosition(0) }
                    snackbar(R.string.preset_applied_toast).show()
                }
            }
        }
    }

    // Translate the original built-in labels for display only. Never rename stored rules.
    private fun ruleTitle(rule: RuleEntity): String {
        val title = rule.displayName()
        val key = when {
            rule.protocol == "quic" && rule.network == "udp" -> R.string.route_opt_block_quic
            rule.ruleset == "geosite-category-ads-all" -> R.string.route_opt_block_ads
            "com.android.vending" in rule.packages && "domain:googleapis.cn" in rule.domains -> R.string.route_play_store
            rule.domains in setOf("geosite:cn", "geosite:ir", "geosite:ru", "geosite:category-ir", "geosite:category-ru") -> R.string.route_bypass_domain
            rule.ip in setOf("geoip:cn", "geoip:ir", "geoip:ru") -> R.string.route_bypass_ip
            else -> return title
        }
        val code = when (key) {
            R.string.route_play_store -> "CN"
            R.string.route_bypass_domain -> rule.domains.substringAfter(':').removePrefix("category-").uppercase()
            R.string.route_bypass_ip -> rule.ip.substringAfter(':').uppercase()
            else -> return if (title == app.getString(key)) getString(key) else title
        }
        val original = when (code) {
            "CN" -> "中国"
            "IR" -> "Iran"
            else -> "Russia"
        }
        if (title != app.getString(key, original)) return title
        val country = java.util.Locale("", code).getDisplayCountry(androidx.core.os.ConfigurationCompat.getLocales(resources.configuration)[0] ?: java.util.Locale.getDefault())
        return getString(key, country)
    }

    inner class RuleAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>(), ProfileManager.RuleListener, UndoSnackbarManager.Interface<RuleEntity> {

        val ruleList = ArrayList<RuleEntity>()
        private val targets = HashMap<Long, RouteTarget?>()

        fun focusRule(id: Long) {
            val index = ruleList.indexOfFirst { it.id == id }
            if (index >= 0) ruleListView.scrollToPosition(index + 1)
        }

        suspend fun reload() {
            val rules = ProfileManager.getRules()
            val resolved = HashMap<Long, RouteTarget>()
            rules.asSequence().filter { it.referencesProfile() }.map { it.outbound }.distinct().chunked(500).forEach { ids ->
                ProfileManager.getProfiles(ids).forEach { resolved[it.id] = RouteTarget.inspect(it) }
            }
            ruleListView.post {
                targets.clear()
                targets.putAll(resolved)
                ruleList.clear()
                ruleList.addAll(rules)
                rulesLoaded = true
                updateModeBanner()
                ruleAdapter.notifyDataSetChanged()
            }
        }

        init {
            runOnDefaultDispatcher {
                reload()
            }
        }

        override fun onCreateViewHolder(
            parent: ViewGroup,
            viewType: Int,
        ): RecyclerView.ViewHolder {
            return if (viewType == 0) {
                DocumentHolder(LayoutEmptyRouteBinding.inflate(layoutInflater, parent, false))
            } else {
                RuleHolder(LayoutRouteItemBinding.inflate(layoutInflater, parent, false))
            }
        }

        override fun getItemViewType(position: Int): Int {
            if (position == 0) return 0
            return 1
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder is DocumentHolder) {
                holder.bind()
            } else if (holder is RuleHolder) {
                holder.bind(ruleList[position - 1])
            }
        }

        override fun getItemCount(): Int {
            return ruleList.size + 1
        }

        override fun getItemId(position: Int): Long {
            if (position == 0) return 0L
            return ruleList[position - 1].id
        }

        private val updated = HashSet<RuleEntity>()
        fun move(from: Int, to: Int) {
            if (from == to) return
            updated.addAll(reorderRuleItems(ruleList, from, to))
            notifyItemMoved(from, to)
        }

        fun commitMove() = runOnDefaultDispatcher {
            if (updated.isNotEmpty()) {
                SagerDatabase.rulesDao.updateRules(updated.toList())
                updated.clear()
                autoReloadServiceIfStarted()
            }
        }

        fun remove(index: Int) {
            expandedIds.remove(ruleList.removeAt(index - 1).id)
            updateModeBanner()
            notifyItemRemoved(index)
        }

        override fun undo(actions: List<Pair<Int, RuleEntity>>) {
            for ((index, item) in actions) {
                ruleList.add(index - 1, item)
                notifyItemInserted(index)
            }
            updateModeBanner()
        }

        override fun commit(actions: List<Pair<Int, RuleEntity>>) {
            val rules = actions.map { it.second }
            runOnDefaultDispatcher {
                ProfileManager.deleteRules(rules)
                autoReloadServiceIfStarted()
            }
        }

        private suspend fun outboundTarget(rule: RuleEntity) = if (rule.referencesProfile()) {
            onIoDispatcher { ProfileManager.getProfile(rule.outbound)?.let { RouteTarget.inspect(it) } }
        } else null

        override suspend fun onAdd(rule: RuleEntity) {
            val target = outboundTarget(rule)
            ruleListView.post {
                if (rule.referencesProfile()) targets[rule.outbound] = target
                ruleList.add(rule)
                updateModeBanner()
                ruleAdapter.notifyItemInserted(ruleList.size)
                autoReloadServiceIfStarted()
            }
        }

        override suspend fun onUpdated(rule: RuleEntity) {
            val target = outboundTarget(rule)
            ruleListView.post {
                val index = ruleList.indexOfFirst { it.id == rule.id }
                if (index == -1) return@post
                if (rule.referencesProfile()) targets[rule.outbound] = target
                ruleList[index] = rule
                updateModeBanner()
                ruleAdapter.notifyItemChanged(index + 1)
                autoReloadServiceIfStarted()
            }
        }

        override suspend fun onRemoved(ruleId: Long) {
            val index = ruleList.indexOfFirst { it.id == ruleId }
            if (index == -1) {
                onMainDispatcher {
                    updateModeBanner()
                    autoReloadServiceIfStarted()
                }
            } else ruleListView.post {
                expandedIds.remove(ruleId)
                ruleList.removeAt(index)
                updateModeBanner()
                ruleAdapter.notifyItemRemoved(index + 1)
                autoReloadServiceIfStarted()
            }
        }

        override suspend fun onCleared() {
            ruleListView.post {
                expandedIds.clear()
                targets.clear()
                ruleList.clear()
                rulesLoaded = true
                updateModeBanner()
                ruleAdapter.notifyDataSetChanged()
                autoReloadServiceIfStarted()
            }
        }

        private val expandedIds = mutableSetOf<Long>()

        inner class DocumentHolder(private val binding: LayoutEmptyRouteBinding) : RecyclerView.ViewHolder(binding.root) {
            fun bind() = with(binding) {
                val prefs = root.context.getSharedPreferences("route_ui", android.content.Context.MODE_PRIVATE)
                panel.isVisible = !prefs.getBoolean("tip_dismissed", false)
                val tint = root.context.getColorAttr(R.attr.primaryOrTextPrimary)
                panel.tintedBackground(tint, 16, 15)
                about.compoundDrawableTintList = ColorStateList.valueOf(about.currentTextColor)
                about.setOnClickListener {
                    MaterialAlertDialogBuilder(it.context)
                        .setTitle(R.string.rl_guide)
                        .setMessage(getString(R.string.rl_body) + "\n\n" + getString(R.string.route_warn))
                        .setPositiveButton(android.R.string.ok, null)
                        .setNeutralButton(R.string.rl_channel) { _, _ -> root.context.launchCustomTab("https://t.me/OwnBoxs") }
                        .show()
                }
                dismiss.setOnClickListener {
                    prefs.edit().putBoolean("tip_dismissed", true).apply()
                    panel.isVisible = false
                }
            }
        }

        inner class RuleHolder(private val binding: LayoutRouteItemBinding) : RecyclerView.ViewHolder(binding.root) {
            lateinit var rule: RuleEntity
            private lateinit var summary: RuleSummary
            private val surface = binding.root.cardBackgroundColor.defaultColor
            private val accent = readableOn(itemView.context.getColorAttr(R.attr.primaryOrTextPrimary), surface)
            private val titleColor = binding.profileName.currentTextColor
            private val secondary = readableOn(binding.profileType.currentTextColor, surface)
            private var resize: ValueAnimator? = null

            init {
                binding.disclosure.maxWidth = (itemView.resources.displayMetrics.widthPixels * 0.48f).toInt()
                binding.disclosure.setTextColor(accent)
                binding.disclosure.compoundDrawableTintList = ColorStateList.valueOf(accent)
                binding.edit.setOnClickListener {
                    startActivity(Intent(it.context, RouteSettingsActivity::class.java).apply {
                        putExtra(RouteSettingsActivity.EXTRA_ROUTE_ID, rule.id)
                    })
                }
                binding.disclosure.setOnClickListener {
                    if (summary.useDialog) {
                        summary.showDetails(it.context, binding.profileName.text)
                    } else {
                        val expanding = expandedIds.add(rule.id)
                        if (!expanding) expandedIds.remove(rule.id)
                        resizeSummary(expanding)
                    }
                }
            }

            fun bind(ruleEntity: RuleEntity) = with(binding) {
                resize?.cancel()
                rule = ruleEntity
                summary = RuleSummary(rule)
                val hint = categoryHints[rule.domains]
                categoryHint.isVisible = hint != null
                categoryHint.text = hint?.let { getString(it.first, it.second) }
                categoryHint.setTextColor(if (hint?.first == R.string.route_geosite_missing)
                    root.context.getColorAttr(com.google.android.material.R.attr.colorError) else secondary)
                val target = targets[rule.outbound]
                val invalid = rule.outbound > 0 && (summary.action == "route" || summary.action == "bypass") &&
                    (target == null || target.emptyGroup)
                profileName.text = if (invalid) "#${rule.id}  ${ruleTitle(rule)}" else ruleTitle(rule)
                routeOutbound.bindAction(rule, summary.action, surface, target)
                showSummary(!summary.useDialog && rule.id in expandedIds)
                enable.contentDescription = profileName.text
                enable.setOnCheckedChangeListener(null)
                enable.isChecked = rule.enabled
                updateEnabled(rule.enabled, false)
                enable.setOnCheckedChangeListener { _, checked ->
                    val changed = rule
                    changed.enabled = checked
                    updateEnabled(checked, true)
                    updateModeBanner()
                    runOnDefaultDispatcher {
                        SagerDatabase.rulesDao.updateRule(changed)
                        autoReloadServiceIfStarted()
                    }
                }
            }

            private fun updateEnabled(enabled: Boolean, animate: Boolean) = with(binding) {
                profileName.setTextColor(if (enabled) titleColor else secondary)
                profileType.setTextColor(secondary)
                val target = if (enabled) 1f else 0.74f
                edit.animate().cancel()
                if (animate) edit.animate().alpha(target).setDuration(160).start()
                else edit.alpha = target
            }

            private fun showSummary(expanded: Boolean) = with(binding) {
                profileType.isVisible = summary.entries.isNotEmpty()
                profileType.maxLines = if (expanded) Int.MAX_VALUE else 3
                profileType.ellipsize = if (expanded) null else TextUtils.TruncateAt.END
                profileType.text = if (expanded) summary.expandedText(root.context, titleColor)
                    else summary.previewText(root.context)
                val remaining = summary.remaining
                val visible = expanded || summary.useDialog || remaining > 0 || summary.hasAbbreviatedPreview
                disclosure.isVisible = visible
                val action = when {
                    summary.useDialog -> R.string.rl_details
                    expanded -> R.string.rl_collapse
                    else -> R.string.rl_expand
                }
                disclosure.text = if (!expanded && remaining > 0) {
                    val count = getString(summary.remainingLabel, remaining)
                    val label = getString(action)
                    val space = disclosure.maxWidth - disclosure.paddingStart - dp2px(24)
                    val full = "$count   $label"
                    if (disclosure.paint.measureText(full) <= space) full else "$count\n$label"
                } else getString(action)
                val icon = when {
                    expanded -> R.drawable.ic_baseline_expand_less_24
                    summary.useDialog -> R.drawable.ic_chevron_right_24
                    else -> R.drawable.ic_baseline_expand_more_24
                }
                disclosure.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, icon, 0)
                if (!visible && profileType.isVisible) {
                    // Wrapping varies with font scale and screen width. Never leave clipped text inaccessible.
                    val bound = summary
                    profileType.doOnLayout {
                        if (summary === bound && rule.id !in expandedIds) {
                            val layout = profileType.layout ?: return@doOnLayout
                            val truncated = (0 until layout.lineCount).any { i -> layout.getEllipsisCount(i) > 0 }
                            if (truncated) {
                                disclosure.post {
                                    if (summary === bound && rule.id !in expandedIds) {
                                        disclosure.isVisible = true
                                    }
                                }
                            }
                        }
                    }
                }
            }

            private fun resizeSummary(expanding: Boolean) = with(binding.profileType) {
                resize?.cancel()
                val startHeight = height
                showSummary(expanding)
                measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                val end = measuredHeight
                // When the header has scrolled above the viewport, keep the same rule in sight.
                if (!expanding && itemView.top < ruleListView.paddingTop && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    (ruleListView.layoutManager as FixedLinearLayoutManager).scrollToPositionWithOffset(bindingAdapterPosition, 0)
                }
                resize = ValueAnimator.ofInt(startHeight, end).apply {
                    duration = 190
                    addUpdateListener { animator ->
                        layoutParams = layoutParams.apply { height = animator.animatedValue as Int }
                    }
                    doOnEnd {
                        layoutParams = layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
                        resize = null
                    }
                }
                resize?.start()
            }
        }
    }
}
