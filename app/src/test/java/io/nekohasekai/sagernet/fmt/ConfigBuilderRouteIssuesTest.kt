package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.IPv6Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression source-contract tests for Issue #88 fixes while keeping Smart Routing
 * (`SmartRouteRules` / `isSmartRouting`) and default speed test parameters intact.
 */
class ConfigBuilderRouteIssuesTest {

    private fun resolveSourceFile(relativeFromApp: String): File {
        val direct = File(relativeFromApp)
        if (direct.isFile) return direct
        val fromRoot = File("app", relativeFromApp)
        if (fromRoot.isFile) return fromRoot
        error("Unable to locate source file: $relativeFromApp (cwd=${File(".").absolutePath})")
    }

    @Test
    fun multicastRejectRuleOmitsSourceIpCidrAndDeadDnsProxyRulesAreRemoved() {
        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()

        val mcastIndex = text.indexOf("listOf(\"224.0.0.0/3\", \"ff00::/8\")")
        assertTrue("Expected multicast block rule in ConfigBuilder.kt", mcastIndex >= 0)
        val mcastWindow = text.substring(maxOf(0, mcastIndex - 200), minOf(text.length, mcastIndex + 200))
        assertFalse("Multicast reject rule must not include source_ip_cidr", mcastWindow.contains("source_ip_cidr"))

        // Hijack-DNS handles port 53 / dns protocol; dead mainProxyTag port-53 route rules should be gone
        assertFalse(
            "Dead DNS port 53 -> mainProxyTag rule should be removed",
            text.contains("port = listOf(53)\n                outbound = mainProxyTag") ||
                text.contains("protocol = listOf(\"dns\")\n                outbound = mainProxyTag"),
        )
    }

    @Test
    fun topRouteRulesAndPlayAndDomesticPriorityPreserveCustomRules() {
        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        val topRouteStart = text.indexOf("val topRouteRules =")
        assertTrue("Expected topRouteRules builder block", topRouteStart >= 0)

        val blockQuicIf = text.indexOf("if (DataStore.blockQuic)", topRouteStart)
        val sniffIf = text.indexOf("if (needSniff)", topRouteStart)
        val playSuffixAdd = text.indexOf("domain_suffix = GOOGLE_PLAY_DOMAIN_SUFFIXES", topRouteStart)
        val firstUserDirectLookup = text.indexOf("val firstUserDirectIdx =", topRouteStart)
        val smartDomesticGuard = text.indexOf("if (isSmartRouting)", topRouteStart)
        val domesticAdd = text.indexOf("domain_suffix = domesticCoreDomainSuffixes", smartDomesticGuard)

        assertTrue("Expected DataStore.blockQuic toggle guard", blockQuicIf >= 0)
        assertTrue("Expected needSniff guard in topRouteRules", sniffIf >= 0)
        assertFalse("Custom rejects must not jump ahead of earlier routes", text.contains("earlyRejectUserRules"))
        assertTrue("Smart routing alone may insert automatic Google Play rules",
            smartDomesticGuard > topRouteStart && playSuffixAdd > smartDomesticGuard &&
                text.substring(smartDomesticGuard, playSuffixAdd).contains("val googlePlayRouteRules = buildList"))
        assertTrue("Smart Play protection must stay before domestic bypass", firstUserDirectLookup > playSuffixAdd)
        assertTrue(text.contains("val globalMode = !forTest && DataStore.globalMode"))
        assertTrue("Unused custom route targets must not be built in global mode",
            text.contains("forTest || globalMode -> listOf()"))
        val dnsGuard = text.indexOf("if (isSmartRouting || globalMode)")
        assertTrue("Custom mode must not force Google DNS",
            dnsGuard >= 0 && text.indexOf("domain_suffix = GOOGLE_PLAY_DOMAIN_SUFFIXES") in dnsGuard until topRouteStart)
        assertTrue("Expected domesticCoreDomainSuffixes scoped to isSmartRouting", smartDomesticGuard >= 0 && domesticAdd > smartDomesticGuard)

        assertTrue("needSniff must precede Google Play rules", sniffIf < playSuffixAdd)
        assertTrue("Google Play protection must precede smart domestic fallback", playSuffixAdd < domesticAdd)
        assertTrue(
            "Normal and inverted rules must use the same ordered route list",
            text.contains("route.rules.add(invertedGroup)") && text.contains("route.rules.add(subRule)"),
        )
        assertTrue(
            "ConfigBuilder must sync rule_set download_detour tags against built outbounds",
            text.contains("syncRuleSetDownloadDetours(route.rule_set, availableOutboundTags, mainProxyTag)"),
        )
        assertTrue(
            "ConfigBuilder must answer HTTPS/SVCB DNS queries via predefined NOERROR action",
            text.contains("query_type = listOf(\"HTTPS\", \"SVCB\")") && text.contains("action = \"predefined\""),
        )
        assertFalse(
            "ConfigBuilder must not force tcp_fast_open=true globally",
            text.contains("_hack_config_map[\"tcp_fast_open\"] = true"),
        )
    }

