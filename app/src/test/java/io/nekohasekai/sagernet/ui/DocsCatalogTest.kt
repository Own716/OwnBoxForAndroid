package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocsCatalogTest {

    private fun loadCatalog(directory: String): DocsCatalog {
        val relative = "src/main/res/$directory/guides.xml"
        val file = listOf(File(relative), File("app", relative)).first(File::isFile)
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("string")
        val texts = (0 until nodes.length).map { nodes.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent }
        val names = R.string::class.java.fields.filter { it.name.startsWith("guide_") }
            .associate { it.getInt(null) to it.name }
        return DocsCatalog { texts.getValue(names.getValue(it)) }
    }

    private val catalog = loadCatalog("values-zh-rCN")

    @Test
    fun everyLanguageCanSearchAllGuides() {
        for (lang in listOf("", "-ru", "-ja", "-ko", "-fa", "-zh-rCN", "-zh-rTW")) {
            val localized = loadCatalog("values$lang")
            assertEquals(catalog.entries.map { it.id }, localized.entries.map { it.id })
            for (entry in localized.entries) {
                assertTrue(entry.title.isNotBlank() && entry.summary.isNotBlank())
                val matches = localized.filter(entry.categoryId, entry.title)
                assertTrue("Missing $lang guide " + entry.id,
                    matches.filterIsInstance<DocListItem.Entry>().any { it.entry.id == entry.id })
            }
        }
    }

    private fun containsEmojiOrSymbolPictograph(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp == 0xFE0F) {
                return true
            }
            i += charCount
        }
        return false
    }

    private fun allTextBlobs(): List<String> {
        val list = ArrayList<String>()
        catalog.categories.forEach { cat ->
            list.add(cat.chipLabel)
            list.add(cat.headerTitle)
            list.add(cat.headerDesc)
        }
        catalog.entries.forEach { e ->
            list.add(e.title)
            list.add(e.badge)
            list.add(e.summary)
            list.add(e.desc)
            list.add(e.notes)
            list.add(e.recommendation)
            list.add(e.keywords)
        }
        return list
    }

    @Test
    fun catalogStructureAndCoverageAreValid() {
        val categoryIds = catalog.categories.map { it.id }
        assertTrue(categoryIds.isNotEmpty())
        assertEquals(categoryIds.size, categoryIds.distinct().size)
        assertFalse(categoryIds.contains(DocsCatalog.CATEGORY_ALL))

        val entryIds = catalog.entries.map { it.id }
        assertTrue(entryIds.size >= 70)
        assertEquals(entryIds.size, entryIds.distinct().size)

        catalog.entries.forEach { entry ->
            assertTrue("Unknown categoryId ${entry.categoryId}", entry.categoryId in categoryIds)
            assertTrue("Empty title for ${entry.id}", entry.title.isNotBlank())
            assertTrue("Empty badge for ${entry.id}", entry.badge.isNotBlank())
            assertTrue("Empty summary for ${entry.id}", entry.summary.isNotBlank())
            assertTrue("Empty desc for ${entry.id}", entry.desc.isNotBlank())
            assertTrue("Empty notes for ${entry.id}", entry.notes.isNotBlank())
            assertTrue("Empty recommendation for ${entry.id}", entry.recommendation.isNotBlank())
            assertTrue("Empty keywords for ${entry.id}", entry.keywords.isNotBlank())
        }

        catalog.categories.forEach { cat ->
            assertTrue(
                "Category ${cat.id} should contain at least one entry",
                catalog.entries.any { it.categoryId == cat.id },
            )
        }
    }

    @Test
    fun catalogHasNoEmojisRawTitleKeysOrStaleLegacyContent() {
        val rawTitleKeyPattern = Regex("""\([a-z][A-Za-z0-9_]*\)""")
        catalog.entries.forEach { entry ->
            assertFalse(
                "Title '${entry.title}' must not expose raw variable names",
                rawTitleKeyPattern.containsMatchIn(entry.title),
            )
        }

        val forbiddenLegacyStrings = listOf(
            "2.9.10",
            "least-load",
            "consistent-hash",
            "round-robin",
            "最大纳入节点数",
            "rank_top_n",
            "standby_size",
        )
        allTextBlobs().forEach { text ->
            assertFalse("Emoji found in docs text: $text", containsEmojiOrSymbolPictograph(text))
            forbiddenLegacyStrings.forEach { legacy ->
                assertFalse(
                    "Stale legacy term '$legacy' found in docs text: $text",
                    text.contains(legacy, ignoreCase = true),
                )
            }
        }
    }

    @Test
    fun catalogReflectsLatestV261124FeaturesAndDefaults() {
        val joined = allTextBlobs().joinToString("\n")
        assertTrue("Expected default MTU 1400", joined.contains("1400"))
        assertTrue("Expected default balancer tolerance 30 ms", joined.contains("30 ms"))
        assertTrue("Expected default speed test simple download + 8000ms", joined.contains("简单下载") && joined.contains("8000"))
        assertTrue("Expected fallback strategy coverage", joined.contains("故障转移"))
        assertTrue("Expected connections monitor coverage", joined.contains("分流连接"))
        assertTrue("Expected HWID subscription toggle coverage", joined.contains("HWID"))
        assertTrue("Expected DNS quick presets coverage", joined.contains("快速预设"))
        assertTrue("Expected smart auto-stop without location permission", joined.contains("无需定位权限"))
        assertTrue("Expected AnyTLS mTLS coverage", joined.contains("AnyTLS") && joined.contains("mTLS"))
        assertTrue("Expected IPv6 dual-stack fallback coverage", joined.contains("回退至 IPv4"))
        assertFalse("resolveDestination must not be recommended ON with FakeDNS", joined.contains("「解析目标地址」建议开启"))
        assertTrue("Expected batch multi-select coverage", joined.contains("反选") && joined.contains("速度测试本组"))
        assertTrue("Expected compact vs detailed card speed rule", joined.contains("互斥替换") && joined.contains("双行"))
        assertTrue("Expected live update island coverage", joined.contains("实况通知") && joined.contains("灵动胶囊"))
        assertTrue("Expected smart auto-stop coverage", joined.contains("智能启停"))
        assertTrue("Expected QUIC blocking coverage", joined.contains("阻断 QUIC"))
        assertTrue("Expected Wi-Fi vs cellular FAQ coverage", joined.contains("连 Wi-Fi 时部分机场更新订阅"))
    }

    @Test
    fun catalogReflectsLatestV26121Features() {
        val joined = allTextBlobs().joinToString("\n")
        assertTrue("Expected traffic chart coverage", joined.contains("流量图表") && joined.contains("按应用"))
        assertTrue("Expected native Mieru coverage", joined.contains("Mieru"))
        assertTrue("Expected VLESS Reality dual-mode handshake coverage", joined.contains("VLESS Reality") && joined.contains("EOF"))
        assertTrue("Expected Hysteria2 SHA-256 fingerprint pin coverage", joined.contains("证书 SHA-256 指纹"))
        assertTrue("Expected plain-language multi-condition rule hint", joined.contains("只要满足其中任意一条就会生效"))
        assertTrue("Expected LAN sharing live speed & 15s cleanup coverage", joined.contains("局域网共享") && joined.contains("15 秒"))
        assertTrue("Expected strategy stats sort & source group coverage", joined.contains("延迟升序") && joined.contains("策略顺位"))
        assertTrue("Expected bottom bar floating styles & 1-RTT retest coverage", joined.contains("悬浮一体") && joined.contains("1-RTT"))
        assertTrue("Expected contributors card coverage", joined.contains("贡献者"))

        val sourceFilterEntry = catalog.entries.first { it.id == "strategy_member_source_filter" }
        assertFalse("Stale country code filter reference must be removed", sourceFilterEntry.desc.contains("国家代码"))
        val routeMatchEntry = catalog.entries.first { it.id == "routing_match_order_and_logic" }
        assertFalse("Main route tutorial prose should avoid raw OR jargon", routeMatchEntry.desc.contains("OR"))
    }

    @Test
    fun filterSupportsCategoryMultiTokenAndInternalKeySearch() {
        val allItems = catalog.filter(DocsCatalog.CATEGORY_ALL, "")
        val headers = allItems.filterIsInstance<DocListItem.Header>()
        val entries = allItems.filterIsInstance<DocListItem.Entry>()
        assertEquals(catalog.categories.size, headers.size)
        assertEquals(catalog.entries.size, entries.size)

        val strategyOnly = catalog.filter("strategy_group", "")
        assertEquals(1, strategyOnly.filterIsInstance<DocListItem.Header>().size)
        assertTrue(strategyOnly.filterIsInstance<DocListItem.Entry>().all { it.entry.categoryId == "strategy_group" })

        val wifiHits = catalog.filter(DocsCatalog.CATEGORY_ALL, "wifi 订阅")
            .filterIsInstance<DocListItem.Entry>()
            .map { it.entry.id }
        assertTrue(wifiHits.contains("faq_wifi_failed_cellular_ok"))

        val toleranceHits = catalog.filter(DocsCatalog.CATEGORY_ALL, "策略组 容差")
            .filterIsInstance<DocListItem.Entry>()
            .map { it.entry.id }
        assertTrue(toleranceHits.contains("strategy_tolerance_and_interrupt"))
        assertTrue(toleranceHits.contains("faq_balancer_interval_tolerance"))

        val keyHits = catalog.filter(DocsCatalog.CATEGORY_ALL, "showDirectSpeed")
            .filterIsInstance<DocListItem.Entry>()
            .map { it.entry.id }
        assertEquals(listOf("ui_notification_speed_and_group"), keyHits)

        val empty = catalog.filter(DocsCatalog.CATEGORY_ALL, "nonexistent_token_xyz_12345")
        assertTrue(empty.isEmpty())
    }

    @Test
    fun beginnerQuestionsAndPunctuationFindTheRightGuide() {
        fun results(term: String, category: String = DocsCatalog.CATEGORY_ALL) =
            catalog.filter(category, term).filterIsInstance<DocListItem.Entry>()
        for ((term, id) in listOf(
            "小白" to "quick_start_workflow",
            "订阅怎么更新" to "home_subscription_card_and_update",
            "怎么备份" to "tool_backup_chart_stun_leak",
            "怎么改语言" to "ui_theme_icon_scale_widget",
            "怎么把微信设置为直连" to "routing_presets",
            "怎么测速" to "home_test_panel",
            "切换节点" to "quick_switch",
            "第一次怎么用" to "quick_start_workflow",
            "国内外分流" to "quick_start_proxy_mode",
            "国内直连国外代理" to "quick_start_proxy_mode",
            "国内外分流怎么设置" to "quick_start_proxy_mode",
            "手动排序" to "home_reorder",
            "导出二维码" to "home_export",
            "微信直连" to "routing_presets",
            "桌面小组件" to "ui_widget",
            "来源有分歧" to "tool_ip_risk",
            "VPN 连不上" to "faq_vpn_start",
            "扫描二维码" to "quick_import",
            "预览版" to "tool_update",
            "怎么导入订阅" to "quick_import",
            "连上没网" to "faq_connected_no_internet",
            "为什么连上了没网？" to "faq_connected_no_internet",
            "请问，节点不见了怎么办？" to "home_cleanup",
            "订阅怎么导入？" to "quick_import",
            "节点不见了" to "home_cleanup",
            "检查预览版更新" to "tool_update",
            "启动时更新所有订阅" to "home_launch",
            "恢复跟随全局外观" to "home_layout",
            "Wi‑Fi　订阅" to "faq_wifi_failed_cellular_ok",
            "Ｇｏｏｇｌｅ，ＦＣＭ" to "perapp_google_play_solution",
        )) assertEquals(term, id, results(term).first().entry.id)
        assertTrue(results("怎么把微信设置为直连", "faq").isEmpty())
        assertTrue(results("启动时更新所有订阅", "faq").isEmpty())
        assertTrue(results("节点不见了", "home_subscription").any { it.entry.id == "home_cleanup" })
        assertTrue(results("手动关闭面板").single().excerpt?.contains("手动关闭面板") == true)
        assertEquals(catalog.entries.size, results("　 ").size)
        assertEquals(catalog.entries.size, results("， 、").size)
    }

    @Test
    fun routingPresetsMatchMenuAndBeginnerQuestions() {
        val guide = catalog.entries.first { it.id == "routing_presets" }
        for (question in listOf("自定义路由怎么设置？", "分流规则一键预设",
                "怎么设置自定义路由", "五个预设", "中国 IP 规则")) {
            val first = catalog.filter(DocsCatalog.CATEGORY_ALL, question).first() as DocListItem.Entry
            assertEquals(question, guide.id, first.entry.id)
        }
        for (name in listOf("国内应用直连", "海外应用代理", "屏蔽广告", "Google Play 下载修复", "Google FCM 消息推送")) {
            assertTrue(name, name in guide.desc || name in guide.notes)
        }
    }

    @Test
    fun allLocalesCoverRecentFeaturesAndMatchAcrossFields() {
        for (lang in listOf("", "-ru", "-ja", "-ko", "-fa", "-zh-rCN", "-zh-rTW")) {
            val all = loadCatalog("values$lang")
            assertEquals("quick_start_workflow", all.entries.first().id)
            val ids = all.entries.map { it.id }
            for (id in listOf("routing_presets", "quick_import", "home_launch", "home_layout", "home_search",
                "home_reorder", "home_export", "ui_widget", "ui_home_wallpaper_and_search", "tool_ip_risk",
                "home_test_panel", "home_cleanup", "protocol_wireguard", "tool_topology",
                "tool_speedtest", "tool_trace", "tool_more", "tool_update", "faq_vpn_start")) {
                assertTrue("Missing $lang $id", id in ids)
            }
            for (entry in all.entries) {
                val question = entry.title + " " + entry.badge
                assertTrue(all.filter(entry.categoryId, question)
                    .filterIsInstance<DocListItem.Entry>().any { it.entry.id == entry.id })
            }
        }
    }

    @Test
    fun catalogReflectsLatestV2711Features() {
        assertTrue("Expected at least 71 entries", catalog.entries.size >= 71)
        val byId = catalog.entries.associateBy { it.id }

        val wallpaper = byId.getValue("ui_home_wallpaper_and_search")
        assertTrue(wallpaper.desc.contains("首页壁纸") && wallpaper.desc.contains("卡片不透明度") && wallpaper.desc.contains("设置"))
        assertEquals(
            "ui_home_wallpaper_and_search",
            catalog.filter(DocsCatalog.CATEGORY_ALL, "壁纸").filterIsInstance<DocListItem.Entry>().first().entry.id,
        )
        assertEquals(
            "ui_home_wallpaper_and_search",
            catalog.filter(DocsCatalog.CATEGORY_ALL, "设置搜索").filterIsInstance<DocListItem.Entry>().first().entry.id,
        )

        val batch = byId.getValue("home_batch_multiselect")
        assertTrue(batch.desc.contains("导出配置") && batch.desc.contains("清理测试结果"))

        val display = byId.getValue("ui_home_display_preferences")
        assertTrue(display.desc.contains("落地 IP 显示方式") && display.desc.contains("不显示，关闭自动查询"))

        val traffic = byId.getValue("tool_traffic_chart")
        assertTrue(traffic.desc.contains("启用流量图表"))
        assertFalse(traffic.notes.contains("也没有单独的关闭开关"))

        val strategy = byId.getValue("strategy_cold_start_and_probe")
        assertTrue(strategy.desc.contains("检测超时") && strategy.desc.contains("检测并发数"))

        val obs = byId.getValue("observatory_speedtest_params")
        assertTrue(obs.desc.contains("4 秒"))
        assertFalse(obs.desc.contains("3000 毫秒"))

        val routeMatch = byId.getValue("routing_match_order_and_logic")
        assertTrue(routeMatch.desc.contains("未启用规则") && routeMatch.desc.contains("修复规则"))

        val routeActions = byId.getValue("routing_actions_and_re2_editor")
        assertTrue(routeActions.desc.contains("DNS 解析器"))

        val subAdv = byId.getValue("group_subscription_advanced")
        assertTrue(subAdv.desc.contains("OwnBox/Android/27.1"))

        val wg = byId.getValue("protocol_wireguard")
        assertTrue(wg.desc.contains("MASQUE"))
    }
}
