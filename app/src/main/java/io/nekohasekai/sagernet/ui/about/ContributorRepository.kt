// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.util.AtomicFile
import android.util.LruCache
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.tryProxyOutbound
import libcore.HTTPClient
import libcore.Libcore
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class ContributorItem(
    val name: String,
    val role: String = "",
    val platform: String = "",
    val profileUrl: String = "",
    val avatarAssetName: String = "",
    val avatarUrl: String = "",
    val preferLiveAvatar: Boolean = false,
    val github: String = "",
    val telegram: String = "",
)

// Only construct profile links from account handles. Do not launch arbitrary manifest URLs.
internal data class ContributorProfile(val platform: String, val url: String, val appUri: String = url)

private val githubHandle = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,37}[a-zA-Z0-9])?")
private val telegramHandle = Regex("[a-zA-Z][a-zA-Z0-9_]{0,31}")

internal fun ContributorItem.profiles(): List<ContributorProfile> = buildList {
    fun handle(prefix: String) = if (profileUrl.startsWith(prefix)) profileUrl.removePrefix(prefix) else ""
    val gh = github.ifBlank { handle("https://github.com/") }
    val tg = telegram.ifBlank { handle("https://t.me/").removeSuffix("?profile") }
    if (githubHandle.matches(gh)) add(ContributorProfile("GitHub", "https://github.com/$gh"))
    if (telegramHandle.matches(tg)) {
        add(ContributorProfile("Telegram", "https://t.me/$tg?profile", "tg://resolve?domain=$tg&profile"))
    }
}

fun parseContributorsJson(raw: String): List<ContributorItem> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val array = if (trimmed.startsWith("[")) {
        JSONArray(trimmed)
    } else {
        JSONObject(trimmed).optJSONArray("contributors") ?: return emptyList()
    }
    val result = ArrayList<ContributorItem>(array.length())
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val name = obj.optString("name", "").trim()
        if (name.isEmpty()) continue

        val github = obj.optString("github", "").trim().removePrefix("@")
        val telegram = obj.optString("telegram", "").trim().removePrefix("@")
        val rawAvatar = obj.optString("avatar", "").trim()
        val role = obj.optString("role", "").trim()

        val platform = obj.optString("platform", "").trim().ifBlank {
            when {
                github.isNotBlank() -> "GitHub"
                telegram.isNotBlank() -> "Telegram"
                else -> ""
            }
        }
        val profileUrl = obj.optString("url", "").trim().ifBlank {
            when {
                github.isNotBlank() -> "https://github.com/$github"
                telegram.isNotBlank() -> "https://t.me/$telegram"
                else -> ""
            }
        }

        var avatarAssetName = ""
        var avatarUrl = ""
        var preferLiveAvatar = false
        when {
            rawAvatar.startsWith("http://", ignoreCase = true) ||
                rawAvatar.startsWith("https://", ignoreCase = true) -> {
                avatarUrl = rawAvatar
                preferLiveAvatar = true
            }

            rawAvatar.isNotBlank() -> {
                avatarAssetName = rawAvatar
                avatarUrl = "${ContributorRepository.RAW_BASE_URL}avatars/$rawAvatar"
                preferLiveAvatar = false
            }

            github.isNotBlank() -> {
                avatarAssetName = "${github.lowercase()}.jpg"
                avatarUrl = "https://avatars.githubusercontent.com/$github?s=128"
                preferLiveAvatar = true
            }
        }

        result.add(
            ContributorItem(
                name = name,
                role = role,
                platform = platform,
                github = github,
                telegram = telegram,
                profileUrl = profileUrl,
                avatarAssetName = avatarAssetName,
                avatarUrl = avatarUrl,
                preferLiveAvatar = preferLiveAvatar,
            )
        )
    }
    return result
}

object ContributorRepository {

