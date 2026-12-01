package io.nekohasekai.sagernet.route

import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.utils.PackageCache
import libcore.Libcore
import java.io.File

/**
 * 智能分流引擎（Smart Routing Engine）：
 * 根据用户在设置中所选的国家/地区（如 cn / ir / ru / tr / id / in / vn / br），
 * 自动执行「应用级 (App) + 域名级 (GeoSite & DNS) + IP 级 (GeoIP)」三维智能国内外分流。
 */
object SmartRouteRules {

    /** 浏览器与通用网页组件：不在应用层锁定，交由下层按域名与真实 IP 动态分流 */
    val BROWSER_AND_HYBRID_PACKAGES = setOf(
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "com.chrome.canary",
        "org.chromium.chrome",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "org.mozilla.fenix",
        "org.mozilla.focus",
        "com.microsoft.emmx",
        "com.microsoft.emmx.canary",
        "com.microsoft.emmx.beta",
        "com.microsoft.emmx.dev",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        "com.opera.browser",
        "com.opera.browser.beta",
        "com.opera.mini.native",
        "com.opera.touch",
        "com.opera.gx",
        "com.vivaldi.browser",
        "com.vivaldi.browser.snapshot",
        "com.duckduckgo.mobile.android",
        "mark.via",
        "mark.via.gp",
        "com.kiwibrowser.browser",
        "org.cromite.cromite",
        "app.vanadium.browser",
        "org.torproject.torbrowser",
        "org.mozilla.fenix.nightly",
        "com.UCMobile",
        "com.UCMobile.intl",
        "com.tencent.mtt",
        "com.quark.browser",
        "com.baidu.searchbox",
        "com.android.browser",
        "com.mi.globalbrowser",
        "com.sec.android.app.sbrowser",
        "com.heytap.browser",
        "com.coloros.browser",
        "com.vivo.browser",
        "com.huawei.browser",
        "com.hihonor.browser",
        "com.google.android.webview",
        "com.android.webview",
        "idm.internet.download.manager",
        "idm.internet.download.manager.plus"
    )

    /** 国际版/海外发行版国内厂商应用：不归入中国大陆直连，交由海外规则或下层域名动态分流 */
    private val INTERNATIONAL_CN_EXCLUDED_PACKAGES = setOf(
        "com.bilibili.app.in",
        "cn.wps.moffice_eng"
    )

