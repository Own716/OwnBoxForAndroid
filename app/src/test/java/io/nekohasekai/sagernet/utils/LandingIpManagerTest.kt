package io.nekohasekai.sagernet.utils

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LandingIpManagerTest {

    private fun sampleInfo(country: String, ip: String, queryTimestamp: Long) = LandingIpInfo(
        ip = ip,
        country = country,
        countryCode = "JP",
        countryFlag = "🇯🇵",
        city = "Tokyo",
        region = "Tokyo",
        isp = "TestISP",
        org = "TestOrg",
        asn = "AS1234",
        durationMs = 120L,
        queryTimestamp = queryTimestamp,
    )

    @After
    fun tearDown() {
        LandingIpManager.clearCache()
    }

    @Test
    fun getCachedInfo_rejectsMismatchedOrInvalidProfileId() {
        val now = System.currentTimeMillis()
        LandingIpManager.setCacheForTest(101L, sampleInfo("日本", "1.2.3.4", now))

        val matched = LandingIpManager.getCachedInfo(expectedProfileId = 101L)
        assertNotNull(matched)
        assertEquals("日本", matched?.country)

        assertNull(LandingIpManager.getCachedInfo(expectedProfileId = 202L))
        assertNull(LandingIpManager.getCachedInfo(expectedProfileId = 0L))
        assertNull(LandingIpManager.getCachedInfo(expectedProfileId = -1L))
    }

    @Test
    fun getCachedInfo_rejectsExpiredCache() {
        val expiredTimestamp = System.currentTimeMillis() - LandingIpManager.CACHE_TTL_MS - 1_000L
        LandingIpManager.setCacheForTest(101L, sampleInfo("日本", "1.2.3.4", expiredTimestamp))

        assertNull(LandingIpManager.getCachedInfo(expectedProfileId = 101L))
    }

    @Test
    fun clearCache_removesStaleProfileAndData() {
        val now = System.currentTimeMillis()
        LandingIpManager.setCacheForTest(101L, sampleInfo("新加坡", "5.6.7.8", now))
        assertNotNull(LandingIpManager.getCachedInfo(expectedProfileId = 101L))

        LandingIpManager.clearCache()
        assertEquals(-1L, LandingIpManager.cachedProfileId)
        assertNull(LandingIpManager.getCachedInfo())
        assertNull(LandingIpManager.getCachedInfo(expectedProfileId = 101L))
    }

    private fun sourceFile(relative: String): File {
        return sequenceOf(File(relative), File("app", relative), File("../app", relative))
            .firstOrNull { it.exists() } ?: File(relative)
    }

    @Test
    fun selectorSwitchAndStatsBarRefresh_clearUiCacheAndSyncModernBar() {
        val mainActivitySrc = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/MainActivity.kt").readText()
        val cbStart = mainActivitySrc.indexOf("override fun cbSelectorUpdate(")
        assertTrue("cbSelectorUpdate must exist in MainActivity.kt", cbStart >= 0)
        val cbEnd = mainActivitySrc.indexOf("override fun onPreferenceDataStoreChanged", cbStart)
        assertTrue("cbSelectorUpdate block must end before onPreferenceDataStoreChanged", cbEnd > cbStart)
        val cbBlock = mainActivitySrc.substring(cbStart, cbEnd)
        val clearIdx = cbBlock.indexOf("LandingIpManager.clearCache(resetBackoff = true)")
        val refreshIdx = cbBlock.indexOf("binding.stats.refreshLandingIp(")
        assertTrue("cbSelectorUpdate must clear landing IP cache before refresh", clearIdx >= 0 && clearIdx < refreshIdx)

        val statsBarSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/widget/StatsBar.kt").readText()
        val fnStart = statsBarSrc.indexOf("fun refreshLandingIp(")
        assertTrue("refreshLandingIp must exist in StatsBar.kt", fnStart >= 0)
        val fnEnd = statsBarSrc.indexOf("fun updateSpeed(", fnStart)
        assertTrue("refreshLandingIp block must end before updateSpeed", fnEnd > fnStart)
        val fnBlock = statsBarSrc.substring(fnStart, fnEnd)
        assertTrue("refreshLandingIp must clear cache when forceRefresh", fnBlock.contains("LandingIpManager.clearCache(resetBackoff = true)"))
        assertTrue("refreshLandingIp must sync querying text to modernIpText", fnBlock.contains("modernIpText?.text = queryingText"))
        assertTrue("refreshLandingIp must sync intermediate IP display to modernIpText", fnBlock.contains("modernIpText?.text = display"))
    }

    @Test
    fun hotSwitchFixes_evictPoolSyncActiveNodeAndGuardSwitchDebounce() {
        val landingIpSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/utils/LandingIpManager.kt").readText()
        val clearStart = landingIpSrc.indexOf("fun clearCache(")
        val clearEnd = landingIpSrc.indexOf("fun getCachedInfo(", clearStart)
        val clearBlock = landingIpSrc.substring(clearStart, clearEnd)
        assertTrue("clearCache must evict stale OkHttp connections", clearBlock.contains("evictConnectionPool()"))

        val queryStart = landingIpSrc.indexOf("suspend fun queryLandingIp(")
        val queryBlock = landingIpSrc.substring(queryStart)
        val forceIdx = queryBlock.indexOf("if (forceRefresh)")
        val forceEnd = queryBlock.indexOf("} else {", forceIdx)
        val forceBlock = queryBlock.substring(forceIdx, forceEnd)
        assertTrue("forceRefresh path must evict stale OkHttp connections", forceBlock.contains("evictConnectionPool()"))

        val baseServiceSrc = sourceFile("src/main/java/io/nekohasekai/sagernet/bg/BaseService.kt").readText()
        val reloadStart = baseServiceSrc.indexOf("fun reload(")
        val reloadEnd = baseServiceSrc.indexOf("fun canReloadSelector(", reloadStart)
        val reloadBlock = baseServiceSrc.substring(reloadStart, reloadEnd)
        assertTrue("reload must check box.selectOutbound return value", reloadBlock.contains("val selected = box.selectOutbound(tag)"))
        assertTrue("reload must sync ActiveOutboundTracker after selector switch", reloadBlock.contains("ActiveOutboundTracker.checkAndUpdate(data)"))

        val mainActivitySrc = sourceFile("src/main/java/io/nekohasekai/sagernet/ui/MainActivity.kt").readText()
        val prefStart = mainActivitySrc.indexOf("Key.PROFILE_ID ->")
        val prefEnd = mainActivitySrc.indexOf("Key.SHOW_LANDING_IP ->", prefStart)
        val prefBlock = mainActivitySrc.substring(prefStart, prefEnd)
        assertTrue("Key.PROFILE_ID must guard against pending switch debounce", prefBlock.contains("DataStore.selectedProxy != DataStore.currentProfile"))
        assertTrue("Key.PROFILE_ID must reset bar without probing while switchPending", prefBlock.contains("binding.stats.resetForPendingSwitch()"))
    }
}
