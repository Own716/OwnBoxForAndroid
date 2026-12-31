package io.nekohasekai.sagernet.ui

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.StringReader
import java.util.Properties

class AboutUpdateCheckTest {

    @Test
    fun formalBuildSupersedesAllDecemberFirstPreviews() {
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.12", "26.12.1.71-preview") > 0)
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.1.71-preview", "26.12.12") < 0)
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.12.1-preview", "26.12.12") > 0)
    }


    @Test
    fun compareVersionNames_ordersFormalAndPreviewReliably() {
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.1", "26.11.24") > 0)
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.1", "26.11.24.29-preview") > 0)
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.1.1-preview", "26.12.1") > 0)
        assertEquals(0, AboutFragment.AboutContent.compareVersionNames("v26.12.1", "26.12.1"))
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.11.24.29-preview", "26.12.1") < 0)
        assertTrue(AboutFragment.AboutContent.compareVersionNames("v26.12.1", "v26.12.1-preview") > 0)
    }

    @Test
    fun selectBestRelease_picksHighestByTagAndRespectsChannel() {
        val releases = JSONArray().apply {
            put(JSONObject().apply {
                put("tag_name", "v26.12.2-preview")
                put("name", "Draft Preview")
                put("draft", true)
                put("prerelease", true)
                put("html_url", "https://example.invalid/draft")
            })
            put(JSONObject().apply {
                put("tag_name", "v26.11.24.28-preview")
                put("name", "OwnBox v26.11.24.28-preview")
                put("draft", false)
                put("prerelease", true)
                put("html_url", "https://example.invalid/28")
            })
            put(JSONObject().apply {
                put("tag_name", "v26.11.24")
                put("name", "OwnBox v26.11.24 正式版")
                put("draft", false)
                put("prerelease", false)
                put("html_url", "https://example.invalid/26.11.24")
            })
            put(JSONObject().apply {
                put("tag_name", "v26.11.24.29-preview")
                put("name", "OwnBox v26.11.24.29-preview")
                put("draft", false)
                put("prerelease", true)
                put("html_url", "https://example.invalid/29")
            })
            put(JSONObject().apply {
                put("tag_name", "v26.12.1")
                put("name", "OwnBox v26.12.1 正式版 (Build 2)")
                put("draft", false)
                put("prerelease", false)
                put("html_url", "https://example.invalid/26.12.1")
            })
        }

        val bestPreview = AboutFragment.AboutContent.selectBestRelease(releases, targetIsPreview = true)
        assertNotNull(bestPreview)
        assertEquals("v26.11.24.29-preview", bestPreview!!.tag)
        assertEquals(
            "https://github.com/Own716/OwnBoxForAndroid/releases/tag/v26.11.24.29-preview",
            bestPreview.htmlUrl,
        )

        val bestFormal = AboutFragment.AboutContent.selectBestRelease(releases, targetIsPreview = false)
        assertNotNull(bestFormal)
        assertEquals("v26.12.1", bestFormal!!.tag)
        assertEquals("OwnBox v26.12.1 正式版 (Build 2)", bestFormal.displayName)
        assertEquals(
            "https://github.com/Own716/OwnBoxForAndroid/releases/tag/v26.12.1",
            bestFormal.htmlUrl,
        )
        assertTrue(AboutFragment.AboutContent.isTrustedReleaseUrl(bestFormal.htmlUrl))
        assertFalse(AboutFragment.AboutContent.isTrustedReleaseUrl("https://evil.example/Own716/OwnBoxForAndroid/releases/tag/v1"))
        assertFalse(AboutFragment.AboutContent.isTrustedReleaseUrl("http://github.com/Own716/OwnBoxForAndroid/releases/tag/v1"))
        // Comparing strictly by tag ensures display suffixes like "(Build 2)" never skew semver.
        assertEquals(0, AboutFragment.AboutContent.compareVersionNames(bestFormal.tag, "26.12.1"))
    }

    @Test
    fun selectBestRelease_returnsNullWhenChannelEmpty() {
        val onlyPreview = JSONArray().apply {
            put(JSONObject().apply {
                put("tag_name", "v26.11.24.29-preview")
                put("name", "OwnBox v26.11.24.29-preview")
                put("draft", false)
                put("prerelease", true)
            })
        }
        assertNull(AboutFragment.AboutContent.selectBestRelease(onlyPreview, targetIsPreview = false))
    }

    @Test
    fun fallbackUrlsAndMetadataResolution_prioritizeUncachedRawAndChannelKeys() {
        val urls = AboutFragment.AboutContent.buildFallbackMetadataUrls(123456L, preview = false)
        val previewUrls = AboutFragment.AboutContent.buildFallbackMetadataUrls(123456L, preview = true)
        assertEquals(3, previewUrls.size)
        assertTrue(previewUrls.all { it.contains("beta1-1.15/nb4a.properties?t=123456") })
        assertEquals(3, urls.size)
        assertTrue(urls[0].startsWith("https://raw.githubusercontent.com/Own716/OwnBoxForAndroid/main/nb4a.properties?t=123456"))
        assertTrue(urls.all { it.contains("t=123456") })

        val props = Properties().apply {
            load(
                StringReader(
                    """
                    VERSION_NAME=26.12.1
                    PRE_VERSION_NAME=26.11.24.29-preview
                    LATEST_RELEASE_VERSION=26.12.1
                    """.trimIndent()
                )
            )
        }
        assertEquals("26.12.1", AboutFragment.AboutContent.resolveFallbackVersion(props, targetIsPreview = false))
        assertEquals("26.11.24.29-preview", AboutFragment.AboutContent.resolveFallbackVersion(props, targetIsPreview = true))
    }

    @Test
    fun releaseAndPreviewWorkflows_enforceFlavorAndSyncGate() {
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "nb4a.properties").exists() }
            ?: error("Cannot locate repo root")

        val releaseWorkflow = File(root, ".github/workflows/release.yml").readText()
        assertTrue(releaseWorkflow.contains("assembleOssRelease"))
        assertTrue(releaseWorkflow.contains("testOssDebugUnitTest"))
        assertTrue(releaseWorkflow.contains("Verify Version Sync"))

        val previewWorkflow = File(root, ".github/workflows/preview.yml").readText()
        assertTrue(previewWorkflow.contains("LATEST_RELEASE_VERSION"))
        assertTrue(previewWorkflow.contains("should_publish"))
    }
}
