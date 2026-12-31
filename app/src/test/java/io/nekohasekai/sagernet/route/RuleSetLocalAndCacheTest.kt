package io.nekohasekai.sagernet.route

import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.generateRemoteRuleSet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.DeflaterOutputStream

class RuleSetLocalAndCacheTest {

    @Test
    fun rawAndExplicitMirrorLinksKeepTheirSourceAndQuery() {
        val raw = "https://raw.githubusercontent.com/a/b/refs/heads/main/demo.srs?list=x,y&file=.json"
        val mirror = "https://cdn.jsdelivr.net/gh/a/b@main/demo.json?version=2"
        val sets = mutableListOf<SingBoxOptions.RuleSet>()
        assertEquals(listOf(raw, mirror), RuleSets.entries("$raw, $mirror"))
        assertEquals(listOf("geosite-cn", "geoip:us", "rssite:$raw"),
            RuleSets.entries("geosite-cn,geoip:us\nrssite:$raw"))
        val commaInQuery = raw + ",geoip-cn,https://example.org/redirect"
        assertEquals(listOf(commaInQuery), RuleSets.entries(commaInQuery))
        for (link in listOf(raw, mirror, raw)) {
            generateRemoteRuleSet(link, sets, "0", RuleSets.tagFor(link))
        }
        assertEquals(listOf(raw, mirror), sets.map { it.url })
        assertEquals(listOf("binary", "source"), sets.map { it.format })
        assertTrue(sets.all { it.download_detour == "proxy" && it.update_interval == null })
        assertTrue(RuleSets.isRemoteLink(raw))
        assertFalse(RuleSets.isRemoteLink("https://user:pass@example.com/test.srs"))
        assertFalse(RuleSets.isRemoteLink("http://example.com/test.srs"))
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildBinarySrs(ruleCount: Int): ByteArray {
        val headerAndBody = ByteArrayOutputStream().apply {
            // SRS magic bytes + version(3)
            write(byteArrayOf(0x53, 0x52, 0x53, 0x03))
            DeflaterOutputStream(this).use { deflater ->
                deflater.write(ruleCount)
                if (ruleCount > 0) {
                    // Append minimal non-empty payload so populated SRS test resembles real binary payload
                    deflater.write(byteArrayOf(0x00, 0x01, 0x02))
                }
            }
        }
        return headerAndBody.toByteArray()
    }

    @Test
    fun emptySrsPlaceholderIsNotTreatedAsPopulatedCache() {
        val srsDir = tempFolder.newFolder("srs")
        val placeholderFile = File(srsDir, "geosite-cn.srs")
        placeholderFile.writeBytes(buildBinarySrs(ruleCount = 0))

        assertTrue(placeholderFile.length() > 0L)
        assertFalse(RuleSets.isPopulatedSrsCache(placeholderFile))
        assertNull(RuleSets.findCachedSrsFile(srsDir, "geosite:cn"))
    }

    @Test
    fun populatedCacheMatchesHyphenAndLegacyUnderscoreVariants() {
        val srsDir = tempFolder.newFolder("srs2")
        // Write empty placeholder under hyphen name, and populated cache under legacy underscore name
        File(srsDir, "geoip-cn.srs").writeBytes(buildBinarySrs(ruleCount = 0))
        val populatedUnderscore = File(srsDir, "geoip_cn.srs")
        populatedUnderscore.writeBytes(buildBinarySrs(ruleCount = 1))

        val found = RuleSets.findCachedSrsFile(srsDir, "geoip:cn")
        assertNotNull(found)
        assertEquals(populatedUnderscore.name, found?.name)
        assertTrue(RuleSets.isPopulatedSrsCache(populatedUnderscore))
    }

    @Test
    fun localRuleSetLookupSupportsBothRulesDirAndExternalFilesDir() {
        val rulesDir = tempFolder.newFolder("rulesets")
        val extDir = tempFolder.newFolder("external")
        val filesDir = tempFolder.newFolder("files")
        val dirs = listOf(rulesDir, extDir, filesDir)

        val customSrs = File(rulesDir, "my-custom.srs").apply { writeText("srs") }
        val customDb = File(extDir, "geoip-lite.db").apply { writeText("db") }
        val bothFileInRules = File(rulesDir, "shared.srs").apply { writeText("from-rules") }
        File(extDir, "shared.srs").apply { writeText("from-ext") }

        assertEquals(customSrs, RuleSetCatalog.findLocalRuleSetFile("local:my-custom.srs", dirs))
        assertEquals(customDb, RuleSetCatalog.findLocalRuleSetFile("local:geoip-lite.db", dirs))
        // Priority preserves rulesets/ first for existing user files
        assertEquals(bothFileInRules, RuleSetCatalog.findLocalRuleSetFile("local:shared.srs", dirs))
        assertEquals("local-geoip-lite", RuleSetCatalog.localRuleSetTag("local:geoip-lite.db"))
    }

    @Test
    fun isIpEntryHandlesCommonPathsAndAvoidsSubstringFalsePositives() {
        val ipCases = listOf(
            "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/srs/sing-box/ip/telegram.srs",
            "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/refs/heads/srs/sing-box/ip/telegram.srs",
            "https://cdn.jsdelivr.net/gh/Jamfly/skk-singbox-ruleset@srs/sing-box/ip/telegram.srs",
            "https://example.com/rules/ipcidr/telegram.srs",
            "https://example.com/rules/telegram-ip.srs",
            "https://example.com/rules/china_ip_ipv6.srs",
            "https://example.com/rules/asn/telegram.srs",
            "rsip:https://example.com/custom.srs",
            "geoip-cn",
            "geoip:us",
            "local:ip/telegram.srs",
            "local:telegram_ip.srs",
        )
        for (entry in ipCases) {
            assertTrue("Expected IP rule-set: $entry", RuleSets.isIpEntry(entry))
        }

        val nonIpCases = listOf(
            "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/srs/sing-box/non_ip/telegram.srs",
            "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/refs/heads/srs/sing-box/non_ip/ai.srs",
            "https://cdn.jsdelivr.net/gh/Jamfly/skk-singbox-ruleset@srs/sing-box/non_ip/telegram.srs",
            "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/srs/sing-box/domainset/reject.srs",
            "https://ip.example.com/rules/telegram.srs",
            "local:wikipedia.srs",
            "local:bilibili_vip.srs",
            "local:stripe.srs",
            "local:non_ip.srs",
            "https://example.com/noip.srs",
            "https://example.com/no-ip.srs",
            "rssite:https://example.com/ip/telegram.srs",
            "geosite-cn",
            "geosite:telegram",
        )
        for (entry in nonIpCases) {
            assertFalse("Expected non-IP rule-set: $entry", RuleSets.isIpEntry(entry))
        }
    }

    @Test
    fun isIpEntryMatchesEveryBundledSrsListUrl() {
        val candidates = listOf(
            File("src/main/assets/routeprofiles/srslist.h"),
            File("app/src/main/assets/routeprofiles/srslist.h"),
        )
        val srsListFile = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate srslist.h (cwd=${File(".").absolutePath})")
        val pattern = Regex("""\{"([^"]+)",\s*"([^"]+)"\}""")
        val matches = pattern.findAll(srsListFile.readText()).toList()
        assertTrue("Expected bundled srslist.h entries", matches.size > 2000)
        for (m in matches) {
            val name = m.groupValues[1]
            val url = m.groupValues[2]
            val expectedIp = name.startsWith("geoip-")
            assertEquals("Mismatch for $name ($url)", expectedIp, RuleSets.isIpEntry(url))
            assertEquals("Mismatch for catalog entry $name", expectedIp, RuleSets.isIpEntry(name, url))
        }
    }

    @Test
    fun sourceAndPreviewLabelDifferentiateCustomRuleSets() {
        val raw = "https://raw.githubusercontent.com/Jamfly/skk-singbox-ruleset/srs/sing-box/ip/telegram.srs"
        val blob = "https://github.com/SagerNet/sing-geosite/blob/rule-set/geosite-reddit.srs"
        val mirror = "https://cdn.jsdelivr.net/gh/MetaCubeX/meta-rules-dat@sing/geo/geoip/telegram.srs"
        val custom = "https://rules.example.com/custom/telegram.srs"

        assertEquals("Jamfly/skk-singbox-ruleset", RuleSets.source(raw))
        assertEquals("SagerNet/sing-geosite", RuleSets.source(blob))
        assertEquals("MetaCubeX/meta-rules-dat", RuleSets.source(mirror))
        assertEquals("rules.example.com", RuleSets.source(custom))

        assertEquals("telegram.srs · Jamfly/skk-singbox-ruleset", RuleSets.previewLabel(raw))
        assertEquals("telegram.srs · MetaCubeX/meta-rules-dat", RuleSets.previewLabel(mirror))
        assertEquals("telegram.srs · rules.example.com", RuleSets.previewLabel(custom))
        assertEquals("geoip-cn", RuleSets.previewLabel("geoip-cn"))
        assertEquals("local:my.srs", RuleSets.previewLabel("local:my.srs"))
    }

    @Test
    fun parseSingleRemoteLinkAndReplacementHelpersHandleEdgeCases() {
        val oldUrl = "https://raw.githubusercontent.com/a/b/main/old.srs?list=x,y"
        val newUrl = "https://cdn.jsdelivr.net/gh/a/b@main/new.srs"

        assertEquals(oldUrl, RuleSets.parseSingleRemoteLink("  $oldUrl  "))
        assertEquals("rsip:$newUrl", RuleSets.parseSingleRemoteLink("rsip:$newUrl"))
        assertEquals("rssite:$newUrl", RuleSets.parseSingleRemoteLink("rssite:$newUrl"))
        assertNull(RuleSets.parseSingleRemoteLink(""))
        assertNull(RuleSets.parseSingleRemoteLink("   "))
        assertNull(RuleSets.parseSingleRemoteLink("$oldUrl\n$newUrl"))
        assertNull(RuleSets.parseSingleRemoteLink("$oldUrl, $newUrl"))
        assertNull(RuleSets.parseSingleRemoteLink("http://example.com/a.srs"))
        assertNull(RuleSets.parseSingleRemoteLink("https://user:pass@example.com/a.srs"))

        assertEquals(
            listOf("geoip-cn", newUrl, "local:mine.srs"),
            RuleSets.replaceEntry(listOf("geoip-cn", oldUrl, "local:mine.srs"), oldUrl, newUrl),
        )
        assertEquals(
            listOf("geoip-cn", newUrl),
            RuleSets.replaceEntry(listOf("geoip-cn", oldUrl, newUrl), oldUrl, newUrl),
        )

        val serialized = "geoip-cn\n$oldUrl\nlocal:mine.srs"
        assertTrue(RuleSets.containsEntry(serialized, oldUrl))
        assertFalse(RuleSets.containsEntry(serialized, newUrl))
        assertEquals("geoip-cn\n$newUrl\nlocal:mine.srs", RuleSets.replaceInRulesetText(serialized, oldUrl, newUrl))
        assertNull(RuleSets.replaceInRulesetText("geoip-cn\nlocal:mine.srs", oldUrl, newUrl))
    }
}
