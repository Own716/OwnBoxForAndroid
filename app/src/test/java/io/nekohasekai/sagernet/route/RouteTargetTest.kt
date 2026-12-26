package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.database.RuleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteTargetTest {
    @Test
    fun onlyRulesThatUseTheProfileDependOnItsPresence() {
        val rule = RuleEntity(id = 24, outbound = 42)
        assertTrue(rule.referencesProfile())
        rule.config = """{"action":"bypass"}"""
        assertTrue(rule.referencesProfile())
        for (action in listOf("reject", "resolve", "sniff", "hijack-dns", "route-options")) {
            rule.config = """{"action":"$action"}"""
            assertFalse(action, rule.referencesProfile())
        }
        rule.config = ""
        for (builtin in listOf(0L, -1L, -2L)) {
            rule.outbound = builtin
            assertFalse(rule.referencesProfile())
        }
    }

    @Test
    fun repairUsesPersistentRuleIdAndIgnoresDelimitersInUserText() {
        val reason = "规则 #24「[route#1] 失效」 · 节点 #35"
        assertEquals(24L to reason, RouteTargetException.decode("[route#24] $reason"))
        for (msg in listOf("error 24", "bad [route#24] text", "[route#0] x", "[route#-1] x",
            "[route#xyz] x", "[route#24]", "[route#24] ", "[route#123456789123456789123] x")) {
            assertNull(msg, RouteTargetException.decode(msg))
        }
    }
}
