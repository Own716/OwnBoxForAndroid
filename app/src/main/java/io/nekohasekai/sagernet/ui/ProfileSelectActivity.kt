package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ktx.getColour
import io.nekohasekai.sagernet.ktx.onMainDispatcher
import io.nekohasekai.sagernet.ktx.runOnDefaultDispatcher
import io.nekohasekai.sagernet.ui.motion.SmoothMotion
import moe.matsuri.nb4a.Protocols.getProtocolColor

class ProfileSelectActivity : ThemedActivity(R.layout.layout_profile_select),
    ConfigurationFragment.SelectCallback {

    companion object {
        const val EXTRA_SELECTED = "selected"
        const val EXTRA_PROFILE_ID = "id"
        const val EXTRA_MULTI_SELECT = "multi_select"
        const val EXTRA_SELECTED_IDS = "selected_ids"
        const val EXTRA_EXCLUDE_IDS = "exclude_ids"
        const val EXTRA_EXCLUDE_BALANCERS = "exclude_balancers"
        const val EXTRA_PROFILE_IDS = "profile_ids"
    }

    private var isMultiSelect = false
    private val selectedIds = LinkedHashSet<Long>()
    private var selectFragment: ConfigurationFragment? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val selected = intent.getParcelableExtra<ProxyEntity>(EXTRA_SELECTED)
        isMultiSelect = intent.getBooleanExtra(EXTRA_MULTI_SELECT, false)
        val initialSelected = intent.getLongArrayExtra(EXTRA_SELECTED_IDS)
        val excludeIds = intent.getLongArrayExtra(EXTRA_EXCLUDE_IDS)
        val excludeBalancers = intent.getBooleanExtra(EXTRA_EXCLUDE_BALANCERS, false)

        if (initialSelected != null) {
            selectedIds.addAll(initialSelected.toList())
        }

        val bottomBar = findViewById<MaterialCardView>(R.id.bottom_bar)
        val bottomBarContent = findViewById<View>(R.id.bottom_bar_content)
        val fragmentHolder = findViewById<View>(R.id.fragment_holder)
        val rootLayout = findViewById<View>(R.id.profile_select_root) ?: findViewById(android.R.id.content)
        val selectedCountContainer = findViewById<View>(R.id.selected_count_container)

        if (isMultiSelect) {
            bottomBar?.isVisible = true
            updateBottomBar()
            selectedCountContainer?.setOnClickListener {
                if (selectedIds.isNotEmpty()) {
                    showSelectedNodesSheet()
                }
            }
            findViewById<MaterialButton>(R.id.btn_confirm)?.setOnClickListener {
                setResult(RESULT_OK, Intent().apply {
                    putExtra(EXTRA_PROFILE_IDS, selectedIds.toLongArray())
                })
                finish()
            }
        } else {
            bottomBar?.isVisible = false
        }

        fun getNavigationBarHeightFallback(): Int {
            return runCatching {
                val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
                if (resId > 0) resources.getDimensionPixelSize(resId) else 0
            }.getOrDefault(0)
        }

        fun applyBottomInsets(navBottom: Int) {
            if (isMultiSelect && bottomBar != null) {
                bottomBar.setContentPadding(0, 0, 0, navBottom)
                bottomBarContent?.updatePadding(bottom = navBottom)
                fragmentHolder?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = dp2px(64) + navBottom
                }
            } else {
                bottomBar?.setContentPadding(0, 0, 0, 0)
                bottomBarContent?.updatePadding(bottom = 0)
                fragmentHolder?.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                    bottomMargin = 0
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { _, insets ->
            val navBars = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemBars()
            )
            val navBottom = if (navBars.bottom > 0) navBars.bottom else getNavigationBarHeightFallback()
            applyBottomInsets(navBottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootLayout)

        selectFragment = (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ConfigurationFragment)
            ?: ConfigurationFragment(
                select = true,
                selectedItem = selected,
                titleRes = if (isMultiSelect) R.string.select_multi_profile else R.string.select_profile,
                multiSelect = isMultiSelect,
                initialSelectedIds = initialSelected,
                excludedIds = excludeIds,
                excludeBalancers = excludeBalancers
            ).also {
                supportFragmentManager.beginTransaction()
                    .replace(R.id.fragment_holder, it)
                    .commitAllowingStateLoss()
            }

        onBackPressedDispatcher.addCallback(this) {
            if (currentConfigurationFragment()?.handleSelectBackPressed() == true) {
                return@addCallback
            }
            finish()
        }
    }

    private fun updateBottomBar() {
        val countText = findViewById<TextView>(R.id.selected_count_text)
        val countArrow = findViewById<ImageView>(R.id.selected_count_arrow)
        val countContainer = findViewById<View>(R.id.selected_count_container)
        val btnConfirm = findViewById<MaterialButton>(R.id.btn_confirm)
        val count = selectedIds.size
        countText?.text = getString(R.string.selected_count, count)
        countArrow?.isVisible = count > 0
        countContainer?.isClickable = count > 0
        btnConfirm?.isEnabled = true
        btnConfirm?.text = if (count > 0) {
            getString(R.string.select_confirm_count, count)
        } else {
            getString(R.string.btn_confirm)
        }
    }

    private fun currentConfigurationFragment(): ConfigurationFragment? {
        return selectFragment ?: (supportFragmentManager.findFragmentById(R.id.fragment_holder) as? ConfigurationFragment)
    }

    private fun showSelectedNodesSheet() {
        val idsSnapshot = selectedIds.toList()
        if (idsSnapshot.isEmpty()) return

        runOnDefaultDispatcher {
            val allGroups = runCatching { SagerDatabase.groupDao.allGroups() }.getOrDefault(emptyList())
            val groupNames = HashMap<Long, String>()
            allGroups.filter { !it.ungrouped }.forEach { groupNames[it.id] = it.displayName() }
            val profileMap = ProfileManager.getProfiles(idsSnapshot).associateBy { it.id }
            val items = idsSnapshot.mapNotNull { profileMap[it] }.toMutableList()

            onMainDispatcher {
                if (isFinishing || isDestroyed) return@onMainDispatcher
                if (items.isEmpty()) {
                    selectedIds.clear()
                    currentConfigurationFragment()?.clearMultiSelection()
                    updateBottomBar()
                    return@onMainDispatcher
                }

                val dialog = BottomSheetDialog(this@ProfileSelectActivity)
                val sheetRoot = LinearLayout(this@ProfileSelectActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(getColorAttr(com.google.android.material.R.attr.colorSurface))
                    setPadding(0, dp2px(12), 0, dp2px(12))
                }

                val header = LinearLayout(this@ProfileSelectActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp2px(20), dp2px(6), dp2px(12), dp2px(10))
                }
                val titleView = TextView(this@ProfileSelectActivity).apply {
                    textSize = 16f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(getColorAttr(android.R.attr.textColorPrimary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val clearBtn = MaterialButton(
                    this@ProfileSelectActivity,
                    null,
                    com.google.android.material.R.attr.borderlessButtonStyle
                ).apply {
                    setText(R.string.selected_nodes_clear)
                    minHeight = 0
                    minimumHeight = 0
                    setPadding(dp2px(12), dp2px(6), dp2px(12), dp2px(6))
                }
                header.addView(titleView)
                header.addView(clearBtn)
                sheetRoot.addView(header)

                val divider = View(this@ProfileSelectActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2px(1))
                    setBackgroundColor(getColorAttr(android.R.attr.listDivider))
                }
                sheetRoot.addView(divider)

                lateinit var sheetAdapter: RecyclerView.Adapter<RecyclerView.ViewHolder>
                fun refreshHeader() {
                    titleView.text = getString(R.string.selected_nodes_sheet_title, items.size)
                }
                refreshHeader()

                val recycler = RecyclerView(this@ProfileSelectActivity).apply {
                    layoutManager = LinearLayoutManager(this@ProfileSelectActivity)
                    clipToPadding = false
                    setPadding(dp2px(8), dp2px(4), dp2px(8), dp2px(8))
                    val maxH = (resources.displayMetrics.heightPixels * 0.55f).toInt()
                    val desiredH = if (items.size > 6) maxH else ViewGroup.LayoutParams.WRAP_CONTENT
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredH)
                }

                sheetAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                        val row = LayoutInflater.from(parent.context)
                            .inflate(R.layout.layout_balancer_node_item, parent, false)
                        return object : RecyclerView.ViewHolder(row) {}
                    }

                    override fun getItemCount(): Int = items.size

                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                        val entity = items[position]
                        val row = holder.itemView
                        val priorityIndex = row.findViewById<TextView>(R.id.priority_index)
                        val nodeName = row.findViewById<TextView>(R.id.node_name)
                        val tierBadge = row.findViewById<TextView>(R.id.tier_badge)
                        val nodeProtocol = row.findViewById<TextView>(R.id.node_protocol)
                        val nodeGroupMeta = row.findViewById<TextView>(R.id.node_group_meta)
                        val nodeStatus = row.findViewById<TextView>(R.id.node_status)
                        val removeButton = row.findViewById<ImageButton>(R.id.remove_button)
                        val dragHandle = row.findViewById<ImageView>(R.id.drag_handle)

                        (priorityIndex.parent as? View)?.isVisible = false
                        tierBadge.isVisible = false
                        dragHandle.isVisible = false

                        nodeName.text = entity.displayName()
                        nodeProtocol.text = entity.typeLabel(nodeProtocol.context)
                        nodeProtocol.setTextColor(row.context.getProtocolColor(entity.type))

                        val groupName = groupNames[entity.groupId]?.takeIf { it.isNotBlank() }
                        nodeGroupMeta.isVisible = groupName != null
                        nodeGroupMeta.text = if (groupName != null) " · $groupName" else ""

                        when (entity.status) {
                            1 -> {
                                val ping = entity.ping
                                if (ping > 0) {
                                    val color = when {
                                        ping < 300 -> row.context.getColour(R.color.material_green_500)
                                        ping < 800 -> Color.parseColor("#FFA000")
                                        else -> row.context.getColour(R.color.material_red_500)
                                    }
                                    nodeStatus.isVisible = true
                                    nodeStatus.text = "$ping ms"
                                    nodeStatus.setTextColor(color)
                                } else {
                                    nodeStatus.isVisible = false
                                }
                            }
                            2, 3 -> {
                                nodeStatus.isVisible = true
                                nodeStatus.setText(R.string.unavailable)
                                nodeStatus.setTextColor(row.context.getColour(R.color.material_red_500))
                            }
                            else -> nodeStatus.isVisible = false
                        }

                        removeButton.setOnClickListener {
                            val idx = holder.bindingAdapterPosition
                            if (idx !in items.indices) return@setOnClickListener
                            val removed = items.removeAt(idx)
                            selectedIds.remove(removed.id)
                            currentConfigurationFragment()?.unselectMultiProfile(removed.id)
                            sheetAdapter.notifyItemRemoved(idx)
                            updateBottomBar()
                            if (items.isEmpty()) {
                                dialog.dismiss()
                            } else {
                                refreshHeader()
                            }
                        }
                    }
                }
                recycler.adapter = sheetAdapter
                sheetRoot.addView(recycler)

                clearBtn.setOnClickListener {
                    items.clear()
                    selectedIds.clear()
                    currentConfigurationFragment()?.clearMultiSelection()
                    updateBottomBar()
                    dialog.dismiss()
                }

                dialog.setContentView(sheetRoot)
                SmoothMotion.run { dialog.showSmooth() }
            }
        }
    }

    override fun returnProfile(profileId: Long) {
        setResult(RESULT_OK, Intent().apply {
            putExtra(EXTRA_PROFILE_ID, profileId)
        })
        finish()
    }

    override fun onProfileToggled(profileId: Long, isSelected: Boolean, totalSelected: Int) {
        if (isSelected) {
            selectedIds.add(profileId)
        } else {
            selectedIds.remove(profileId)
        }
        updateBottomBar()
    }

    override fun onMultiSelectionChanged(selectedIds: Collection<Long>) {
        this.selectedIds.clear()
        this.selectedIds.addAll(selectedIds)
        updateBottomBar()
    }
}