    /** 含站外网页/跨境内容的混合型国内内容与社交应用：智能分流下不在应用层强制直连，交由域名与真实 IP 动态分流（分应用代理手动选择除外） */
    val HYBRID_CONTENT_PACKAGES = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.xingin.xhs",
        "com.zhihu.android",
        "com.sina.weibo",
        "com.sina.weibolite",
        "com.coolapk.market",
        "tv.danmaku.bili",
        "com.douban.frodo"
    )

    /** 系统底层核心组件：不参与应用层强绑 */
    private val SYSTEM_EXCLUDED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.providers.telephony",
        "com.android.providers.downloads",
        "com.android.providers.downloads.ui",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.android.captiveportallogin",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.android.externalstorage",
        "com.android.shell",
        "com.android.phone",
        "com.android.nfc",
        "com.android.bluetooth",
        "com.google.android.inputmethod.latin",
        "com.google.android.inputmethod.pinyin",
        BuildConfig.APPLICATION_ID
    )

    /** 核心海外专属应用（始终优先走代理隧道与远程抗污染 DNS） */
    val CORE_FOREIGN_PACKAGES = setOf(
        // Google 核心套件
        "com.android.vending",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.google.android.apps.youtube.kids",
        "app.revanced.android.youtube",
        "com.bvanced.android.youtube",
        "com.google.android.gm",
        "com.google.android.apps.maps",
        "com.google.android.apps.photos",
        "com.google.android.apps.translate",
        "com.google.android.apps.docs",
        "com.google.android.googlequicksearchbox",
        "com.google.android.apps.bard",
        // 国际即时通讯与社交
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.telegram.messenger.beta",
        "org.telegram.plus",
        "org.thunderdog.challegram",
        "tw.nekomimi.nekogram",
        "uz.unnarsx.cherrygram",
        "com.radolyn.ayugram",
        "xyz.nextalone.nagram",
        "xyz.nextalone.nnngram",
        "nu.gpu.nagram",
        "nu.gpu.nagramx",
        "nu.gpu.nagramxturbo",
        "com.exteragram.messenger",
        "com.exteraless.messenger",
        "org.forkgram.messenger",
        "it.octogram.android",
        "top.nkbe.niagram",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.discord",
        "com.twitter.android",
        "com.instagram.android",
        "com.instagram.barcelona",
        "com.facebook.katana",
        "com.facebook.orca",
        "com.facebook.lite",
        "com.reddit.frontpage",
        "jp.naver.line.android",
        "com.snapchat.android",
        "com.pinterest",
        "com.tumblr",
        "com.linkedin.android",
        "org.thoughtcrime.securesms",
        "com.viber.voip",
        "com.kakao.talk",
        // AI 与生产力工具
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "ai.perplexity.app.android",
        "ai.x.grok",
        "com.microsoft.copilot",
        "com.facebook.aura",
        "com.app.museai",
        "com.quora.poe",
        "ai.character.app",
        "com.github.android",
        "io.notion.app",
        // 海外流媒体、短视频与国际服游戏
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.netflix.mediaclient",
        "com.spotify.music",
        "tv.twitch.android.app",
        "com.valvesoftware.android.steam.community",
        "com.roblox.client",
        "com.tencent.ig",
        "com.pubg.krmobile",
        "com.supercell.clashofclans",
        "com.supercell.brawlstars",
        "com.Supercell.clashroyale",
        "com.nianticlabs.pokemongo",
        "com.binance.dev",
        "com.okinc.okex.gp"
    )

    private val FOREIGN_PACKAGE_PREFIXES = listOf(
        "com.google.android.apps.",
        "org.telegram.",
        "xyz.nextalone.",
        "nu.gpu.nagram",
        "com.exteragram.",
        "com.exteraless.",
        "com.openai.",
        "com.anthropic.",
        "ai.perplexity.",
        "ai.character.",
        "com.museai.",
        "com.facebook.",
        "com.instagram.",
        "com.twitter.",
        "com.netflix.",
        "com.spotify.",
        "com.valvesoftware.",
        "com.supercell."
    )

    /** 中国大陆核心本土应用白名单（保留供分应用代理识别使用；混合内容应用由 HYBRID_CONTENT_PACKAGES 控制在智能分流中放行） */
    private val CN_EXPLICIT_PACKAGES = setOf(
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.tencent.tim",
        "com.tencent.wework",
        "com.tencent.qqmusic",
        "com.tencent.qqlive",
        "com.tencent.news",
        "com.tencent.WBlog",
        "com.tencent.tmgp.sgame",
        "com.tencent.tmgp.pubgmhd",
        "com.tencent.jkchess",
        "com.tencent.lolm",
        "com.eg.android.AlipayGphone",
        "com.taobao.taobao",
        "com.taobao.litetao",
        "com.taobao.idlefish",
        "com.taobao.trip",
        "com.alibaba.wireless",
        "com.alibaba.android.rimet",
        "com.jingdong.app.mall",
        "com.xunmeng.pinduoduo",
        "tv.danmaku.bili",
        "com.ss.android.ugc.aweme",
        "com.ss.android.ugc.aweme.lite",
        "com.ss.android.article.news",
        "com.ss.android.lark",
        "com.ss.android.auto",
        "com.dragon.read",
        "com.smile.gifmaker",
        "com.kuaishou.nebula",
        "com.xingin.xhs",
        "com.sankuai.meituan",
        "com.sankuai.meituan.takeoutnew",
        "com.dianping.v1",
        "me.ele",
        "com.netease.cloudmusic",
        "com.netease.newsreader.activity",
        "com.netease.mail",
        "com.kugou.android",
        "cn.kuwo.player",
        "com.autonavi.minimap",
        "com.baidu.BaiduMap",
        "com.baidu.tieba",
        "com.baidu.netdisk",
        "com.zhihu.android",
        "com.sina.weibo",
        "com.sina.weibolite",
        "com.coolapk.market",
        "com.MobileTicket",
        "com.sdu.didi.psnger",
        "com.unionpay",
        "ctrip.android.view",
        "com.Qunar",
        "com.shizhuang.duapp",
        "com.cubic.autohome",
        "com.douban.frodo",
        "com.hupu.games",
        "com.sf.activity",
        "com.cainiao.wireless",
        "com.greenpoint.android.mc10086.activity",
        "com.sinovatech.unicom.ui",
        "com.ct.client",
        "cn.gov.tax.its",
        "com.tmri.app.main",
        "com.qiyi.video",
        "com.youku.phone",
        "com.hunantv.imgo.activity",
        "com.wudaokou.hippo",
        "com.achievo.vipshop",
        "com.yinxiang"
    )

    private val CN_PACKAGE_PREFIXES = listOf(
        "cn.",
        "com.cn.",
        "com.tencent.",
        "com.alibaba.",
        "com.taobao.",
        "com.alipay.",
        "com.autonavi.",
        "com.baidu.",
        "com.bytedance.",
        "com.ss.android.",
        "com.netease.",
        "com.sina.",
        "com.weibo.",
        "com.sankuai.",
        "com.meituan.",
        "com.jingdong.",
        "com.jd.",
        "com.xunmeng.",
        "com.youku.",
        "com.qiyi.",
        "com.iqiyi.",
        "com.hunantv.",
        "com.xiaomi.",
        "com.miui.",
        "com.huawei.",
        "com.hihonor.",
        "com.heytap.",
        "com.coloros.",
        "com.oppo.",
        "com.vivo.",
        "com.bbk.",
        "com.icbc.",
        "com.cmbchina.",
        "com.chinamworld.",
        "com.abchina.",
        "com.bankcomm.",
        "com.cebbank.",
        "com.pingan.",
        "com.spdb.",
        "com.cib.",
        "com.ecitic.",
        "com.cmbc.",
        "com.psbc."
    )

    /** 智能分流专用收紧前缀：移除易误伤出海游戏/国际应用的泛厂商前缀（com.tencent./com.bytedance./com.ss.android./com.netease./OEM等） */
    private val SMART_CN_PACKAGE_PREFIXES = listOf(
        "cn.",
        "com.cn.",
        "com.alibaba.",
        "com.taobao.",
        "com.alipay.",
        "com.autonavi.",
        "com.baidu.",
        "com.sina.",
        "com.weibo.",
        "com.sankuai.",
        "com.meituan.",
        "com.jingdong.",
        "com.jd.",
        "com.xunmeng.",
        "com.youku.",
        "com.qiyi.",
        "com.iqiyi.",
        "com.hunantv.",
        "com.icbc.",
        "com.cmbchina.",
        "com.chinamworld.",
        "com.abchina.",
        "com.bankcomm.",
        "com.cebbank.",
        "com.pingan.",
        "com.spdb.",
        "com.cib.",
        "com.ecitic.",
        "com.cmbc.",
        "com.psbc."
    )

    private val RU_EXPLICIT_PACKAGES = setOf(
        "com.vkontakte.android",
        "ru.sberbankmobile",
        "com.idamob.tinkoff.android",
        "ru.alfabank.mobile.android",
        "ru.vtb24.mobilebanking.android",
        "ru.ozon.app.android",
        "com.wildberries.ru",
        "com.avito.android",
        "ru.dublgis.dgismobile",
        "ru.rostel",
        "ru.mts.mymts",
        "ru.megafon.mlk",
        "ru.yandex.taxi",
        "ru.yandex.Maps",
        "ru.yandex.music",
        "ru.yandex.mail",
        "ru.beru.android"
    )

    private val RU_PACKAGE_PREFIXES = listOf(
        "ru.",
        "com.yandex.",
        "ru.yandex.",
        "com.vkontakte.",
        "com.vk."
    )

    private val IR_EXPLICIT_PACKAGES = setOf(
        "cab.snapp.passenger",
        "com.digikala",
        "ir.divar",
        "ir.torob",
        "com.farsitel.bazaar",
        "ir.mci.ecareapp",
        "com.myirancell",
        "ir.nasim",
        "ir.eitaa.messenger",
        "ir.rubika.app",
        "mobi.bale.messenger",
        "ir.gap.messenger",
        "mobi.plus.messenger"
    )

    private val IR_PACKAGE_PREFIXES = listOf(
        "ir.",
        "cab.snapp.",
        "com.digikala"
    )

    fun domesticExplicitPackages(country: String): Set<String> = when (country) {
        "cn" -> CN_EXPLICIT_PACKAGES
        "ru" -> RU_EXPLICIT_PACKAGES
        "ir" -> IR_EXPLICIT_PACKAGES
        "tr" -> setOf("com.turkcell.bip", "com.ziraat.ziraatmobil", "com.garanti.cepsubesi", "com.sahibinden", "trendyol.com", "com.getir")
        "id" -> setOf("com.gojek.app", "com.tokopedia.tkpd", "com.shopee.id", "id.dana", "ovo.id")
        "in" -> setOf("net.one97.paytm", "com.phonepe.app", "com.flipkart.android", "in.amazon.mShop.android.shopping", "com.jio.myjio")
        "vn" -> setOf("com.zing.zalo", "com.vng.zalopay", "com.shopee.vn", "vn.tiki.app.tikiandroid")
        "br" -> setOf("com.nu.production", "com.mercadolivre", "br.com.bb.android", "com.itau", "br.gov.caixa.tem")
        else -> CN_EXPLICIT_PACKAGES
    }

    fun domesticPackagePrefixes(country: String): List<String> = when (country) {
        "cn" -> CN_PACKAGE_PREFIXES
        "ru" -> RU_PACKAGE_PREFIXES
        "ir" -> IR_PACKAGE_PREFIXES
        "tr" -> listOf("tr.", "com.turkcell.", "com.ziraat.")
        "id" -> listOf("id.", "co.id.", "com.gojek.", "com.tokopedia.")
        "in" -> listOf("in.", "co.in.")
        "vn" -> listOf("vn.", "com.zing.", "com.vng.")
        "br" -> listOf("br.", "com.br.")
        else -> listOf("$country.")
    }

    /** 各国家/地区的核心直连域名后缀保底列表 */
    fun domesticCoreDomainSuffixes(country: String): List<String> = when (country) {
        "cn" -> listOf(
            "cn",
            "xn--fiqs8s", // .中国
            "douyin.com", "iesdouyin.com", "bytedance.com", "snssdk.com", "pstatp.com", "bytecdn.cn",
            "qq.com", "tencent.com", "weixin.com", "qpic.cn", "gtimg.cn",
            "taobao.com", "alipay.com", "alicdn.com", "tmall.com", "alibaba.com", "aliyun.com",
            "baidu.com", "bdstatic.com", "bilibili.com", "bilivideo.com", "hdslb.com",
            "jd.com", "360buyimg.com", "pinduoduo.com", "yangkeduo.com",
            "meituan.com", "dianping.com", "xiaohongshu.com", "xhscdn.com",
            "amap.com", "sina.com.cn", "weibo.com", "zhihu.com", "163.com", "126.net", "sohu.com"
        )
        "ir" -> listOf(
            "ir",
            "digikala.com", "snapp.ir", "divar.ir", "shaparak.ir", "aparat.com", "cafebazaar.ir", "torob.com"
        )
        "ru" -> listOf(
            "ru", "su", "xn--p1ai", // .рф
            "yandex.ru", "yandex.net", "yandex.com", "ya.ru", "vk.com", "userapi.com",
            "mail.ru", "sberbank.ru", "tbank.ru", "tinkoff.ru", "ozon.ru", "wb.ru", "wildberries.ru", "avito.ru", "gosuslugi.ru"
        )
        "tr" -> listOf("tr", "com.tr", "gov.tr", "sahibinden.com", "trendyol.com", "hepsiburada.com", "turkcell.com.tr")
        "id" -> listOf("id", "co.id", "go.id", "tokopedia.com", "gojek.com", "shopee.co.id", "bukalapak.com")
        "in" -> listOf("in", "co.in", "gov.in", "flipkart.com", "paytm.com", "phonepe.com", "jio.com", "hotstar.com")
        "vn" -> listOf("vn", "com.vn", "gov.vn", "zalo.me", "zing.vn", "vnexpress.net", "shopee.vn", "tiki.vn")
        "br" -> listOf("br", "com.br", "gov.br", "globo.com", "uol.com.br", "mercadolivre.com.br", "nubank.com.br")
        else -> listOf(country)
    }

    @Suppress("unused")
    private fun loadBundledForeignPackages(): Set<String> {
        return runCatching {
            SagerNet.application.assets.open("proxy_packagename.txt")
                .bufferedReader()
                .useLines { lines ->
                    lines.map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .toSet()
                }
        }.getOrDefault(emptySet())
    }

    private fun loadInstalledPackageNames(): Set<String> {
        runCatching { SagerNet.application }.getOrNull() ?: return emptySet()
        return runCatching {
            var pkgs = runCatching { PackageCache.installedPackages }.getOrNull()
            var apps = runCatching { PackageCache.installedApps }.getOrNull()
            if (pkgs.isNullOrEmpty() && apps.isNullOrEmpty()) {
                runCatching { PackageCache.awaitLoadSync() }
                pkgs = runCatching { PackageCache.installedPackages }.getOrNull()
                apps = runCatching { PackageCache.installedApps }.getOrNull()
            }
            when {
                !pkgs.isNullOrEmpty() -> pkgs.keys.toSet()
                !apps.isNullOrEmpty() -> apps.keys.toSet()
                else -> emptySet()
            }
        }.getOrDefault(emptySet())
    }

    /**
     * 对本机已安装应用（或预置集合）进行国内/国外智能分类（FlClash 域名/IP/DNS 优先模式）。
     * 默认不加载预置长包名表 `proxy_packagename.txt`，仅强绑定高置信度国内外应用与前缀，
     * 浏览器、系统下载/媒体/网络组件及普通未命中应用均不绑定应用包名，交由下层域名与 IP 分流。
     */
    fun classifyApps(
        country: String,
        installedPackages: Set<String> = loadInstalledPackageNames(),
        bundledForeign: Set<String> = emptySet(),
        proxyAppsEnabled: Boolean = runCatching { DataStore.proxyApps }.getOrDefault(false),
        bypassMode: Boolean = runCatching { DataStore.bypass }.getOrDefault(true),
        individualPackages: Set<String> = runCatching {
            DataStore.individual
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
        }.getOrDefault(emptySet()),
    ): Pair<Set<String>, Set<String>> {
        val normCountry = country.trim().lowercase().ifBlank { "cn" }
        val explicitDomestic = domesticExplicitPackages(normCountry)
        val domesticPrefixes = if (normCountry == "cn") SMART_CN_PACKAGE_PREFIXES else domesticPackagePrefixes(normCountry)

        val resolvedForeign = LinkedHashSet<String>()
        val resolvedDomestic = LinkedHashSet<String>()

        if (installedPackages.isNotEmpty()) {
            for (pkg in installedPackages) {
                if (pkg in SYSTEM_EXCLUDED_PACKAGES ||
                    pkg in BROWSER_AND_HYBRID_PACKAGES ||
                    pkg in HYBRID_CONTENT_PACKAGES ||
                    pkg in INTERNATIONAL_CN_EXCLUDED_PACKAGES
                ) {
                    continue
                }

                when {
                    pkg in CORE_FOREIGN_PACKAGES -> resolvedForeign.add(pkg)
                    pkg in explicitDomestic -> resolvedDomestic.add(pkg)
                    FOREIGN_PACKAGE_PREFIXES.any { pkg.startsWith(it) } -> resolvedForeign.add(pkg)
                    domesticPrefixes.any { pkg.startsWith(it) } -> resolvedDomestic.add(pkg)
                    pkg in bundledForeign -> resolvedForeign.add(pkg)
                }
            }
        }

        // 确保核心常用应用即使在未完成全量包扫描时也有保底覆盖
        for (pkg in CORE_FOREIGN_PACKAGES) {
            if (pkg !in SYSTEM_EXCLUDED_PACKAGES &&
                pkg !in BROWSER_AND_HYBRID_PACKAGES &&
                pkg !in HYBRID_CONTENT_PACKAGES
            ) {
                if (installedPackages.isEmpty() || pkg in installedPackages) {
                    resolvedForeign.add(pkg)
                }
            }
        }
        for (pkg in explicitDomestic) {
            if (pkg !in SYSTEM_EXCLUDED_PACKAGES &&
                pkg !in BROWSER_AND_HYBRID_PACKAGES &&
                pkg !in HYBRID_CONTENT_PACKAGES &&
                pkg !in INTERNATIONAL_CN_EXCLUDED_PACKAGES &&
                pkg !in resolvedForeign
            ) {
                if (installedPackages.isEmpty() || pkg in installedPackages) {
                    resolvedDomestic.add(pkg)
                }
            }
        }

        // 尊重用户在「分应用代理」中的手动选择优先级，防止用户勾选的国内应用被智能分流强制直连
        if (proxyAppsEnabled && individualPackages.isNotEmpty()) {
            if (!bypassMode) {
                // 仅代理选中应用模式：用户显式勾选的应用优先走代理，从本国直连名单中移除
                for (pkg in individualPackages) {
                    if (pkg in SYSTEM_EXCLUDED_PACKAGES) continue
                    resolvedDomestic.remove(pkg)
                    if (pkg !in BROWSER_AND_HYBRID_PACKAGES) {
                        resolvedForeign.add(pkg)
                    }
                }
            } else {
                // 绕过选中应用模式：用户显式勾选绕过的应用从海外代理名单中移除并归入直连
                for (pkg in individualPackages) {
                    if (pkg in SYSTEM_EXCLUDED_PACKAGES) continue
                    resolvedForeign.remove(pkg)
                    if (pkg !in BROWSER_AND_HYBRID_PACKAGES) {
                        resolvedDomestic.add(pkg)
                    }
                }
            }
        }

        return Pair(resolvedDomestic, resolvedForeign)
    }

    private fun hasLocalDb(fileName: String): Boolean = runCatching {
        val extDir = SagerNet.application.getExternalFilesDir(null) ?: SagerNet.application.filesDir
        val filesDir = SagerNet.application.filesDir
        if (File(extDir, fileName).isFile || File(filesDir, fileName).isFile) {
            return@runCatching true
        }
        runCatching { Libcore.ensureGeoAssets() }
        File(extDir, fileName).isFile || File(filesDir, fileName).isFile
    }.getOrDefault(false)

    private fun hasGeositeCategory(code: String, catalog: RuleSetCatalog?): Boolean {
        if (hasLocalDb("geosite.db")) {
            val supported = runCatching { Libcore.hasGeositeCode(code) }.getOrNull()
            if (supported != null) return supported
        }
        return catalog?.urlOf("geosite:$code") != null
    }

    /**
     * 构建当前国家/地区的完整四层精准智能分流规则列表：
     * 1. 私有内网域名 (geosite:private) -> 直连 + 本地 DNS
     * 2. Google Play 商店 + 海外专属软件 + 海外明确域名库 (geosite:geolocation-!cn) -> 代理 + 远程抗污染 DNS
     * 3. 本国专属软件 + 本国域名 (geosite:<country> + 核心本国域名后缀) -> 直连 + 本地直连 DNS
     * 4. 本国 IP 段 (geoip:<country>) -> 直连（在 ConfigBuilder 前置按需无污染解析）
     * 5. 其余未命中流量由 route.final 兜底走主代理节点
     */
    fun buildSmartRules(rawCountry: String = "cn"): List<RuleEntity> {
        val country = rawCountry.trim().lowercase().ifBlank { "cn" }
        val rules = ArrayList<RuleEntity>()
        val catalog = runCatching { RuleSetCatalog.current() }.getOrNull()

        // 1. 私有内网域名优先直连（防止局域网/公司内网域名泄漏或走远程 DNS）
        if (hasGeositeCategory("private", catalog)) {
            rules.add(
                RuleEntity(
                    name = "Smart-Private",
                    domains = "geosite:private",
                    outbound = -1L,
                    enabled = true
                )
            )
        }

        // 2. Google Play 商店专线保护（防止被 .cn 等后缀直连规则误伤）
        val playDomains = buildList {
            if (hasGeositeCategory("google-play", catalog)) {
                add("geosite:google-play")
            }
            addAll(
                listOf(
                    "domain:googleapis.cn",
                    "domain:gvt1.com",
                    "domain:gvt2.com",
                    "domain:gvt3.com",
                    "domain:gvt1-cn.com",
                    "domain:gvt2-cn.com",
                    "domain:googleusercontent.com",
                    "domain:play.googleapis.com",
                    "domain:android.clients.google.com",
                    "domain:xn--ngstr-lra8j.com",
                    "domain:xn--ngstr-cn-8za9o.com"
                )
            )
        }
        rules.add(
            RuleEntity(
                name = "Smart-GooglePlay",
                domains = playDomains.joinToString("\n"),
                outbound = 0L,
                enabled = true
            )
        )

        // 3. 应用级与明确海外域名分类：混合应用放行至下层按域名/IP 动态分流
        val (domesticApps, foreignApps) = classifyApps(country)
        if (foreignApps.isNotEmpty()) {
            rules.add(
                RuleEntity(
                    name = "Smart-Foreign-Apps",
                    packages = foreignApps,
                    outbound = 0L,
                    enabled = true
                )
            )
        }
        if (country == "cn" && hasGeositeCategory("geolocation-!cn", catalog)) {
            rules.add(
                RuleEntity(
                    name = "Smart-Foreign-Domains",
                    domains = "geosite:geolocation-!cn",
                    outbound = 0L,
                    enabled = true
                )
            )
        }
        if (domesticApps.isNotEmpty()) {
            rules.add(
                RuleEntity(
                    name = "Smart-Domestic-Apps-$country",
                    packages = domesticApps,
                    outbound = -1L,
                    enabled = true
                )
            )
        }

        // 4. 本国域名级智能分流：仅在当前离线库/目录实际支持该国家代码时附加 geosite:<country>
        val domainEntries = LinkedHashSet<String>()
        val geositeTag = "geosite:$country"
        if (hasGeositeCategory(country, catalog)) {
            domainEntries.add(geositeTag)
        }
        domesticCoreDomainSuffixes(country).forEach { suffix ->
            domainEntries.add("domain:$suffix")
        }
        if (domainEntries.isNotEmpty()) {
            rules.add(
                RuleEntity(
                    name = "Smart-Domestic-Domains-$country",
                    domains = domainEntries.joinToString("\n"),
                    outbound = -1L,
                    enabled = true
                )
            )
        }

        // 5. 本国 GeoIP 地址段兜底直连（未知长尾域名在 ConfigBuilder 内先通过无污染 DNS 解析真实 IP）
        val ipEntries = LinkedHashSet<String>()
        val geoipTag = "geoip:$country"
        if (catalog?.urlOf(geoipTag) != null || hasLocalDb("geoip.db")) {
            ipEntries.add(geoipTag)
        }
        if (ipEntries.isNotEmpty()) {
            rules.add(
                RuleEntity(
                    name = "Smart-Domestic-IP-$country",
                    ip = ipEntries.joinToString("\n"),
                    outbound = -1L,
                    enabled = true
                )
            )
        }

        return rules
    }
}