    @Test
    fun mixedProbesRequireBothInboundAndProbeSource() {
        val scope = requireNotNull(LandingProbeScope.create(mixed = true, vpnPackage = "qa.vpn"))
        val route = scope.routeRule("main")
        val dns = scope.dnsRule()
        assertEquals(listOf(TAG_MIXED), route.inbound)
        assertEquals(listOf("127.0.0.2/32"), route.source_ip_cidr)
        assertEquals("main", route.outbound)
        assertEquals("dns-remote", dns.server)
        assertEquals(route.inbound, dns.inbound)
        assertEquals(route.source_ip_cidr, dns.source_ip_cidr)
        assertEquals(LANDING_IP_PROBE_DOMAINS, dns.domain)
        assertEquals(dns.domain + "cloudflare.com", route.domain)
    }

    @Test
    fun tunProbesRequireOurPackageAndCannotBecomeGlobal() {
        val scope = requireNotNull(LandingProbeScope.create(mixed = false, vpnPackage = "qa.vpn"))
        val route = scope.routeRule("group")
        val dns = scope.dnsRule()
        assertEquals(listOf("tun-in"), route.inbound)
        assertEquals(listOf("qa.vpn"), route.package_name)
        assertEquals(route.inbound, dns.inbound)
        assertEquals(route.package_name, dns.package_name)
        assertEquals("group", route.outbound)
        assertTrue(LandingProbeScope.create(false, null) == null)
        assertTrue(LandingProbeScope.create(false, " ") == null)
    }

    @Test
    fun downloadManagerRemovedFromRoutingRulesWhilePreservedInTunWhitelist() {
        val configBuilder = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        val profileManager = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/database/ProfileManager.kt").readText()
        val vpnService = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/bg/VpnService.kt").readText()

        assertFalse(
            "ConfigBuilder must not force com.android.providers.downloads into user rule packages",
            configBuilder.contains("com.android.providers.downloads"),
        )
        assertFalse(
            "Reading rules must not add or strip the user's DownloadManager package",
            profileManager.contains("com.android.providers.downloads"),
        )
        assertTrue(
            "VpnService TUN whitelist must keep DownloadManager allowed so Play Store downloads keep working",
            vpnService.contains("com.android.providers.downloads"),
        )
    }

    @Test
    fun groupSettingsUsesRawUrlTestPreferenceToAvoidBakingGlobalDefault() {
        val groupSettings = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/ui/GroupSettingsActivity.kt").readText()
        val dataStore = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()

        assertTrue(
            "GroupSettingsActivity must initialize groupUrlTestUrl from rawGroupUrlTestUrl(id)",
            groupSettings.contains("DataStore.groupUrlTestUrl = DataStore.rawGroupUrlTestUrl(id)"),
        )
        assertTrue(
            "DataStore.groupUrlTestUrl must fallback to DataStore.connectionTestURL when blank or default",
            dataStore.contains("stored.takeIf { it.isNotBlank() && it != defaultUrl } ?: connectionTestURL"),
        )
    }

