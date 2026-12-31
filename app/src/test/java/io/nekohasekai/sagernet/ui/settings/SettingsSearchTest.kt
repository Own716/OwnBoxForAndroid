package io.nekohasekai.sagernet.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private val exact = SettingTarget("screenAdvanced", "mode", "订阅更新方式", "进阶设置", 0, "优先代理，连接失败时直连")
    private val other = SettingTarget("screenAdvanced", "ua", "订阅更新", "进阶设置", 0, "User-Agent")
    private val ip = SettingTarget("screenUI", "ip", "显示落地 IP", "界面设置", 0, "国旗")
    private val targets = listOf(exact, other, ip)

    @Test fun searchUsesAllWordsAcrossTitleOptionAndPage() {
        assertEquals(listOf(other, exact), targets.searchSettings("订阅更新"))
        assertEquals(listOf(exact), targets.searchSettings(" 直连   进阶 "))
        assertEquals(listOf(ip), targets.searchSettings("落地ip"))
        assertEquals(listOf(ip), targets.searchSettings("IP 国旗"))
        assertEquals(listOf(other), targets.searchSettings("userAGENT"))
        assertTrue(targets.searchSettings("ip 代理").isEmpty())
        assertTrue(targets.searchSettings("...").isEmpty())
    }
}
