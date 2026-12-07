package io.nekohasekai.sagernet.utils

import io.nekohasekai.sagernet.utils.ChainDisplayHelper.ChainHopRole
import io.nekohasekai.sagernet.utils.ChainDisplayHelper.ChainNodeMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChainDisplayHelperTest {

    private val typeVmess = 1
    private val typeBalancer = 998
    private val typeChain = 999
    private val missingLabel = "[已失效节点]"
    private val cycleLabel = "[循环引用]"

    private fun node(
        id: Long,
        name: String,
        type: Int = typeVmess,
        protocolLabel: String = "VMESS",
        groupId: Long = 10L,
        groupName: String = "默认分组",
        ping: Int = 88,
        status: Int = 1,
        nested: List<Long>? = null,
    ) = ChainNodeMeta(
        id = id,
        name = name,
        type = type,
        protocolLabel = protocolLabel,
        groupId = groupId,
        groupName = groupName,
        ping = ping,
        status = status,
        nestedChainProxies = nested,
    )

    @Test
    fun resolveAndFormatEmptyAndSingleAndTwoHops() {
        val db = mapOf(
            1L to node(1L, "香港IPLC"),
            2L to node(2L, "美国原生家宽"),
        )

        val empty = ChainDisplayHelper.resolveHops(
            chainId = 100L,
            rawProxyIds = emptyList(),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertTrue(empty.hops.isEmpty())
        assertEquals("", ChainDisplayHelper.formatSummary(empty, isNarrow = true) { "(${it}跳)" })

        val single = ChainDisplayHelper.resolveHops(
            chainId = 101L,
            rawProxyIds = listOf(1L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertEquals(1, single.hops.size)
        assertEquals(ChainHopRole.SINGLE, single.hops[0].role)
        assertEquals("香港IPLC", ChainDisplayHelper.formatSummary(single, isNarrow = true) { "(${it}跳)" })

        val twoHops = ChainDisplayHelper.resolveHops(
            chainId = 102L,
            rawProxyIds = listOf(1L, 2L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertEquals(2, twoHops.hops.size)
        assertEquals(ChainHopRole.ENTRY, twoHops.hops[0].role)
        assertEquals(ChainHopRole.EXIT, twoHops.hops[1].role)
        assertEquals(
            "香港IPLC → 美国原生家宽",
            ChainDisplayHelper.formatSummary(twoHops, isNarrow = false) { "(${it}跳)" },
        )
    }

    @Test
    fun foldThreeAndFourHopsCleanly() {
        val db = mapOf(
            1L to node(1L, "广港中转"),
            2L to node(2L, "东京中继"),
            3L to node(3L, "新加坡节点"),
            4L to node(4L, "美西住宅"),
        )

        val three = ChainDisplayHelper.resolveHops(
            chainId = 200L,
            rawProxyIds = listOf(1L, 2L, 4L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertEquals(listOf(ChainHopRole.ENTRY, ChainHopRole.MIDDLE, ChainHopRole.EXIT), three.hops.map { it.role })
        assertEquals(
            "广港中转 → … → 美西住宅 (3跳)",
            ChainDisplayHelper.formatSummary(three, isNarrow = true) { "(${it}跳)" },
        )

        val four = ChainDisplayHelper.resolveHops(
            chainId = 201L,
            rawProxyIds = listOf(1L, 2L, 3L, 4L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertEquals(4, four.hops.size)
        assertEquals(
            "广港中转 → … → 美西住宅 (4跳)",
            ChainDisplayHelper.formatSummary(four, isNarrow = false) { "(${it}跳)" },
        )
    }

    @Test
    fun truncateLongNamesPreservingArrowAndSuffix() {
        val db = mapOf(
            1L to node(1L, "VeryLongSuperFastPremiumTransitEntryNode_HK01"),
            2L to node(2L, "UltraCleanResidentialISPStaticLandingNode_US99"),
        )

        val snap = ChainDisplayHelper.resolveHops(
            chainId = 202L,
            rawProxyIds = listOf(1L, 2L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        val narrow = ChainDisplayHelper.formatSummary(snap, isNarrow = true) { "(${it}跳)" }
        val wide = ChainDisplayHelper.formatSummary(snap, isNarrow = false) { "(${it}跳)" }

        assertTrue(narrow.contains(" → "))
        assertTrue(narrow.contains("…"))
        assertTrue(narrow.endsWith("S99"))
        assertTrue(wide.length > narrow.length)
        assertTrue(wide.contains(" → "))
    }

    @Test
    fun flattenNestedChainsAndDetectDirectAndMutualCycles() {
        val db = mapOf(
            1L to node(1L, "前置A"),
            2L to node(2L, "中继B"),
            3L to node(3L, "落地C"),
            50L to node(50L, "子链", type = typeChain, nested = listOf(2L, 3L)),
            60L to node(60L, "互环A", type = typeChain, nested = listOf(1L, 61L)),
            61L to node(61L, "互环B", type = typeChain, nested = listOf(60L)),
            70L to node(70L, "自环", type = typeChain, nested = listOf(1L, 70L)),
        )

        val nestedSnap = ChainDisplayHelper.resolveHops(
            chainId = 300L,
            rawProxyIds = listOf(1L, 50L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertFalse(nestedSnap.hasCycle)
        assertFalse(nestedSnap.hasMissing)
        assertEquals(listOf("前置A", "中继B", "落地C"), nestedSnap.hops.map { it.name })

        val mutualCycle = ChainDisplayHelper.resolveHops(
            chainId = 60L,
            rawProxyIds = listOf(1L, 61L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertTrue(mutualCycle.hasCycle)
        assertEquals(listOf("前置A", cycleLabel), mutualCycle.hops.map { it.name })

        val selfCycle = ChainDisplayHelper.resolveHops(
            chainId = 70L,
            rawProxyIds = listOf(1L, 70L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertTrue(selfCycle.hasCycle)
        assertTrue(selfCycle.hops.any { it.cyclic && it.name == cycleLabel })
    }

    @Test
    fun detectMissingNodesAndOverlayActiveBalancerLeaf() {
        val db = mapOf(
            10L to node(10L, "Auto", type = typeBalancer, protocolLabel = "策略组"),
            20L to node(20L, "家宽出口"),
        )

        val missingSnap = ChainDisplayHelper.resolveHops(
            chainId = 400L,
            rawProxyIds = listOf(10L, 9999L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertTrue(missingSnap.hasMissing)
        assertEquals("Auto → [已失效节点]", ChainDisplayHelper.formatSummary(missingSnap, isNarrow = false) { "(${it}跳)" })

        val connectedSnap = ChainDisplayHelper.resolveHops(
            chainId = 401L,
            rawProxyIds = listOf(10L, 20L),
            nodeLookup = { db[it] },
            balancerTypeInt = typeBalancer,
            chainTypeInt = typeChain,
            missingLabel = missingLabel,
            cycleLabel = cycleLabel,
        )
        assertEquals("Auto → 家宽出口", ChainDisplayHelper.formatSummary(connectedSnap, isNarrow = false) { "(${it}跳)" })

        val withLeaf = ChainDisplayHelper.withActiveBalancerLeaf(connectedSnap) { balancerId ->
            if (balancerId == 10L) "香港 01" else null
        }
        assertEquals("Auto(香港 01) → 家宽出口", ChainDisplayHelper.formatSummary(withLeaf, isNarrow = false) { "(${it}跳)" })
    }

    @Test
    fun batchCollectReferencedIdsInBoundedLevels() {
        val db = mapOf(
            1L to node(1L, "A"),
            2L to node(2L, "SubChain", type = typeChain, nested = listOf(3L, 4L, 999L)),
            3L to node(3L, "B"),
            4L to node(4L, "C"),
        )

        var batchCalls = 0
        val requestedBatches = ArrayList<List<Long>>()
        val loaded = ChainDisplayHelper.collectReferencedIds(
            chains = listOf(
                100L to listOf(1L, 2L),
                101L to listOf(2L, 3L),
            ),
        ) { ids ->
            batchCalls++
            requestedBatches.add(ids.toList())
            ids.mapNotNull { id -> db[id]?.let { id to it } }.toMap()
        }

        // Level 0: {1, 2, 3}; Level 1: {4, 999} (3 already requested at Level 0, so omitted; 999 missing stops here)
        assertEquals(2, batchCalls)
        assertEquals(listOf(1L, 2L, 3L), requestedBatches[0])
        assertEquals(listOf(4L, 999L), requestedBatches[1])
        assertEquals(setOf(1L, 2L, 3L, 4L), loaded.keys)

        val deps = ChainDisplayHelper.collectDependencyIds(
            chainId = 100L,
            rawProxyIds = listOf(1L, 2L),
            nodeLookup = { loaded[it] },
            chainTypeInt = typeChain,
        )
        assertEquals(setOf(1L, 2L, 3L, 4L, 999L), deps)
    }
}
