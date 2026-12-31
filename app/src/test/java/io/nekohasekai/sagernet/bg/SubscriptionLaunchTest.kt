package io.nekohasekai.sagernet.bg

import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubscriptionLaunchTest {
    private fun group(id: Long, scheduled: Boolean = false, proxyOnly: Boolean = false) =
        ProxyGroup(id = id, type = GroupType.SUBSCRIPTION, subscription = SubscriptionBean().apply {
            link = "https://example.invalid/$id"
            autoUpdate = scheduled
            updateModeOverride = if (proxyOnly) 1 else 0
            lastUpdated = 100
            autoUpdateDelay = 1440
        })

    @Test
    fun disabledDoesNotEvenLoadGroups() = runBlocking {
        SubscriptionUpdater.updateLaunchBatch(
            enabled = { false },
            subscriptions = { error("unexpected query") },
            current = { error("unexpected lookup") },
            globalSetting = { 0 }, connected = { error("unexpected connection check") },
            update = { error("unexpected update") }
        )
    }

    @Test
    fun coversUnscheduledAndScheduledGroupsAndContinuesAfterFailure() = runBlocking {
        val groups = listOf(
            group(1), group(2, scheduled = true), group(3, proxyOnly = true),
            group(4).apply { subscription!!.link = "  " }, ProxyGroup(id = 5),
            group(6).apply { subscription!!.link = "content://test/file" }
        )
        val calls = mutableListOf<Long>()
        SubscriptionUpdater.updateLaunchBatch(
            enabled = { true }, subscriptions = { groups }, current = groups.associateBy { it.id }::get,
            globalSetting = { 0 }, connected = { false },
            update = {
                calls.add(it.id)
                it.id != 1L
            }
        )
        assertEquals(listOf(1L, 2L, 6L), calls)
    }

    @Test
    fun mixedLaunchUsesEachCurrentOverrideEvenWhenGlobalRequiresProxy() = runBlocking {
        val queued = (1L..5L).map { group(it) }
        val current = listOf(
            group(1),
            group(2).apply { subscription!!.updateModeOverride = 2 },
            group(3).apply { subscription!!.updateModeOverride = 1 },
            group(4, scheduled = true).apply { subscription!!.updateModeOverride = 2 },
            group(5)
        ).associateBy { it.id }
        suspend fun runBatch(setting: Int, online: Boolean): List<Long> {
            val calls = mutableListOf<Long>()
            SubscriptionUpdater.updateLaunchBatch(
                enabled = { true }, subscriptions = { queued }, current = current::get,
                globalSetting = { setting }, connected = { online }, update = { calls.add(it.id) }
            )
            return calls
        }
        assertEquals(listOf(2L, 4L), runBatch(1, false))
        assertEquals(listOf(1L, 2L, 4L, 5L), runBatch(2, false))
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), runBatch(0, true))
    }

    @Test
    fun respectsDisconnectAndSwitchOffWhileRunning() = runBlocking {
        val groups = (1L..4L).map { group(it, proxyOnly = it <= 2) }
        val calls = mutableListOf<Long>()
        SubscriptionUpdater.updateLaunchBatch(
            enabled = { calls.size < 2 }, subscriptions = { groups },
            current = groups.associateBy { it.id }::get,
            globalSetting = { 0 }, connected = { calls.isEmpty() }, update = { calls.add(it.id) }
        )
        assertEquals(listOf(1L, 3L), calls)
    }

    @Test
    fun skipsRemovedAndAlreadyUpdatedGroupsAndUsesCurrentSettings() = runBlocking {
        val groups = (1L..4L).map { group(it) }
        val current = listOf(
            group(2).apply { subscription!!.lastUpdated = 101 },
            group(3).apply { subscription!!.link = "https://example.invalid/new" },
            group(4).apply { type = GroupType.BASIC }
        )
        val links = mutableListOf<String>()
        SubscriptionUpdater.updateLaunchBatch(
            enabled = { true }, subscriptions = { groups }, current = current.associateBy { it.id }::get,
            globalSetting = { 0 }, connected = { true }, update = { links.add(it.subscription!!.link) }
        )
        assertEquals(listOf("https://example.invalid/new"), links)
    }

    @Test
    fun coalescesRapidReopenButAllowsNextFreshLaunch() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val calls = mutableListOf<Long>()
        val group = group(1)
        suspend fun open() = SubscriptionUpdater.updateLaunchBatch(
            enabled = { true }, subscriptions = { listOf(group) }, current = { group },
            globalSetting = { 0 }, connected = { true }, update = {
                calls.add(it.id)
                started.complete(Unit)
                finish.await()
                true
            }
        )
        withTimeout(5000) {
            val first = launch { open() }
            started.await()
            open()
            finish.complete(Unit)
            first.join()
            open()
        }
        assertEquals(listOf(1L, 1L), calls)
    }

    @Test
    fun onlyFreshActivityCreationTriggersTheSilentBatch() {
        val main = listOf("src/main", "app/src/main", "../app/src/main").map(::File)
            .first { it.resolve("AndroidManifest.xml").exists() }
        val src = main.resolve("java/io/nekohasekai/sagernet")
        val activity = src.resolve("ui/MainActivity.kt").readText()
        val trigger = "SubscriptionUpdater.updateOnLaunch()"
        assertEquals(1, activity.split(trigger).size - 1)
        val create = activity.substringAfter("override fun onCreate(").substringBefore("override fun onResume(")
        val guard = create.substringBefore(trigger, "").trimEnd()
        assertTrue(guard.endsWith("if (savedInstanceState == null) {"))
        assertTrue(src.resolve("bg/SubscriptionUpdater.kt").readText()
            .contains("GroupUpdater.executeUpdate(it, byUser = false)"))
        val pref = main.resolve("res/xml/settings_advanced.xml").readText()
            .substringBefore("app:key=\"updateSubscriptionsOnLaunch\"", "").substringAfterLast("<SwitchPreferenceCompat")
        assertTrue(pref.contains("app:defaultValue=\"false\""))
    }
}
