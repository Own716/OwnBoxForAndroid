package io.nekohasekai.sagernet.group

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.database.SubscriptionBean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

class SubscriptionDownloadTest {
    @Test fun sharedSettingsPreserveExistingValues() {
        val auto = SubscriptionMode.fromSetting(0)
        val proxy = SubscriptionMode.fromSetting(1)
        val direct = SubscriptionMode.fromSetting(2)
        assertEquals(SubscriptionRoute.PROXY_FIRST, auto.route(true))
        assertEquals(SubscriptionRoute.DIRECT, auto.route(false))
        assertEquals(SubscriptionRoute.PROXY, proxy.route(true))
        assertNull(proxy.route(false))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(true))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(false))
    }

    @Test fun followGlobalTracksChangesAndOverridesAreLocal() {
        val follow = SubscriptionBean()
        val proxy = SubscriptionBean().apply { updateModeOverride = 1 }
        val direct = SubscriptionBean().apply { updateModeOverride = 2 }
        for (global in listOf(0, 1, 2, 0)) {
            assertEquals(SubscriptionMode.fromSetting(global), follow.updateMode(global))
            assertEquals(SubscriptionMode.PROXY, proxy.updateMode(global))
            assertEquals(SubscriptionMode.DIRECT, direct.updateMode(global))
        }
        direct.updateModeOverride = 0
        assertEquals(SubscriptionMode.PROXY, direct.updateMode(1))
        direct.updateModeOverride = 99
        assertEquals(SubscriptionMode.PROXY, direct.updateMode(1))
    }

    @Test fun mixedDownloadsUseIndependentClientsAndDoNotLeakFallback() = runBlocking {
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        for ((index, setting) in listOf(0, 2, 2, 2, 1, 0).withIndex()) {
            val sub = SubscriptionBean().apply { updateModeOverride = setting }
            val route = requireNotNull(sub.updateMode(0).route(true))
            SubscriptionDownload(route).fetch({ assertEquals(0, index) }) { proxy ->
                attempts.add(index to proxy)
                if (index == 0 && proxy) throw SubscriptionDownload.TransportFailure(SocketTimeoutException())
            }
        }
        assertEquals(listOf(0 to true, 0 to false, 1 to false, 2 to false, 3 to false, 4 to true, 5 to true), attempts)
    }

    @Test fun autoUpdatesAndReconnectRespectRestrictionsForEveryMode() {
        for (global in 0..2) for (local in 0..2) {
            val sub = SubscriptionBean().apply {
                updateModeOverride = local
            }
            val needsConnection = local == 1 || (local == 0 && global == 1)
            assertEquals(!needsConnection, sub.canUpdateAutomatically(global, connected = false))
            assertTrue(sub.canUpdateAutomatically(global, connected = true))
            assertEquals(needsConnection, sub.canUpdateAutomatically(global, connected = true, onReconnect = true))
            assertFalse(sub.canUpdateAutomatically(global, connected = false, onReconnect = true))
        }
    }

    @Test fun storagePreservesOverridesAndLegacyLayoutsWithoutChangingShares() {
        for (regions in listOf("", "JP,US")) for (local in 0..2) {
            val bean = SubscriptionBean().apply {
                initializeDefaultValues()
                filterCountries = regions
                updateModeOverride = local
                link = "https://example.invalid/sub"
                retainValidNodes = true
            }
            val output = ByteBufferOutput(2048)
            bean.serializeToBuffer(output)
            output.writeInt(1234)
            val bytes = output.toBytes()
            val expectedVersion = if (local != 0) 7 else if (regions.isEmpty()) 5 else 6
            assertEquals(expectedVersion, ByteBufferInput(bytes).readInt())
            val input = ByteBufferInput(bytes)
            val saved = SubscriptionBean().apply { deserializeFromBuffer(input) }
            assertEquals(local, saved.updateModeOverride)
            assertEquals(regions, saved.filterCountries)
            assertTrue(saved.retainValidNodes)
            assertEquals(1234, input.readInt())

            val share = ByteBufferOutput(2048)
            bean.serializeForShare(share)
            share.writeInt(4321)
            val shared = ByteBufferInput(share.toBytes())
            val imported = SubscriptionBean().apply { deserializeFromShare(shared) }
            assertEquals(0, imported.updateModeOverride)
            assertEquals(bean.link, imported.link)
            assertEquals(4321, shared.readInt())
        }
    }

    @Test fun onlyAllPlainProxy403sRetryOnceWithPreferredUa() = runBlocking {
        val agents = linkedSetOf("custom", "alternate", "custom")
        val attempts = mutableListOf<Pair<String, Boolean>>()
        val download = SubscriptionDownload(SubscriptionRoute.PROXY_FIRST)
        for (ua in agents) {
            val failure = runCatching {
                download.fetch<Unit>({ fail("must finish trying proxy UAs") }) { proxy ->
                    attempts.add(ua to proxy)
                    download.execute<Unit>(proxy) { throw Exception("HTTP 403") }
                }
            }.exceptionOrNull()
            assertEquals("HTTP 403", failure?.message)
        }
        download.retryIfAllForbidden(agents) { ua ->
            download.execute<Unit>(false) { attempts.add(ua to false) }
        }
        download.retryIfAllForbidden(agents) { fail("second direct attempt") }
        assertEquals(listOf("custom" to true, "alternate" to true, "custom" to false), attempts)

        // The next update and the other subscription both still start on the proxy.
        repeat(2) {
            val next = SubscriptionDownload(SubscriptionRoute.PROXY_FIRST)
            next.fetch({ fail("unexpected fallback") }) { proxy -> assertTrue(proxy) }
            next.retryIfAllForbidden(agents) { fail("leaked 403 state") }
        }
    }

    @Test fun noForbiddenRetryForMixedResponsesStrictRoutesOrDeviceRestrictions() = runBlocking {
        val agents = linkedSetOf("first", "second")
        for (route in SubscriptionRoute.entries) {
            val proxy = route != SubscriptionRoute.DIRECT
            val errors = mutableListOf<Exception?>(
                null, Exception("HTTP 401"), Exception("HTTP 429"), Exception("HTTP 404"),
                Exception("HTTP 403 [x-hwid-max-devices-reached]"), Exception("HTTP 403 [x-hwid-not-supported]"),
                CancellationException("HTTP 403"), SSLHandshakeException("HTTP 403")
            )
            if (route != SubscriptionRoute.PROXY_FIRST) errors.add(Exception("HTTP 403"))
            for (error in errors) {
                val download = SubscriptionDownload(route)
                runCatching { download.execute<Unit>(proxy) { throw IOException("HTTP 403") } }
                runCatching { download.execute<Unit>(proxy) { if (error != null) throw error } }
                download.retryIfAllForbidden(agents) { fail("unexpected direct retry for $route / $error") }
            }
        }
    }

    @Test fun directFailureDoesNotRepeatOrReenterUserAgentLoop() = runBlocking {
        val agents = linkedSetOf("preferred")
        val download = SubscriptionDownload(SubscriptionRoute.PROXY_FIRST)
        runCatching { download.execute<Unit>(true) { throw IOException("HTTP 403") } }
        val directError = IOException("HTTP 403")
        val result = runCatching {
            download.retryIfAllForbidden(agents) {
                download.execute<Unit>(false) { throw directError }
            }
        }
        assertSame(directError, result.exceptionOrNull())
        download.retryIfAllForbidden(agents) { fail("must not loop") }
    }

    @Test fun transportFallbackCannotTriggerAnExtra403Retry() = runBlocking {
        val download = SubscriptionDownload(SubscriptionRoute.PROXY_FIRST)
        val attempts = mutableListOf<Boolean>()
        val failure = runCatching {
            download.fetch<Unit>({}) { proxy ->
                attempts.add(proxy)
                download.execute<Unit>(proxy) {
                    if (proxy) throw SocketTimeoutException()
                    throw IOException("HTTP 403")
                }
            }
        }
        assertEquals("HTTP 403", failure.exceptionOrNull()?.message)
        download.retryIfAllForbidden(setOf("preferred")) { fail("already tried direct") }
        assertEquals(listOf(true, false), attempts)
    }

    @Test fun genericTransportErrorsDoNotCauseRepeatedUserAgentRetries() {
        assertFalse(SubscriptionDownload.isHttpStatus(Exception("HTTP request failed")))
        assertTrue(SubscriptionDownload.isHttpStatus(Exception("HTTP 403")))
        assertTrue(SubscriptionDownload.isHttpStatus(Exception("HTTP 403 [x-hwid-limit]")))
    }

    @Test fun onlyNetworkFailuresAllowImmediateFallback() {
        for (msg in listOf("HTTP request failed", "fail connect socks5", "proxy handshake rejected",
                "HTTP 408", "HTTP 502", "HTTP 503", "HTTP 504")) {
            assertTrue(msg, SubscriptionDownload.isTransportFailure(Exception(msg)))
        }
        assertTrue(SubscriptionDownload.isTransportFailure(SocketTimeoutException()))
        for (err in listOf(Exception("HTTP 401"), IOException("HTTP 403"), Exception("HTTP 429"),
                IOException("x-hwid-limit"), IOException("context canceled"), CancellationException(),
                SSLHandshakeException("cert"), IllegalArgumentException("bad URL"))) {
            assertFalse(err.toString(), SubscriptionDownload.isTransportFailure(err))
        }
    }

    @Test fun retryOnceAndKeepDirectForOtherUserAgentsWithinTheSameUpdate() = runBlocking {
        val download = SubscriptionDownload(SubscriptionRoute.PROXY_FIRST)
        var fallbacks = 0
        val attempts = mutableListOf<Boolean>()
        repeat(2) {
            download.fetch({ fallbacks++ }) { proxy ->
                attempts.add(proxy)
                if (proxy) throw SubscriptionDownload.TransportFailure(SocketTimeoutException())
            }
        }
        assertEquals(listOf(true, false, false), attempts)
        assertEquals(1, fallbacks)
    }

    @Test fun doNotRetryStrictRoutesOrNonTransportFailures() = runBlocking {
        for (route in SubscriptionRoute.entries) {
            for (error in listOf(CancellationException(), IllegalArgumentException("parse"), IOException("HTTP 401"),
                    SubscriptionDownload.TransportFailure(SocketTimeoutException()))) {
                if (route == SubscriptionRoute.PROXY_FIRST && error is SubscriptionDownload.TransportFailure) continue
                val attempts = mutableListOf<Boolean>()
                val thrown = runCatching {
                    SubscriptionDownload(route).fetch({ fail("unexpected direct retry") }) { proxy ->
                        attempts.add(proxy)
                        throw error
                    }
                }.exceptionOrNull()
                assertSame(error, thrown)
                assertEquals(listOf(route != SubscriptionRoute.DIRECT), attempts)
            }
        }
    }

    @Test fun loopbackSubscriptionAlwaysRoutesDirectAndBypassesProxyChecks() {
        for (url in listOf(
            "http://127.0.0.1:8166/url=https%3A%2F%2Fsub.example.com&hwid=1&ua=Happ%2F4.13.0",
            "http://127.2.3.4:8080/sub",
            "http://localhost:8166/bridge",
            "http://LOCALHOST.:8166/bridge",
            "http://[::1]:8166/bridge",
            "http://[0:0:0:0:0:0:0:1]:8166/bridge",
        )) {
            assertTrue("expected loopback: $url", isLoopbackSubscriptionUrl(url))
            for (global in 0..2) for (local in 0..2) for (connected in listOf(false, true)) {
                val sub = SubscriptionBean().apply {
                    link = url
                    updateModeOverride = local
                }
                assertEquals(SubscriptionRoute.DIRECT, sub.resolveDownloadRoute(global, connected))
                assertTrue(sub.canUpdateAutomatically(global, connected, onReconnect = false))
                assertFalse(sub.canUpdateAutomatically(global, connected, onReconnect = true))
            }
        }
        for (url in listOf(
            "",
            null,
            "https://127.example.com/sub",
            "https://example.com/127.0.0.1",
            "http://126.0.0.1:8080/sub",
            "http://192.168.1.1:8080/sub",
        )) {
            assertFalse("expected non-loopback: $url", isLoopbackSubscriptionUrl(url))
        }
    }
}
