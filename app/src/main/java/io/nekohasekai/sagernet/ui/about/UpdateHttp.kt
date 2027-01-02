// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.bg.SubscriptionUpdater
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.AboutFragment.AboutContent
import io.nekohasekai.sagernet.ui.AboutFragment.AboutContent.Companion.ReleaseCandidate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.resume

internal class UpdateHttpException(val code: Int) : IOException()

/** All requests originate from a tap on one of the two About rows. */
internal class UpdateHttp {
    private val network = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun localProxy(): OkHttpClient? {
        if (!SubscriptionUpdater.isServiceConnectedAcrossProcesses() || DataStore.mixedInboundDisabled) return null
        val port = DataStore.mixedPort
        if (port !in 1..65535) return null
        val builder = network.newBuilder().proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", port)))
        if (DataStore.mixedInboundNeedsAuth) {
            val credential = Credentials.basic(DataStore.mixedUsername, DataStore.mixedPassword)
            builder.proxyAuthenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) null
                else response.request.newBuilder().header("Proxy-Authorization", credential).build()
            }
        }
        return builder.build()
    }

    private suspend fun <T> request(client: OkHttpClient, start: HttpUrl, read: (ResponseBody) -> T): T {
        var url = start
        repeat(5) {
            coroutineContext.ensureActive()
            val call = client.newCall(Request.Builder().url(url)
                .header("User-Agent", "OwnBox/${BuildConfig.VERSION_NAME}")
                .header("Accept-Encoding", "identity")
                .header("Accept", if (isAssetApi(url)) "application/octet-stream" else "*/*").build())
            // This runs on Dispatchers.IO. Cancellation must interrupt a blocked socket read too.
            var next: HttpUrl? = null
            val value = suspendCancellableCoroutine<T?> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                try {
                    val result = call.execute().use { response ->
                        when {
                            response.isRedirect -> {
                                next = response.header("Location")?.let(url::resolve)
                                if (next == null || !trustedRedirect(start, next!!)) throw UpdateIntegrityException()
                                null
                            }
                            response.code == 200 -> read(response.body ?: throw IOException("Missing response body"))
                            else -> throw UpdateHttpException(response.code)
                        }
                    }
                    continuation.resume(result)
                } catch (e: Exception) {
                    if (continuation.isActive) {
                        // Redirect URLs contain temporary tokens. Never log the URL or exception message.
                        val failure = if (e is UpdateHttpException) "HTTP ${e.code}" else e.javaClass.simpleName
                        Logs.w("OwnBox update request to ${url.host} failed ($failure)")
                    }
                    continuation.resumeWithException(e)
                }
            }
            url = next ?: return value ?: throw IOException()
        }
        throw IOException("Too many redirects")
    }

    suspend fun <T> get(url: String, assetId: Long, read: (ResponseBody) -> T): T = withContext(Dispatchers.IO) {
        // The API and the regular GitHub download host can have different reachability.
        val sources = buildList {
            if (assetId > 0) add("https://api.github.com$assetPath$assetId".toHttpUrl())
            add(url.toHttpUrl())
        }
        suspend fun fetch(client: OkHttpClient): T {
            for (source in sources) {
                try {
                    return request(client, source, read)
                } catch (e: IOException) {
                    coroutineContext.ensureActive()
                    if (e is UpdateIntegrityException || e is kotlin.io.FileSystemException || source == sources.last()) throw e
                }
            }
            throw IOException("No update source")
        }
        try {
            fetch(network)
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            if (e is UpdateIntegrityException || e is kotlin.io.FileSystemException) throw e
            fetch(localProxy() ?: throw e)
        }
    }

    suspend fun text(url: String, limit: Long, assetId: Long = 0): String = get(url, assetId) { body ->
        if (body.contentLength() > limit || body.source().request(limit + 1)) throw UpdateIntegrityException()
        body.string()
    }

    private suspend fun <T> attempt(action: suspend () -> T): T? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun latest(preview: Boolean): ReleaseCandidate {
        val api = "https://api.github.com/repos/Own716/OwnBoxForAndroid/releases"
        if (!preview) {
            attempt {
                val latest = JSONObject(text("$api/latest", 1024 * 1024))
                AboutContent.selectBestRelease(JSONArray().put(latest), false)
            }?.let { return it }
        }
        attempt {
            AboutContent.selectBestRelease(JSONArray(text("$api?per_page=10", 2 * 1024 * 1024)), preview)
        }?.let { return it }
        attempt {
            AboutContent.selectBestRelease(JSONArray(text("$api?per_page=100", 8 * 1024 * 1024)), preview)
        }?.let { return it }

        for (url in AboutContent.buildFallbackMetadataUrls(System.currentTimeMillis(), preview)) {
            val version = attempt {
                val props = Properties().also { it.load(text(url, 64 * 1024).reader()) }
                AboutContent.resolveFallbackVersion(props, preview)
            } ?: continue
            if (version.isNotBlank() && version.endsWith("-preview") == preview) {
                val tag = "v$version"
                return ReleaseCandidate(tag, tag, AboutContent.resolveTrustedReleaseUrl(null, tag))
            }
        }
        throw IOException("Release metadata unavailable")
    }

    companion object {
        private const val assetPath = "/repos/Own716/OwnBoxForAndroid/releases/assets/"
        private fun isAssetApi(url: HttpUrl) = url.host == "api.github.com" &&
            url.encodedPath.startsWith(assetPath) && url.encodedPath.removePrefix(assetPath).toLongOrNull() != null

        internal fun trustedRedirect(origin: HttpUrl, target: HttpUrl): Boolean {
            if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() || target.password.isNotEmpty()) return false
            if (origin.host == target.host) return origin.encodedPath == target.encodedPath
            return (origin.host == "github.com" || isAssetApi(origin)) && target.host in setOf(
                "release-assets.githubusercontent.com", "objects.githubusercontent.com", "github-releases.githubusercontent.com"
            )
        }
    }
}
