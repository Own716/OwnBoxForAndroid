// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import android.app.Dialog
import android.graphics.Rect
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.databinding.ItemDocCardBinding
import io.nekohasekai.sagernet.databinding.ItemDocHeaderBinding
import io.nekohasekai.sagernet.databinding.LayoutDocsBinding
import io.nekohasekai.sagernet.widget.ListListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DocsFragment : ToolbarFragment(R.layout.layout_docs) {
    private var _binding: LayoutDocsBinding? = null
    private val binding get() = _binding!!
    private val expanded = hashSetOf<String>()
    private lateinit var catalog: DocsCatalog
    private lateinit var adapter: DocsAdapter
    private var category = DocsCatalog.CATEGORY_ALL
    private var query = ""
    private var searchJob: Job? = null
    private var dialog: Dialog? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        _binding = LayoutDocsBinding.bind(view)
        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)
        toolbar.setTitle(R.string.menu_documentation)
        catalog = DocsCatalog { getString(it) }
        if (savedInstanceState != null) {
            category = savedInstanceState.getString("section") ?: DocsCatalog.CATEGORY_ALL
            query = savedInstanceState.getString("search").orEmpty()
            expanded.addAll(savedInstanceState.getStringArrayList("expanded").orEmpty())
        }
        adapter = DocsAdapter().apply {
            stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        }
        binding.docsRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.docsRecycler.adapter = adapter
        binding.docsRecycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) hideKeyboard()
            }
        })
        categories()
        binding.searchInput.apply {
            setText(query)
            setSelection(length())
            binding.btnClearSearch.isVisible = query.isNotEmpty()
            doAfterTextChanged {
                binding.btnClearSearch.isVisible = !it.isNullOrEmpty()
                val value = it.toString().trim()
                if (value != query) {
                    query = value
                    filter()
                }
            }
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                    hideKeyboard()
                    true
                }
            }
        }
        binding.btnClearSearch.setOnClickListener { binding.searchInput.text.clear() }
        binding.btnResetFilter.setOnClickListener {
            hideKeyboard()
            if (category != DocsCatalog.CATEGORY_ALL) selectAll() else binding.searchInput.text.clear()
        }
        binding.btnToggleExpandAll.setOnClickListener {
            val ids = visibleIds()
            if (expanded.containsAll(ids)) expanded.removeAll(ids.toSet()) else expanded.addAll(ids)
            adapter.notifyItemRangeChanged(0, adapter.itemCount, Unit)
            updateControls()
        }
        filter(scroll = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", category)
        outState.putString("search", query)
        outState.putStringArrayList("expanded", ArrayList(expanded))
        super.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        searchJob?.cancel()
        dialog?.dismiss()
        dialog = null
        binding.docsRecycler.adapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun hideKeyboard() {
        if (!binding.searchInput.hasFocus()) return
        ViewCompat.getWindowInsetsController(binding.searchInput)?.hide(WindowInsetsCompat.Type.ime())
        binding.searchInput.clearFocus()
    }

    override fun onBackPressed(): Boolean {
        hideKeyboard()
        when {
            binding.searchInput.length() > 0 -> binding.searchInput.text.clear()
            category != DocsCatalog.CATEGORY_ALL -> selectAll()
            else -> return false
        }
        return true
    }

    private fun selectAll() = binding.categoryChipGroup.check(binding.categoryChipGroup.getChildAt(0).id)

    private fun categories() {
        val group = binding.categoryChipGroup
        val labels = listOf(DocsCatalog.CATEGORY_ALL to getString(R.string.toolbox_filter_all)) +
            catalog.categories.map { it.id to it.chipLabel }
        fun reveal(chip: View) = chip.post {
            chip.requestRectangleOnScreen(Rect(0, 0, chip.width, chip.height), true)
        }
        for ((id, label) in labels) {
            val chip = layoutInflater.inflate(R.layout.item_doc_category_chip, group, false) as Chip
            chip.id = View.generateViewId()
            chip.tag = id
            chip.text = label
            group.addView(chip)
            if (id == category) {
                group.check(chip.id)
                reveal(chip)
            }
        }
        group.setOnCheckedStateChangeListener { _, ids ->
            val chip = group.findViewById<Chip>(ids.firstOrNull() ?: return@setOnCheckedStateChangeListener)
                ?: return@setOnCheckedStateChangeListener
            if (category != chip.tag) {
                category = chip.tag as String
                hideKeyboard()
                reveal(chip)
                filter()
            }
        }
        binding.btnCategories.setOnClickListener {
            if (dialog?.isShowing == true) return@setOnClickListener
            hideKeyboard()
            dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.docs_categories)
                .setSingleChoiceItems(labels.map { it.second }.toTypedArray(), labels.indexOfFirst { it.first == category }) { d, i ->
                    group.check(group.getChildAt(i).id)
                    reveal(group.getChildAt(i))
                    d.dismiss()
                }.show()
        }
    }

    private fun filter(scroll: Boolean = true) {
        searchJob?.cancel()
        val section = category
        val input = query
        val source = catalog
        searchJob = viewLifecycleOwner.lifecycleScope.launch {
            val items = withContext(Dispatchers.Default) { source.filter(section, input) }
            adapter.submitList(items) {
                if (_binding == null || input != query || section != category) return@submitList
                updateControls()
                if (scroll && items.isNotEmpty()) binding.docsRecycler.scrollToPosition(0)
            }
        }
    }

    private fun visibleIds() = adapter.currentList.mapNotNull { (it as? DocListItem.Entry)?.entry?.id }

    private fun updateControls() = with(binding) {
        val ids = visibleIds()
        val limited = category != DocsCatalog.CATEGORY_ALL
        docsRecycler.isVisible = ids.isNotEmpty()
        emptyState.isVisible = ids.isEmpty()
        docsResultSummary.text = when {
            ids.isEmpty() -> getString(R.string.msg_no_match)
            limited || query.isNotEmpty() -> getString(R.string.msg_matches, ids.size)
            else -> getString(R.string.msg_articles, ids.size)
        }
        if (ids.isEmpty()) emptyHint.setText(if (limited) R.string.docs_empty_category else R.string.docs_empty_hint)
        btnResetFilter.setText(if (limited) R.string.docs_search_all else R.string.msg_reset_filter)
        btnToggleExpandAll.isVisible = ids.isNotEmpty()
        val collapse = expanded.containsAll(ids)
        btnToggleExpandAll.setText(when {
            ids.size == 1 -> if (collapse) R.string.docs_hide_steps else R.string.docs_show_steps
            collapse -> R.string.msg_collapse
            else -> R.string.msg_expand
        })
    }

    private fun open(id: Int) {
        hideKeyboard()
        (activity as? MainActivity)?.displayFragmentWithId(id)
    }

    private fun menuOrSettings(id: Int, label: Int) =
        if ((activity as? MainActivity)?.navigation?.menu?.findItem(id)?.isVisible == true) id to label
        else R.id.nav_settings to R.string.settings

    private fun destination(entry: DocEntry) = when (entry.id) {
        "quick_import", "group_subscription_advanced", "home_subscription_card_and_update",
        "faq_wifi_failed_cellular_ok" -> R.id.nav_group to R.string.menu_group
        "tool_update" -> R.id.nav_about to R.string.menu_about
        "tool_network_diagnostics", "faq_connected_no_internet" -> R.id.nav_diagnostics to R.string.menu_diagnostics
        "tool_connections_monitor" -> menuOrSettings(R.id.nav_connections, R.string.menu_connections)
        "tool_singbox_dashboard" -> menuOrSettings(R.id.nav_dashboard, R.string.menu_dashboard)
        "adv_security_perf_debug" -> R.id.nav_logcat to R.string.menu_log
        "tool_traffic_chart" -> menuOrSettings(R.id.nav_live_graphs, R.string.menu_traffic_charts)
        "tool_ip_risk", "tool_backup_chart_stun_leak", "tool_speedtest", "tool_more", "tool_trace",
        "faq_webdav_sync_failed" -> R.id.nav_tools to R.string.menu_tools
        "routing_presets", "core_ruleset_srs", "routing_match_order_and_logic", "routing_actions_and_re2_editor",
        "perapp_google_play_solution" -> R.id.nav_route to R.string.custom_route
        "perapp_principle_and_list" -> R.id.nav_apps to R.string.proxied_apps
        "home_launch", "ui_home_display_preferences", "ui_home_wallpaper_and_search", "faq_vpn_start", "quick_start_proxy_mode" -> R.id.nav_settings to R.string.settings
        "tool_topology", "protocol_wireguard", "protocol_mtls_and_hy2",
        "faq_balancer_interval_tolerance" -> R.id.nav_configuration to R.string.menu_configuration
        else -> when (entry.categoryId) {
            "quick_start", "home_subscription", "strategy_group" -> R.id.nav_configuration to R.string.menu_configuration
            else -> R.id.nav_settings to R.string.settings
        }
    }

    private inner class DocsAdapter : ListAdapter<DocListItem, RecyclerView.ViewHolder>(DocDiff) {
        override fun getItemViewType(position: Int) = if (getItem(position) is DocListItem.Header) 0 else 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == 0) HeaderHolder(ItemDocHeaderBinding.inflate(inflater, parent, false))
            else CardHolder(ItemDocCardBinding.inflate(inflater, parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is DocListItem.Header -> (holder as HeaderHolder).bind(item.category)
                is DocListItem.Entry -> (holder as CardHolder).bind(item)
            }
        }
    }

    private class HeaderHolder(private val row: ItemDocHeaderBinding) : RecyclerView.ViewHolder(row.root) {
        fun bind(category: DocCategory) {
            row.headerIcon.setImageResource(when (category.id) {
                "quick_start" -> R.drawable.solar_rocket_2_linear
                "home_subscription" -> R.drawable.solar_server_square_linear
                "strategy_group" -> R.drawable.solar_layers_linear
                "ui_notification" -> R.drawable.solar_bell_ring_linear
                "vpn_perapp" -> R.drawable.solar_shield_linear
                "core_routing" -> R.drawable.solar_wi_fi_router_linear
                "dns_speedtest" -> R.drawable.solar_bolt_circle_linear
                "advanced_tools" -> R.drawable.solar_tuning_linear
                else -> R.drawable.solar_chat_round_line_linear
            })
            row.headerTitle.text = category.headerTitle
            row.headerDesc.text = category.headerDesc
        }
    }

    private inner class CardHolder(private val row: ItemDocCardBinding) : RecyclerView.ViewHolder(row.root) {
        fun bind(item: DocListItem.Entry) = with(row) {
            val entry = item.entry
            val show = entry.id in expanded
            docItemTitle.text = entry.title
            docRecommendBadge.text = entry.badge
            docRecommendBadge.isVisible = show || item.excerpt != null || entry.id == "quick_start_workflow"
            docSummary.text = if (show) entry.summary else item.excerpt ?: entry.summary
            docSummary.maxLines = if (show) Int.MAX_VALUE else 2
            docSummary.ellipsize = if (show) null else TextUtils.TruncateAt.END
            docExpandIcon.rotation = if (show) 180f else 0f
            docDetailContainer.isVisible = show
            ViewCompat.setStateDescription(root, getString(if (show) R.string.docs_expanded else R.string.docs_collapsed))
            if (show) {
                docDesc.text = entry.desc
                docNotes.text = entry.notes
                docRecommendation.text = entry.recommendation
                val (id, name) = destination(entry)
                docOpen.text = getString(R.string.docs_go, getString(name))
                docOpen.setOnClickListener { open(id) }
            }
            root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                hideKeyboard()
                val opening = expanded.add(entry.id)
                if (!opening) expanded.remove(entry.id)
                adapter.notifyItemChanged(pos, Unit)
                // Keep the title and the first steps together, even on short screens.
                if (opening && (root.top < 0 || root.top > binding.docsRecycler.height / 3)) {
                    (binding.docsRecycler.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(pos, 0)
                }
                updateControls()
            }
        }
    }

    private object DocDiff : DiffUtil.ItemCallback<DocListItem>() {
        override fun areItemsTheSame(old: DocListItem, new: DocListItem) = when (old) {
            is DocListItem.Header -> new is DocListItem.Header && old.category.id == new.category.id
            is DocListItem.Entry -> new is DocListItem.Entry && old.entry.id == new.entry.id
        }
        override fun areContentsTheSame(old: DocListItem, new: DocListItem) = old == new
    }
}
