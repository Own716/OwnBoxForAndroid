package io.nekohasekai.sagernet.ui.route

import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.RuleEntity
import org.junit.Assert.*
import org.junit.Test

class RuleSummaryTest {
    @Test fun threeMatchesStayComplete() {
        val summary = RuleSummary(RuleEntity(domains = "domain:example.net,full:foo.example.net\nkeyword:site"))
        assertEquals(listOf(R.string.rr_domain_suffix, R.string.rr_domain, R.string.rr_domain_keyword), summary.preview.map { it.label })
        assertEquals(0, summary.remaining)
        assertFalse(summary.useDialog)
    }

    @Test fun noMutationOrLossWhenCollapsingMixedFields() {
        val domains = (1..23).joinToString("\n") { "domain:d$it.example" }
        val rule = RuleEntity(domains = domains, packages = linkedSetOf("org.a", "org.b"))
        val copy = rule.copy()
        val summary = RuleSummary(rule)
        assertEquals(22, summary.remaining)
        assertEquals(R.string.rl_remaining, summary.remainingLabel)
        assertEquals("org.b", summary.entries.last().value)
        assertEquals("d23.example", summary.entries[22].value)
        assertFalse(summary.useDialog)
        assertEquals(copy, rule)
        assertEquals(R.string.rl_domains, RuleSummary(rule.copy(packages = emptySet())).remainingLabel)
    }

    @Test fun largeRulesHaveScrollableDetails() {
        val summary = RuleSummary(RuleEntity(domains = (1..1000).joinToString(",") { "d$it.example" }))
        assertEquals(997, summary.remaining)
        assertTrue(summary.useDialog)
        assertEquals("d1000.example", summary.entries.last().value)
        assertTrue(RuleSummary(RuleEntity(domains = "regexp:" + "a".repeat(500))).useDialog)
    }

    @Test fun advancedConditionsKeepCommasAndUnknownKeys() {
        val summary = RuleSummary(RuleEntity(config = """{"domain_regex":["a{2,3}"],"network_type":["wifi"],"action":"reject","extra":42}"""))
        assertEquals("reject", summary.action)
        assertTrue(summary.entries.contains(RuleSummary.Entry(R.string.rl_regex, "a{2,3}")))
        assertTrue(summary.entries.contains(RuleSummary.Entry(R.string.route_rule_network_type, "wifi")))
        assertTrue(summary.entries.contains(RuleSummary.Entry(R.string.rl_raw, "extra = 42")))
        assertEquals("{bad", RuleSummary(RuleEntity(config = "{bad")).entries.single().value)
    }

    @Test fun singleCustomUrlMarksAbbreviatedPreviewAndPreservesQueryCommas() {
        val url = "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/srs/sing-box/ip/telegram.srs?list=a,b"
        val summary = RuleSummary(RuleEntity(ruleset = url))
        assertEquals(1, summary.entries.size)
        assertEquals(url, summary.entries.single().value)
        assertEquals(0, summary.remaining)
        assertFalse(summary.useDialog)
        assertTrue(summary.hasAbbreviatedPreview)

        val builtin = RuleSummary(RuleEntity(ruleset = "geoip-cn"))
        assertEquals(listOf("geoip-cn"), builtin.entries.map { it.value })
        assertFalse(builtin.hasAbbreviatedPreview)
    }

    @Test fun dnsServerUsesLocalizedLabel() {
        val summary = RuleSummary(RuleEntity(domains = "example.cn", outbound = -1L, config = """{"dns_server":"dns-local"}"""))
        assertTrue(summary.entries.contains(RuleSummary.Entry(R.string.rr_dns_server, "dns-local")))
        assertFalse(summary.entries.any { it.label == R.string.rl_raw })
    }
}
