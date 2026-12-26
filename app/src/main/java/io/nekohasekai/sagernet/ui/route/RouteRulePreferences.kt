package io.nekohasekai.sagernet.ui.route

import android.text.InputType
import android.text.SpannableStringBuilder
import androidx.core.text.bold
import androidx.preference.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.fmt.shouldUseFakeDns
import io.nekohasekai.sagernet.route.RouteRuleEditor
import io.nekohasekai.sagernet.route.RuleSets
import io.nekohasekai.sagernet.ui.RouteSettingsActivity

/** JSON-backed preferences leave Room and the legacy binary backup contract untouched. */
class RouteRulePreferences(private val fragment: PreferenceFragmentCompat) {
    private var expanded = false
    private val context get() = fragment.requireContext()
    private fun pref(key: String) = fragment.findPreference<Preference>(key)!!

    companion object {
        val NETWORK_TYPES = listOf("wifi", "cellular", "ethernet", "other")
        private val BASIC_FIELDS = setOf("action", "method", "strategy", "route_only", "domain_suffix")

        internal fun dnsServerEntriesRes(outboundId: Long, useFakeDns: Boolean): Int = when {
            outboundId == -1L -> R.array.rr_dns_server_direct_entries
            useFakeDns -> R.array.rr_dns_server_proxy_entries
            else -> R.array.rr_dns_server_proxy_remote_entries
        }

        internal fun dnsServerValuesRes(outboundId: Long): Int =
            if (outboundId == -1L) R.array.rr_dns_server_direct_values else R.array.rr_dns_server_proxy_values
    }

    fun bind() {
        for (key in listOf(
            Key.ROUTE_DOMAIN, Key.ROUTE_IP, Key.ROUTE_SOURCE, Key.ROUTE_PORT,
            Key.ROUTE_SOURCE_PORT, Key.ROUTE_NETWORK, Key.ROUTE_PROTOCOL
        )) {
            (pref(key) as? EditTextPreference)?.setOnBindEditTextListener { edit ->
                edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                edit.isSingleLine = false
                edit.minLines = 3
                edit.maxLines = 10
            }
        }
        for (field in RouteRuleEditor.fields) {
            val preference = fragment.findPreference<Preference>("rr_$field") ?: continue
            if (preference is EditTextPreference) preference.setOnBindEditTextListener { edit ->
                edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                edit.isSingleLine = false
                edit.minLines = if (field in RouteRuleEditor.lists) 3 else 1
            }
            if (field == "network_type") continue
            preference.setOnPreferenceChangeListener { _, value ->
                try {
                    DataStore.serverConfig = RouteRuleEditor.change(DataStore.serverConfig, field, value)
                    DataStore.dirty = true
                    preferenceScreenState()
                    true
                } catch (_: Exception) {
                    val reason = if (runCatching { RouteRuleEditor.json(DataStore.serverConfig) }.isFailure)
                        R.string.rr_json_error else R.string.rr_value_error
                    MaterialAlertDialogBuilder(context).setTitle(R.string.rr_invalid)
                        .setMessage(context.getString(R.string.rr_problem, preference.title, context.getString(reason)))
                        .setPositiveButton(android.R.string.ok, null).show()
                    false
                }
            }
        }
        pref(Key.ROUTE_RULESET).setOnPreferenceClickListener {
            val currentList = RuleSets.entries(DataStore.routeRuleset)
            (fragment.activity as? RouteSettingsActivity)?.selectRuleSets?.launch(
                RuleSetPickerActivity.Request(currentList, DataStore.editingId)
            )
            true
        }
        pref("rr_network_type").setOnPreferenceClickListener {
            pickNetworkTypes()
            true
        }
        pref("rr_ruleset_auto_update").setOnPreferenceClickListener {
            RuleSetAutoUpdateDialog.show(context) {
                refresh()
            }
            true
        }
        pref("rr_toggle").setOnPreferenceClickListener {
            expanded = !expanded
            preferenceScreenState()
            true
        }
        expanded = countAdvancedSet() > 0
        refresh()
    }

