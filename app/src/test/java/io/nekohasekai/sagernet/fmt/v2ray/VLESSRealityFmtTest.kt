package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.KryoConverters
import moe.matsuri.nb4a.SingBoxOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VLESSRealityFmtTest {

    private val id = "11111111-2222-3333-4444-555555555555"

    private fun encodedLink(endpoint: String): String =
        "vless://" + java.util.Base64.getEncoder().encodeToString(endpoint.toByteArray())

    @Test
    fun encodedVlessImportsRealityAndVision() {
        val link = encodedLink(":$id@198.51.100.7:443") +
            "?remarks=%E6%B5%8B%E8%AF%95%2001&tls=1&peer=dest.example.com" +
            "&allowInsecure=1&udp=1&xtls=2&pbk=test_key-123&sid=0123456789abcdef&fingerprint=chrome"
        val bean = parseV2Ray(link) as VMessBean
        bean.initializeDefaultValues()
        assertTrue(bean.isVLESS)
        assertEquals(id, bean.uuid)
        assertEquals("198.51.100.7", bean.serverAddress)
        assertEquals(443, bean.serverPort.toInt())
        assertEquals("测试 01", bean.name)
        assertTrue(bean.allowInsecure)
        assertEquals("reality", bean.security)
        val outbound = buildSingBoxOutboundStandardV2RayBean(bean) as SingBoxOptions.Outbound_VLESSOptions
        assertEquals("xtls-rprx-vision", outbound.flow)
        assertEquals("dest.example.com", outbound.tls.server_name)
        assertEquals("test_key-123", outbound.tls.reality.public_key)
        assertEquals("0123456789abcdef", outbound.tls.reality.short_id)
        assertEquals("chrome", outbound.tls.utls.fingerprint)
    }

    @Test
    fun encodedVlessKeepsExplicitFieldsAndBracketedIpv6() {
        val link = encodedLink("auto:$id@[2001:db8::1]:8443").trimEnd('=') +
            "?tls=1&sni=first.example&peer=other.example&fp=firefox&fingerprint=chrome" +
            "&type=ws&path=%2Ftest%3Fa%3D1&remarks=ignored#Name%202"
        val bean = parseV2Ray(link)
        assertEquals("2001:db8::1", bean.serverAddress)
        assertEquals(8443, bean.serverPort.toInt())
        assertEquals("tls", bean.security)
        assertEquals("first.example", bean.sni)
        assertEquals("firefox", bean.utlsFingerprint)
        assertEquals("ws", bean.type)
        assertEquals("/test?a=1", bean.path)
        assertEquals("Name 2", bean.name)
    }

    @Test
    fun encodedVlessRejectsMalformedEndpoints() {
        for (endpoint in listOf("not-a-uuid@example.com:443", "$id@example.com",
            "$id@example.com:0", "$id@example.com:65536", "$id@a@b:443")) {
            assertTrue(runCatching { parseV2Ray(encodedLink(endpoint) + "?tls=1") }.isFailure)
        }
    }

    @Test
    fun standardVlessKeepsExistingQuerySemantics() {
        val bean = parseV2Ray("vless://$id@example.com:8443?tls=1&peer=other.example&remarks=ignored#original")
        assertEquals(id, bean.uuid)
        assertEquals("example.com", bean.serverAddress)
        assertEquals("original", bean.name)
        assertEquals("none", bean.security)
    }

    @Test
    fun parseVlessRealityUrlPreservesPublicKeyAfterKryoRoundTrip() {
        val testUrl = "vless://11111111-2222-3333-4444-555555555555@reality.example.com:443" +
                "?encryption=none&flow=xtls-rprx-vision&security=reality&sni=dest.example.com" +
                "&fp=chrome&pbk=TestPublicKeyBase64String1234567890abcdef=&sid=1a2b3c4d#reality-test"

        val bean = parseV2Ray(testUrl)
        assertTrue(bean.isVLESS)
        assertEquals("reality", bean.security)
        assertEquals("dest.example.com", bean.sni)
        assertEquals("chrome", bean.utlsFingerprint)
        assertEquals("TestPublicKeyBase64String1234567890abcdef=", bean.realityPubKey)
        assertEquals("1a2b3c4d", bean.realityShortId)

        bean.initializeDefaultValues()

        // Test Kryo serialization and deserialization (fixes Issue #76)
        val serializedBytes = KryoConverters.serialize(bean)
        val restored = KryoConverters.deserialize(VMessBean(), serializedBytes)

        assertEquals("reality", restored.security)
        assertEquals("dest.example.com", restored.sni)
        assertEquals("chrome", restored.utlsFingerprint)
        assertEquals("TestPublicKeyBase64String1234567890abcdef=", restored.realityPubKey)
        assertEquals("1a2b3c4d", restored.realityShortId)

        // Test sing-box outbound generation
        val outbound = buildSingBoxOutboundStandardV2RayBean(restored)
        assertTrue(outbound is SingBoxOptions.Outbound_VLESSOptions)
        val vless = outbound as SingBoxOptions.Outbound_VLESSOptions
        assertEquals("xtls-rprx-vision", vless.flow)
        assertNotNull(vless.tls)
        assertNotNull(vless.tls.reality)
        assertTrue(vless.tls.reality.enabled)
        assertEquals("TestPublicKeyBase64String1234567890abcdef=", vless.tls.reality.public_key)
        assertEquals("1a2b3c4d", vless.tls.reality.short_id)
        assertEquals("chrome", vless.tls.utls.fingerprint)
        assertEquals("dest.example.com", vless.tls.server_name)
    }

    @Test
    fun vlessFlowNormalizationFiltersUnsupportedFlows() {
        // none / unsupported flows should not be passed to sing-box outbound
        val urlWithoutFlow = "vless://11111111-2222-3333-4444-555555555555@example.com:443?encryption=none"
        val bean = parseV2Ray(urlWithoutFlow)
        bean.initializeDefaultValues()
        val outbound = buildSingBoxOutboundStandardV2RayBean(bean) as SingBoxOptions.Outbound_VLESSOptions
        assertNull(outbound.flow)
    }
}