    const val RAW_BASE_URL = "https://raw.githubusercontent.com/Own716/OwnBoxForAndroid/main/contributors/"
    private const val REMOTE_MANIFEST_URL = "${RAW_BASE_URL}contributors.json"
    private const val BUNDLED_MANIFEST_ASSET = "contributors/contributors.json"
    private const val MANIFEST_TTL_MS = 6L * 3600L * 1000L
    private const val AVATAR_TTL_MS = 24L * 3600L * 1000L
    private const val MAX_AVATAR_PX = 256

    private val memoryCache = object : LruCache<String, Bitmap>(64) {}

    // Drop only cache references. Views may still be drawing these bitmaps.
    internal fun trimAvatarCache() = memoryCache.evictAll()

    private fun cacheRoot(context: Context): File =
        File(context.cacheDir, "contributors").apply { mkdirs() }

    private fun avatarCacheDir(context: Context): File =
        File(cacheRoot(context), "avatars").apply { mkdirs() }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("contributors_cache", Context.MODE_PRIVATE)

    // Ignore legacy manifests once, then keep the last good online list across app updates.
    private fun manifest(context: Context) = AtomicFile(File(cacheRoot(context), "online-contributors.json"))

    @Synchronized
    private fun readManifest(context: Context): List<ContributorItem> = runCatching {
        parseContributorsJson(manifest(context).readFully().decodeToString())
    }.getOrDefault(emptyList())

