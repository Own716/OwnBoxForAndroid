package io.nekohasekai.sagernet.group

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
        assertEquals(SubscriptionRoute.PROXY_FIRST, auto.route(true, false))
        assertEquals(SubscriptionRoute.DIRECT, auto.route(false, false))
        assertEquals(SubscriptionRoute.PROXY, proxy.route(true, false))
        assertNull(proxy.route(false, false))
        assertNull(proxy.route(false, true, confirmedDirect = true))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(true, false))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(false, false))
    }

    @Test fun restrictedGroupsCannotSilentlyFallBackAfterADisconnect() {
        for (mode in SubscriptionMode.entries) assertNull(mode.route(false, true))
        assertEquals(SubscriptionRoute.PROXY, SubscriptionMode.AUTO.route(true, true))
        assertEquals(SubscriptionRoute.DIRECT, SubscriptionMode.AUTO.route(false, true, confirmedDirect = true))
    }

    @Test fun genericTransportErrorsDoNotCauseRepeatedUserAgentRetries() {
        assertFalse(SubscriptionDownload.isHttpStatus(Exception("HTTP request failed")))
        assertTrue(SubscriptionDownload.isHttpStatus(Exception("HTTP 403")))
        assertTrue(SubscriptionDownload.isHttpStatus(Exception("HTTP 403 [x-hwid-limit]")))
    }

    @Test fun onlyNetworkFailuresAllowFallback() {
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
}
