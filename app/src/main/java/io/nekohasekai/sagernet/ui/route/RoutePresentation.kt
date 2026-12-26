package io.nekohasekai.sagernet.ui.route

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.text.bold
import androidx.core.text.color
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.databinding.LayoutRoutePresetBinding
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.dp2pxf
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.route.RuleSets
import io.nekohasekai.sagernet.route.RouteTarget
import io.nekohasekai.sagernet.utils.PackageCache

internal fun readableOn(color: Int, surface: Int): Int {
    val target = if (ColorUtils.calculateLuminance(surface) > 0.179) Color.BLACK else Color.WHITE
    for (step in 0..10) {
        val shade = ColorUtils.blendARGB(color, target, step / 10f)
        if (ColorUtils.calculateContrast(shade, surface) >= 4.5) return shade
    }
    return target
}

internal fun View.tintedBackground(color: Int, radius: Int, opacity: Int = 28) {
    background = GradientDrawable().apply {
        cornerRadius = dp2pxf(radius)
        setColor(ColorUtils.setAlphaComponent(color, opacity))
    }
}

internal fun TextView.bindAction(rule: RuleEntity, action: String, surface: Int, target: RouteTarget?) {
    val (label, tint) = when {
        action == "reject" || (action == "route" && rule.outbound == -2L) ->
            context.getString(R.string.route_block) to R.color.color_route_block
        action != "route" && action != "bypass" -> {
            val index = resources.getStringArray(R.array.rr_action_values).indexOf(action)
            (resources.getStringArray(R.array.rr_action_entries).getOrNull(index) ?: action) to R.color.color_route_config
        }
        rule.outbound == -1L -> context.getString(R.string.direct) to R.color.color_route_direct
        rule.outbound == 0L -> context.getString(R.string.route_proxy) to R.color.color_route_proxy
        target == null -> context.getString(R.string.rl_missing) to android.R.color.holo_orange_dark
        target.emptyGroup -> context.getString(R.string.route_target_group, target.name) to android.R.color.holo_orange_dark
        else -> target.name to R.color.color_route_config
    }
    text = label
    val base = ContextCompat.getColor(context, tint)
    tintedBackground(base, 18)
    setTextColor(readableOn(base, ColorUtils.blendARGB(surface, base, 28f / 255)))
}

internal class PresetAdapter : BaseAdapter() {
    data class Item(val title: Int, val info: Int, val icon: Int, val tint: Int)

    private val items = listOf(
        Item(R.string.rl_domestic, R.string.rl_domestic_info, R.drawable.solar_transfer_horizontal_linear, R.color.color_route_direct),
        Item(R.string.rl_foreign, R.string.rl_foreign_info, R.drawable.solar_global_linear, R.color.color_route_proxy),
        Item(R.string.route_opt_block_ads, R.string.rl_ads_info, R.drawable.solar_shield_linear, R.color.color_route_block),
        Item(R.string.google_preset_play, R.string.rl_play_info, R.drawable.solar_cloud_download_linear, R.color.color_route_proxy),
        Item(R.string.google_preset_fcm, R.string.rl_fcm_info, R.drawable.solar_bell_ring_linear, R.color.color_route_direct),
    )

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val binding = convertView?.let { LayoutRoutePresetBinding.bind(it) }
            ?: LayoutRoutePresetBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val item = items[position]
        binding.label.setText(item.title)
        binding.description.setText(item.info)
        binding.symbol.apply {
            val tint = ContextCompat.getColor(context, item.tint)
            setImageResource(item.icon)
            tintedBackground(tint, 20)
            setColorFilter(readableOn(tint, context.getColorAttr(com.google.android.material.R.attr.colorSurface)))
        }
        return binding.root
    }
}

private fun RuleSummary.Entry.displayValue(preview: Boolean): String = when (label) {
    R.string.apps -> {
        val name = PackageCache.loadLabel(value)
        if (name == value) name else "$name · $value"
    }
    R.string.rr_rule_set -> if (preview) RuleSets.previewLabel(value) else value
    else -> value
}

internal fun RuleSummary.previewText(context: Context): String = preview.joinToString("\n") {
    context.getString(it.label) + "  " + it.displayValue(true).replace('\n', ' ')
}

private fun Context.groupTitle(label: Int, count: Int) = getString(R.string.rl_heading, getString(label), count)

internal fun RuleSummary.expandedText(context: Context, titleColor: Int) = SpannableStringBuilder().apply {
    for ((label, group) in entries.groupBy { it.label }) {
        if (isNotEmpty()) append("\n\n")
        color(titleColor) { bold { append(context.groupTitle(label, group.size)) } }
        for (entry in group) append("\n").append(entry.displayValue(false))
    }
}

internal fun RuleSummary.showDetails(context: Context, title: CharSequence) {
    // Bind visible rows only, even for rule sets with thousands of matches.
    val rows = buildList {
        for ((label, group) in entries.groupBy { it.label }) {
            add(RuleSummary.Entry(0, context.groupTitle(label, group.size)))
            addAll(group)
        }
    }
    val dialog = MaterialAlertDialogBuilder(context)
    val list = RecyclerView(dialog.context).apply {
        layoutManager = LinearLayoutManager(context)
        isVerticalScrollBarEnabled = true
        setPadding(dp2px(24), dp2px(8), dp2px(24), dp2px(8))
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = rows.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int): RecyclerView.ViewHolder {
                val text = TextView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setTextColor(context.getColorAttr(android.R.attr.textColorPrimary))
                    textSize = 15f
                }
                return object : RecyclerView.ViewHolder(text) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = rows[position]
                val heading = row.label == 0
                (holder.itemView as TextView).apply {
                    setPadding(0, dp2px(if (heading) 14 else 6), 0, dp2px(6))
                    setTypeface(null, if (heading) Typeface.BOLD else Typeface.NORMAL)
                    setTextIsSelectable(!heading)
                    text = row.displayValue(false)
                }
            }
        }
    }
    dialog.setTitle(title)
        .setView(list)
        .setPositiveButton(R.string.close, null)
        .show()
}