    @Test
    fun echQueryDomainsExemptFromPredefinedHttpsBlockAndRoutedToDirectDns() {
        val outboundMaps: List<Map<String, Any?>> = listOf(
            // 1. Explicit ech.query_server_name (mixed case + trailing dot -> normalized)
            mapOf(
                "tag" to "proxy-explicit",
                "server" to "8.216.61.208",
                "tls" to mapOf(
                    "enabled" to true,
                    "server_name" to "cf.worker.example",
                    "ech" to mapOf(
                        "enabled" to true,
                        "query_server_name" to "WWW.Britannica.COM.",
                    ),
                ),
            ),
            // 2. Fallback to tls.server_name when query_server_name omitted
            mapOf(
                "tag" to "proxy-sni-fallback",
                "server" to "8.216.61.209",
                "tls" to mapOf(
                    "enabled" to true,
                    "server_name" to "cdn.example.org",
                    "ech" to mapOf("enabled" to true),
                ),
            ),
            // 3. Fallback to server when both query_server_name and tls.server_name omitted
            mapOf(
                "tag" to "proxy-server-fallback",
                "server" to "edge.example.net",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf("enabled" to true),
                ),
            ),
            // 4. Static ech.config as List<String> -> skipped
            mapOf(
                "tag" to "proxy-static-list",
                "server" to "static-list.example.com",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf(
                        "enabled" to true,
                        "config" to listOf("-----BEGIN ECH CONFIGS-----", "AAA="),
                    ),
                ),
            ),
            // 5. Static ech.config as String -> skipped
            mapOf(
                "tag" to "proxy-static-string",
                "server" to "static-str.example.com",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf(
                        "enabled" to true,
                        "config" to "-----BEGIN ECH CONFIGS-----\nAAA=",
                    ),
                ),
            ),
            // 6. Static ech.config_path -> skipped
            mapOf(
                "tag" to "proxy-static-path",
                "server" to "static-path.example.com",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf(
                        "enabled" to true,
                        "config_path" to "/data/local/tmp/ech.pem",
                    ),
                ),
            ),
            // 7. ech.enabled = false -> skipped
            mapOf(
                "tag" to "proxy-ech-disabled",
                "server" to "no-ech.example.com",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf("enabled" to false),
                ),
            ),
            // 8. tls.enabled = false -> skipped
            mapOf(
                "tag" to "proxy-tls-disabled",
                "server" to "no-tls.example.com",
                "tls" to mapOf(
                    "enabled" to false,
                    "ech" to mapOf("enabled" to true),
                ),
            ),
            // 9. IPv4 literal server without domain SNI -> skipped
            mapOf(
                "tag" to "proxy-ipv4-only",
                "server" to "8.216.61.208",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf("enabled" to true),
                ),
            ),
            // 10. IPv6 literal server without domain SNI -> skipped
            mapOf(
                "tag" to "proxy-ipv6-only",
                "server" to "[2606:4700::1]",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf("enabled" to true),
                ),
            ),
            // 11. Duplicate domain -> deduplicated
            mapOf(
                "tag" to "proxy-dup",
                "server" to "1.1.1.1",
                "tls" to mapOf(
                    "enabled" to true,
                    "ech" to mapOf(
                        "enabled" to true,
                        "query_server_name" to "www.britannica.com",
                    ),
                ),
            ),
        )

        val domains = extractEchQueryDomains(outboundMaps)
        assertEquals(listOf("www.britannica.com", "cdn.example.org", "edge.example.net"), domains)

        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        val predefinedIdx = text.indexOf("action = \"predefined\"")
        val echExtractIdx = text.indexOf("val echQueryDomains = extractEchQueryDomains(outboundMaps)")
        val echRuleIdx = text.indexOf("domain = echQueryDomains", echExtractIdx)
        val echDirectIdx = text.indexOf("server = \"dns-direct\"", echRuleIdx)

        assertTrue("Expected predefined HTTPS/SVCB DNS rule", predefinedIdx >= 0)
        assertTrue("Expected ECH domain extraction after predefined rule so add(0, ...) prepends before it", echExtractIdx > predefinedIdx)
        assertTrue("Expected ECH exemption rule referencing domain = echQueryDomains", echRuleIdx > echExtractIdx)
        assertTrue("Expected ECH exemption rule routed explicitly via server = \"dns-direct\"", echDirectIdx > echRuleIdx)
    }

    @Test
    fun extractDnsTargetsInCustomModeOnlyIncludesConfiguredServers() {
        val (customDirectDomains, customDirectIps) = extractDnsTargets(
            dnsList = listOf("quic://my-direct.example", "local", "hosts", "fakeip", "dhcp://auto", "223.5.5.5"),
            isRemote = false,
            ipv6Mode = IPv6Mode.ENABLE,
            includeDefaultPublicDns = false,
        )
        assertEquals(setOf("my-direct.example"), customDirectDomains)
        assertEquals(setOf("223.5.5.5/32"), customDirectIps)

        val (customRemoteDomains, customRemoteIps) = extractDnsTargets(
            dnsList = listOf("https://my-remote.example/dns-query", "https://[2606:4700:4700::1111]/dns-query"),
            isRemote = true,
            ipv6Mode = IPv6Mode.ENABLE,
            includeDefaultPublicDns = false,
        )
        assertEquals(setOf("my-remote.example"), customRemoteDomains)
        assertEquals(setOf("2606:4700:4700::1111/128"), customRemoteIps)
        assertFalse(customRemoteDomains.contains("dns.google"))
        assertFalse(customRemoteDomains.contains("cloudflare-dns.com"))
        assertFalse(customRemoteIps.contains("8.8.8.8/32"))
        assertFalse(customRemoteIps.contains("1.1.1.1/32"))

        // IPv6 mode filters formatted CIDRs
        val (_, v4OnlyIps) = extractDnsTargets(
            dnsList = listOf("1.1.1.1", "2606:4700:4700::1111"),
            isRemote = true,
            ipv6Mode = IPv6Mode.DISABLE,
            includeDefaultPublicDns = false,
        )
        assertEquals(setOf("1.1.1.1/32"), v4OnlyIps)
        val (_, v6OnlyIps) = extractDnsTargets(
            dnsList = listOf("1.1.1.1", "2606:4700:4700::1111"),
            isRemote = true,
            ipv6Mode = IPv6Mode.ONLY,
            includeDefaultPublicDns = false,
        )
        assertEquals(setOf("2606:4700:4700::1111/128"), v6OnlyIps)

        // Smart routing keeps full built-in public DNS protection
        val (smartDirectDomains, smartDirectIps) = extractDnsTargets(
            dnsList = emptyList(),
            isRemote = false,
            ipv6Mode = IPv6Mode.ENABLE,
            includeDefaultPublicDns = true,
        )
        assertTrue(smartDirectDomains.contains("dns.alidns.com"))
        assertTrue(smartDirectIps.contains("223.5.5.5/32"))

        val (smartRemoteDomains, smartRemoteIps) = extractDnsTargets(
            dnsList = emptyList(),
            isRemote = true,
            ipv6Mode = IPv6Mode.ENABLE,
            includeDefaultPublicDns = true,
        )
        assertTrue(smartRemoteDomains.contains("dns.google"))
        assertTrue(smartRemoteIps.contains("8.8.8.8/32"))
        assertTrue(smartRemoteIps.contains("1.1.1.1/32"))
    }

    @Test
    fun buildDnsHostsMapInCustomModeOnlyIncludesActiveBootstrapHosts() {
        val customOnly = buildDnsHostsMap(
            customHostsRaw = "my.host.example 192.0.2.10",
            activeDnsAddresses = listOf("quic://my-direct.example", "https://my-remote.example/dns-query"),
            includeAllBuiltinBootstrap = false,
        )
        assertEquals(setOf("my.host.example"), customOnly.keys)
        assertEquals(listOf("192.0.2.10"), customOnly["my.host.example"])

        val withGoogle = buildDnsHostsMap(
            customHostsRaw = "dns.google 198.51.100.8",
            activeDnsAddresses = listOf("https://dns.google/dns-query", "quic://my-direct.example"),
            includeAllBuiltinBootstrap = false,
        )
        assertEquals(setOf("dns.google"), withGoogle.keys)
        assertEquals(listOf("198.51.100.8"), withGoogle["dns.google"])

        val smartHosts = buildDnsHostsMap(
            customHostsRaw = "my.host.example 192.0.2.10",
            activeDnsAddresses = listOf("quic://my-direct.example"),
            includeAllBuiltinBootstrap = true,
        )
        assertTrue(smartHosts.containsKey("dns.google"))
        assertTrue(smartHosts.containsKey("dns.alidns.com"))
        assertEquals(listOf("192.0.2.10"), smartHosts["my.host.example"])
    }

    @Test
    fun customRouteEliminatesMulticastConflictAndTrailingTelegramFallback() {
        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()

        val loopbackStart = text.indexOf("\"127.0.0.0/8\",")
        assertTrue("Expected loopback direct rule", loopbackStart >= 0)
        val loopbackWindow = text.substring(loopbackStart, minOf(text.length, loopbackStart + 220))
        assertFalse("Top direct loopback rule must not include 224.0.0.0/4", loopbackWindow.contains("\"224.0.0.0/4\""))

        val mcastLiteral = "listOf(\"224.0.0.0/3\", \"ff00::/8\")"
        val firstMcast = text.indexOf(mcastLiteral)
        val secondMcast = text.indexOf(mcastLiteral, firstMcast + 1)
        val userRulesIdx = text.indexOf("val userRulesStartIndex =")
        assertTrue("Expected multicast reject rule before userRulesStartIndex", firstMcast in 0 until userRulesIdx)
        assertEquals("Multicast reject rule must appear only once", -1, secondMcast)

        val sniffBlockStart = text.indexOf("if (needSniff)")
        val sniffWindow = text.substring(sniffBlockStart, minOf(text.length, sniffBlockStart + 280))
        assertTrue("Sniff exemption for telegramDcIps must remain", sniffWindow.contains("ip_cidr = telegramDcIps") && sniffWindow.contains("invert = true"))

        val trailingTgGuard = text.indexOf("if (isSmartRouting) {\n                if (DataStore.blockQuic)")
        assertTrue("Trailing Telegram DC fallback must be guarded by isSmartRouting", trailingTgGuard >= 0)
        val trailingTgEnd = text.indexOf("if (DataStore.bypassLanInCore)", trailingTgGuard)
        assertTrue("Expected bypassLanInCore after Telegram DC guard", trailingTgEnd > trailingTgGuard)
        val trailingTgWindow = text.substring(trailingTgGuard, trailingTgEnd)
        assertTrue(trailingTgWindow.contains("ip_cidr = telegramDcIps") && trailingTgWindow.contains("outbound = mainProxyTag"))
    }

    @Test
    fun dnsDirectUsesBuiltinAndCustomDnsHostsBeforeLocalFallback() {
        val hosts = buildDnsHostsMap(
            customHostsRaw = "My.DoH.Example 1.2.3.4\nOnlyV6.DoH.Example 2001:db8::53",
            activeDnsAddresses = listOf(
                "quic://dns.alidns.com",
                "https://doh.pub/dns-query",
                "https://My.DoH.Example/dns-query",
                "https://OnlyV6.DoH.Example/dns-query",
            ),
            includeAllBuiltinBootstrap = false,
        )

        // Builtin dual-stack host (dns.alidns.com) matches TAG_DNS_HOSTS in all IPv6 modes
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("quic://dns.alidns.com", hosts, IPv6Mode.ENABLE, "dns-local"))
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("quic://dns.alidns.com", hosts, IPv6Mode.DISABLE, "dns-local"))
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("quic://dns.alidns.com", hosts, IPv6Mode.ONLY, "dns-local"))

        // IPv4-only builtin host (doh.pub) falls back safely on IPv6-only networks
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("https://doh.pub/dns-query", hosts, IPv6Mode.ENABLE, "dns-local"))
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("https://doh.pub/dns-query", hosts, IPv6Mode.DISABLE, "dns-local"))
        assertEquals("dns-local", resolveDnsServerDomainResolver("https://doh.pub/dns-query", hosts, IPv6Mode.ONLY, "dns-local"))

        // Custom mixed-case host normalized to lowercase and filtered by IP family
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("https://my.doh.example/dns-query", hosts, IPv6Mode.ENABLE, "dns-local"))
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("https://MY.DOH.EXAMPLE/dns-query", hosts, IPv6Mode.DISABLE, "dns-local"))
        assertEquals("dns-local", resolveDnsServerDomainResolver("https://my.doh.example/dns-query", hosts, IPv6Mode.ONLY, "dns-local"))

        // IPv6-only custom host falls back when IPv6 is disabled
        assertEquals("dns-local", resolveDnsServerDomainResolver("https://onlyv6.doh.example/dns-query", hosts, IPv6Mode.DISABLE, "dns-local"))
        assertEquals(TAG_DNS_HOSTS, resolveDnsServerDomainResolver("https://onlyv6.doh.example/dns-query", hosts, IPv6Mode.ONLY, "dns-local"))

        // Unmapped domains, plain IP, and local fall back directly
        assertEquals("dns-local", resolveDnsServerDomainResolver("https://unmapped.doh.example/dns-query", hosts, IPv6Mode.ENABLE, "dns-local"))
        assertEquals("dns-local", resolveDnsServerDomainResolver("https://223.5.5.5/dns-query", hosts, IPv6Mode.ENABLE, "dns-local"))
        assertEquals("dns-local", resolveDnsServerDomainResolver("local", hosts, IPv6Mode.ENABLE, "dns-local"))

        // Source contract: dns-direct, dns-remote, and dns-sub-* all use resolveDnsServerDomainResolver
        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertFalse(
            "dns-direct must not hardcode domainResolver = \"dns-local\"",
            text.contains("tag = \"dns-direct\",\n                detour = TAG_DIRECT,\n                domainResolver = \"dns-local\","),
        )
        assertTrue(text.contains("val directDomainResolver = resolveDnsServerDomainResolver("))
        assertTrue(text.contains("val remoteDomainResolver = resolveDnsServerDomainResolver("))
        assertTrue(text.contains("val subDomainResolver = resolveDnsServerDomainResolver("))
    }

    @Test
    fun perRuleDnsServerOrderingAndAntiLeakContracts() {
        val remote = moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions().apply { server = "dns-remote" }
        val local = moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions().apply { server = "dns-local" }
        val direct = moe.matsuri.nb4a.SingBoxOptions.DNSRule_DefaultOptions().apply { server = "dns-direct" }
        assertEquals(1, findFirstDirectDnsRuleIndex(listOf(remote, local, direct)))
        assertEquals(1, findFirstDirectDnsRuleIndex(listOf(remote, direct, local)))
        assertEquals(-1, findFirstDirectDnsRuleIndex(listOf(remote)))

        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertTrue(text.contains("val customDnsServer = RouteRuleEditor.resolveDnsServerOverride(rule.config, routingAction, rule.outbound)"))
        assertTrue(text.contains("val directDnsServer = customDnsServer ?: \"dns-direct\""))
        assertTrue(text.contains("val useFakeForRule = useFakeDns && customDnsServer != RouteRuleEditor.DNS_SERVER_REMOTE"))
        assertTrue(text.contains("val firstDirectDnsIdx = findFirstDirectDnsRuleIndex(dns.rules)"))
    }

    @Test
    fun customRouteAutoInsertsResolveOnlyBeforeFirstPublicIpRuleUnderFakeDns() {
        fun rsRule(tag: String, out: String) = moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
            rule_set = mutableListOf(tag)
            outbound = out
        }

        // 1. [geosite:cn, geoip:cn] -> inserts resolve (route_only=true) right at index 1.
        val basic = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            rsRule("geosite:cn", TAG_BYPASS),
            rsRule("geoip:cn", TAG_BYPASS),
        )
        assertTrue(maybeInsertCustomRouteResolveBeforePublicIpRule(basic, 0, setOf("geoip:cn"), "prefer_ipv4"))
        assertEquals(3, basic.size)
        val inserted = basic[1] as moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions
        val insertedMap = inserted.asMap()
        assertEquals("resolve", insertedMap["action"])
        assertEquals(true, insertedMap["route_only"])
        assertEquals("prefer_ipv4", insertedMap["strategy"])
        assertFalse(insertedMap.containsKey("server"))

        // 2. Skips ip_is_private and inserts resolve right before geoip:cn.
        val withPrivate = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
                ip_is_private = true
                outbound = TAG_BYPASS
            },
            rsRule("geosite:cn", TAG_BYPASS),
            rsRule("geoip:cn", TAG_BYPASS),
        )
        assertTrue(maybeInsertCustomRouteResolveBeforePublicIpRule(withPrivate, 0, setOf("geoip:cn"), "prefer_ipv4"))
        assertEquals(4, withPrivate.size)
        assertEquals("resolve", (withPrivate[2] as moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions).action)

        // 3. Respects existing explicit user resolve rule before public IP rules.
        val withUserResolve = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            rsRule("geosite:cn", TAG_BYPASS),
            moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
                action = "resolve"
                server = "dns-direct"
            },
            rsRule("geoip:cn", TAG_BYPASS),
        )
        assertFalse(maybeInsertCustomRouteResolveBeforePublicIpRule(withUserResolve, 0, setOf("geoip:cn"), "prefer_ipv4"))
        assertEquals(3, withUserResolve.size)

        // 4. Does not insert when only domain and ip_is_private rules exist.
        val privateOnly = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            rsRule("geosite:cn", TAG_BYPASS),
            moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions().apply {
                ip_is_private = true
                outbound = TAG_BYPASS
            },
        )
        assertFalse(maybeInsertCustomRouteResolveBeforePublicIpRule(privateOnly, 0, emptySet(), "prefer_ipv4"))
        assertEquals(2, privateOnly.size)

        // 5. Detects remote IP rule-set tags and inverted logical groups containing geoip:cn.
        val withRemoteIp = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            rsRule("custom-cn-ip", TAG_BYPASS),
        )
        assertTrue(maybeInsertCustomRouteResolveBeforePublicIpRule(withRemoteIp, 0, setOf("custom-cn-ip"), null))
        assertEquals(2, withRemoteIp.size)
        assertEquals("resolve", (withRemoteIp[0] as moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions).action)

        val withInvertedLogical = mutableListOf<moe.matsuri.nb4a.SingBoxOptions.Rule>(
            moe.matsuri.nb4a.SingBoxOptions.Rule().apply {
                _hack_custom_config = """{"type":"logical","mode":"or","invert":true,"rules":[{"rule_set":["geoip:cn"]}],"outbound":"bypass"}"""
            },
        )
        assertTrue(maybeInsertCustomRouteResolveBeforePublicIpRule(withInvertedLogical, 0, emptySet(), null))
        assertEquals(2, withInvertedLogical.size)
        assertEquals("resolve", (withInvertedLogical[0] as moe.matsuri.nb4a.SingBoxOptions.Rule_DefaultOptions).action)

        // 6. ConfigBuilder invokes the helper only in custom mode under FakeDNS without resolveDestination.
        val text = resolveSourceFile("src/main/java/io/nekohasekai/sagernet/fmt/ConfigBuilder.kt").readText()
        assertTrue(text.contains("} else if (!globalMode && useFakeDns && !DataStore.resolveDestination) {"))
        assertTrue(text.contains("maybeInsertCustomRouteResolveBeforePublicIpRule("))
    }
}
