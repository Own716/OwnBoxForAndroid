package io.nekohasekai.sagernet.ui.about

import io.nekohasekai.sagernet.ui.AboutFragment.AboutContent.Companion.ReleaseCandidate
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateReleaseTest {
    private val sha = "a".repeat(64)
    private val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

    private fun candidate(preview: Boolean, available: List<String> = abis): ReleaseCandidate {
        val version = if (preview) "26.12.12.29" else "26.12.12"
        val tag = "v$version" + if (preview) "-preview" else ""
        val assets = JSONArray()
        val names = available.map { "OwnBox-$version-$it" + if (preview) "-release.apk" else ".apk" }
        for (name in names + "sha256sums.txt") {
            assets.put(JSONObject().put("name", name).put("id", 100L + assets.length()).put("size", 100).put("state", "uploaded")
                .put("digest", "sha256:$sha").put("browser_download_url",
                    "https://github.com/Own716/OwnBoxForAndroid/releases/download/$tag/$name"))
        }
        return ReleaseCandidate(tag, tag, "", assets = assets)
    }

    @Test fun bothChannelsUseExactlyTheInstalledAbi() {
        for (preview in listOf(true, false)) {
            val candidate = candidate(preview)
            for (abi in abis) {
                val result = requireNotNull(UpdateRelease.from(candidate, preview, abi))
                assertEquals(abi, result.abi)
                assertEquals(100L + abis.indexOf(abi), result.assetId)
                assertEquals(104L, result.checksumsId)
                assertEquals(if (preview) "OwnBox-26.12.12.29-$abi-release.apk"
                    else "OwnBox-26.12.12-$abi.apk", result.name)
            }
            assertNull(UpdateRelease.from(candidate, !preview, abis.first()))
        }
    }

    @Test fun neverSwitchAbiEvenIfDeviceCanRunOtherPackages() {
        val release = candidate(true, listOf("arm64-v8a", "x86_64"))
        assertNull(UpdateRelease.from(release, true, "armeabi-v7a"))
        assertNull(UpdateRelease.from(release, true, "x86"))
        assertNull(UpdateRelease.from(release, true, "riscv64"))
        assertNull(UpdateRelease.from(release, true, null))
    }

    @Test fun archiveContentsOverrideDevicePreferenceAndFileName() {
        val apk = File.createTempFile("ownbox-test-arm64", ".apk")
        try {
            fun pack(vararg architectures: String) {
                ZipOutputStream(apk.outputStream()).use { zip ->
                    for (abi in architectures) {
                        zip.putNextEntry(ZipEntry("lib/$abi/libgojni.so"))
                        zip.closeEntry()
                    }
                }
            }
            for (abi in abis) {
                pack(abi)
                assertEquals(abi, UpdatePackage.archiveAbi(listOf(apk.path), abis))
                assertNull(UpdatePackage.archiveAbi(listOf(apk.path), abis - abi))
            }
            pack("arm64-v8a", "armeabi-v7a")
            assertNull(UpdatePackage.archiveAbi(listOf(apk.path), abis))
            pack()
            assertNull(UpdatePackage.archiveAbi(listOf(apk.path), abis))
        } finally {
            apk.delete()
        }
    }

    @Test fun rejectForeignUrlsMissingChecksumsOrInvalidTag() {
        val release = candidate(true, listOf("x86"))
        assertNull(UpdateRelease.from(release.copy(tag = "v../v1-preview"), true, "x86"))
        val assets = requireNotNull(release.assets)
        val apk = assets.getJSONObject(0)
        assertNull(UpdateRelease.from(release.copy(assets = JSONArray().put(apk)), true, "x86"))
        apk.put("browser_download_url", "https://example.org/file.apk")
        assertNull(UpdateRelease.from(release, true, "x86"))
    }

    @Test fun digestMustMatchExactlyOneRecordForThisFile() {
        val item = requireNotNull(UpdateRelease.from(candidate(true), true, "x86_64"))
        val valid = "$sha  ${item.name}"
        assertEquals(sha, item.checksum("$sha  other.apk\n$valid\n"))
        for (invalid in listOf("$valid.bak", "$valid\n$valid", "b".repeat(64) + "  " + item.name)) {
            assertThrows(UpdateIntegrityException::class.java) { item.checksum(invalid) }
        }
    }

    @Test fun onlyHttpsGithubAssetRedirects() {
        val url = "https://github.com/Own716/OwnBoxForAndroid/releases/download/v1.0.0/file.apk".toHttpUrl()
        fun allowed(target: String) = UpdateHttp.trustedRedirect(url, target.toHttpUrl())
        assertTrue(allowed("https://release-assets.githubusercontent.com/file.apk?token=example"))
        assertFalse(allowed("http://release-assets.githubusercontent.com/file.apk"))
        assertFalse(allowed("https://release-assets.githubusercontent.com.example.org/file.apk"))
        assertFalse(allowed("https://github.com/other/release"))
        val api = "https://api.github.com/repos/Own716/OwnBoxForAndroid/releases/assets/123".toHttpUrl()
        val target = "https://release-assets.githubusercontent.com/file.apk".toHttpUrl()
        assertTrue(UpdateHttp.trustedRedirect(api, target))
        assertFalse(UpdateHttp.trustedRedirect("https://api.github.com/releases/latest".toHttpUrl(), target))
        assertFalse(UpdateHttp.trustedRedirect(api, "https://example.org/file.apk".toHttpUrl()))
    }
}
