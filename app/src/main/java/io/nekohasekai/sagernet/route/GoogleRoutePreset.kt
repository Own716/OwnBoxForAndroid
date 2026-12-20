package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.database.RuleEntity
import moe.matsuri.nb4a.utils.listByLineOrComma

/** Only used when the user explicitly adds a preset. Saved rows are ordinary editable rules. */
internal enum class GoogleRoutePreset(
    private val outbound: Long,
    private val domains: List<String>,
    private val relatedPackages: Set<String>,
) {
    PLAY(
        0L,
        listOf(
            "domain:xn--ngstr-lra8j.com", "domain:xn--ngstr-cn-8za9o.com", "domain:googleapis.cn",
            "domain:play.googleapis.com", "domain:play.google.com", "domain:market.android.com",
            "domain:android.clients.google.com", "domain:android.apis.google.com",
            "domain:playstoregatewayadapter-pa.googleapis.com", "domain:dl.google.com",
            "domain:dl-ssl.google.com", "domain:ggpht.com", "domain:gvt1-cn.com", "domain:gvt2-cn.com",
        ) + (1..9).map { "domain:gvt$it.com" },
        setOf("com.android.vending"),
    ),
    // Only match FCM transport hosts, never all Play services traffic or all TCP/443.
    FCM(
        -1L,
        listOf(
            "full:mtalk.google.com", "full:mtalk4.google.com",
            "full:mtalk-staging.google.com", "full:mtalk-dev.google.com",
        ) + (1..8).map { "full:alt$it-mtalk.google.com" },
        setOf("com.google.android.gms"),
    );

    private val hosts = domains.map { it.substringAfter(':') }
    private val matchSet = domains.map { it.removePrefix("domain:") }.toSet()

    sealed interface Result {
        data class Add(val rule: RuleEntity) : Result
        data class Existing(val rule: RuleEntity) : Result
        data class Conflict(val rule: RuleEntity) : Result
    }

    /** Recheck the current rows in the insert transaction, including after confirmation. */
    fun plan(name: String, rules: List<RuleEntity>, confirmed: RuleEntity? = null): Result {
        rules.firstOrNull(::sameMatch)?.let { return Result.Existing(it) }
        val conflict = rules.firstOrNull(::overlaps)
        if (conflict != null && conflict != confirmed) return Result.Conflict(conflict)
        // Put the requested preset before broad bypass rules without rewriting existing rows.
        val first = rules.minOfOrNull { it.userOrder } ?: 1L
        check(first != Long.MIN_VALUE)
        return Result.Add(rule(name, first - 1))
    }

    fun rule(name: String, order: Long) = RuleEntity(
        name = name, userOrder = order, enabled = true,
        domains = domains.joinToString("\n"), outbound = outbound,
    )

    // Compare the match itself. Switching the outbound, renaming, moving or disabling
    // a preset must never cause a second tap to overwrite it or install a duplicate.
    fun sameMatch(rule: RuleEntity): Boolean =
        rule.packages.isEmpty() && rule.config.isBlank() &&
            rule.ip.isBlank() && rule.ruleset.isBlank() && rule.source.isBlank() &&
            rule.port.isBlank() && rule.sourcePort.isBlank() && rule.network.isBlank() && rule.protocol.isBlank() &&
            rule.domains.listByLineOrComma().map { it.lowercase().removePrefix("domain:") }.toSet() == matchSet

    fun overlaps(rule: RuleEntity): Boolean {
        if (!rule.enabled) return false
        if (rule.packages.any { it in relatedPackages }) return true
        if (rule.domains.listByLineOrComma().any(::overlapsEntry)) return true
        if (rule.ruleset.listByLineOrComma().any(::overlapsEntry)) return true
        if (rule.config.isBlank()) return false
        return runCatching {
            val config = RouteRuleEditor.json(rule.config)
            RouteRuleEditor.values(config, "domain").any { matchesHost(it.lowercase()) } ||
                RouteRuleEditor.values(config, "domain_suffix").any { matchesSuffix(it.lowercase()) } ||
                RouteRuleEditor.values(config, "domain_keyword").any { word -> hosts.any { word.lowercase() in it } } ||
                config.has("domain_regex") || RouteRuleEditor.values(config, "rule_set").any(::overlapsEntry)
        }.getOrDefault(true)
    }

    private fun overlapsEntry(entry: String): Boolean {
        val value = entry.lowercase()
        return when {
            value.startsWith("full:") -> matchesHost(value.substringAfter(':'))
            value.startsWith("keyword:") -> hosts.any { it.contains(value.substringAfter(':')) }
            value.startsWith("regexp:") -> true
            value.startsWith("geosite") || ".srs" in value -> "google" in value || "firebase" in value
            else -> matchesSuffix(value.removePrefix("domain:"))
        }
    }

    private fun matchesHost(host: String) = hosts.any { host == it || (this == PLAY && host.endsWith(".$it")) }

    private fun matchesSuffix(suffix: String): Boolean {
        val domain = suffix.trim('.')
        return matchesHost(domain) || hosts.any { it.endsWith(".$domain") }
    }
}
