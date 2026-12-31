package io.nekohasekai.sagernet.ui.profile

import android.content.Context
import android.view.LayoutInflater
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.fmt.internal.BalancerCountries
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.fmt.internal.NodeNameFilter
import io.nekohasekai.sagernet.ktx.dp2px
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.utils.IpRiskParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.Locale

internal enum class NodeFilterUse(val title: Int, val help: Int, val subscription: Boolean = false) {
    INCLUDE(R.string.node_filter_include, R.string.node_include_help),
    EXCLUDE(R.string.balancer_exclusions, R.string.balancer_exclusions_help),
    TIER(R.string.node_filter_tier, R.string.node_tier_help),
    SUB_INCLUDE(R.string.node_filter_include, R.string.subscription_nodes_help, true),
    SUB_EXCLUDE(R.string.balancer_exclusions, R.string.subscription_nodes_help, true),
}

internal fun Context.filterLabel(saved: Set<String>, pattern: String): String {
    @Suppress("DEPRECATION")
    val locale = resources.configuration.locale
    return listOfNotNull(
        saved.takeIf { it.isNotEmpty() }?.sorted()?.joinToString("、", limit = 3, truncated = "…") {
            Locale("", it).getDisplayCountry(locale).ifBlank { it }
        },
        pattern.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
}

internal fun Preference.bindNodeFilter(
    use: NodeFilterUse,
    result: BalancerMemberResolver.ResolutionResult,
    saved: Set<String>,
    pattern: String,
    onApply: (Set<String>, String) -> Unit,
) {
    val exclude = use == NodeFilterUse.EXCLUDE
    val candidates = if (exclude) result.exclusionCandidates else result.inclusionCandidates
    val invalid = if (exclude) result.excludeRegexInvalid else result.includeRegexInvalid
    isEnabled = true
    summary = when {
        invalid -> context.getString(R.string.balancer_exclusions_invalid)
        saved.isEmpty() && pattern.isBlank() -> context.getString(
            if (exclude) R.string.balancer_exclusions_none else R.string.node_filter_all
        )
        else -> context.getString(
            if (exclude) R.string.node_exclude_summary else R.string.node_include_summary,
            context.filterLabel(saved, pattern),
            if (exclude) result.excludedCount else result.inclusionMatchedCount,
        )
    }
    setOnPreferenceClickListener {
        context.showNodeFilter(use, candidates, saved, pattern, onApply)
        true
    }
}

internal fun Context.showNodeFilter(
    use: NodeFilterUse,
    pool: List<BalancerMemberResolver.FilterCandidate>,
    saved: Set<String>,
    pattern: String,
    onApply: (Set<String>, String) -> Unit,
) {
    val builder = MaterialAlertDialogBuilder(this)
    val ctx = builder.context
    val exclude = use == NodeFilterUse.EXCLUDE || use == NodeFilterUse.SUB_EXCLUDE
    val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_balancer_exclusions, null)
    val search = view.findViewById<EditText>(R.id.exclusion_search)
    val list = view.findViewById<LinearLayout>(R.id.exclusion_countries)
    val noResults = view.findViewById<TextView>(R.id.exclusion_no_results)
    val toggle = view.findViewById<TextView>(R.id.exclusion_regex_toggle)
    val regex = view.findViewById<EditText>(R.id.exclusion_regex)
    val status = view.findViewById<TextView>(R.id.exclusion_status)
    view.findViewById<TextView>(R.id.exclusion_help).setText(use.help)
    if (!exclude) regex.setHint(R.string.node_include_example)
    val counts = pool.groupingBy { it.country }.eachCount()
    @Suppress("DEPRECATION")
    val locale = ctx.resources.configuration.locale
    // Previously selected regions stay editable even when this subscription has no matches.
    val present = (counts.keys + saved).filterTo(mutableSetOf()) { it.isNotEmpty() }
    // Already-filtered local subscriptions cannot tell us all regions available upstream.
    val regions = if (use.subscription) Locale.getISOCountries().toSet() else present
    val names = regions.associateWith {
        Locale("", it).getDisplayCountry(locale).ifBlank { it }
    }
    val chosen = saved.toMutableSet()
    regex.setText(pattern)
    val scope = MainScope()
    var previewJob: Job? = null
    val dialog = builder.setTitle(use.title)
        .setView(view)
        .setPositiveButton(android.R.string.ok) { _, _ ->
            val draft = regex.text.toString()
            if (chosen != saved || draft != pattern) onApply(chosen.toSet(), draft)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .setOnDismissListener { scope.cancel() }
        .create()

    fun preview(typing: Boolean = false) {
        previewJob?.cancel()
        val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        confirm.isEnabled = false
        val selected = chosen.toSet()
        val expression = regex.text.toString().let { if (use.subscription) it.trim() else it }
        previewJob = scope.launch {
            if (typing) delay(180)
            val matched = withContext(Dispatchers.Default) {
                val rules = NodeNameFilter(selected, expression, ignoreCase = use.subscription)
                if (rules.invalidRegex) return@withContext null
                if (!rules.active) return@withContext if (exclude) 0 else pool.size
                pool.count { node ->
                    ensureActive()
                    rules.matches(node.name, node.country)
                }
            }
            val invalid = matched == null
            val empty = pool.isNotEmpty() && use == NodeFilterUse.EXCLUDE && matched == pool.size
            status.text = when {
                invalid -> ctx.getString(R.string.balancer_exclusions_invalid)
                empty -> ctx.getString(R.string.balancer_exclusions_empty)
                use.subscription && pool.isEmpty() -> ctx.getString(R.string.subscription_nodes_new)
                use.subscription -> ctx.getString(
                    if (exclude) R.string.subscription_nodes_exclude else R.string.subscription_nodes_include,
                    pool.size, matched,
                )
                !exclude -> ctx.getString(R.string.node_filter_matches, pool.size, matched)
                else -> ctx.getString(R.string.balancer_exclusions_progress, pool.size, matched, pool.size - requireNotNull(matched))
            }
            status.setTextColor(ctx.getColorAttr(if (invalid || empty) com.google.android.material.R.attr.colorError else android.R.attr.textColorPrimary))
            confirm.isEnabled = !invalid && !empty
        }
    }

    val collator = Collator.getInstance(locale)
    val order = names.keys.sortedWith { a, b -> collator.compare(names[a], names[b]) }
    val rows = mutableMapOf<String, CheckBox>()
    fun filter(query: String) {
        val visible = if (query.isBlank() && present.isNotEmpty()) present + chosen
            else BalancerCountries.search(query, names)
        list.removeAllViews()
        order.filter { it in visible }.forEach { code ->
            val row = rows.getOrPut(code) {
                CheckBox(ctx).apply {
                    minHeight = dp2px(48)
                    textSize = 16f
                    text = "${IpRiskParser.countryCodeToFlagEmoji(code)}  ${names[code]}  (${counts[code] ?: 0})"
                    isChecked = code in chosen
                    setOnCheckedChangeListener { _, checked ->
                        if (checked) chosen.add(code) else chosen.remove(code)
                        preview()
                    }
                }
            }
            list.addView(row, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        noResults.isVisible = visible.isEmpty()
        noResults.setText(if (names.isEmpty()) R.string.balancer_exclusions_unknown else R.string.balancer_exclusions_no_results)
    }
    search.doAfterTextChanged { filter(it.toString()) }
    filter("")
    fun showRegex(expand: Boolean) {
        regex.isVisible = expand
        toggle.setText(if (!expand && regex.text.isNotBlank()) R.string.balancer_exclusions_regex_on
            else R.string.balancer_exclusions_regex)
        val arrow = if (expand) R.drawable.ic_baseline_keyboard_arrow_up_24 else R.drawable.ic_baseline_keyboard_arrow_down_24
        toggle.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, arrow, 0)
    }
    showRegex(NodeNameFilter(saved, pattern).invalidRegex)
    toggle.setOnClickListener { showRegex(!regex.isVisible) }
    regex.doAfterTextChanged { preview(typing = true) }
    dialog.setOnShowListener { preview() }
    dialog.show()
}