    fun refresh() {
        if (!fragment.isAdded) return
        val obj = runCatching { RouteRuleEditor.json(DataStore.serverConfig) }.getOrNull()
        if (obj != null) {
            for (field in RouteRuleEditor.fields) {
                if (field == RouteRuleEditor.DNS_SERVER_FIELD) continue
                val preference = fragment.findPreference<Preference>("rr_$field") ?: continue
                when (preference) {
                    is SwitchPreferenceCompat -> preference.isChecked = obj.optBoolean(field)
                    is ListPreference -> preference.value = RouteRuleEditor.text(DataStore.serverConfig, field)
                    is EditTextPreference -> preference.text = RouteRuleEditor.text(DataStore.serverConfig, field)
                }
            }
        }
        updateRuleSetSummary()
        updateNetworkTypeSummary()
        pref("rr_ruleset_auto_update").summary = RuleSets.formatUpdateInterval(context, DataStore.rulesUpdateInterval)
        preferenceScreenState()
    }

    private fun updateRuleSetSummary() {
        val entries = RuleSets.entries(DataStore.routeRuleset)
        pref(Key.ROUTE_RULESET).summary = if (entries.isEmpty()) {
            context.getString(androidx.preference.R.string.not_set)
        } else {
            val shown = entries.take(3)
            if (shown.any { RuleSets.isUrl(it) }) {
                SpannableStringBuilder().apply {
                    shown.forEachIndexed { index, entry ->
                        if (index > 0) append("\n\n")
                        if (RuleSets.isUrl(entry)) {
                            bold { append(RuleSets.shortName(entry)) }
                            append("\n").append(entry)
                        } else {
                            append(RuleSets.shortName(entry))
                        }
                    }
                    if (entries.size > 3) append("\n…")
                }
            } else {
                val text = shown.joinToString("\n") { RuleSets.shortName(it) }
                if (entries.size > 3) "$text\n…" else text
            }
        }
    }

    private fun updateNetworkTypeSummary() {
        val obj = runCatching { RouteRuleEditor.json(DataStore.serverConfig) }.getOrNull()
        val values = if (obj != null) RouteRuleEditor.values(obj, "network_type") else emptyList()
        val labels = context.resources.getStringArray(R.array.route_rule_network_type_entries)
        val names = values.map { v ->
            val idx = NETWORK_TYPES.indexOf(v)
            if (idx >= 0 && idx < labels.size) labels[idx] else v
        }
        pref("rr_network_type").summary = if (names.isEmpty()) {
            context.getString(androidx.preference.R.string.not_set)
        } else {
            names.joinToString(", ")
        }
    }

