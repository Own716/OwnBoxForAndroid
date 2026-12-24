package io.nekohasekai.sagernet.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContributorRepositoryTest {

    @Test
    fun profilesUseAccountHandlesAndOpenTelegramDetails() {
        val entries = parseContributorsJson(
            """[
                {"name":"Own716","telegram":"@Own716"},
                {"name":"TIGGER","github":"TGCome"},
                {"name":"Both","github":"gh-user","telegram":"tg_user"},
                {"name":"No account"},
                {"name":"Bad","github":"x/redirect","telegram":"x&text=hello","url":"https://github.com.evil.com/a"},
                {"name":"From URL","url":"https://t.me/Example_User"}
            ]"""
        )
        val tg = entries[0].profiles().single()
        assertEquals("Telegram", tg.platform)
        assertEquals("tg://resolve?domain=Own716&profile", tg.appUri)
        assertEquals("https://t.me/Own716?profile", tg.url)
        assertEquals("https://github.com/TGCome", entries[1].profiles().single().url)
        assertEquals(listOf("GitHub", "Telegram"), entries[2].profiles().map { it.platform })
        assertTrue(entries[3].profiles().isEmpty())
        assertTrue(entries[4].profiles().isEmpty())
        assertEquals("https://t.me/Example_User?profile", entries[5].profiles().single().url)
    }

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
