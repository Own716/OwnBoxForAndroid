package io.nekohasekai.sagernet.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.ServiceCategory
import io.nekohasekai.sagernet.utils.ServiceStatusItem
import io.nekohasekai.sagernet.utils.ServiceTestState
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible

class ServiceDiagnosticsAdapter(
    private val context: android.content.Context,
    private val allItems: MutableList<ServiceStatusItem>,
    private val onStatsChanged: ((unlocked: Int, blocked: Int, other: Int) -> Unit)? = null,
    private val onItemClick: (ServiceStatusItem) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_HEADER = 0
        private const val TYPE_ITEM = 1

    }

    sealed class DisplayEntry {
        data class Header(
            val title: String,
            val count: Int,
            val iconRes: Int,
            val color: Int
        ) : DisplayEntry()

        data class Item(val service: ServiceStatusItem) : DisplayEntry()
    }

    private var currentCategory: ServiceCategory = ServiceCategory.ALL
    private val displayEntries = mutableListOf<DisplayEntry>()

    init {
        rebuildDisplayEntries()
    }

    fun getCurrentCategoryItems(): List<ServiceStatusItem> {
        return if (currentCategory == ServiceCategory.ALL) {
            allItems.toList()
        } else {
            allItems.filter { it.category == currentCategory }
        }
    }

    fun filterByCategory(category: ServiceCategory) {
        currentCategory = category
        rebuildDisplayEntries()
        notifyDataSetChanged()
    }

    fun updateItem(item: ServiceStatusItem) {
        rebuildDisplayEntries()
        notifyDataSetChanged()
    }

    fun updateAll() {
        rebuildDisplayEntries()
        notifyDataSetChanged()
    }

    private fun rebuildDisplayEntries() {
        val filtered = getCurrentCategoryItems()

        val unlockedList = mutableListOf<ServiceStatusItem>()
        val blockedList = mutableListOf<ServiceStatusItem>()
        val otherList = mutableListOf<ServiceStatusItem>()

        for (item in filtered) {
            when (item.state) {
                ServiceTestState.AVAILABLE -> unlockedList.add(item)
                ServiceTestState.UNAVAILABLE -> blockedList.add(item)
                else -> otherList.add(item)
            }
        }

        // Notify top dashboard stats based on allItems
        val allUnlocked = allItems.count { it.state == ServiceTestState.AVAILABLE }
        val allBlocked = allItems.count { it.state == ServiceTestState.UNAVAILABLE }
        val allOther = allItems.size - allUnlocked - allBlocked
        onStatsChanged?.invoke(allUnlocked, allBlocked, allOther)

        displayEntries.clear()

        // 1. Unlocked Group (✓ 已完成)
        if (unlockedList.isNotEmpty()) {
            displayEntries.add(
                DisplayEntry.Header(
                    title = context.getString(R.string.msg_complete, unlockedList.size),
                    count = unlockedList.size,
                    iconRes = R.drawable.ic_baseline_check_circle_24,
                    color = R.color.panel_teal
                )
            )
            for (item in unlockedList) {
                displayEntries.add(DisplayEntry.Item(item))
            }
        }

        // 2. Blocked Group (✗ 未解锁)
        if (blockedList.isNotEmpty()) {
            displayEntries.add(
                DisplayEntry.Header(
                    title = context.getString(R.string.msg_blocked, blockedList.size),
                    count = blockedList.size,
                    iconRes = R.drawable.ic_baseline_cancel_24,
                    color = R.color.panel_danger
                )
            )
            for (item in blockedList) {
                displayEntries.add(DisplayEntry.Item(item))
            }
        }

        // 3. Other Group (待检测 / 其他)
        if (otherList.isNotEmpty()) {
            val title = if (otherList.all { it.state == ServiceTestState.IDLE }) {
                context.getString(R.string.msg_pending, otherList.size)
            } else {
                context.getString(R.string.msg_pending_other, otherList.size)
            }
            displayEntries.add(
                DisplayEntry.Header(
                    title = title,
                    count = otherList.size,
                    iconRes = R.drawable.ic_baseline_info_24,
                    color = R.color.panel_amber
                )
            )
            for (item in otherList) {
                displayEntries.add(DisplayEntry.Item(item))
            }
        }
    }

    override fun getItemViewType(position: Int): Int {
        return when (displayEntries[position]) {
            is DisplayEntry.Header -> TYPE_HEADER
            is DisplayEntry.Item -> TYPE_ITEM
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_HEADER) {
            val view = inflater.inflate(R.layout.item_diagnostics_section_header, parent, false)
            HeaderViewHolder(view)
        } else {
            val view = inflater.inflate(R.layout.item_service_diagnostics, parent, false)
            ItemViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = displayEntries[position]) {
            is DisplayEntry.Header -> (holder as HeaderViewHolder).bind(entry)
            is DisplayEntry.Item -> (holder as ItemViewHolder).bind(
                entry.service,
                displayEntries.getOrNull(position - 1) !is DisplayEntry.Item,
                displayEntries.getOrNull(position + 1) !is DisplayEntry.Item
            )
        }
    }

    override fun getItemCount(): Int = displayEntries.size

    inner class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivIcon = itemView.findViewById<ImageView>(R.id.iv_section_icon)
        private val tvTitle = itemView.findViewById<TextView>(R.id.tv_section_title)

        fun bind(header: DisplayEntry.Header) {
            ivIcon.setImageResource(header.iconRes)
            val color = ContextCompat.getColor(itemView.context, header.color)
            ivIcon.setColorFilter(color)
            tvTitle.text = header.title
            tvTitle.setTextColor(color)
        }
    }

    inner class ItemViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val rootCard = itemView.findViewById<MaterialCardView>(R.id.card_service_root)
        private val layoutRowBg = itemView.findViewById<LinearLayout>(R.id.layout_service_row_bg)
        private val viewRowDivider = itemView.findViewById<View>(R.id.view_row_divider)
        private val icon = itemView.findViewById<ImageView>(R.id.service_icon)
        private val tvName = itemView.findViewById<TextView>(R.id.tv_service_name)
        private val tvSub = itemView.findViewById<TextView>(R.id.tv_service_sub)
        private val layoutStatusBadge = itemView.findViewById<LinearLayout>(R.id.layout_status_badge)
        private val viewStatusDot = itemView.findViewById<View>(R.id.view_status_dot)
        private val pbBadgeTesting = itemView.findViewById<ProgressBar>(R.id.pb_badge_testing)
        private val tvBadge = itemView.findViewById<TextView>(R.id.tv_service_badge)
        private val btnRefresh = itemView.findViewById<FrameLayout>(R.id.btn_item_refresh)

        fun bind(item: ServiceStatusItem, first: Boolean, last: Boolean) {
            val context = itemView.context
            val density = context.resources.displayMetrics.density

            tvName.text = if (item.id == "bilibili") context.getString(R.string.msg_bilitv) else item.name
            icon.setImageResource(item.iconRes)
            tvSub.text = if (item.state == ServiceTestState.TESTING) context.getString(R.string.panel_testing) else item.subtitle

            tvSub.isVisible = item.state != ServiceTestState.IDLE
            val radius = 16f * density
            rootCard.shapeAppearanceModel = rootCard.shapeAppearanceModel.toBuilder()
                .setTopLeftCornerSize(if (first) radius else 0f)
                .setTopRightCornerSize(if (first) radius else 0f)
                .setBottomLeftCornerSize(if (last) radius else 0f)
                .setBottomRightCornerSize(if (last) radius else 0f)
                .build()
            layoutRowBg.setBackgroundResource(
                when {
                    first && last -> R.drawable.bg_diag_group_single
                    first -> R.drawable.bg_diag_group_top
                    last -> R.drawable.bg_diag_group_bottom
                    else -> R.drawable.bg_diag_group_middle
                }
            )
            viewRowDivider.isVisible = !last
            btnRefresh.contentDescription = context.getString(R.string.panel_test_scope, tvName.text)
            btnRefresh.isEnabled = item.state != ServiceTestState.TESTING

            fun createBadge(color: Int): GradientDrawable {
                val fillColor = Color.argb(
                    24,
                    Color.red(color),
                    Color.green(color),
                    Color.blue(color)
                )
                val strokeColor = Color.argb(
                    44,
                    Color.red(color),
                    Color.green(color),
                    Color.blue(color)
                )
                return GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 999f * density
                    setColor(fillColor)
                    setStroke((1f * density).toInt().coerceAtLeast(1), strokeColor)
                }
            }

            fun setDot(color: Int) {
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
                viewStatusDot.background = dot
            }

            when (item.state) {
                ServiceTestState.TESTING -> {
                    viewStatusDot.visibility = View.GONE
                    pbBadgeTesting.visibility = View.VISIBLE
                    tvBadge.setText(R.string.panel_testing)
                    tvBadge.setTextColor(ContextCompat.getColor(context, R.color.panel_blue))
                    layoutStatusBadge.background = createBadge(ContextCompat.getColor(context, R.color.panel_blue))
                }
                ServiceTestState.AVAILABLE -> {
                    viewStatusDot.visibility = View.VISIBLE
                    pbBadgeTesting.visibility = View.GONE
                    setDot(ContextCompat.getColor(context, R.color.panel_teal))
                    tvBadge.setText(R.string.panel_done)
                    tvBadge.setTextColor(ContextCompat.getColor(context, R.color.panel_teal))
                    layoutStatusBadge.background = createBadge(ContextCompat.getColor(context, R.color.panel_teal))
                }
                ServiceTestState.RESTRICTED -> {
                    viewStatusDot.visibility = View.VISIBLE
                    pbBadgeTesting.visibility = View.GONE
                    setDot(ContextCompat.getColor(context, R.color.panel_amber))
                    tvBadge.text = context.getString(R.string.msg_regional)
                    tvBadge.setTextColor(ContextCompat.getColor(context, R.color.panel_amber))
                    layoutStatusBadge.background = createBadge(ContextCompat.getColor(context, R.color.panel_amber))
                }
                ServiceTestState.UNAVAILABLE -> {
                    viewStatusDot.visibility = View.VISIBLE
                    pbBadgeTesting.visibility = View.GONE
                    setDot(ContextCompat.getColor(context, R.color.panel_danger))
                    tvBadge.setText(R.string.panel_blocked)
                    tvBadge.setTextColor(ContextCompat.getColor(context, R.color.panel_danger))
                    layoutStatusBadge.background = createBadge(ContextCompat.getColor(context, R.color.panel_danger))
                }
                ServiceTestState.IDLE -> {
                    viewStatusDot.visibility = View.VISIBLE
                    pbBadgeTesting.visibility = View.GONE
                    setDot(ContextCompat.getColor(context, R.color.panel_muted))
                    tvBadge.setText(R.string.panel_wait)
                    tvBadge.setTextColor(ContextCompat.getColor(context, R.color.panel_muted))
                    layoutStatusBadge.background = createBadge(ContextCompat.getColor(context, R.color.panel_muted))
                }
            }

            val clickAction = View.OnClickListener {
                if (item.state != ServiceTestState.TESTING) {
                    onItemClick(item)
                }
            }
            btnRefresh.setOnClickListener(clickAction)
            rootCard.setOnClickListener(clickAction)
        }
    }
}