    private fun pickNetworkTypes() {
        val obj = runCatching { RouteRuleEditor.json(DataStore.serverConfig) }.getOrNull()
        val current = if (obj != null) RouteRuleEditor.values(obj, "network_type") else emptyList()
        val checked = BooleanArray(NETWORK_TYPES.size) { NETWORK_TYPES[it] in current }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.route_rule_network_type)
            .setMultiChoiceItems(R.array.route_rule_network_type_entries, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val selected = NETWORK_TYPES.filterIndexed { i, _ -> checked[i] }.joinToString("\n")
                DataStore.serverConfig = RouteRuleEditor.change(DataStore.serverConfig, "network_type", selected)
                DataStore.dirty = true
                updateNetworkTypeSummary()
                preferenceScreenState()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun countAdvancedSet(): Int {
        var count = 0
        for (legacyKey in listOf(
            DataStore.routeSource, DataStore.routePort, DataStore.routeSourcePort,
            DataStore.routeNetwork, DataStore.routeProtocol
        )) {
            if (legacyKey.isNotBlank()) count++
        }
        val obj = runCatching { RouteRuleEditor.json(DataStore.serverConfig) }.getOrNull() ?: return count + 1
        for (field in obj.keys()) {
            if (field in BASIC_FIELDS) continue
            if (field in RouteRuleEditor.booleans) {
                if (obj.optBoolean(field)) count++
            } else if (field in RouteRuleEditor.lists) {
                if (RouteRuleEditor.values(obj, field).isNotEmpty()) count++
            } else if (obj.optString(field).isNotBlank()) {
                count++
            }
        }
        return count
    }

    private fun currentOutboundId(): Long = when (DataStore.routeOutbound) {
        0 -> 0L
        1 -> -1L
        2 -> -2L
        else -> DataStore.routeOutboundRule
    }

    private fun currentRuleSnapshot(outboundId: Long): RuleEntity = RuleEntity(
        config = DataStore.serverConfig,
        domains = DataStore.routeDomain,
        ip = DataStore.routeIP,
        port = DataStore.routePort,
        sourcePort = DataStore.routeSourcePort,
        network = DataStore.routeNetwork,
        source = DataStore.routeSource,
        protocol = DataStore.routeProtocol,
        ruleset = DataStore.routeRuleset,
        outbound = outboundId,
        packages = DataStore.routePackages.split("\n").filter { it.isNotBlank() }.toSet(),
    )

    private fun preferenceScreenState() {
        pref("rr_advanced").isVisible = expanded
        pref("rr_config_section").isVisible = expanded
        val act = runCatching { RouteRuleEditor.json(DataStore.serverConfig).optString("action").ifBlank { "route" } }.getOrDefault("route")
        val outboundId = currentOutboundId()
        val sanitizedConfig = RouteRuleEditor.sanitizeDnsServer(DataStore.serverConfig, act, outboundId)
        if (sanitizedConfig != DataStore.serverConfig) {
            DataStore.serverConfig = sanitizedConfig
            DataStore.dirty = true
        }
        val advancedCount = countAdvancedSet()
        pref("rr_toggle").apply {
            title = if (advancedCount > 0) {
                context.getString(R.string.rl_heading, context.getString(R.string.rl_more), advancedCount)
            } else {
                context.getString(R.string.rl_more)
            }
            setSummary(if (expanded) R.string.rr_hide_advanced else R.string.rl_show)
            setIcon(if (expanded) R.drawable.ic_baseline_expand_less_24 else R.drawable.ic_baseline_expand_more_24)
        }
        pref(Key.ROUTE_OUTBOUND).isEnabled = act == "route"
        fragment.findPreference<ListPreference>("rr_${RouteRuleEditor.DNS_SERVER_FIELD}")?.let { dnsPref ->
            val allowed = RouteRuleEditor.allowedDnsServers(act, outboundId)
            dnsPref.isVisible = allowed.isNotEmpty()
            if (allowed.isNotEmpty()) {
                val useFakeDns = shouldUseFakeDns(
                    enableFakeDns = DataStore.enableFakeDns,
                    forTest = false,
                    serviceMode = DataStore.serviceMode,
                    proxyApps = DataStore.proxyApps,
                    bypass = DataStore.bypass,
                )
                val entriesRes = dnsServerEntriesRes(outboundId, useFakeDns)
                val valuesRes = dnsServerValuesRes(outboundId)
                val targetEntries = context.resources.getStringArray(entriesRes)
                val targetValues = context.resources.getStringArray(valuesRes)
                if (dnsPref.entries?.map { it.toString() } != targetEntries.toList() ||
                    dnsPref.entryValues?.map { it.toString() } != targetValues.toList()
                ) {
                    dnsPref.setEntries(entriesRes)
                    dnsPref.setEntryValues(valuesRes)
                }
                val currentVal = RouteRuleEditor.resolveDnsServerOverride(DataStore.serverConfig, act, outboundId).orEmpty()
                dnsPref.value = currentVal
                val idx = dnsPref.findIndexOfValue(currentVal).coerceAtLeast(0)
                val label = dnsPref.entries.getOrNull(idx)?.toString().orEmpty()
                dnsPref.summary = if (RouteRuleEditor.supportsDnsRule(currentRuleSnapshot(outboundId))) {
                    label
                } else {
                    context.getString(R.string.rr_dns_server_ineligible_summary, label)
                }
            }
        }
        // Preserve previously entered action options so changing actions never silently loses data.
        for ((field, applicable) in mapOf(
            "method" to (act == "reject"),
            "no_drop" to (act == "reject"),
            "strategy" to (act == "resolve"),
            "route_only" to (act == "resolve"),
            "sniffer" to (act == "sniff"),
            "override_address" to (act in setOf("route", "route-options")),
            "override_port" to (act in setOf("route", "route-options"))
        )) {
            pref("rr_$field").isVisible = applicable || runCatching { RouteRuleEditor.json(DataStore.serverConfig).has(field) }.getOrDefault(false)
        }
    }
}