    @Synchronized
    private fun writeManifest(context: Context, body: String) {
        val file = manifest(context)
        val stream = file.startWrite()
        try {
            stream.write(body.toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun loadInitial(context: Context): List<ContributorItem> {
        val appCtx = context.applicationContext
        val cached = readManifest(appCtx)
        if (cached.isNotEmpty()) return cached
        return runCatching {
            appCtx.assets.open(BUNDLED_MANIFEST_ASSET).bufferedReader().use {
                parseContributorsJson(it.readText())
            }
        }.getOrDefault(emptyList())
    }

    fun refreshRemoteIfNeeded(context: Context, force: Boolean = false): List<ContributorItem>? {
        val appCtx = context.applicationContext
        val p = prefs(appCtx)
        val now = System.currentTimeMillis()
        val lastFetch = p.getLong("last_fetch_ms", 0L)
        if (!force && now - lastFetch in 0L until MANIFEST_TTL_MS && manifest(appCtx).baseFile.isFile) {
            return null
        }

        return try {
            val client = Libcore.newHttpClient().apply {
                modernTLS()
                tryProxyOutbound()
            }
            val response = client.newRequest().apply {
                // Force refresh bypasses the raw.githubusercontent.com CDN cache
                setURL(if (force) "$REMOTE_MANIFEST_URL?t=$now" else REMOTE_MANIFEST_URL)
                setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
            }.execute()
            val body = Util.getStringBox(response.contentString)
            val parsed = parseContributorsJson(body)
            if (parsed.isEmpty()) return null

            writeManifest(appCtx, body)
            p.edit().putLong("last_fetch_ms", now).apply()
            parsed
        } catch (e: Exception) {
            Logs.d("ContributorRepository remote refresh skipped", e)
            null
        }
    }

    fun loadBundledAvatarSync(context: Context, item: ContributorItem): Bitmap? {
        if (item.preferLiveAvatar && item.avatarAssetName.isBlank()) return null
        val key = cacheKeyFor(item)
        memoryCache.get(key)?.let { return it }
        val bmp = decodeBundledAsset(context.applicationContext, item.avatarAssetName) ?: return null
        memoryCache.put(key, bmp)
        return bmp
    }

    /** One client per avatar batch so connections are reused (keep-alive). */
    fun newAvatarHttpClient(): HTTPClient = Libcore.newHttpClient().apply {
        modernTLS()
        keepAlive()
        tryProxyOutbound()
    }

    /** Memory/disk/bundled only, never touches the network. */
    fun loadCachedAvatarBitmap(context: Context, item: ContributorItem): Bitmap? {
        val appCtx = context.applicationContext
        val key = cacheKeyFor(item)
        memoryCache.get(key)?.let { return it }
        val diskFile = File(avatarCacheDir(appCtx), "${sha256Hex(key)}.img")
        return decodeFile(diskFile) ?: decodeBundledAsset(appCtx, item.avatarAssetName)
    }

    fun loadAvatarBitmap(
        context: Context,
        item: ContributorItem,
        forceRefresh: Boolean = false,
        client: HTTPClient? = null,
    ): Bitmap? {
        val appCtx = context.applicationContext
        val key = cacheKeyFor(item)
        if (!forceRefresh) {
            memoryCache.get(key)?.let { return it }
        }

        val diskFile = File(avatarCacheDir(appCtx), "${sha256Hex(key)}.img")
        val now = System.currentTimeMillis()
        var decoded: Bitmap? = null

        if (forceRefresh && item.avatarUrl.isNotBlank()) {
            decoded = downloadAndDecode(item.avatarUrl, diskFile, client)
        }

        if (decoded == null && !item.preferLiveAvatar) {
            decoded = decodeBundledAsset(appCtx, item.avatarAssetName)
                ?: decodeFile(diskFile)
                ?: downloadAndDecode(item.avatarUrl, diskFile, client)
        } else if (decoded == null) {
            val freshOnDisk = diskFile.isFile && (now - diskFile.lastModified() < AVATAR_TTL_MS)
            if (freshOnDisk) {
                decoded = decodeFile(diskFile)
            }
            if (decoded == null) {
                decoded = downloadAndDecode(item.avatarUrl, diskFile, client)
                    ?: decodeFile(diskFile)
                    ?: decodeBundledAsset(appCtx, item.avatarAssetName)
            }
        }

        if (decoded != null) {
            memoryCache.put(key, decoded)
        }
        return decoded
    }

    fun createCircularBitmap(source: Bitmap, targetSizePx: Int): Bitmap {
        val size = targetSizePx.coerceAtLeast(16)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val srcW = source.width.toFloat().coerceAtLeast(1f)
        val srcH = source.height.toFloat().coerceAtLeast(1f)
        // Slight 1.03x zoom hides anti-aliased corner pixels from circular screenshot crops
        val scale = maxOf(size / srcW, size / srcH) * 1.03f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate((size - srcW * scale) * 0.5f, (size - srcH * scale) * 0.5f)
        }
        shader.setLocalMatrix(matrix)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = shader
        }
        val radius = size * 0.5f
        canvas.drawCircle(radius, radius, radius, paint)
        return out
    }

    private fun cacheKeyFor(item: ContributorItem): String {
        val raw = item.avatarUrl.ifBlank { item.avatarAssetName }.ifBlank { item.name }
        // Normalize to the legacy s=256 key so existing disk cache is reused
        // even though avatars are now requested at s=128.
        return if (raw.contains("avatars.githubusercontent.com")) {
            raw.substringBefore('?') + "?s=256"
        } else {
            raw
        }
    }

    private fun decodeBundledAsset(context: Context, assetName: String): Bitmap? {
        if (assetName.isBlank()) return null
        return runCatching {
            val bytes = context.assets.open("contributors/avatars/$assetName").use { it.readBytes() }
            decodeByteArrayBounded(bytes)
        }.getOrNull()
    }

    private fun decodeFile(file: File): Bitmap? {
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            decodeByteArrayBounded(file.readBytes())
        }.getOrNull()
    }

    private fun downloadAndDecode(
        url: String,
        targetFile: File,
        sharedClient: HTTPClient? = null,
    ): Bitmap? {
        if (url.isBlank()) return null
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        return try {
            val client = sharedClient ?: newAvatarHttpClient()
            val response = client.newRequest().apply {
                setURL(url)
                setUserAgent("OwnBox/${BuildConfig.VERSION_NAME}")
            }.execute()
            response.writeTo(tmpFile.canonicalPath)
            val bmp = decodeFile(tmpFile) ?: return null
            if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            bmp
        } catch (e: Exception) {
            Logs.d("Contributor avatar download skipped: $url", e)
            runCatching { tmpFile.delete() }
            null
        }
    }

    private fun decodeByteArrayBounded(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_AVATAR_PX * 2 ||
            bounds.outHeight / sampleSize > MAX_AVATAR_PX * 2
        ) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
