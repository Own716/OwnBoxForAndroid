package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.utils.BackupCodec
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.makeSingBoxRule
import org.junit.Assert.*
import org.junit.Test

class GoogleRoutePresetTest {
    private val play = GoogleRoutePreset.PLAY
    private val fcm = GoogleRoutePreset.FCM

    @Test fun downloadAndPushAreNormalIndependentRules() {
        val store = play.rule("Play", 0)
        val push = fcm.rule("FCM", -1)
        assertTrue(store.enabled && push.enabled)
        assertEquals(0L, store.outbound)
        assertEquals(-1L, push.outbound)
        assertTrue(store.packages.isEmpty() && push.packages.isEmpty())
        assertTrue(store.port.isBlank() && push.port.isBlank())
        assertFalse(play.overlaps(push))
        assertFalse(fcm.overlaps(store))
        val download = SingBoxOptions.Rule_DefaultOptions().apply {
            makeSingBoxRule(store.domains.lines(), false)
        }
        assertTrue(download.domain_suffix.containsAll(listOf("xn--ngstr-lra8j.com",
            "xn--ngstr-cn-8za9o.com", "googleapis.cn", "gvt1.com", "dl.google.com")))
        assertFalse(download.domain_suffix.contains("google.com"))
        assertFalse(download.domain_suffix.contains("googleapis.com"))
        val notifications = SingBoxOptions.Rule_DefaultOptions().apply {
            makeSingBoxRule(push.domains.lines(), false)
        }
        assertNull(notifications.domain_suffix)
        assertTrue(notifications.domain.containsAll(listOf("mtalk.google.com", "mtalk4.google.com",
            "alt1-mtalk.google.com", "alt8-mtalk.google.com")))
    }

    @Test fun issue133ConflictLeavesCustomRuleIntact() {
        val original = RuleEntity(id = 42, enabled = true, name = "Play B", outbound = 23,
            domains = "googleapis.cn,domain:xn--ngstr-lra8j.com\ndomain:xn--ngstr-cn-8za9o.com",
            userOrder = 2)
        val saved = original.copy()
        assertFalse(play.overlaps(RuleEntity(enabled = true, domains = "domain:whitelist.example", outbound = -1)))
        assertTrue(play.overlaps(original))
        assertFalse(play.sameMatch(original))
        assertFalse(fcm.overlaps(original))
        assertEquals(saved, original)
        assertFalse(play.overlaps(original.copy(enabled = false)))
        assertTrue(play.overlaps(original.copy(domains = "domain:cn")))
        assertTrue(play.overlaps(original.copy(domains = "geosite:google-play")))
        assertTrue(play.overlaps(original.copy(domains = "full:cdn.gvt1.com")))
        assertFalse(play.overlaps(original.copy(domains = "domain:notgvt1.com")))
    }

    @Test fun detectsAppsAndAdvancedDomainFilters() {
        val rule = RuleEntity(enabled = true, packages = setOf("com.google.android.gms"))
        assertTrue(fcm.overlaps(rule))
        assertFalse(play.overlaps(rule))
        assertTrue(play.overlaps(rule.copy(packages = setOf("com.android.vending"))))
        assertTrue(fcm.overlaps(rule.copy(packages = emptySet(), config = """{"domain_suffix":["google.com"]}""")))
        assertTrue(play.overlaps(rule.copy(config = """{"domain":["dl.google.com"]}""")))
    }

    @Test fun presetOnlyChangesPriorityAfterExplicitConfirmation() {
        val other = RuleEntity(userOrder = 7, enabled = true, domains = "domain:unrelated.example")
        val custom = RuleEntity(userOrder = 8, enabled = true, outbound = 23, domains = "domain:googleapis.cn")
        val original = listOf(other, custom)
        val before = original.map { it.copy() }
        val conflict = play.plan("Play", original) as GoogleRoutePreset.Result.Conflict
        assertEquals(custom, conflict.rule)
        val changed = listOf(other, custom.copy(outbound = 55))
        assertTrue(play.plan("Play", changed, conflict.rule) is GoogleRoutePreset.Result.Conflict)
        val add = play.plan("Play", original, conflict.rule) as GoogleRoutePreset.Result.Add
        assertTrue(add.rule.userOrder < other.userOrder)
        assertEquals(before, original)
        assertTrue(play.plan("Play", original + add.rule) is GoogleRoutePreset.Result.Existing)
        assertTrue(fcm.plan("FCM", original + add.rule) is GoogleRoutePreset.Result.Add)
        assertTrue(play.plan("Play", listOf(other)) is GoogleRoutePreset.Result.Add)
    }

    @Test fun repeatedTapDoesNotReplaceEditedDisabledOrRestoredRules() {
        for (preset in GoogleRoutePreset.values()) {
            val renamed = preset.rule("renamed", 11).copy(id = 12, enabled = false, outbound = 555)
            val restored = BackupCodec.ruleFromJson(BackupCodec.ruleToJson(renamed))
            assertEquals(renamed, restored)
            assertTrue(preset.sameMatch(restored))
            assertEquals(GoogleRoutePreset.Result.Existing(renamed), preset.plan("preset", listOf(restored)))
            assertTrue(preset.sameMatch(renamed.copy(domains = renamed.domains.lines().reversed().joinToString(","))))
            assertFalse(preset.sameMatch(renamed.copy(network = "tcp")))
            assertFalse(preset.sameMatch(renamed.copy(packages = setOf("com.android.vending"))))
        }
    }
}
