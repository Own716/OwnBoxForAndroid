package io.nekohasekai.sagernet.ui.about

import io.nekohasekai.sagernet.ui.AboutFragment.AboutContent
import org.json.JSONObject
import java.io.IOException

internal class UpdateIntegrityException : IOException()

/** APK URLs are derived from a validated release, never from Markdown or a mirror. */
internal data class UpdateRelease(
    val tag: String,
    val preview: Boolean,
    val abi: String,
    val size: Long,
    val digest: String,
    val notes: String = "",
    val assetId: Long = 0L,
    val checksumsId: Long = 0L,
) {
    val version = tag.removePrefix("v").substringBefore('-')
    val name = "OwnBox-$version-$abi" + if (preview) "-release.apk" else ".apk"
    val base = "https://github.com/Own716/OwnBoxForAndroid/releases/download/$tag/"

    init {
        require(tag.matches(Regex("""v\d{1,6}(?:\.\d{1,6}){2,4}(-preview)?""")))
        require(preview == tag.endsWith("-preview") && abi in architectures)
        require(size in 0..MAX_BYTES && (digest.isEmpty() || hash.matches(digest)))
    }

    companion object {
        const val MAX_BYTES = 256L * 1024 * 1024
        val architectures = setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        private val hash = Regex("[a-fA-F0-9]{64}")

        fun from(candidate: AboutContent.Companion.ReleaseCandidate, preview: Boolean, installedAbi: String?): UpdateRelease? {
            val abi = installedAbi ?: return null
            val item = runCatching {
                UpdateRelease(candidate.tag, preview, abi, 0, "", candidate.notes.take(16000))
            }.getOrNull() ?: return null
            val assets = candidate.assets ?: return item // Static version fallback; verify against published checksums.
            fun find(name: String): JSONObject? {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    if (asset.optString("name") != name || asset.optString("state") != "uploaded") continue
                    if (asset.optString("browser_download_url") == item.base + name) return asset
                }
                return null
            }
            val apk = find(item.name) ?: return null
            val sums = find("sha256sums.txt") ?: return null
            val size = apk.optLong("size")
            if (size !in 1..MAX_BYTES) return null
            val digest = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:").orEmpty()
            if (digest.isNotEmpty() && !hash.matches(digest)) return null
            return item.copy(size = size, digest = digest, assetId = apk.optLong("id"), checksumsId = sums.optLong("id"))
        }
    }

    fun checksum(list: String): String {
        val entries = list.lineSequence().map { it.trim().split(Regex("\\s+"), limit = 2) }
            .filter { it.size == 2 && it[1].removePrefix("*") == name }
        val expected = entries.singleOrNull()?.first() ?: throw UpdateIntegrityException()
        if (!hash.matches(expected) || (digest.isNotEmpty() && !expected.equals(digest, true))) {
            throw UpdateIntegrityException()
        }
        return expected.lowercase()
    }
}
