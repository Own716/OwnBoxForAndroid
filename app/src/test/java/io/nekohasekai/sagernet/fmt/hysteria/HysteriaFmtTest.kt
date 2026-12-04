package io.nekohasekai.sagernet.fmt.hysteria

import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.group.parseYamlBool
import moe.matsuri.nb4a.SingBoxOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HysteriaFmtTest {

    @Test
    fun hopPortsToSingboxListFormatsPortRangesWithColons() {
        // Range with dash (e.g. from subscription)
        assertEquals(listOf("50000:55000"), hopPortsToSingboxList("50000-55000"))

        // Range with colon
        assertEquals(listOf("50000:55000"), hopPortsToSingboxList("50000:55000"))

        // Single port in hopping string
        assertEquals(listOf("443:443"), hopPortsToSingboxList("443"))

        // Multiple comma-separated ranges and ports
        assertEquals(
            listOf("50000:55000", "8000:9000", "443:443"),
            hopPortsToSingboxList("50000-55000, 8000:9000, 443")
        )
    }

    @Test
    fun getFirstPortParsesVariousFormats() {
        assertEquals(50000, getFirstPort("50000-55000"))
        assertEquals(50000, getFirstPort("50000:55000"))
        assertEquals(443, getFirstPort("443"))
        assertEquals(8080, getFirstPort("8080,9000-9100"))
        assertEquals(443, getFirstPort("invalid"))
    }

    @Test
    fun buildSingBoxOutboundHysteria2UsesColonSeparatedServerPorts() {
        val bean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "203.10.99.59"
            serverPorts = "50000-55000"
            authPayload = "secret-token"
            hopInterval = 10
            sni = "www.bing.com"
            allowInsecure = true
        }

        val option = buildSingBoxOutboundHysteriaBean(bean)
        val hy2 = option as SingBoxOptions.Outbound_Hysteria2Options

        assertEquals("hysteria2", hy2.type)
        assertEquals("203.10.99.59", hy2.server)
        assertEquals(listOf("50000:55000"), hy2.server_ports)
        assertNull(hy2.server_port)
        assertEquals("10s", hy2.hop_interval)
        assertEquals("secret-token", hy2.password)
        assertEquals("www.bing.com", hy2.tls.server_name)
        assertEquals(true, hy2.tls.insecure)
        assertEquals(listOf("h3"), hy2.tls.alpn)
    }

    @Test
    fun buildSingBoxOutboundHysteria2UsesSinglePortWhenNumeric() {
        val bean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "203.10.99.59"
            serverPorts = "8443"
            authPayload = "secret-token"
        }

        val option = buildSingBoxOutboundHysteriaBean(bean)
        val hy2 = option as SingBoxOptions.Outbound_Hysteria2Options

        assertEquals("hysteria2", hy2.type)
        assertEquals(8443, hy2.server_port)
        assertNull(hy2.server_ports)
        assertNull(hy2.disable_path_mtu_discovery)
    }

    @Test
    fun buildSingBoxOutboundHysteria2EmitsDisablePathMtuDiscoveryWhenEnabled() {
        val bean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "203.10.99.59"
            serverPorts = "8443"
            authPayload = "secret-token"
            disableMtuDiscovery = true
        }

        val option = buildSingBoxOutboundHysteriaBean(bean)
        val hy2 = option as SingBoxOptions.Outbound_Hysteria2Options

        assertEquals(true, hy2.disable_path_mtu_discovery)
    }

    @Test
    fun normalizeHysteriaPinSha256HandlesHexPrefixBase64AndRejectsInvalid() {
        val rawBytes = ByteArray(32) { idx -> (idx + 1).toByte() }
        val expectedBase64 = Base64.getEncoder().encodeToString(rawBytes)
        val plainHex = rawBytes.joinToString("") { "%02x".format(it) }
        val colonUpperHex = rawBytes.joinToString(":") { "%02X".format(it) }
        val urlSafeUnpadded = expectedBase64.replace('+', '-').replace('/', '_').trimEnd('=')

        assertEquals(listOf(expectedBase64), normalizeHysteriaPinSha256(plainHex))
        assertEquals(listOf(expectedBase64), normalizeHysteriaPinSha256("sha256/$colonUpperHex"))
        assertEquals(listOf(expectedBase64), normalizeHysteriaPinSha256("sha256:$urlSafeUnpadded"))
        assertEquals(listOf(expectedBase64), normalizeHysteriaPinSha256(" $expectedBase64 "))

        val secondBytes = ByteArray(32) { idx -> (0xff - idx).toByte() }
        val secondBase64 = Base64.getEncoder().encodeToString(secondBytes)
        val secondHex = secondBytes.joinToString("") { "%02x".format(it) }
        assertEquals(
            listOf(expectedBase64, secondBase64),
            normalizeHysteriaPinSha256("$plainHex, $expectedBase64\n$secondHex")
        )

        // uTLS browser names or malformed hashes must be rejected cleanly
        assertEquals(emptyList<String>(), normalizeHysteriaPinSha256("chrome"))
        assertEquals(emptyList<String>(), normalizeHysteriaPinSha256("abcd1234"))
        assertEquals(emptyList<String>(), normalizeHysteriaPinSha256(""))
    }

    @Test
    fun parseHysteria2SupportsPinSha256AliasesInsecureFlagsAndRoundTrip() {
        val hexPin = "01".repeat(32)
        val uri = "hy2://pass123@example.com:8443/?sni=camo.example.com&alpn=h3&allowInsecure=1&pinSHA256=$hexPin#NodeA"
        val bean = parseHysteria2(uri)

        assertEquals(2, bean.protocolVersion)
        assertEquals("example.com", bean.serverAddress)
        assertEquals("8443", bean.serverPorts)
        assertEquals("camo.example.com", bean.sni)
        assertEquals("h3", bean.alpn)
        assertTrue(bean.allowInsecure)
        assertEquals(hexPin, bean.pinSha256)

        val exported = bean.toUri()
        val reparsed = parseHysteria2(exported)
        assertEquals(hexPin, reparsed.pinSha256)
        assertTrue(reparsed.allowInsecure)
        assertEquals("camo.example.com", reparsed.sni)

        val peerAndSkip = parseHysteria2("hysteria2://pw@1.2.3.4:443?peer=sni.host&skip-cert-verify=yes&fingerprint=chrome")
        assertEquals("sni.host", peerAndSkip.sni)
        assertTrue(peerAndSkip.allowInsecure)
        assertTrue(peerAndSkip.pinSha256.isNullOrEmpty())
        peerAndSkip.initializeDefaultValues()
        assertEquals("", peerAndSkip.pinSha256)
    }

    @Test
    fun buildSingBoxOutboundHysteria2PinSha256AndConflictRules() {
        val hexPin = "ab".repeat(32)
        val expectedBase64 = Base64.getEncoder().encodeToString(ByteArray(32) { 0xab.toByte() })

        // 1. Pin emitted when insecure=false and caText is empty
        val pinnedBean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "hy2.example.com"
            serverPorts = "443"
            authPayload = "secret"
            pinSha256 = hexPin
            allowInsecure = false
        }
        val pinnedOut = buildSingBoxOutboundHysteriaBean(pinnedBean) as SingBoxOptions.Outbound_Hysteria2Options
        assertEquals(listOf(expectedBase64), pinnedOut.tls.certificate_sha256)
        assertEquals(false, pinnedOut.tls.insecure)
        assertNull(pinnedOut.tls.certificate)

        // 2. caText takes precedence and avoids sing-box conflict with certificate_sha256
        val caAndPinBean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "hy2.example.com"
            serverPorts = "443"
            authPayload = "secret"
            pinSha256 = hexPin
            caText = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----"
        }
        val caOut = buildSingBoxOutboundHysteriaBean(caAndPinBean) as SingBoxOptions.Outbound_Hysteria2Options
        assertNull(caOut.tls.certificate_sha256)
        assertEquals(caAndPinBean.caText, caOut.tls.certificate)

        // 3. allowInsecure skips certificate_sha256 so sing-box does not still enforce VerifyPeerCertificate
        val insecureBean = HysteriaBean().apply {
            protocolVersion = 2
            serverAddress = "hy2.example.com"
            serverPorts = "443"
            authPayload = "secret"
            pinSha256 = hexPin
            allowInsecure = true
        }
        val insecureOut = buildSingBoxOutboundHysteriaBean(insecureBean) as SingBoxOptions.Outbound_Hysteria2Options
        assertTrue(insecureOut.tls.insecure)
        assertNull(insecureOut.tls.certificate_sha256)
    }

    @Test
    fun hysteriaBeanKryoRoundTripPreservesPinSha256() {
        val defaults = HysteriaBean().apply { initializeDefaultValues() }
        assertEquals("", defaults.pinSha256)

        val original = HysteriaBean().apply {
            initializeDefaultValues()
            protocolVersion = 2
            serverAddress = "hy2.example.com"
            serverPorts = "443"
            authPayload = "pw"
            pinSha256 = "sha256/" + "cd".repeat(32)
        }
        val bytes = KryoConverters.serialize(original)
        val restored = KryoConverters.deserialize(HysteriaBean(), bytes)
        assertEquals(original.pinSha256, restored.pinSha256)
        assertEquals(original.authPayload, restored.authPayload)

        val cloned = original.clone()
        assertEquals(original.pinSha256, cloned.pinSha256)
    }

    @Test
    fun parseYamlBoolSupportsBooleanNumericAndStringValues() {
        assertTrue(parseYamlBool(true))
        assertTrue(parseYamlBool(1))
        assertTrue(parseYamlBool("1"))
        assertTrue(parseYamlBool(" true "))
        assertTrue(parseYamlBool("YES"))
        assertFalse(parseYamlBool(false))
        assertFalse(parseYamlBool(0))
        assertFalse(parseYamlBool("0"))
        assertFalse(parseYamlBool("false"))
        assertFalse(parseYamlBool(null))
    }
}
