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
        assertEquals(SubscriptionRoute.PROXY_FIRST, auto.route(true, false))
        assertEquals(SubscriptionRoute.DIRECT, auto.route(false, false))
        assertEquals(SubscriptionRoute.PROXY, proxy.route(true, false))
        assertNull(proxy.route(false, false))
        assertNull(proxy.route(false, true, confirmedDirect = true))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(true, false))
        assertEquals(SubscriptionRoute.DIRECT, direct.route(false, false))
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
            val route = requireNotNull(sub.updateMode(0).route(true, false))
            SubscriptionDownload(route).fetch({ assertEquals(0, index) }) { proxy ->
                attempts.add(index to proxy)
                if (index == 0 && proxy) throw SubscriptionDownload.TransportFailure(SocketTimeoutException())
            }
        }
        assertEquals(listOf(0 to true, 0 to false, 1 to false, 2 to false, 3 to false, 4 to true, 5 to true), attempts)
    }

    @Test fun autoUpdatesAndReconnectRespectRestrictionsForEveryMode() {
        for (global in 0..2) for (local in 0..2) for (restricted in listOf(false, true)) {
            val sub = SubscriptionBean().apply {
                updateModeOverride = local
                updateWhenConnectedOnly = restricted
            }
            val needsConnection = restricted || local == 1 || (local == 0 && global == 1)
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
                updateWhenConnectedOnly = true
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
            assertTrue(saved.updateWhenConnectedOnly)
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
