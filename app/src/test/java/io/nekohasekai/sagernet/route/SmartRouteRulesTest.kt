package io.nekohasekai.sagernet.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartRouteRulesTest {

    @Test
    fun classifyAppsSeparatesDomesticForeignAndUnlocksHybridApps() {
        val sampleInstalled = setOf(
            "com.tencent.mm",
            "com.xingin.xhs",
            "com.zhihu.android",
            "tv.danmaku.bili",
            "com.bilibili.app.in",
            "cn.wps.moffice_eng",
            "com.eg.android.AlipayGphone",
            "com.icbc.im",
            "cn.gov.tax.its",
            "org.telegram.messenger",
            "com.google.android.youtube",
            "com.openai.chatgpt",
            "com.zhiliaoapp.musically",
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.microsoft.emmx"
        )

        val (domesticCn, foreignCn) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = sampleInstalled,
            bundledForeign = setOf("com.android.chrome", "org.telegram.messenger", "android")
        )

        // 纯国内应用应归入直连
        assertTrue(domesticCn.contains("com.eg.android.AlipayGphone"))
        assertTrue(domesticCn.contains("com.icbc.im"))
        assertTrue(domesticCn.contains("cn.gov.tax.its"))

        // 混合内容应用与国际版应用不再被应用层一刀切锁死直连
        for (hybrid in listOf(
            "com.tencent.mm",
            "com.xingin.xhs",
            "com.zhihu.android",
            "tv.danmaku.bili",
            "com.bilibili.app.in",
            "cn.wps.moffice_eng"
        )) {
            assertFalse("Hybrid/international package $hybrid must not be forced into domestic", domesticCn.contains(hybrid))
        }

        // 国外专属应用（含 TikTok 国际版）应归入代理
        assertTrue(foreignCn.contains("org.telegram.messenger"))
        assertTrue(foreignCn.contains("com.google.android.youtube"))
        assertTrue(foreignCn.contains("com.openai.chatgpt"))
        assertTrue(foreignCn.contains("com.zhiliaoapp.musically"))
        assertFalse(domesticCn.contains("com.zhiliaoapp.musically"))

        // 浏览器与系统核心不得被锁死在应用层
        assertFalse(domesticCn.contains("com.android.chrome"))
        assertFalse(foreignCn.contains("com.android.chrome"))
        assertFalse(domesticCn.contains("org.mozilla.firefox"))
        assertFalse(foreignCn.contains("org.mozilla.firefox"))
        assertFalse(domesticCn.contains("com.microsoft.emmx"))
        assertFalse(foreignCn.contains("com.microsoft.emmx"))
        assertFalse(foreignCn.contains("android"))
    }

    @Test
    fun buildSmartRulesAdaptsToSelectedCountryAndIncludesLayeredRules() {
        val cnRules = SmartRouteRules.buildSmartRules("cn")
        assertTrue(cnRules.any { it.outbound == -1L && it.domains.contains("geosite:private") })
        assertTrue(cnRules.any { it.outbound == 0L && it.domains.contains("geosite:geolocation-!cn") })
        assertTrue(cnRules.any { it.outbound == -1L && it.domains.contains("geosite:cn") && it.domains.contains("domain:cn") })
        assertTrue(cnRules.any { it.outbound == -1L && it.ip.contains("geoip:cn") })

        val ruRules = SmartRouteRules.buildSmartRules("ru")
        assertTrue(ruRules.any { it.outbound == -1L && it.domains.contains("geosite:ru") && it.domains.contains("domain:ru") })
        assertTrue(ruRules.any { it.outbound == -1L && it.ip.contains("geoip:ru") })

        val irRules = SmartRouteRules.buildSmartRules("ir")
        assertTrue(irRules.any { it.outbound == -1L && it.domains.contains("geosite:ir") && it.domains.contains("domain:ir") })
        assertTrue(irRules.any { it.outbound == -1L && it.ip.contains("geoip:ir") })
    }

    @Test
    fun classifyAppsRespectsPerAppProxySelection() {
        val sampleInstalled = setOf(
            "tv.danmaku.bili",
            "com.eg.android.AlipayGphone",
            "org.telegram.messenger"
        )

        // 当分应用代理开启且为「仅代理选中应用 (!bypassMode)」时，手动勾选的应用应走代理
        val (domesticProxyMode, foreignProxyMode) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = sampleInstalled,
            bundledForeign = emptySet(),
            proxyAppsEnabled = true,
            bypassMode = false,
            individualPackages = setOf("tv.danmaku.bili", "com.eg.android.AlipayGphone")
        )
        assertFalse(domesticProxyMode.contains("com.eg.android.AlipayGphone"))
        assertTrue(foreignProxyMode.contains("com.eg.android.AlipayGphone"))
        assertTrue(foreignProxyMode.contains("tv.danmaku.bili"))

        // 当分应用代理开启且为「绕过选中应用 (bypassMode)」时，手动勾选绕过的应用应从代理名单移除并归入直连
        val (domesticBypassMode, foreignBypassMode) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = sampleInstalled,
            bundledForeign = emptySet(),
            proxyAppsEnabled = true,
            bypassMode = true,
            individualPackages = setOf("org.telegram.messenger")
        )
        assertFalse(foreignBypassMode.contains("org.telegram.messenger"))
        assertTrue(domesticBypassMode.contains("org.telegram.messenger"))
    }

    @Test
    fun classifyAppsExcludesSystemDownloadAndNetworkPackages() {
        val systemPkgs = setOf(
            "com.android.providers.downloads",
            "com.android.providers.downloads.ui",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.android.captiveportallogin",
            "com.android.networkstack",
            "com.google.android.networkstack",
            "com.android.externalstorage",
            "com.android.shell",
        )
        val (domestic, foreign) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = systemPkgs + "com.eg.android.AlipayGphone",
            bundledForeign = systemPkgs,
            proxyAppsEnabled = false,
            individualPackages = emptySet()
        )
        for (pkg in systemPkgs) {
            assertFalse("System package $pkg must not be classified as domestic", domestic.contains(pkg))
            assertFalse("System package $pkg must not be classified as foreign", foreign.contains(pkg))
        }
        assertTrue(domestic.contains("com.eg.android.AlipayGphone"))
    }

    @Test
    fun classifyAppsBroadVendorPrefixDoesNotLockOverseasApps() {
        val (domestic, foreign) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = setOf("com.tencent.international.game", "com.taobao.taobao", "org.telegram.messenger"),
            bundledForeign = setOf("com.tencent.international.game"),
            proxyAppsEnabled = false,
            individualPackages = emptySet()
        )
        assertFalse(domestic.contains("com.tencent.international.game"))
        assertTrue(domestic.contains("com.taobao.taobao"))
        assertTrue(foreign.contains("org.telegram.messenger"))
    }

    @Test
    fun classifyAppsLeavesOrdinaryAppsUnclassifiedAndOmitsUninstalled() {
        val (domestic, foreign) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = setOf("com.example.unknownapp", "com.eg.android.AlipayGphone"),
            bundledForeign = emptySet(),
            proxyAppsEnabled = false,
            individualPackages = emptySet()
        )
        assertFalse(domestic.contains("com.example.unknownapp"))
        assertFalse(foreign.contains("com.example.unknownapp"))
        assertTrue(domestic.contains("com.eg.android.AlipayGphone"))
        assertFalse(foreign.contains("org.telegram.messenger"))
        assertFalse(domestic.contains("com.taobao.taobao"))
    }

    @Test
    fun classifyAppsDefaultsToEmptyBundledForeign() {
        val (domestic, foreign) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = setOf("com.eg.android.AlipayGphone", "com.android.providers.downloads"),
            proxyAppsEnabled = false,
            individualPackages = emptySet()
        )
        assertEquals(setOf("com.eg.android.AlipayGphone"), domestic)
        assertTrue(foreign.isEmpty())
    }

    @Test
    fun classifyAppsHandlesEdgeVariantsNagramXAndMuseAi() {
        val (domestic, foreign) = SmartRouteRules.classifyApps(
            country = "cn",
            installedPackages = setOf(
                "com.microsoft.emmx.canary",
                "com.microsoft.emmx.beta",
                "com.microsoft.emmx.dev",
                "nu.gpu.nagram",
                "nu.gpu.nagramx",
                "com.facebook.aura",
                "com.app.museai",
            ),
            proxyAppsEnabled = false,
            individualPackages = emptySet()
        )
        // Edge variants are hybrid browsers and must stay unlocked from app-level binding
        for (edge in listOf("com.microsoft.emmx.canary", "com.microsoft.emmx.beta", "com.microsoft.emmx.dev")) {
            assertFalse(domestic.contains(edge))
            assertFalse(foreign.contains(edge))
        }
        // Nagram X & Muse AI must be classified as foreign
        assertTrue(foreign.contains("nu.gpu.nagram"))
        assertTrue(foreign.contains("nu.gpu.nagramx"))
        assertTrue(foreign.contains("com.facebook.aura"))
        assertTrue(foreign.contains("com.app.museai"))
    }
}
