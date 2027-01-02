package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.bg.StrategySnapshot.TimeBucket
import io.nekohasekai.sagernet.bg.StrategyMemberSnapshot.LatencyState
import io.nekohasekai.sagernet.database.ProxyEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategySnapshotTest {

    @Test
    fun deletionChecksOnlyDistinctRuntimeMembersInBoundedQueries() {
        val groups = mapOf(10L to (1L..97L).toList(), 20L to (27L..1100L).toList())
        val queries = mutableListOf<Long>()
        val deleted = StrategySnapshotHelper.missingMembers(groups) { ids ->
            assertTrue(ids.size in 1..500)
            queries.addAll(ids)
            ids.filterNot { it in 27L..97L }
        }
        assertEquals(1100, queries.size)
        assertEquals(1100, queries.distinct().size)
        assertEquals((27L..97L).toSet(), deleted)
        assertEquals((1L..26L).toList(), groups.getValue(10L).filterNot { it in deleted })
    }

    @Test(expected = IllegalStateException::class)
    fun interruptedMemberQueryNeverReturnsAPartialDeletion() {
        StrategySnapshotHelper.missingMembers(mapOf(1L to (1L..501L).toList())) {
            if (it.size < 500) error("database unavailable")
            emptyList()
        }
    }

    @Test
    fun activeWithEvidenceButNoMeasurementIsNotUntested() {
        val group = requireNotNull(StrategySnapshot.parse(
            """{"active":true,"activeTag":"sg","members":[
                {"tag":"sg","role":"active","lastCheckMs":180000,"delay":0,"available":true},
                {"tag":"backup","role":"standby","delay":138},
                {"tag":"down","role":"failed","delay":0}
            ]}"""
        ))
        val current = requireNotNull(group.displayedMember())
        assertEquals(2, group.availableCount)
        assertEquals(LatencyState.NO_DELAY, current.latencyState(false))
        assertEquals(LatencyState.CHECKING, current.latencyState(true))
        assertEquals(LatencyState.NO_DELAY, current.copy(available = false).latencyState(false))
        assertEquals(LatencyState.NO_DELAY, current.copy(lastCheckMs = 0L).latencyState(false))
        val cold = current.copy(available = false, lastCheckMs = 0L)
        assertEquals(LatencyState.UNTESTED, cold.latencyState(false))
        assertEquals(LatencyState.UNTESTED, cold.copy(pinned = true).latencyState(false))
        assertEquals(LatencyState.NO_DELAY, cold.copy(checkCount = 1).latencyState(false))
        assertEquals(LatencyState.CHECKING, cold.latencyState(true))
        assertEquals(LatencyState.MEASURED, group.members[1].latencyState(true))
        assertEquals(LatencyState.UNAVAILABLE, group.members[2].latencyState(false))
        assertEquals(LatencyState.UNAVAILABLE, current.copy(error = "timeout").latencyState(false))
    }

    @Test
    fun onlyTheSameRunningBalancerAndMemberSetCanSupplyEditorCounts() {
        val members = (1..24).joinToString(",") { """{"tag":"sg-$it","profileId":$it}""" }
        val snapshot = requireNotNull(StrategySnapshot.parse(
            """{"active":true,"strategyKind":"balancer","editProfileId":71,
                "totalCount":24,"availableCount":22,"members":[$members]}"""
        ))
        val ids = (24L downTo 1L).toSet()
        assertTrue(snapshot.matchesEditor(71L, ids))
        assertEquals(22, snapshot.availableCount)
        assertFalse(snapshot.matchesEditor(72L, ids))
        assertFalse(snapshot.matchesEditor(0L, ids))
        assertFalse(snapshot.matchesEditor(71L, ids - 1L + 41L))
        assertFalse(snapshot.matchesEditor(71L, ids - 1L))
        assertFalse(snapshot.copy(active = false).matchesEditor(71L, ids))
        assertFalse(snapshot.copy(strategyKind = "group").matchesEditor(71L, ids))
    }

    @Test
    fun lowestLatencyIgnoresSavedStrategyOrderAndKeepsTiesStable() {
        val group = StrategySnapshot.parse(
            """
            {
              "active":true, "strategyType":"autoselect", "selectionMode":"latency",
              "activeTag":"sg-5", "pinnedTag":"sg-5", "pinnedProfileId":5,
              "members":[
                {"tag":"down","error":"timeout","delay":1},
                {"tag":"sg-5","profileId":5,"active":true,"pinned":true,"delay":127},
                {"tag":"new"},
                {"tag":"tie2","delay":123},
                {"tag":"tie1","delay":123},
                {"tag":"first","delay":114}
              ]
            }
            """.trimIndent()
        )!!
        val order = listOf("first", "tie2", "tie1", "sg-5", "new", "down")
        assertEquals(order, group.membersForDisplay(false).map { it.tag })
        assertEquals(order, group.membersForDisplay(true).map { it.tag })
        assertEquals("sg-5", group.displayedMember()?.tag)
        assertEquals("down", group.members.first().tag)
    }

    @Test
    fun locateUsesIdentityAcrossDuplicateNamesReorderingAndUnpinning() {
        val group = StrategySnapshot.parse(
            """
            {
              "active":true, "activeTag":"a", "activeProfileId":1,
              "pinnedTag":"b", "pinnedProfileId":2,
              "members":[
                {"name":"Singapore","tag":"a","profileId":1,"active":true},
                {"name":"Singapore","tag":"b","profileId":2,"pinned":true}
              ]
            }
            """.trimIndent()
        )!!
        assertEquals(2L, group.displayedMember()?.profileId)
        assertEquals(2L, group.copy(members = group.members.reversed()).displayedMember()?.profileId)
        assertEquals(2L, group.copy(pinnedTag = "").displayedMember()?.profileId)
        assertNull(group.copy(members = group.members.take(1)).displayedMember())
        assertEquals(1L, group.copy(pinnedTag = "", pinnedProfileId = 0).displayedMember()?.profileId)
    }

    @Test
    fun onlyLatencyGroupsHideTheSortToggle() {
        val group = StrategySnapshot.parse("""{"active":true,"strategyType":"autoselect"}""")!!
        assertTrue(group.latencyOnly)
        assertTrue(group.copy(strategyType = "leastPing").latencyOnly)
        assertTrue(group.copy(strategyType = "least_ping").latencyOnly)
        assertFalse(group.copy(selectionMode = "priority").latencyOnly)
        assertFalse(group.copy(selectionMode = "fallback").latencyOnly)
        assertFalse(group.copy(strategyType = "failover").latencyOnly)
        assertFalse(group.copy(strategyType = "random").latencyOnly)
    }

    @Test
    fun parseReturnsNullOnEmptyMalformedOrInactiveJson() {
        assertNull(StrategySnapshot.parse(null))
        assertNull(StrategySnapshot.parse(""))
        assertNull(StrategySnapshot.parse("{not-json"))
        assertNull(StrategySnapshot.parse("""{"active":false,"groupTag":"proxy"}"""))
    }

    @Test
    fun parseExtractsActivePinnedAndUnavailableMembers() {
        val json = """
            {
              "active": true,
              "strategyKey": "balancer_42",
              "strategyKind": "balancer",
              "strategyId": 42,
              "editProfileId": 42,
              "editGroupId": 0,
              "groupName": "日本策略组",
              "groupTag": "balancer-42",
              "strategyType": "leastPing",
              "activeTag": "out-1",
              "activeProfileId": 101,
              "activeName": "Japan 01",
              "activeDelay": 120,
              "pinnedTag": "out-1",
              "pinnedProfileId": 101,
              "pinnedName": "Japan 01",
              "checking": false,
              "lastCheckMs": 1700000000000,
              "members": [
                {
                  "tag": "out-1",
                  "profileId": 101,
                  "name": "Japan 01",
                  "delay": 120,
                  "error": "",
                  "lastCheckMs": 1700000000000,
                  "active": true,
                  "pinned": true
                },
                {
                  "tag": "out-2",
                  "profileId": 102,
                  "name": "Japan 02",
                  "delay": 0,
                  "error": "context deadline exceeded",
                  "lastCheckMs": 1699999995000,
                  "active": false,
                  "pinned": false
                }
              ]
            }
        """.trimIndent()

        val snap = StrategySnapshot.parse(json)
        assertNotNull(snap)
        snap!!
        assertTrue(snap.active)
        assertTrue(snap.isPinned)
        assertTrue(snap.canEdit)
        assertEquals("balancer_42", snap.strategyKey)
        assertEquals("日本策略组", snap.groupName)
        assertEquals("leastPing", snap.strategyType)
        assertEquals(101L, snap.pinnedProfileId)
        assertEquals(120, snap.activeDelay)
        assertEquals(2, snap.members.size)

        val first = snap.members[0]
        assertTrue(first.active)
        assertTrue(first.pinned)
        assertFalse(first.isUnavailable)
        assertEquals(120, first.delay)

        val second = snap.members[1]
        assertFalse(second.active)
        assertFalse(second.pinned)
        assertTrue(second.isUnavailable)
        assertEquals("context deadline exceeded", second.error)
    }

    @Test
    fun computeRelativeTimeHandlesBoundaryBuckets() {
        val now = 1_700_000_000_000L

        assertEquals(TimeBucket.NEVER, StrategySnapshot.computeRelativeTime(0L, now).bucket)
        assertEquals(TimeBucket.NEVER, StrategySnapshot.computeRelativeTime(-1L, now).bucket)

        // Future timestamp clamps to 0s -> JUST_NOW
        assertEquals(TimeBucket.JUST_NOW, StrategySnapshot.computeRelativeTime(now + 5_000L, now).bucket)
        assertEquals(TimeBucket.JUST_NOW, StrategySnapshot.computeRelativeTime(now, now).bucket)
        assertEquals(TimeBucket.JUST_NOW, StrategySnapshot.computeRelativeTime(now - 9_999L, now).bucket)

        val sec10 = StrategySnapshot.computeRelativeTime(now - 10_000L, now)
        assertEquals(TimeBucket.SECONDS, sec10.bucket)
        assertEquals(10, sec10.amount)

        val sec59 = StrategySnapshot.computeRelativeTime(now - 59_999L, now)
        assertEquals(TimeBucket.SECONDS, sec59.bucket)
        assertEquals(59, sec59.amount)

        val min1 = StrategySnapshot.computeRelativeTime(now - 60_000L, now)
        assertEquals(TimeBucket.MINUTES, min1.bucket)
        assertEquals(1, min1.amount)

        val min59 = StrategySnapshot.computeRelativeTime(now - 3_599_000L, now)
        assertEquals(TimeBucket.MINUTES, min59.bucket)
        assertEquals(59, min59.amount)

        val hr1 = StrategySnapshot.computeRelativeTime(now - 3_600_000L, now)
        assertEquals(TimeBucket.HOURS, hr1.bucket)
        assertEquals(1, hr1.amount)

        val hr23 = StrategySnapshot.computeRelativeTime(now - 86_399_000L, now)
        assertEquals(TimeBucket.HOURS, hr23.bucket)
        assertEquals(23, hr23.amount)

        val day1 = StrategySnapshot.computeRelativeTime(now - 86_400_000L, now)
        assertEquals(TimeBucket.DAYS, day1.bucket)
        assertEquals(1, day1.amount)

        val day7 = StrategySnapshot.computeRelativeTime(now - 7 * 86_400_000L, now)
        assertEquals(TimeBucket.DAYS, day7.bucket)
        assertEquals(7, day7.amount)
    }

    @Test
    fun parseExtractsAutoSelectMetadataRolesAndStats() {
        val json = """
            {
              "active": true,
              "strategyKey": "balancer_9",
              "strategyKind": "balancer",
              "strategyId": 9,
              "editProfileId": 9,
              "editGroupId": 0,
              "groupName": "SG Auto",
              "groupTag": "balancer-9",
              "strategyType": "autoselect",
              "selectionMode": "latency",
              "balanceEnabled": true,
              "availableCount": 3,
              "totalCount": 5,
              "lastSwitchMs": 1700000100000,
              "switchReason": "best_available",
              "nextCheckSec": 205,
              "learnedSiteCount": 18,
              "learnEnabled": true,
              "localOffline": false,
              "activeTag": "out-1",
              "activeProfileId": 101,
              "activeName": "SG 01",
              "activeDelay": 320,
              "pinnedTag": "",
              "pinnedProfileId": 0,
              "pinnedName": "",
              "checking": false,
              "lastCheckMs": 1700000200000,
              "members": [
                {
                  "tag": "out-1",
                  "profileId": 101,
                  "name": "SG 01",
                  "delay": 320,
                  "error": "",
                  "lastCheckMs": 1700000200000,
                  "active": true,
                  "pinned": false,
                  "role": "active",
                  "checkCount": 8,
                  "failCount": 0
                },
                {
                  "tag": "out-2",
                  "profileId": 102,
                  "name": "SG 02",
                  "delay": 506,
                  "error": "",
                  "lastCheckMs": 1700000190000,
                  "active": false,
                  "pinned": false,
                  "role": "standby",
                  "checkCount": 8,
                  "failCount": 0
                },
                {
                  "tag": "out-3",
                  "profileId": 103,
                  "name": "SG 03",
                  "delay": 523,
                  "error": "",
                  "lastCheckMs": 1700000180000,
                  "active": false,
                  "pinned": false,
                  "role": "reserve",
                  "checkCount": 8,
                  "failCount": 1
                },
                {
                  "tag": "out-4",
                  "profileId": 104,
                  "name": "SG 04",
                  "delay": 490,
                  "error": "",
                  "lastCheckMs": 1700000170000,
                  "active": false,
                  "pinned": false,
                  "role": "reserve",
                  "checkCount": 8,
                  "failCount": 0
                },
                {
                  "tag": "out-5",
                  "profileId": 105,
                  "name": "SG 05",
                  "delay": 0,
                  "error": "passive suspect cooldown",
                  "lastCheckMs": 1700000160000,
                  "active": false,
                  "pinned": false,
                  "role": "suspect",
                  "checkCount": 4,
                  "failCount": 3,
                  "suspectUntilMs": 1700000260000,
                  "suspectRemainingSec": 45
                }
              ]
            }
        """.trimIndent()

        val snap = StrategySnapshot.parse(json)!!
        assertEquals("autoselect", snap.strategyType)
        assertEquals("latency", snap.selectionMode)
        assertTrue(snap.balanceEnabled)
        assertEquals(3, snap.availableCount)
        assertEquals(5, snap.totalCount)
        assertEquals(1700000100000L, snap.lastSwitchMs)
        assertEquals("best_available", snap.switchReason)
        assertEquals(205, snap.nextCheckSec)
        assertEquals(18, snap.learnedSiteCount)
        assertTrue(snap.learnEnabled)
        assertFalse(snap.localOffline)

        assertEquals(StrategySnapshot.MemberSubtitleKind.CARRYING_TRAFFIC, StrategySnapshot.resolveMemberSubtitleKind(snap.members[0]))
        assertEquals(StrategySnapshot.MemberSubtitleKind.STANDBY, StrategySnapshot.resolveMemberSubtitleKind(snap.members[1]))
        assertEquals(StrategySnapshot.MemberSubtitleKind.NONE, StrategySnapshot.resolveMemberSubtitleKind(snap.members[2]))
        assertFalse(StrategySnapshot.shouldShowPartialFailureWarning(snap.members[2]))
        assertEquals(StrategySnapshot.MemberSubtitleKind.NONE, StrategySnapshot.resolveMemberSubtitleKind(snap.members[3]))
        assertEquals(StrategySnapshot.MemberSubtitleKind.SUSPECT, StrategySnapshot.resolveMemberSubtitleKind(snap.members[4]))
        assertEquals(45, snap.members[4].suspectRemainingSec)
        assertEquals(-2L, StrategySnapshotHelper.ACTION_CLEAR_LEARNED)
        assertEquals(":clear_learned", StrategySnapshot.CLEAR_LEARNED_TAG)
    }

    @Test
    fun partialFailureWarningRequiresRepeatedFailures() {
        val singleBlip = StrategyMemberSnapshot(
            tag = "out-1", profileId = 1, name = "N1", delay = 100, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "reserve", checkCount = 8, failCount = 1,
        )
        assertFalse(StrategySnapshot.shouldShowPartialFailureWarning(singleBlip))
        assertEquals(StrategySnapshot.MemberSubtitleKind.NONE, StrategySnapshot.resolveMemberSubtitleKind(singleBlip))

        val lowRatioTwoFails = singleBlip.copy(checkCount = 10, failCount = 2)
        assertFalse(StrategySnapshot.shouldShowPartialFailureWarning(lowRatioTwoFails))

        val unstable = singleBlip.copy(checkCount = 8, failCount = 3)
        assertTrue(StrategySnapshot.shouldShowPartialFailureWarning(unstable))
        assertEquals(StrategySnapshot.MemberSubtitleKind.PARTIAL_FAILURES, StrategySnapshot.resolveMemberSubtitleKind(unstable))
    }

    @Test
    fun sortMembersForDisplaySinksUnavailableNodesPreservingRelativeOrder() {
        val failedA = StrategyMemberSnapshot(
            tag = "out-a", profileId = 1, name = "Failed A", delay = 0, error = "i/o timeout", lastCheckMs = 0L,
            active = false, pinned = false, role = "failed",
        )
        val standby1 = StrategyMemberSnapshot(
            tag = "out-b", profileId = 2, name = "Standby 1", delay = 180, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby",
        )
        val pinnedActive = StrategyMemberSnapshot(
            tag = "out-c", profileId = 3, name = "Pinned Active", delay = 220, error = "", lastCheckMs = 0L,
            active = true, pinned = true, role = "active",
        )
        val failedB = StrategyMemberSnapshot(
            tag = "out-d", profileId = 4, name = "Failed B", delay = 0, error = "connection refused", lastCheckMs = 0L,
            active = false, pinned = false, role = "failed",
        )
        val standby2 = StrategyMemberSnapshot(
            tag = "out-e", profileId = 5, name = "Standby 2", delay = 150, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby",
        )

        val sorted = StrategySnapshot.sortMembersForDisplay(listOf(failedA, standby1, pinnedActive, failedB, standby2))
        assertEquals(
            listOf("out-c", "out-b", "out-e", "out-a", "out-d"),
            sorted.map { it.tag },
        )
    }

    @Test
    fun sortMembersForDisplayLatencyAscOrdersLowestDelayFirstAndSinksUnavailable() {
        val failed1 = StrategyMemberSnapshot(
            tag = "out-f1", profileId = 1, name = "Failed 1", delay = 0, error = "i/o timeout", lastCheckMs = 0L,
            active = false, pinned = false, role = "failed",
        )
        val activeSlow = StrategyMemberSnapshot(
            tag = "out-active", profileId = 2, name = "Active 220", delay = 220, error = "", lastCheckMs = 0L,
            active = true, pinned = false, role = "active",
        )
        val standby180 = StrategyMemberSnapshot(
            tag = "out-180", profileId = 3, name = "Standby 180", delay = 180, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby",
        )
        val standby93 = StrategyMemberSnapshot(
            tag = "out-93", profileId = 4, name = "Standby 93", delay = 93, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby",
        )
        val untested = StrategyMemberSnapshot(
            tag = "out-untested", profileId = 5, name = "Untested", delay = 0, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "reserve",
        )
        val standby111 = StrategyMemberSnapshot(
            tag = "out-111", profileId = 6, name = "Standby 111", delay = 111, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby",
        )
        val failed2 = StrategyMemberSnapshot(
            tag = "out-f2", profileId = 7, name = "Failed 2", delay = 0, error = "connection refused", lastCheckMs = 0L,
            active = false, pinned = false, role = "failed",
        )

        val input = listOf(failed1, activeSlow, standby180, standby93, untested, standby111, failed2)

        val latencySorted = StrategySnapshot.sortMembersForDisplay(
            input,
            StrategySnapshot.MemberDisplaySort.LATENCY_ASC,
        )
        assertEquals(
            listOf("out-93", "out-111", "out-180", "out-active", "out-untested", "out-f1", "out-f2"),
            latencySorted.map { it.tag },
        )

        val defaultSorted = StrategySnapshot.sortMembersForDisplay(
            input,
            StrategySnapshot.MemberDisplaySort.DEFAULT_ORDER,
        )
        assertEquals(
            listOf("out-active", "out-180", "out-93", "out-untested", "out-111", "out-f1", "out-f2"),
            defaultSorted.map { it.tag },
        )
    }

    @Test
    fun shouldWrapToolbarSubtitleAvoidsDoubleWrapping() {
        assertTrue(StrategySnapshot.shouldWrapToolbarSubtitle("日本"))
        assertFalse(StrategySnapshot.shouldWrapToolbarSubtitle("(日本🇯🇵)策略组：最低延迟"))
        assertFalse(StrategySnapshot.shouldWrapToolbarSubtitle("日本策略组"))
        assertFalse(StrategySnapshot.shouldWrapToolbarSubtitle("香港策略組"))
        assertFalse(StrategySnapshot.shouldWrapToolbarSubtitle("(US)"))
        assertFalse(StrategySnapshot.shouldWrapToolbarSubtitle("   "))
    }

    @Test
    fun sortMembersForDisplayDefaultOrderReflectsRealStrategyTakeoverOrder() {
        val activeSlow = StrategyMemberSnapshot(
            tag = "out-active", profileId = 1, name = "Active 220", delay = 220, error = "", lastCheckMs = 0L,
            active = true, pinned = false, role = "active", tier = 1,
        )
        val standby420 = StrategyMemberSnapshot(
            tag = "out-420", profileId = 2, name = "Standby 420", delay = 420, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby", tier = 1,
        )
        val standby110 = StrategyMemberSnapshot(
            tag = "out-110", profileId = 3, name = "Standby 110", delay = 110, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby", tier = 1,
        )
        val standby150 = StrategyMemberSnapshot(
            tag = "out-150", profileId = 4, name = "Standby 150", delay = 150, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "standby", tier = 1,
        )
        val untested = StrategyMemberSnapshot(
            tag = "out-untested", profileId = 5, name = "Untested", delay = 0, error = "", lastCheckMs = 0L,
            active = false, pinned = false, role = "reserve", tier = 1,
        )
        val failed = StrategyMemberSnapshot(
            tag = "out-failed", profileId = 6, name = "Failed", delay = 0, error = "i/o timeout", lastCheckMs = 0L,
            active = false, pinned = false, role = "failed", tier = 1,
        )

        val latencyOrder = StrategySnapshot.sortMembersForDisplay(
            listOf(failed, activeSlow, standby420, standby110, untested, standby150),
            StrategySnapshot.MemberDisplaySort.DEFAULT_ORDER,
            selectionMode = "latency",
        )
        assertEquals(
            listOf("out-active", "out-110", "out-150", "out-420", "out-untested", "out-failed"),
            latencyOrder.map { it.tag },
        )

        val t1Active = activeSlow.copy(tag = "t1-active", delay = 180, tier = 1)
        val t2Fast = standby110.copy(tag = "t2-fast", delay = 90, tier = 2)
        val t1Standby140 = standby150.copy(tag = "t1-140", delay = 140, tier = 1)
        val t1Standby110 = standby110.copy(tag = "t1-110", delay = 110, tier = 1)
        val ungroupedFast = standby110.copy(tag = "ungrouped-70", delay = 70, tier = 0)
        val t1Failed = failed.copy(tag = "t1-failed", tier = 1)

        val priorityOrder = StrategySnapshot.sortMembersForDisplay(
            listOf(t1Failed, t1Active, t2Fast, t1Standby140, ungroupedFast, t1Standby110),
            StrategySnapshot.MemberDisplaySort.DEFAULT_ORDER,
            selectionMode = "priority",
        )
        assertEquals(
            listOf("t1-active", "t1-110", "t1-140", "t2-fast", "ungrouped-70", "t1-failed"),
            priorityOrder.map { it.tag },
        )

        val fallbackOrder = StrategySnapshot.sortMembersForDisplay(
            listOf(failed, activeSlow, standby420, standby110),
            StrategySnapshot.MemberDisplaySort.DEFAULT_ORDER,
            selectionMode = "fallback",
        )
        assertEquals(
            listOf("out-active", "out-420", "out-110", "out-failed"),
            fallbackOrder.map { it.tag },
        )
    }

    @Test
    fun parseExtractsMemberTier() {
        val json = """
            {
              "active": true,
              "strategyType": "autoselect",
              "selectionMode": "priority",
              "members": [
                {
                  "tag": "out-1",
                  "profileId": 101,
                  "name": "Tier 2 Node",
                  "delay": 95,
                  "role": "standby",
                  "tier": 2
                }
              ]
            }
        """.trimIndent()
        val snap = StrategySnapshot.parse(json)!!
        assertEquals(2, snap.members[0].tier)
    }

    @Test
    fun classifyErrorMapsWrappedGoErrorsBeforeGenericProbeWrapper() {
        assertEquals(StrategySnapshot.ErrorKind.NONE, StrategySnapshot.classifyError("   "))
        assertEquals(
            StrategySnapshot.ErrorKind.TIMEOUT,
            StrategySnapshot.classifyError("Get \"https://www.gstatic.com/generate_204\": dial tcp 1.2.3.4:443: i/o timeout"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.TIMEOUT,
            StrategySnapshot.classifyError("context deadline exceeded"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.REFUSED,
            StrategySnapshot.classifyError("dial tcp 127.0.0.1:443: connect: connection refused"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.RESET,
            StrategySnapshot.classifyError("read tcp 10.0.0.2:12345->1.2.3.4:443: read: connection reset by peer"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.TLS,
            StrategySnapshot.classifyError("Get \"https://example.com\": tls: failed to verify certificate: x509: certificate signed by unknown authority"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.DNS,
            StrategySnapshot.classifyError("Get \"https://example.com\": dial tcp: lookup example.com: no such host"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.UNREACHABLE,
            StrategySnapshot.classifyError("connect: network is unreachable"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.EOF,
            StrategySnapshot.classifyError("Get \"https://example.com\": unexpected EOF"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.PROBE_FAILED,
            StrategySnapshot.classifyError("probe failed: unexpected status 502"),
        )
        assertEquals(
            StrategySnapshot.ErrorKind.UNKNOWN,
            StrategySnapshot.classifyError("custom backend error"),
        )
    }

    @Test
    fun resolveBalancerStrategyTagTracksHotSwitchedBalancerAndClearsOnSingleNode() {
        val balancerTagMap = mapOf(
            10L to "香港",
            20L to "美国",
        )

        // Switched from initial balancer (10 -> "香港") to another balancer (20 -> "美国")
        val switchedBalancer = StrategySnapshotHelper.resolveBalancerStrategyTag(
            currentProfileId = 20L,
            currentProfileType = ProxyEntity.TYPE_BALANCER,
            configActiveStrategyKind = "balancer",
            configActiveStrategyId = 10L,
            configActiveStrategyTag = "香港",
            balancerTagMap = balancerTagMap,
        )
        assertEquals(20L to "美国", switchedBalancer)

        // Staying on initial balancer falls back to configActiveStrategyTag if balancerTagMap lacks entry
        val fallbackInitial = StrategySnapshotHelper.resolveBalancerStrategyTag(
            currentProfileId = 10L,
            currentProfileType = ProxyEntity.TYPE_BALANCER,
            configActiveStrategyKind = "balancer",
            configActiveStrategyId = 10L,
            configActiveStrategyTag = "香港",
            balancerTagMap = emptyMap(),
        )
        assertEquals(10L to "香港", fallbackInitial)

        // Switching to a plain single node must not inherit the old startup balancer
        val switchedSingleNode = StrategySnapshotHelper.resolveBalancerStrategyTag(
            currentProfileId = 30L,
            currentProfileType = ProxyEntity.TYPE_VMESS,
            configActiveStrategyKind = "balancer",
            configActiveStrategyId = 10L,
            configActiveStrategyTag = "香港",
            balancerTagMap = balancerTagMap,
        )
        assertNull(switchedSingleNode)

        // Chain profile backed by a balancer keeps the chain's balancer tag
        val chainWithBalancer = StrategySnapshotHelper.resolveBalancerStrategyTag(
            currentProfileId = 40L,
            currentProfileType = ProxyEntity.TYPE_CHAIN,
            configActiveStrategyKind = "balancer",
            configActiveStrategyId = 20L,
            configActiveStrategyTag = "美国",
            balancerTagMap = balancerTagMap,
        )
        assertEquals(20L to "美国", chainWithBalancer)
    }

    @Test
    fun liveDelayForProfileReturnsActivePinnedUnavailableOrNull() {
        val snap = requireNotNull(StrategySnapshot.parse(
            """
            {
              "active": true,
              "strategyKey": "balancer_42",
              "strategyKind": "balancer",
              "strategyId": 42,
              "editProfileId": 42,
              "activeTag": "sg-1",
              "activeDelay": 128,
              "members": [
                {"tag": "sg-1", "profileId": 1, "delay": 128, "active": true, "available": true},
                {"tag": "sg-2", "profileId": 2, "delay": 349, "pinned": false, "available": true},
                {"tag": "sg-3", "profileId": 3, "delay": 0, "error": "timeout", "role": "failed"}
              ]
            }
            """.trimIndent()
        ))

        // Active member delay when unpinned
        assertEquals(128, snap.liveDelayForProfile(42L))
        // Non-matching profile or inactive snapshot or non-balancer kind returns null
        assertNull(snap.liveDelayForProfile(99L))
        assertNull(snap.copy(active = false).liveDelayForProfile(42L))
        assertNull(snap.copy(strategyKind = "group").liveDelayForProfile(42L))
        // Fallback to strategyId when editProfileId is unset
        assertEquals(128, snap.copy(editProfileId = 0L, strategyId = 42L).liveDelayForProfile(42L))
        // Pinned healthy member overrides active member
        val pinnedHealthy = snap.copy(
            pinnedTag = "sg-2",
            pinnedProfileId = 2L,
            members = snap.members.map { it.copy(pinned = it.tag == "sg-2") },
        )
        assertEquals(349, pinnedHealthy.liveDelayForProfile(42L))
        // Pinned unavailable member returns -1
        val pinnedDown = snap.copy(
            pinnedTag = "sg-3",
            pinnedProfileId = 3L,
            members = snap.members.map { it.copy(pinned = it.tag == "sg-3") },
        )
        assertEquals(-1, pinnedDown.liveDelayForProfile(42L))
    }
}
