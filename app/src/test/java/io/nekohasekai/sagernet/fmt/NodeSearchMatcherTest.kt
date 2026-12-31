package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.internal.NodeSearchMatcher
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeSearchMatcherTest {

    private fun entity(
        id: Long,
        name: String,
        address: String = "example.com",
        status: Int = 1,
    ): ProxyEntity {
        val bean = SOCKSBean().apply {
            this.name = name
            this.serverAddress = address
            this.serverPort = 1080
            initializeDefaultValues()
        }
        return ProxyEntity(
            id = id,
            groupId = 10L,
            type = ProxyEntity.TYPE_SOCKS,
            socksBean = bean,
            status = status,
            ping = if (status == 1) 80 else 0,
        )
    }

    @Test
    fun exactNameSearchMatchesWhatWasTypedWithoutFalsePositives() {
        val gpon = entity(1L, "GPON01", address = "gp.relay.net")
        val japan = entity(2L, "日本🇯🇵01", address = "gp-transit.example.com")
        val japanSpecial = entity(3L, "🇯🇵 高级 专线 日本 12", address = "edge.example.com")

        // Searching GP must match GPON01 and must NOT pull in Japan even if serverAddress contains "gp".
        assertTrue(NodeSearchMatcher.matchesProfileSearch(gpon, "GP", nameOnly = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(japan, "GP", nameOnly = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(japanSpecial, "GP", nameOnly = true))

        // Searching 日本 matches Japan nodes directly.
        assertTrue(NodeSearchMatcher.matchesProfileSearch(japan, "日本", nameOnly = true))
        assertTrue(NodeSearchMatcher.matchesProfileSearch(japanSpecial, "日本", nameOnly = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(gpon, "日本", nameOnly = true))

        // Multi-token whitespace query narrows results strictly by AND semantics.
        assertTrue(NodeSearchMatcher.matchesProfileSearch(japanSpecial, "日本 专线", nameOnly = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(japan, "日本 专线", nameOnly = true))
    }

    @Test
    fun hideUnavailableExcludesFailedAndErrorNodesOnly() {
        val healthy = entity(1L, "GPON01", status = 1)
        val untested = entity(2L, "GPON02", status = 0)
        val timeout = entity(3L, "GPON03", status = 2)
        val error = entity(4L, "GPON04", status = 3)

        assertTrue(NodeSearchMatcher.matchesProfileSearch(healthy, "GP", nameOnly = true, hideUnavailable = true))
        assertTrue(NodeSearchMatcher.matchesProfileSearch(untested, "GP", nameOnly = true, hideUnavailable = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(timeout, "GP", nameOnly = true, hideUnavailable = true))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(error, "GP", nameOnly = true, hideUnavailable = true))
    }

    @Test
    fun reusedTokensKeepNameOnlyAndSingleMemberBoundaries() {
        val tokens = NodeSearchMatcher.tokenizeQuery("  JP  \t  Fast  ")
        val node = entity(1, "JP", "fast.example")
        assertTrue(NodeSearchMatcher.matchesProfileSearch(node, tokens, false, false))
        assertFalse(NodeSearchMatcher.matchesProfileSearch(node, tokens, true, false))
        assertFalse(NodeSearchMatcher.matchesGroupSearch("JP", listOf("Fast", "JP"), tokens))
        assertTrue(NodeSearchMatcher.matchesGroupSearch("", listOf("FAST jp"), tokens))
    }

    @Test
    fun groupSearchMatchesGroupNameOrMemberNodeName() {
        val members = listOf("GPON01", "🇯🇵 高级 专线 日本 12")
        assertTrue(NodeSearchMatcher.matchesGroupSearch("verge", members, "verge"))
        assertTrue(NodeSearchMatcher.matchesGroupSearch("verge", members, "GPON"))
        assertTrue(NodeSearchMatcher.matchesGroupSearch("verge", members, "日本 专线"))
        assertFalse(NodeSearchMatcher.matchesGroupSearch("verge", members, "UK"))
    }
}
