package io.nekohasekai.sagernet.ui.route

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.route.RouteRuleEditor
import io.nekohasekai.sagernet.route.RuleSets
import moe.matsuri.nb4a.utils.listByLineOrComma

/** A read-only presentation of the original fields. Never serialized back to the rule. */
internal class RuleSummary(rule: RuleEntity) {
    data class Entry(val label: Int, val value: String)

    private val json = runCatching { RouteRuleEditor.json(rule.config) }.getOrNull()
    val action = json?.optString("action").orEmpty().ifBlank { "route" }
    val entries = buildList {
        fun addField(label: Int, value: String) {
            if (value.isNotBlank()) add(Entry(label, value))
        }
        fun legacy(label: Int, text: String) {
            if (text.isNotBlank()) text.listByLineOrComma().forEach { addField(label, it) }
        }
        for (value in rule.domains.listByLineOrComma()) {
            when {
                value.startsWith("geosite:") || value.startsWith("geosite-") -> addField(R.string.rr_rule_set, value)
                value.startsWith("full:") -> addField(R.string.rr_domain, value.drop(5))
                value.startsWith("keyword:") -> addField(R.string.rr_domain_keyword, value.drop(8))
                value.startsWith("regexp:") -> addField(R.string.rl_regex, value.drop(7))
                else -> addField(R.string.rr_domain_suffix, value.removePrefix("domain:"))
            }
        }
        if (json == null) addField(R.string.rl_raw, rule.config)
        else for (key in json.keys()) {
            if (key == "action") continue // Represented by the action badge.
            val label = labels[key]
            when {
                label == null -> addField(R.string.rl_raw, key + " = " + json.opt(key))
                key in RouteRuleEditor.lists -> {
                    val items = runCatching { RouteRuleEditor.values(json, key) }.getOrNull()
                    if (items == null) addField(R.string.rl_raw, key + " = " + json.opt(key))
                    else items.forEach { addField(label, it) }
                }
                else -> addField(label, json.optString(key))
            }
        }
        for (value in rule.ip.listByLineOrComma()) {
            val set = value.startsWith("geoip:") || value.startsWith("geoip-")
            addField(if (set) R.string.rr_rule_set else R.string.rr_ip_cidr, value)
        }
        if (rule.ruleset.isNotBlank()) {
            RuleSets.entries(rule.ruleset).forEach { addField(R.string.rr_rule_set, it) }
        }
        rule.packages.forEach { addField(R.string.apps, it) }
        legacy(R.string.rr_source_ip_cidr, rule.source)
        legacy(R.string.rl_port, rule.port)
        legacy(R.string.rl_source_port, rule.sourcePort)
        legacy(R.string.rl_network, rule.network)
        legacy(R.string.rr_protocol, rule.protocol)
    }
    val useDialog = entries.size > 50 || entries.sumOf { it.value.length } > 2400 ||
        entries.any { it.value.length > 320 || '\n' in it.value }
    val preview = entries.take(3)
    val hasAbbreviatedPreview = preview.any { it.label == R.string.rr_rule_set && RuleSets.isUrl(it.value) }
    val remaining = entries.size - preview.size
    val remainingLabel = if (entries.asSequence().drop(3).all {
            it.label == R.string.rr_domain || it.label == R.string.rr_domain_suffix
        }) R.string.rl_domains else R.string.rl_remaining

    companion object {
        private val labels = mapOf(
            "domain" to R.string.rr_domain, "domain_suffix" to R.string.rr_domain_suffix,
            "domain_keyword" to R.string.rr_domain_keyword, "domain_regex" to R.string.rl_regex,
            "network_type" to R.string.route_rule_network_type,
            "network_is_expensive" to R.string.route_rule_network_is_expensive,
            "ip_is_private" to R.string.rr_ip_is_private,
            "source_ip_is_private" to R.string.rr_source_ip_is_private,
            "ip_version" to R.string.rr_ip_version, "inbound" to R.string.rr_inbound,
            "sniffer" to R.string.rr_sniffer, "invert" to R.string.rr_invert,
            "method" to R.string.rr_method, "strategy" to R.string.rr_strategy,
            "no_drop" to R.string.rr_no_drop, "route_only" to R.string.rr_route_only,
            "override_address" to R.string.rr_override_address,
            "override_port" to R.string.rr_override_port,
            RouteRuleEditor.DNS_SERVER_FIELD to R.string.rr_dns_server,
        )
    }
}
