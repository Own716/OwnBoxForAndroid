package io.nekohasekai.sagernet.fmt.v2ray

import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.parseSingBoxOutbound
import moe.matsuri.nb4a.SingBoxOptions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VlessRealityCompatTest {

    private fun newVlessRealityBean(fp: String, supportPQ: Boolean? = null): VMessBean {
        return VMessBean().apply {
            alterId = -1
            serverAddress = "1.2.3.4"
            serverPort = 443
            uuid = "11111111-2222-3333-4444-555555555555"
            security = "reality"
            sni = "www.icloud.com"
            realityPubKey = "TestPublicKeyBase64String1234567890abcdef="
            realityShortId = "0123abcd"
            utlsFingerprint = fp
            realitySupportX25519MLKEM768 = supportPQ
            initializeDefaultValues()
        }
    }

    @Test
    fun buildSingBoxOutbound_preservesExplicitFingerprintsAndDefaultsBlank() {
        for (fp in listOf("random", "randomized", "firefox", "safari")) {
            val vless = buildSingBoxOutboundStandardV2RayBean(newVlessRealityBean(fp)) as SingBoxOptions.Outbound_VLESSOptions
            assertNotNull(vless.tls)
            assertNotNull(vless.tls.utls)
            assertTrue(vless.tls.utls.enabled)
            assertEquals("Expected fingerprint $fp to be preserved", fp, vless.tls.utls.fingerprint)
        }

        for (blankFp in listOf("", "none", "  ")) {
            val vless = buildSingBoxOutboundStandardV2RayBean(newVlessRealityBean(blankFp)) as SingBoxOptions.Outbound_VLESSOptions
            assertEquals("chrome", vless.tls.utls.fingerprint)
        }
    }

    @Test
    fun buildSingBoxOutbound_propagatesRealitySupportPQTriState() {
        val autoOutbound = buildSingBoxOutboundStandardV2RayBean(newVlessRealityBean("chrome", null)) as SingBoxOptions.Outbound_VLESSOptions
        assertNull(autoOutbound.reality_support_x25519mlkem768)

        val falseOutbound = buildSingBoxOutboundStandardV2RayBean(newVlessRealityBean("chrome", false)) as SingBoxOptions.Outbound_VLESSOptions
        assertEquals(java.lang.Boolean.FALSE, falseOutbound.reality_support_x25519mlkem768)

        val trueOutbound = buildSingBoxOutboundStandardV2RayBean(newVlessRealityBean("chrome", true)) as SingBoxOptions.Outbound_VLESSOptions
        assertEquals(java.lang.Boolean.TRUE, trueOutbound.reality_support_x25519mlkem768)
    }

    @Test
    fun kryoRoundTrip_preservesRealitySupportPQTriState() {
        for (state in listOf(null, false, true)) {
            val bean = newVlessRealityBean("random", state)
            val bytes = KryoConverters.serialize(bean)
            val restored = KryoConverters.deserialize(VMessBean(), bytes)
            assertEquals(state, restored.realitySupportX25519MLKEM768)
            assertEquals("random", restored.utlsFingerprint)
            assertEquals("TestPublicKeyBase64String1234567890abcdef=", restored.realityPubKey)
        }
    }

    @Test
    fun parseV2RayAndSingBoxJson_parseFingerprintAndSupportPQFlag() {
        val url = "vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443" +
            "?encryption=none&security=reality&sni=www.icloud.com" +
            "&fp=random&pbk=TestPubKey123&sid=abcd&support-x25519mlkem768=false#node"
        val parsed = parseV2Ray(url)
        parsed.initializeDefaultValues()
        assertEquals("random", parsed.utlsFingerprint)
        assertEquals(java.lang.Boolean.FALSE, parsed.realitySupportX25519MLKEM768)

        val json = JSONObject(
            """
            {
              "type": "vless",
              "tag": "v1",
              "server": "1.2.3.4",
              "server_port": 443,
              "uuid": "11111111-2222-3333-4444-555555555555",
              "reality_support_x25519mlkem768": false,
              "tls": {
                "enabled": true,
                "server_name": "www.icloud.com",
                "utls": { "enabled": true, "fingerprint": "firefox" },
                "reality": { "enabled": true, "public_key": "pub123", "short_id": "01" }
              }
            }
            """.trimIndent()
        )
        val parsedBean = parseSingBoxOutbound(json) as VMessBean
        assertTrue(parsedBean.isVLESS)
        assertEquals("firefox", parsedBean.utlsFingerprint)
        assertFalse(parsedBean.realitySupportX25519MLKEM768!!)
    }
}
