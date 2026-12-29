package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.utils.NodeTopology.Kind
import io.nekohasekai.sagernet.utils.NodeTopology.Node
import io.nekohasekai.sagernet.utils.NodeTopology.Origin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeTopologyTest {
    private val a = Node(1, Kind.ENDPOINT)
    private val b = Node(2, Kind.ENDPOINT)
    private val front = Node(3, Kind.ENDPOINT)
    private val landing = Node(4, Kind.ENDPOINT)

    private fun resolve(root: Node, frontId: Long = 0, landingId: Long = 0, vararg extra: Node) =
        (listOf(root, a, b, front, landing) + extra).associateBy { it.id }.let { nodes ->
            NodeTopology.configured(root, frontId, landingId, nodes::get)
        }

    @Test fun singleAndExplicitChainAreInPhysicalDialOrder() {
        assertEquals(listOf(1L), resolve(a).map { it.id })
        val chain = Node(10, Kind.CHAIN, listOf(1, 2))
        assertEquals(listOf(1L, 2L), resolve(chain).map { it.id })
    }

    @Test fun nestedChainsFollowEditorDialOrder() {
        val nested = Node(9, Kind.CHAIN, listOf(1, 2))
        val chain = Node(10, Kind.CHAIN, listOf(3, 9, 4))
        assertEquals(listOf(3L, 1L, 2L, 4L), resolve(chain, 0, 0, nested).map { it.id })
    }

    @Test fun wholeGroupChainsAndRepeatedChildrenKeepOrderAndRoles() {
        val nested = Node(9, Kind.CHAIN, listOf(1, 2))
        val root = Node(10, Kind.CHAIN, listOf(9, 9))
        assertEquals(listOf(1L, 2L, 1L, 2L), resolve(root, 0, 0, nested).map { it.id })
        val hops = resolve(front, 9, 4, nested)
        assertEquals(listOf(1L, 2L, 3L, 4L), hops.map { it.id })
        assertEquals(listOf(Origin.GROUP_FRONT, Origin.GROUP_FRONT, Origin.CONFIGURED, Origin.GROUP_LANDING),
            hops.map { it.origin })
    }

    @Test fun inheritedFrontAndLandingAreExplicitAndDoNotDuplicateNodes() {
        val hops = resolve(a, 3, 4)
        assertEquals(listOf(3L, 1L, 4L), hops.map { it.id })
        assertEquals(listOf(Origin.GROUP_FRONT, Origin.CONFIGURED, Origin.GROUP_LANDING), hops.map { it.origin })
        assertEquals(listOf(1L), resolve(a, 1, 1).map { it.id })
        assertNull(resolve(a, 3, 27).last().id)
    }

    @Test fun missingAndCyclicReferencesAreNotShownAsServerHops() {
        val chain = Node(10, Kind.CHAIN, listOf(1, 10, 404, 2))
        assertEquals(listOf(Origin.CONFIGURED, Origin.CYCLE, Origin.MISSING, Origin.CONFIGURED),
            resolve(chain).map { it.origin })
        assertEquals(Origin.MISSING, resolve(Node(10, Kind.CHAIN)).single().origin)
    }

    @Test fun strategyIsNotAnEndpointAndHugeChainsAreBounded() {
        val strategy = Node(12, Kind.STRATEGY)
        assertEquals(Kind.STRATEGY, resolve(strategy).single().kind)
        val huge = resolve(Node(10, Kind.CHAIN, List(1000) { 1L }))
        assertTrue(huge.size <= 49)
        assertEquals(Origin.TRUNCATED, huge.last().origin)
    }

    @Test fun simultaneousRoutesMustBeAttributedIndependentlyByExactTag() {
        val owners = mapOf("out-a" to setOf(1L), "out-b" to setOf(2L), "ambiguous" to setOf(1L, 2L))
        assertEquals(listOf(null, 1L), NodeTopology.observed(1, listOf("unknown", "out-a"), owners))
        assertNull(NodeTopology.observed(1, listOf("out-b"), owners))
        assertNull(NodeTopology.observed(1, listOf("OUT-A", "ambiguous", "direct"), owners))
        assertEquals(listOf(2L), NodeTopology.observed(2, listOf("out-b"), owners))
    }

    @Test fun importedNamesCannotExposeKnownEndpointsAndAddressLikeText() {
        assertEquals("昌吉 联通", NodeTopology.safeName("昌吉 联通", null))
        assertEquals("•••", NodeTopology.safeName("singlelabel", "singlelabel"))
        assertEquals("•••", NodeTopology.safeName("login:password@singlelabel", "singlelabel"))
        val confidential = listOf("sub.example.test", "198.51.100.10", "2001:db8::9", "secret@")
        val label = NodeTopology.safeName("A sub.example.test 198.51.100.10 2001:db8::9 vless://secret@example.test", null)
        confidential.forEach { assertFalse(label.contains(it)) }
    }
    @Test fun repeatedTrafficAggregatesWithoutJoiningDifferentOutbounds() {
        val own = mapOf("a" to setOf(1L), "x" to setOf(2L), "y" to setOf(2L))
        val rows = NodeTopology.summarize(1L,
            sequenceOf(listOf("a", "x"), listOf("a", "x"), listOf("a", "y"), listOf("y")), own)
        assertEquals(3, rows.total)
        assertEquals(listOf(2, 1), rows.rows.map { it.count })
        val many = NodeTopology.summarize(1L, (0..19).asSequence().map { listOf("a", "unknown-$it") }, own)
        assertEquals(20, many.total)
        assertEquals(12, many.rows.size)
    }

    @Test fun policyMemberRequiresTheExactGroupAndUnambiguousMemberInTheSameFlow() {
        val owners = mapOf("group" to setOf(9L), "a" to setOf(1L), "b" to setOf(2L), "shared" to setOf(1L, 2L))
        val members = setOf("a", "b", "shared")
        assertEquals(1L, NodeTopology.strategyMember("group", listOf("group", "a"), members, owners))
        assertEquals(2L, NodeTopology.strategyMember("group", listOf("b", "group"), members, owners))
        assertNull(NodeTopology.strategyMember("group", listOf("a"), members, owners))
        assertNull(NodeTopology.strategyMember("group", listOf("group"), members, owners))
        assertNull(NodeTopology.strategyMember("group", listOf("group", "a", "b"), members, owners))
        assertNull(NodeTopology.strategyMember("group", listOf("group", "shared"), members, owners))
    }
}
