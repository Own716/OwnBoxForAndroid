package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.fmt.ConfigBuildResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SelectorStartupSyncAndTrafficToggleTest {

    private fun repoFile(relative: String): File {
        val candidates = listOf(
            File(relative),
            File("../$relative"),
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relative from ${File(".").absolutePath}")
    }

    private fun buildConfigResult(
        selectorGroupId: Long,
        profileTagMap: Map<Long, String>,
    ): ConfigBuildResult = ConfigBuildResult(
        config = "{}",
        externalIndex = emptyList(),
        mainEntId = 1L,
        trafficMap = emptyMap(),
        profileTagMap = profileTagMap,
        selectorGroupId = selectorGroupId,
    )

    @Test
    fun resolveInitialSelectorTagReturnsTagOnlyForActiveSelectorGroups() {
        val selectorCfg = buildConfigResult(
            selectorGroupId = 5L,
            profileTagMap = mapOf(204L to "HK-ali157svip", 205L to "   "),
        )
        assertEquals("HK-ali157svip", resolveInitialSelectorTag(selectorCfg, 204L))
        assertNull(resolveInitialSelectorTag(selectorCfg, 999L))
        assertNull(resolveInitialSelectorTag(selectorCfg, 205L))

        val ungroupedSelectorCfg = buildConfigResult(
            selectorGroupId = 0L,
            profileTagMap = mapOf(12L to "SG-01"),
        )
        assertEquals("SG-01", resolveInitialSelectorTag(ungroupedSelectorCfg, 12L))

        val nonSelectorCfg = buildConfigResult(
            selectorGroupId = -1L,
            profileTagMap = mapOf(204L to "HK-ali157svip"),
        )
        assertNull(resolveInitialSelectorTag(nonSelectorCfg, 204L))
    }

    @Test
    fun launchSyncsSelectorBeforeAdaptersAndNativeCallbackGuardsActiveProfile() {
        val boxInstance = repoFile("app/src/main/java/io/nekohasekai/sagernet/bg/proto/BoxInstance.kt").readText()
        val launchBlock = boxInstance.substringAfter("\n    override fun launch() {")
            .substringBefore("\n    override fun close() {")
        val startIdx = launchBlock.indexOf("box.start()")
        val syncIdx = launchBlock.indexOf("syncInitialSelectorSelection()")
        val awgIdx = launchBlock.indexOf("amneziaWGAdapters.values.forEach")
        val pinIdx = launchBlock.indexOf("StrategySnapshotHelper.applyPersistedPin(this)")
        assertTrue(startIdx in 0 until syncIdx)
        assertTrue(syncIdx < awgIdx)
        assertTrue(syncIdx < pinIdx)

        val syncBlock = boxInstance.substringAfter("private fun syncInitialSelectorSelection()")
            .substringBefore("internal fun resolveInitialSelectorTag")
        assertTrue(syncBlock.contains("resolveInitialSelectorTag(config, profile.id)"))
        assertTrue(syncBlock.contains("box.selectOutbound(expectedTag)"))

        val nativeIface = repoFile("app/src/main/java/moe/matsuri/nb4a/NativeInterface.kt").readText()
        val callbackBlock = nativeIface.substringAfter("override fun selector_OnProxySelected(")
            .substringBefore("private fun Iterable<String>.toStringIterator")
        assertTrue(callbackBlock.contains("if (data.proxy?.profile?.id == id)"))
        assertFalse(callbackBlock.contains("if (data.proxy?.profile?.id == id && DataStore.currentProfile == id && DataStore.selectedProxy == id)"))
    }

    @Test
    fun showProfileTrafficToggleIsWiredAcrossSettingsUiBackupAndLocales() {
        val constants = repoFile("app/src/main/java/io/nekohasekai/sagernet/Constants.kt").readText()
        assertTrue(constants.contains("""const val SHOW_PROFILE_TRAFFIC = "showProfileTraffic""""))

        val dataStore = repoFile("app/src/main/java/io/nekohasekai/sagernet/database/DataStore.kt").readText()
        assertTrue(dataStore.contains("var showProfileTraffic by configurationStore.boolean(Key.SHOW_PROFILE_TRAFFIC) { true }"))

        val backup = repoFile("app/src/main/java/io/nekohasekai/sagernet/utils/BackupCodec.kt").readText()
        assertTrue(backup.contains("Key.SHOW_PROFILE_TRAFFIC to DataStore.showProfileTraffic"))

        val xml = repoFile("app/src/main/res/xml/settings_appearance.xml").readText()
        assertTrue(xml.contains("""app:key="showProfileTraffic""""))
        assertTrue(xml.contains("""app:defaultValue="true""""))
        assertTrue(xml.contains("""app:title="@string/show_profile_traffic""""))
        assertTrue(xml.contains("""app:summary="@string/show_profile_traffic_sum""""))

        val search = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/settings/SettingsSearch.kt").readText()
        assertTrue(search.contains(""""showProfileTraffic" ->"""))

        val docs = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/DocsCatalog.kt").readText()
        assertTrue(docs.contains("showProfileTraffic"))

        val config = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/ConfigurationFragment.kt").readText()
        assertTrue(config.contains("Key.SHOW_PROFILE_TRAFFIC -> homeRenderSnapshot = null"))
        assertTrue(config.contains("key == Key.SHOW_PROFILE_TRAFFIC"))
        assertTrue(config.contains("val showProfileTraffic: Boolean"))
        assertTrue(config.contains("showProfileTraffic = DataStore.showProfileTraffic"))
        assertTrue(config.contains("showTraffic(proxyEntity, !isCompact && snap.showProfileTraffic)"))
        assertTrue(config.contains("showTraffic(proxyEntity, snap.showProfileTraffic && !snap.compactProfileRows && snap.profileViewMode == 0)"))
        assertTrue(config.contains("val stack = grid && detailed && snap.showProfileTraffic && (hasAddress || alwaysShowAddress || isAllGroupsTab)"))

        val chain = repoFile("app/src/main/java/io/nekohasekai/sagernet/ui/profile/ChainSettingsActivity.kt").readText()
        assertTrue(chain.contains("val showTraffic = DataStore.showProfileTraffic && rx + tx != 0L"))

        val localeFiles = listOf(
            "app/src/main/res/values/strings.xml",
            "app/src/main/res/values-zh-rCN/strings.xml",
            "app/src/main/res/values-zh-rTW/settings_labels.xml",
            "app/src/main/res/values-ja/settings_labels.xml",
            "app/src/main/res/values-ko/settings_labels.xml",
            "app/src/main/res/values-ru/settings_labels.xml",
            "app/src/main/res/values-fa/settings_labels.xml",
        )
        localeFiles.forEach { path ->
            val content = repoFile(path).readText()
            assertTrue("Missing show_profile_traffic in $path", content.contains("""name="show_profile_traffic""""))
            assertTrue("Missing show_profile_traffic_sum in $path", content.contains("""name="show_profile_traffic_sum""""))
        }
    }
}
