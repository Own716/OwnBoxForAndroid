package io.nekohasekai.sagernet.ui.settings

import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.os.Build
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import org.xmlpull.v1.XmlPullParser
import java.util.Locale

internal data class SettingTarget(
    val screenKey: String,
    val key: String?,
    val title: String,
    val path: String,
    val icon: Int,
    val description: String,
) {
    private val name = normalize(title)
    private val details = normalize(description)
    private val section = normalize(path)

    fun rank(words: List<String>): Int {
        var score = 0
        for (word in words) {
            score += when {
                name == word -> 0
                name.startsWith(word) -> 1
                word in name -> 2
                word in details -> 4
                word in section -> 6
                else -> return Int.MAX_VALUE
            }
        }
        return score
    }
}

private fun normalize(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
private val separators = Regex("""\s+""")

internal fun List<SettingTarget>.searchSettings(query: String): List<SettingTarget> {
    val words = query.trim().split(separators).map(::normalize).filter(String::isNotEmpty)
    if (words.isEmpty()) return emptyList()
    return map { it to it.rank(words) }.filter { it.second != Int.MAX_VALUE }.sortedBy { it.second }.map { it.first }
}

// Only read packaged labels. Inflating real preferences here can write defaults or
// expose account values and private DNS endpoints in search results.
internal class SettingsIndex(private val res: Resources) {
    private val screens = mapOf(
        "screenUI" to R.xml.settings_appearance,
        "screenVPN" to R.xml.settings_vpn,
        "screenMode" to R.xml.settings_mode,
        "screenCore" to R.xml.settings_core,
        "screenDNS" to R.xml.settings_dns,
        "screenFragment" to R.xml.settings_fragment,
        "screenObservatory" to R.xml.settings_observatory,
        "screenAdvanced" to R.xml.settings_advanced,
    )

    private fun aliases(key: String) = when (key) {
        "homeWallpaper" -> "背景 背景图 背景圖片 桌布 壁纸 模糊 透明度 wallpaper background blur opacity"
        "appTheme" -> "颜色 主色 配色 顏色 theme color"
        "nightTheme" -> "深色 浅色 黑色 夜间 暗色 暗黑 深色模式 夜間 dark light amoled"
        "landingIpMode" -> "显示落地IP 隐藏IP 隱藏IP 出口IP 国旗 国家 归属地 國旗 关闭自动查询 落地IP exit IP flag country automatic lookup"
        "subscriptionUpdateConnectionMode" -> "更新订阅 更新訂閱 订阅更新连接方式 自动直连 定时更新 手动更新 update subscription proxy direct"
        "updateSubscriptionsOnLaunch" -> "打开自动更新 啟動更新 开机更新 startup subscription"
        "connectionTestURL" -> "延迟 延遲 测速 测试地址 ping urltest latency"
        "connectionTestTimeout" -> "延迟 延遲 超时 逾時 测速超时 ping timeout urltest latency"
        "speedTestMode" -> "测速 測速 speed test"
        "proxyApps" -> "分应用 分应用代理 应用分流 绕过应用 分應用 per app split tunnel"
        "appLanguage" -> "语言 語言 language"
        "profileCardStyle" -> "经典 描边 節點卡片 节点卡片 card style"
        Key.LIVE_UPDATE_ENABLED -> listOf(
            res.getString(R.string.live_update_show_capsule), res.getString(R.string.live_update_show_capsule_sum),
            res.getString(R.string.live_update_sum), "实况通知 灵动岛 流体云 超级岛 live update capsule",
        ).joinToString(" ")
        "notificationPermission" -> "通知权限 通知權限 notification permission"
        "trafficHistoryEnabled" -> "流量图表 流量统计 流量圖表 流量統計 实时图表 历史流量 traffic chart graph stats history"
        "profileViewMode" -> listOf(
            res.getString(R.string.compact_profile_rows), res.getString(R.string.compact_profile_rows_sum),
            res.getString(R.string.show_profile_traffic), res.getString(R.string.show_profile_traffic_sum),
            "流量 统计 流量统计 流量統計 节点流量 卡片流量 隐藏流量 隱藏流量 node traffic stats hide traffic card",
        ).joinToString(" ")
        else -> ""
    }

    private fun XmlResourceParser.index(attr: String) = (0 until attributeCount).firstOrNull { getAttributeName(it) == attr }
    private fun XmlResourceParser.id(attr: String) = index(attr)?.let { getAttributeResourceValue(it, 0) } ?: 0
    private fun XmlResourceParser.label(attr: String): String {
        val ref = id(attr)
        if (ref != 0) return res.getString(ref)
        return index(attr)?.let { getAttributeValue(it) }.orEmpty()
    }

    private fun scan(resource: Int, visit: XmlResourceParser.(String, String, String) -> Unit) {
        res.getXml(resource).use { xml ->
            var category = ""
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG) continue
                val title = xml.label("title")
                if (xml.name == "PreferenceCategory") {
                    category = title
                    continue
                }
                val key = xml.label("key")
                if (title.isBlank() || key.isBlank() || xml.label("isPreferenceVisible") == "false") continue
                if (key == Key.METERED_NETWORK && Build.VERSION.SDK_INT < 28) continue
                xml.visit(key, title, category)
            }
        }
    }

    val entries: List<SettingTarget> by lazy {
        buildList {
            scan(R.xml.global_preferences) { page, pageTitle, group ->
                val icon = id("icon")
                add(SettingTarget(page, null, pageTitle, group, icon, label("summary")))
                val resource = screens[page] ?: return@scan
                scan(resource) { key, title, category ->
                    val entries = id("entries").takeIf { it != 0 }?.let { res.getStringArray(it).joinToString(" ") }.orEmpty()
                    val path = listOf(pageTitle, category).filter { it.isNotBlank() }.distinct().joinToString("  ›  ")
                    val description = listOf(label("summary"), entries, aliases(key)).joinToString(" ")
                    add(SettingTarget(page, key, title, path, id("icon").takeIf { it != 0 } ?: icon, description))
                }
            }
        }
    }

    fun find(text: String) = entries.searchSettings(text).filter {
        when (it.key) {
            Key.RULES_GEOSITE_URL, Key.RULES_GEOIP_URL -> DataStore.rulesProvider == 4
            else -> true
        }
    }
}
