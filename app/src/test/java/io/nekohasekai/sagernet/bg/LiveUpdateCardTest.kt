package io.nekohasekai.sagernet.bg

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdateCardTest {
    private val info = LiveUpdateFormatter.LiveUpdateInfo(
        profileName = "🇯🇵 日本 01", groupName = "策略组", downSpeed = "4 MB/s",
        upSpeed = "7 kB/s", totalDownTraffic = "1 GB", totalUpTraffic = "2 MB",
        totalTraffic = "1 GB", duration = "02:03", protocol = "VLESS",
        latency = "42 ms", directDownSpeed = "0 B/s", directUpSpeed = "325 B/s",
        ip = "192.0.2.1", server = "example.com", country = "日本",
    )

    @Test
    fun everyPresetUsesTheSameFieldsAsThePreview() {
        for (preset in listOf("group_first", "node_first", "minimal_ip", "full_stats")) {
            val template = LiveUpdateFormatter.getPresetTemplates(preset)
            val card = template.render(info)
            assertEquals(LiveUpdateFormatter.format(template.collapsed, info), card.collapsed)
            assertEquals(LiveUpdateFormatter.format(template.title, info), card.title)
            assertEquals(LiveUpdateFormatter.format(template.content, info), card.content)
            assertEquals(LiveUpdateFormatter.format(template.subText, info), card.summary)
        }
    }

    @Test
    fun customOrderAndSeparateTitlesSurviveBothIslandSizes() {
        val card = LiveUpdateFormatter.Templates(
            "{group}", "{profile}", "直连 ↑ {direct_up}", "代理 ↓ {down}",
        ).render(info)
        assertEquals("直连 ↑ 325 B/s\n代理 ↓ 4 MB/s", card.orderedBody)
        val params = JSONObject(card.focusParams(3)).getJSONObject("param_v2")
        val island = params.getJSONObject("param_island")
        val left = island.getJSONObject("bigIslandArea").getJSONObject("imageTextInfoLeft")
        assertEquals("策略组", left.getJSONObject("textInfo").getString("title"))
        assertEquals(LiveUpdateCard.PICTURE, left.getJSONObject("picInfo").getString("pic"))
        assertEquals(LiveUpdateCard.PICTURE, island.getJSONObject("smallIslandArea")
            .getJSONObject("picInfo").getString("pic"))
        val base = params.getJSONObject("baseInfo")
        assertEquals("🇯🇵 日本 01", base.getString("title"))
        assertEquals("直连 ↑ 325 B/s", base.getString("content"))
        assertEquals("代理 ↓ 4 MB/s", base.getString("subContent"))
        assertEquals("#FFFFFF", base.getString("colorTitleDark"))
        assertEquals("#FFFFFF", base.getString("colorContentDark"))
        assertEquals("#C5CAD3", base.getString("colorSubContentDark"))
        assertFalse(base.has("colorTitle"))
        assertFalse(base.has("colorContent"))
        assertFalse(params.toString().contains(info.ip))
        assertFalse(params.getBoolean("filterWhenNoPermission"))
        val actions = params.getJSONArray("actions")
        assertEquals(3, actions.length())
        repeat(3) { assertEquals("miui.focus.action_${it + 1}", actions.getJSONObject(it).getString("action")) }
    }

    @Test
    fun emptySummaryAndHiddenDirectSpeedDoNotAddRowsOrActions() {
        val t = LiveUpdateFormatter.Templates("{profile}", "{group}", "{latency}", "直连：↑ {direct_up} ↓ {direct_down}")
        val card = t.render(info.copy(directUpSpeed = "", directDownSpeed = ""))
        assertEquals("42 ms", card.orderedBody)
        val params = JSONObject(card.focusParams(0)).getJSONObject("param_v2")
        assertFalse(params.getJSONObject("baseInfo").has("subContent"))
        assertFalse(params.getJSONObject("baseInfo").has("colorSubContentDark"))
        assertFalse(params.has("actions"))
        assertEquals("42 ms", t.copy(subText = "").render(info).orderedBody)
    }

    @Test
    fun summaryOnlyKeepsThePrimaryTextColor() {
        val card = LiveUpdateCard("JP", "日本", "", "自定义摘要")
        val base = JSONObject(card.focusParams(0)).getJSONObject("param_v2").getJSONObject("baseInfo")
        assertEquals("自定义摘要", base.getString("content"))
        assertEquals("#FFFFFF", base.getString("colorContentDark"))
        assertFalse(base.has("subContent"))
        assertFalse(base.has("colorSubContentDark"))
    }

    @Test
    fun xiaomiLayoutIsIsolatedFromOtherDevices() {
        for (brand in listOf("Xiaomi", "REDMI", "poco")) {
            assertTrue(LiveUpdateCard.isXiaomi("unknown", brand))
        }
        assertTrue(LiveUpdateCard.isXiaomi("XIAOMI", "unknown"))
        for (brand in listOf("HONOR", "OPPO", "OnePlus", "vivo", "iQOO", "Samsung", "Google")) {
            assertFalse(LiveUpdateCard.isXiaomi(brand, brand))
        }
    }
}
