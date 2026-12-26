package io.nekohasekai.sagernet

import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.route.RouteRuleEditor as Editor
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.makeSingBoxRule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RouteRuleEditorTest {
    @Test fun resolveValidationProvidesOnlyAvailableBuiltInServers() {
        val standard = setOf("dns-local", "dns-direct", "dns-remote")
        for (fake in listOf(false, true)) {
            val expected = if (fake) standard + "dns-fake" else standard
            for (tag in standard + setOf("dns-fake", "dns-typo", "local")) {
                val json = """{"action":"resolve","server":"$tag","route_only":true}"""
                val rule = RuleEntity(domains = "example.org", config = json)
                val config = JSONObject(Editor.validationConfig(rule, fake))
                val servers = config.getJSONObject("dns").getJSONArray("servers")
                val tags = (0 until servers.length()).map {
                    val server = servers.getJSONObject(it)
                    assertEquals("local", server.getString("type"))
                    server.getString("tag")
                }
                assertEquals(expected, tags.toSet())
                assertEquals(expected.size, tags.size)
                val projected = config.getJSONObject("route").getJSONArray("rules").getJSONObject(0)
                assertEquals(tag, projected.getString("server"))
                assertTrue(projected.getBoolean("route_only"))
                assertFalse(projected.has("outbound"))
                assertEquals(json, rule.config)
            }
        }
        val inherited = RuleEntity(domains = "example.org", config = """{"action":"resolve"}""")
        assertFalse(JSONObject(Editor.validationConfig(inherited, true)).has("dns"))
    }

    @Test fun resolveServerBelongsToTheOuterInvertedActionOnly() {
        val children = listOf("a.test", "b.test").map { name ->
            SingBoxOptions.Rule_DefaultOptions().apply {
                domain = listOf(name)
                Editor.applyAction(this, """{"action":"resolve","server":"dns-direct","invert":true}""")
            }
        }
        val group = JSONObject(Editor.invertedGroup(children)!!.asMap())
        assertEquals("dns-direct", group.getString("server"))
        for (i in children.indices) assertFalse(group.getJSONArray("rules").getJSONObject(i).has("server"))
    }

    @Test fun routeOnlyStaysOptInAndBelongsToResolveAction() {
        val original = """{"action":"resolve","strategy":"prefer_ipv4","invert":true}"""
        val config = Editor.change(original, "route_only", true)
        val rule = RuleEntity(domains = "example.org", config = config)
        assertTrue(Editor.problems(rule).isEmpty())
        val result = JSONObject(Editor.validationConfig(rule)).getJSONObject("route").getJSONArray("rules").getJSONObject(0)
        assertTrue(result.getBoolean("route_only"))
        assertEquals("prefer_ipv4", result.getString("strategy"))
        val children = listOf("one.test", "two.test").map { name ->
            SingBoxOptions.Rule_DefaultOptions().apply {
                domain = listOf(name)
                Editor.applyAction(this, config)
            }
        }
        val group = JSONObject(Editor.invertedGroup(children)!!.asMap())
        assertTrue(group.getBoolean("route_only"))
        assertFalse(group.getJSONArray("rules").getJSONObject(0).has("route_only"))
        val disabled = Editor.change(config, "route_only", false)
        assertFalse(JSONObject(disabled).has("route_only"))
        assertTrue(Editor.problems(rule.copy(config = Editor.change(config, "action", "route"))).any { it.field == "route_only" })
    }

    @Test fun wireGuardAndTailscaleAreValidSniffersAndProtocolMatchers() {
        val names = "wireguard\ntailscale-disco"
        val config = Editor.change("""{"action":"sniff"}""", "sniffer", names)
        assertTrue(Editor.problems(RuleEntity(network = "udp", config = config)).isEmpty())
        assertTrue(Editor.problems(RuleEntity(protocol = names)).isEmpty())
        assertTrue(Editor.problems(RuleEntity(protocol = "invalid-protocol")).isNotEmpty())
    }

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test fun fieldEditsPreserveCustomJsonAndOtherState() {
        val original = """{"domain_regex":["a{1,3}\\.example"],"future_match":{"value":7},"invert":true}"""
        val changed = Editor.change(original, "domain_suffix", "example.com\nexample.org")
        assertEquals(7, JSONObject(changed).getJSONObject("future_match").getInt("value"))
        assertEquals("a{1,3}\\.example", Editor.text(changed, "domain_regex"))
        val removed = JSONObject(Editor.change(changed, "domain_suffix", ""))
        assertFalse(removed.has("domain_suffix")); assertTrue(removed.getBoolean("invert"))
        assertEquals(original, RuleEntity(config = original).copy(name = "renamed").config)
    }

    @Test fun addressesPortsAndRangesValidateWithoutDns() {
        listOf("192.0.2.1", "10.0.0.0/8", "2001:db8::/32", "::1").forEach { assertTrue(it, Editor.address(it)) }
        listOf("example.com", "999.0.0.1", "1.2.3", "10.0.0.1/33", "::1/129", "[::1]").forEach { assertFalse(it, Editor.address(it)) }
        listOf("0", "65535", "80:443", ":443", "1024:").forEach { assertTrue(it, Editor.portOrRange(it)) }
        listOf("-1", "65536", "443:80", ":", "abc", "1:2:3").forEach { assertFalse(it, Editor.portOrRange(it)) }
    }

    @Test fun advancedFieldsAndActionOptionsAreValidated() {
        assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"action":"reject","method":"reply","no_drop":true}""")).isEmpty())
        val bad = Editor.problems(RuleEntity(ip = "300.0.0.1", port = "65536", config = """{"action":"reject","method":"drop","no_drop":true}"""))
        assertEquals(setOf("ip_cidr", "port", "method"), bad.map { it.field }.toSet())
        assertTrue(Editor.problems(RuleEntity(config = "{}")).any { it.error == Editor.Error.EMPTY })
        assertTrue(Editor.problems(RuleEntity(config = "[]")).any { it.error == Editor.Error.JSON })
        assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"action":"sniff","strategy":"ipv4_only"}""")).any { it.field == "strategy" })
        for (key in listOf("override_destination", "process_path", "wifi_ssid", "reject_method")) {
            assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"$key":"kept"}""")).any { it.error == Editor.Error.UNSUPPORTED })
        }
    }

    @Test fun unknownSetsAndInboundAreNotSilentlyAccepted() {
        assertTrue(Editor.problems(RuleEntity(domains = "geosite:cn", config = """{"rule_set":["geosite:cn"]}""")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"rule_set":["unknown"]}""")).any { it.field == "rule_set" })
        assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"inbound":["desktop-tun"]}""")).any { it.field == "inbound" })
        assertTrue(Editor.problems(RuleEntity(ruleset = "rssite:https://example.com/list.srs")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(ruleset = "rssite:http://example.com/list.srs")).any { it.field == "rule_set" })
        assertTrue(Editor.problems(RuleEntity(ruleset = "local:custom.srs")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(ruleset = "local:geoip-lite.db")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(ruleset = "local:custom.srs", config = """{"rule_set":["local-custom"]}""")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(domains = "example.com", config = """{"rule_set":["local:custom.srs"]}""")).isEmpty())
        assertTrue(Editor.problems(RuleEntity(ruleset = "local:")).any { it.field == "rule_set" })
        assertTrue(Editor.problems(RuleEntity(ruleset = "local:../escape.srs")).any { it.field == "rule_set" })
    }

    @Test fun routeProjectionUsesActionAndOutboundSemantics() {
        for ((id, expected) in listOf(0L to "proxy", -1L to "bypass", 42L to "proxy")) {
            val rule = Editor.validationConfig(RuleEntity(domains = "full:example.com", outbound = id))
            val projected = JSONObject(rule).getJSONObject("route").getJSONArray("rules").getJSONObject(0)
            assertEquals(expected, projected.getString("outbound")); assertEquals("example.com", projected.getJSONArray("domain").getString(0))
        }
        for (action in listOf("sniff", "resolve", "reject", "hijack-dns", "route-options")) {
            val r = SingBoxOptions.Rule_DefaultOptions().apply { outbound = "actual-node-tag" }
            Editor.applyAction(r, """{"action":"$action"}""")
            val projected = JSONObject(r.asMap())
            assertEquals(action, projected.getString("action")); assertFalse(projected.has("outbound"))
        }
        assertEquals("reject", Editor.action("{\"action\":\"route\"}", -2L))
        val rejected = JSONObject(Editor.validationConfig(RuleEntity(domains = "example.com", outbound = -2, config = "{\"action\":\"route\"}")))
            .getJSONObject("route").getJSONArray("rules").getJSONObject(0)
        assertEquals("reject", rejected.getString("action")); assertFalse(rejected.has("outbound"))
    }

    @Test fun inversionWrapsLegacyAlternativesOnceWithoutNestedActions() {
        val domain = SingBoxOptions.Rule_DefaultOptions().apply { domain_suffix = listOf("example.com"); outbound = "node-42"; _hack_custom_config = "{\"invert\":true}" }
        val ip = SingBoxOptions.Rule_DefaultOptions().apply { ip_cidr = listOf("192.0.2.0/24"); outbound = "node-42"; _hack_custom_config = "{\"invert\":true}" }
        val combined = JSONObject(Editor.invertedGroup(listOf(domain, ip))!!.asMap())
        assertEquals("or", combined.getString("mode")); assertTrue(combined.getBoolean("invert")); assertEquals("node-42", combined.getString("outbound"))
        val children = combined.getJSONArray("rules")
        for (i in 0 until children.length()) for (key in listOf("action", "outbound", "invert")) assertFalse(children.getJSONObject(i).has(key))
        assertNull(Editor.invertedGroup(listOf(domain)))
        domain._hack_custom_config = ""; ip._hack_custom_config = ""
        assertNull(Editor.invertedGroup(listOf(domain, ip)))
    }

    @Test fun editorContractsKeepDatabaseBackupAndServiceScope() {
        val source = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/RouteSettingsActivity.kt").readText()
        assertTrue(source.contains("?.copy()")); assertTrue(source.contains("newTestSingBoxInstance")); assertFalse(source.contains(".start()"))
        assertTrue(source.indexOf("RouteRuleEditor.problems(candidate)") < source.indexOf("ProfileManager.createRule(candidate)"))
        assertTrue(source.contains("saveAndExit(true)")); assertTrue(source.contains("SagerNet.reloadService()")); assertTrue(source.contains("registerChangeListener(this)"))
        val db = sourceFile("src/main/java/io/nekohasekai/sagernet/database/SagerDatabase.kt").readText()
        assertTrue(db.contains("version = 10")); assertFalse(db.contains("fallbackToDestructiveMigration"))
        val entity = sourceFile("src/main/java/io/nekohasekai/sagernet/database/RuleEntity.kt").readText()
        assertTrue(entity.contains("var config: String")); assertFalse(entity.contains("routeProfile"))
        val builder = sourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertTrue(builder.contains("RouteRuleEditor.applyAction(ruleObj, rule.config)")); assertTrue(builder.contains("RouteRuleEditor.invertedGroup(generatedSubRules)"))
        assertTrue(builder.contains("SagerDatabase.rulesDao.enabledRules()")); assertTrue(builder.contains("DataStore.globalMode"))
    }

    @Test fun routeRulesSplitInlineDomainsAndRuleSetsIntoOrWithoutOverwriting() {
        val target = SingBoxOptions.Rule_DefaultOptions().apply {
            makeSingBoxRule(listOf("example.com", "full:exact.example.com"), false)
        }
        val config = """{"domain_suffix":["extra.example.org","example.com"],"domain":["chat.example.net"],"action":"route","invert":true}"""
        Editor.mergeDomainMatchersInto(target, config)
        assertEquals(listOf("example.com", "extra.example.org"), target.domain_suffix)
        assertEquals(listOf("exact.example.com", "chat.example.net"), target.domain)

        target._hack_custom_config = config
        Editor.stripDomainMatchFromCustomConfig(target)
        val cleaned = JSONObject(target._hack_custom_config!!)
        assertFalse(cleaned.has("domain_suffix"))
        assertFalse(cleaned.has("domain"))
        assertTrue(cleaned.getBoolean("invert"))
        assertEquals("route", cleaned.getString("action"))

        val builder = sourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertTrue(builder.contains("val domainRulesetSubRule = Rule_DefaultOptions().apply"))
        assertTrue(builder.contains("val ipRulesetSubRule = Rule_DefaultOptions().apply"))
        assertTrue(builder.contains("RouteRuleEditor.mergeDomainMatchersInto(this, rule.config)"))
        assertTrue(builder.contains("RouteRuleEditor.stripDomainMatchFromCustomConfig(ruleObj)"))
    }

    @Test fun dnsServerEnforcesOutboundIsolationAndStripsFromRouteJson() {
        assertEquals(setOf(Editor.DNS_SERVER_LOCAL), Editor.allowedDnsServers("route", -1L))
        assertEquals(setOf(Editor.DNS_SERVER_REMOTE), Editor.allowedDnsServers("route", 0L))
        assertEquals(setOf(Editor.DNS_SERVER_REMOTE), Editor.allowedDnsServers("route", 42L))
        assertTrue(Editor.allowedDnsServers("route", -2L).isEmpty())
        for (act in listOf("reject", "sniff", "resolve", "hijack-dns", "route-options")) {
            assertTrue(act, Editor.allowedDnsServers(act, -1L).isEmpty())
            assertTrue(act, Editor.allowedDnsServers(act, 0L).isEmpty())
        }

        // Valid overrides resolve; cross-outbound or unknown values return null
        val directLocal = """{"dns_server":"dns-local"}"""
        val proxyRemote = """{"dns_server":"dns-remote"}"""
        assertEquals("dns-local", Editor.resolveDnsServerOverride(directLocal, "route", -1L))
        assertNull(Editor.resolveDnsServerOverride(directLocal, "route", 0L))
        assertNull(Editor.resolveDnsServerOverride(directLocal, "route", 42L))
        assertNull(Editor.resolveDnsServerOverride(directLocal, "reject", -1L))
        assertEquals("dns-remote", Editor.resolveDnsServerOverride(proxyRemote, "route", 0L))
        assertEquals("dns-remote", Editor.resolveDnsServerOverride(proxyRemote, "route", 42L))
        assertNull(Editor.resolveDnsServerOverride(proxyRemote, "route", -1L))
        assertNull(Editor.resolveDnsServerOverride("""{"dns_server":"dns-fake"}""", "route", 0L))

        // problems() flags cross-outbound as ACTION_OPTIONS and unknown as VALUE
        assertTrue(Editor.problems(RuleEntity(domains = "a.cn", outbound = -1L, config = directLocal)).isEmpty())
        assertTrue(Editor.problems(RuleEntity(domains = "a.com", outbound = 0L, config = proxyRemote)).isEmpty())
        assertEquals(
            Editor.Error.ACTION_OPTIONS,
            Editor.problems(RuleEntity(domains = "a.com", outbound = 0L, config = directLocal)).single { it.field == Editor.DNS_SERVER_FIELD }.error,
        )
        assertEquals(
            Editor.Error.ACTION_OPTIONS,
            Editor.problems(RuleEntity(domains = "a.cn", outbound = -1L, config = proxyRemote)).single { it.field == Editor.DNS_SERVER_FIELD }.error,
        )
        assertEquals(
            Editor.Error.VALUE,
            Editor.problems(RuleEntity(domains = "a.cn", outbound = -1L, config = """{"dns_server":"dns-direct"}""")).single { it.field == Editor.DNS_SERVER_FIELD }.error,
        )

        // sanitizeDnsServer clears mismatched entries and keeps valid/other fields intact
        assertEquals("", Editor.sanitizeDnsServer(directLocal, "route", 0L))
        val mixed = """{"domain_suffix":["a.cn"],"dns_server":"dns-local"}"""
        val sanitized = JSONObject(Editor.sanitizeDnsServer(mixed, "route", 0L))
        assertFalse(sanitized.has(Editor.DNS_SERVER_FIELD))
        assertEquals("a.cn", sanitized.getJSONArray("domain_suffix").getString(0))
        assertEquals(mixed, Editor.sanitizeDnsServer(mixed, "route", -1L))

        // applyAction() and validationConfig() always strip dns_server
        val routeOnly = SingBoxOptions.Rule_DefaultOptions().apply { outbound = "direct" }
        Editor.applyAction(routeOnly, directLocal)
        assertNull(routeOnly._hack_custom_config)

        val routeMixed = SingBoxOptions.Rule_DefaultOptions().apply { outbound = "direct" }
        Editor.applyAction(routeMixed, """{"domain_suffix":["a.cn"],"invert":true,"dns_server":"dns-local"}""")
        val cleaned = JSONObject(routeMixed._hack_custom_config!!)
        assertFalse(cleaned.has(Editor.DNS_SERVER_FIELD))
        assertTrue(cleaned.getBoolean("invert"))

        val validated = JSONObject(Editor.validationConfig(RuleEntity(domains = "a.cn", outbound = -1L, config = directLocal)))
            .getJSONObject("route").getJSONArray("rules").getJSONObject(0)
        assertFalse(validated.has(Editor.DNS_SERVER_FIELD))
    }

    @Test fun supportsDnsRuleMatchesConfigBuilderEligibility() {
        assertTrue(Editor.supportsDnsRule(RuleEntity(domains = "example.cn", outbound = -1L)))
        assertTrue(Editor.supportsDnsRule(RuleEntity(domains = "geosite:cn", outbound = -1L)))
        assertTrue(Editor.supportsDnsRule(RuleEntity(config = """{"domain_suffix":["example.cn"]}""", outbound = -1L)))
        assertTrue(Editor.supportsDnsRule(RuleEntity(ruleset = "rssite:https://example.com/cn.srs", outbound = -1L)))
        assertTrue(Editor.supportsDnsRule(RuleEntity(packages = setOf("com.example.app"), outbound = 0L)))

        assertFalse(Editor.supportsDnsRule(RuleEntity(ip = "192.0.2.1/32", outbound = -1L)))
        assertFalse(Editor.supportsDnsRule(RuleEntity(ip = "geoip:cn", outbound = -1L)))
        assertFalse(Editor.supportsDnsRule(RuleEntity(packages = setOf("com.example.app"), port = "443", outbound = 0L)))
        assertFalse(Editor.supportsDnsRule(RuleEntity(domains = "example.cn", config = """{"invert":true}""", outbound = -1L)))
        assertFalse(Editor.supportsDnsRule(RuleEntity(domains = "example.cn", outbound = -2L)))
        assertFalse(Editor.supportsDnsRule(RuleEntity(domains = "example.cn", config = """{"action":"reject"}""", outbound = -1L)))
    }

    @Test fun backupCodecPreservesDnsServerAndLoadsLegacyRules() {
        val modern = RuleEntity(name = "direct-local", domains = "example.cn", outbound = -1L, config = """{"dns_server":"dns-local"}""")
        val encoded = io.nekohasekai.sagernet.utils.BackupCodec.ruleToJson(modern)
        val decoded = io.nekohasekai.sagernet.utils.BackupCodec.ruleFromJson(encoded)
        assertEquals(modern.config, decoded.config)
        assertEquals("dns-local", Editor.resolveDnsServerOverride(decoded.config, "route", decoded.outbound))

        val legacyJson = JSONObject().put("name", "legacy").put("domains", "example.com").put("outbound", 0L)
        val legacyDecoded = io.nekohasekai.sagernet.utils.BackupCodec.ruleFromJson(legacyJson)
        assertEquals("", legacyDecoded.config)
        assertNull(Editor.resolveDnsServerOverride(legacyDecoded.config, "route", legacyDecoded.outbound))
    }

    @Test fun dnsServerPickerReflectsActiveFakeDnsWithoutHidingProxyOption() {
        assertEquals(R.array.rr_dns_server_direct_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(-1L, true))
        assertEquals(R.array.rr_dns_server_direct_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(-1L, false))
        assertEquals(R.array.rr_dns_server_proxy_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(0L, true))
        assertEquals(R.array.rr_dns_server_proxy_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(42L, true))
        assertEquals(R.array.rr_dns_server_proxy_remote_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(0L, false))
        assertEquals(R.array.rr_dns_server_proxy_remote_entries, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerEntriesRes(42L, false))

        assertEquals(R.array.rr_dns_server_direct_values, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerValuesRes(-1L))
        assertEquals(R.array.rr_dns_server_proxy_values, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerValuesRes(0L))
        assertEquals(R.array.rr_dns_server_proxy_values, io.nekohasekai.sagernet.ui.route.RouteRulePreferences.dnsServerValuesRes(42L))

        assertTrue(io.nekohasekai.sagernet.fmt.shouldUseFakeDns(enableFakeDns = true, forTest = false, serviceMode = Key.MODE_VPN, proxyApps = false, bypass = false))
        assertFalse(io.nekohasekai.sagernet.fmt.shouldUseFakeDns(enableFakeDns = false, forTest = false, serviceMode = Key.MODE_VPN, proxyApps = false, bypass = false))
        assertFalse(io.nekohasekai.sagernet.fmt.shouldUseFakeDns(enableFakeDns = true, forTest = false, serviceMode = Key.MODE_PROXY, proxyApps = false, bypass = false))

        val prefsSource = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/route/RouteRulePreferences.kt").readText()
        assertTrue(prefsSource.contains("shouldUseFakeDns("))
        assertTrue(prefsSource.contains("dnsPref.entries?.map { it.toString() } != targetEntries.toList()"))
    }
}
