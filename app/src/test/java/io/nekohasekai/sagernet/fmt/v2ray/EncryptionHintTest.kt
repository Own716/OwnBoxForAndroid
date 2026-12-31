package io.nekohasekai.sagernet.fmt.v2ray

import moe.matsuri.nb4a.SingBoxOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptionHintTest {
    private val eof = """Get "https://example.org/generate_204": EOF"""
    private fun vmess() = VMessBean().apply {
        alterId = 0
        security = "tls"
        encryption = "auto"
        serverAddress = "localhost"
        serverPort = 443
        uuid = "11111111-2222-3333-4444-555555555555"
        initializeDefaultValues()
    }

    @Test fun tlsAutoEofKeepsTheConfiguredCipher() {
        val bean = vmess()
        for (error in listOf(eof, "EOF", "unexpected EOF", "EOFException")) {
            assertEquals(EncryptionHint.VMESS_AUTO_EOF, bean.encryptionHint(error))
        }
        assertEquals("auto", bean.encryption)
        val outbound = buildSingBoxOutboundStandardV2RayBean(bean) as SingBoxOptions.Outbound_VMessOptions
        assertEquals("auto", outbound.security)
        bean.encryption = ""
        assertEquals(EncryptionHint.VMESS_AUTO_EOF, bean.encryptionHint(eof))
    }

    @Test fun noAdviceForOtherFailuresOrSuccess() {
        val bean = vmess()
        for (error in listOf(null, "", "timeout", "Get https://eof.example: refused", "notEOF")) {
            assertNull(bean.encryptionHint(error))
        }
    }

    @Test fun noAdviceForExplicitCipherOrPlainTcp() {
        val bean = vmess()
        for (cipher in listOf("none", "zero", "aes-128-gcm", "chacha20-poly1305")) {
            bean.encryption = cipher
            assertNull(bean.encryptionHint(eof))
        }
        bean.encryption = "auto"
        bean.security = "none"
        assertNull(bean.encryptionHint(eof))
    }

    @Test fun noGuessWhenCustomJsonMayOverrideOutbound() {
        val bean = vmess()
        bean.customOutboundJson = """{"security":"aes-128-gcm"}"""
        assertNull(bean.encryptionHint(eof))
        bean.customOutboundJson = ""
        bean.customConfigJson = """{"outbounds":[]}"""
        assertNull(bean.encryptionHint(eof))
    }

    @Test fun vlessFlowAndRealityAreIndependentOfEncryption() {
        val bean = vmess().apply {
            alterId = -1
            security = "reality"
            encryption = "xtls-rprx-vision"
            realitySupportX25519MLKEM768 = true
        }
        for (value in listOf(null, "", "  ", "none", " NONE ")) {
            assertFalse(hasVlessEncryption(value))
            bean.vlessEncryption = value
            assertNull(bean.encryptionHint(eof))
        }
    }

    @Test fun importedVlessParameterRemainsIntact() {
        val value = "mlkem768x25519plus.native.0rtt.example"
        val link = "vless://11111111-2222-3333-4444-555555555555@localhost:443?encryption=$value"
        val bean = parseV2Ray(link) as VMessBean
        bean.initializeDefaultValues()
        assertEquals(EncryptionHint.VLESS_ENCRYPTION, bean.encryptionHint(null))
        assertEquals(EncryptionHint.VLESS_ENCRYPTION, bean.encryptionHint(eof))
        assertEquals(value, bean.vlessEncryption)
        assertTrue(bean.toUriVMessVLESSTrojan(false).contains("encryption=$value"))
    }
}
