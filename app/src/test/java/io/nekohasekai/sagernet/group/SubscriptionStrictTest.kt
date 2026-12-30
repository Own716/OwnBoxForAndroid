package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria2
import io.nekohasekai.sagernet.ktx.InvalidSubscriptionEntry
import io.nekohasekai.sagernet.ktx.SubscriptionEntryErrorKind
import io.nekohasekai.sagernet.ktx.parseProxies
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionStrictTest {
    private val base = "hy2://fixture@127.0.0.1:444?sni=example.invalid"
    private val pin = "a1".repeat(32)

    @Test
    fun corruptSecondNodeIsRejectedWithoutLeakingLink() = runBlocking {
        val error = runCatching {
            parseProxies("$base\nhy2://fixture@127.0.0.1:999999", strict = true)
        }.exceptionOrNull()
        assertTrue(error is InvalidSubscriptionEntry)
        assertEquals(2, (error as InvalidSubscriptionEntry).position)
        assertFalse(error.toString().contains("fixture"))
    }

    @Test
    fun explicitBrokenPinDoesNotTurnIntoAnUnpinnedNode() {
        for (key in listOf("pinSHA256", "pin_sha256", "pin-sha256", "certificate_sha256")) {
            assertTrue(runCatching { parseHysteria2("$base&$key=bad", true) }.isFailure)
            assertTrue(runCatching { parseHysteria2("$base&$key=$pin,bad", true) }.isFailure)
            assertEquals(pin, parseHysteria2("$base&$key=$pin", true).pinSha256)
        }
    }

    @Test
    fun browserFingerprintIsNotACertificatePin() {
        assertTrue(parseHysteria2("$base&fingerprint=chrome", true).pinSha256.isNullOrBlank())
        assertEquals(pin, parseHysteria2("$base&fingerprint=chrome&certificate_sha256=$pin", true).pinSha256)
    }

    @Test
    fun missingPinAndOptionalManualImportStillWork() = runBlocking {
        val result = parseProxies("$base\nhy2://fixture@127.0.0.1:999999")
        assertEquals(1, result.size)
        assertTrue((result.single() as HysteriaBean).pinSha256.isNullOrBlank())
    }

    @Test
    fun yamlStopsAtUnrepresentablePeer() = runBlocking {
        val yaml = """
            proxies:
              - {name: ok, type: hysteria2, server: 127.0.0.1, port: 443, password: fixture}
              - {name: bad, type: wireguard, peers: []}
        """.trimIndent()
        val error = runCatching { RawUpdater.parseRaw(yaml, strict = true) }.exceptionOrNull()
        assertTrue(error is InvalidSubscriptionEntry)
        assertEquals(2, (error as InvalidSubscriptionEntry).position)
    }

    @Test
    fun iniDoesNotExpandScopedPrefixes() = runBlocking {
        val input = "[Interface]\nAddress = 10.1.0.2/32\n[Peer]\nAllowedIPs = 10.0.0.0/8"
        val error = runCatching { RawUpdater.parseRaw(input, strict = true) }.exceptionOrNull()
        assertTrue(error is InvalidSubscriptionEntry)
        assertEquals("INI", (error as InvalidSubscriptionEntry).source)
    }

    @Test
    fun xrayJsonOutboundIsClassifiedAsUnsupportedXrayJson() = runBlocking {
        val single = """{"outbounds":[{"tag":"proxy","protocol":"vless"}]}"""
        val singleError = runCatching { RawUpdater.parseRaw(single, strict = true) }.exceptionOrNull()
        assertTrue(singleError is InvalidSubscriptionEntry)
        singleError as InvalidSubscriptionEntry
        assertEquals("outbounds", singleError.source)
        assertEquals(1, singleError.position)
        assertEquals(SubscriptionEntryErrorKind.XRAY_JSON, singleError.kind)

        val array = """[{"remarks":"AT","outbounds":[{"protocol":"vless"}]}]"""
        val arrayError = runCatching { RawUpdater.parseRaw(array, strict = true) }.exceptionOrNull()
        assertTrue(arrayError is InvalidSubscriptionEntry)
        arrayError as InvalidSubscriptionEntry
        assertEquals("outbounds", arrayError.source)
        assertEquals(1, arrayError.position)
        assertEquals(SubscriptionEntryErrorKind.XRAY_JSON, arrayError.kind)
    }

    @Test
    fun malformedOutboundWithoutStringProtocolRemainsGeneric() = runBlocking {
        for (input in listOf(
            """{"outbounds":[{"tag":"broken"}]}""",
            """{"outbounds":[{"protocol":123}]}""",
        )) {
            val error = runCatching { RawUpdater.parseRaw(input, strict = true) }.exceptionOrNull()
            assertTrue(error is InvalidSubscriptionEntry)
            assertEquals(SubscriptionEntryErrorKind.GENERIC, (error as InvalidSubscriptionEntry).kind)
        }
    }

    @Test
    fun singBoxOutboundWithBothTypeAndProtocolIsNotRejectedAsXrayJson() = runBlocking {
        val input = """{"outbounds":[{"type":"shadowsocksr","tag":"ssr","server":"127.0.0.1","server_port":443,"method":"aes-256-cfb","password":"pw","protocol":"origin","obfs":"plain"}]}"""
        val result = RawUpdater.parseRaw(input, strict = true)
        assertNotNull(result)
        assertEquals(1, result!!.size)
    }
}
