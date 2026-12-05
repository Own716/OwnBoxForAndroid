package io.nekohasekai.sagernet.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContributorRepositoryTest {

    @Test
    fun parseContributorsJsonHandlesGitHubTelegramUrlAndNicknameEntries() {
        val raw = """
            {
              "version": 1,
              "contributors": [
                {
                  "name": "Own716",
                  "github": "Own716",
                  "role": "核心维护者"
                },
                {
                  "name": "Luna_Gazer",
                  "telegram": "@Luna_Gazer",
                  "avatar": "luna_gazer.jpg",
                  "role": "社区贡献者"
                },
                {
                  "name": "Alice",
                  "avatar": "https://example.com/alice.png",
                  "platform": "Web",
                  "url": "https://example.com"
                },
                {
                  "name": "Bob",
                  "role": "测试"
                },
                {
                  "name": "   "
                }
              ]
            }
        """.trimIndent()

        val list = parseContributorsJson(raw)
        assertEquals(4, list.size)

        val gh = list[0]
        assertEquals("Own716", gh.name)
        assertEquals("GitHub", gh.platform)
        assertEquals("https://github.com/Own716", gh.profileUrl)
        assertEquals("own716.jpg", gh.avatarAssetName)
        assertEquals("https://avatars.githubusercontent.com/Own716?s=128", gh.avatarUrl)
        assertTrue(gh.preferLiveAvatar)

        val tg = list[1]
        assertEquals("Luna_Gazer", tg.name)
        assertEquals("Telegram", tg.platform)
        assertEquals("https://t.me/Luna_Gazer", tg.profileUrl)
        assertEquals("luna_gazer.jpg", tg.avatarAssetName)
        assertEquals("${ContributorRepository.RAW_BASE_URL}avatars/luna_gazer.jpg", tg.avatarUrl)
        assertFalse(tg.preferLiveAvatar)

        val web = list[2]
        assertEquals("Alice", web.name)
        assertEquals("Web", web.platform)
        assertEquals("https://example.com", web.profileUrl)
        assertEquals("https://example.com/alice.png", web.avatarUrl)
        assertTrue(web.preferLiveAvatar)

        val plain = list[3]
        assertEquals("Bob", plain.name)
        assertEquals("", plain.platform)
        assertEquals("", plain.profileUrl)
        assertEquals("", plain.avatarUrl)
    }
}
