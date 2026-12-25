package moe.matsuri.nb4a.proxy.anytls

import com.esotericsoftware.kryo.io.ByteBufferInput
import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.parseSingBoxOutbound
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnyTLSFmtTest {

    private fun baseBean(): AnyTLSBean = AnyTLSBean().apply {
        serverAddress = "example.com"
        serverPort = 443
        password = "secret-password"
        sni = "example.com"
        allowInsecure = false
        applyDefaultValues()
    }

    @Test
    fun buildSingBoxOutbound_mapsInlinePemClientCertAndKey() {
        val certPem = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----"
        val keyPem = "-----BEGIN PRIVATE KEY-----\nMIIE\n-----END PRIVATE KEY-----"
        val bean = baseBean().apply {
            clientCertificate = certPem
            clientKey = keyPem
        }

        val out = buildSingBoxOutboundAnyTLSBean(bean, globalAllowInsecure = false)
        assertEquals(certPem, out.tls.client_certificate)
        assertEquals(keyPem, out.tls.client_key)
        assertNull(out.tls.client_certificate_path)
        assertNull(out.tls.client_key_path)
    }

    @Test
    fun buildSingBoxOutbound_mapsFilePathsAndSkipsEmptyMtls() {
        val beanWithPaths = baseBean().apply {
            clientCertificate = "/data/local/tmp/client.crt"
            clientKey = "/data/local/tmp/client.key"
        }
        val outWithPaths = buildSingBoxOutboundAnyTLSBean(beanWithPaths, globalAllowInsecure = false)
        assertEquals("/data/local/tmp/client.crt", outWithPaths.tls.client_certificate_path)
        assertEquals("/data/local/tmp/client.key", outWithPaths.tls.client_key_path)
        assertNull(outWithPaths.tls.client_certificate)
        assertNull(outWithPaths.tls.client_key)

        val plainBean = baseBean()
        val plainOut = buildSingBoxOutboundAnyTLSBean(plainBean, globalAllowInsecure = false)
        assertNull(plainOut.tls.client_certificate)
        assertNull(plainOut.tls.client_certificate_path)
        assertNull(plainOut.tls.client_key)
        assertNull(plainOut.tls.client_key_path)

        assertTrue(isCertificateFilePath("/etc/ssl/client.pem"))
        assertFalse(isCertificateFilePath("-----BEGIN CERTIFICATE-----\nABC"))
        assertFalse(isCertificateFilePath("   "))
    }

    @Test
    fun kryoSerialization_supportsV2RoundtripAndLegacyV1Compat() {
        val bean = baseBean().apply {
            name = "mTLS Node"
            realityPubKey = "pub"
            realityShortId = "abcd"
            clientCertificate = "/data/local/tmp/c.pem"
            clientKey = "/data/local/tmp/k.pem"
        }
        val roundtrip = bean.clone()
        assertEquals("/data/local/tmp/c.pem", roundtrip.clientCertificate)
        assertEquals("/data/local/tmp/k.pem", roundtrip.clientKey)
        assertEquals("pub", roundtrip.realityPubKey)
        assertEquals("abcd", roundtrip.realityShortId)

        // Simulate legacy v1 serialized payload without trailing clientCertificate/clientKey fields
        val v1Bean = AnyTLSBean().apply {
            serverAddress = "legacy.example.com"
            serverPort = 8443
            password = "legacy-password"
            sni = "legacy.example.com"
            alpn = "h2"
            certificates = ""
            utlsFingerprint = "chrome"
            allowInsecure = false
            echConfig = ""
            realityPubKey = "legacyPub"
            realityShortId = "01"
            applyDefaultValues()
        }
        val v2Buf = ByteBufferOutput(1024).also { v1Bean.serialize(it) }.toBytes()
        assertEquals(2, ByteBufferInput(v2Buf).readInt())
        // Each empty String ("") encodes as 1 byte (0x80) in Kryo Output
        val v1Buf = v2Buf.copyOfRange(0, v2Buf.size - 2)
        ByteBufferOutput(8).apply { writeInt(1) }.toBytes().copyInto(v1Buf, destinationOffset = 0)

        val decoded = AnyTLSBean().apply { deserialize(ByteBufferInput(v1Buf)) }
        assertEquals("legacy.example.com", decoded.serverAddress)
        assertEquals("legacyPub", decoded.realityPubKey)
        assertEquals("01", decoded.realityShortId)
        assertEquals("", decoded.clientCertificate)
        assertEquals("", decoded.clientKey)
    }

    @Test
    fun parseSingBoxOutbound_parsesInlineAndPathMtlsForAnyTls() {
        val inlineJson = JSONObject(
            """
            {
              "type": "anytls",
              "tag": "anytls-inline",
              "server": "a.example.com",
              "server_port": 443,
              "password": "pw",
              "tls": {
                "enabled": true,
                "server_name": "a.example.com",
                "client_certificate": ["-----BEGIN CERTIFICATE-----\nCERT"],
                "client_key": ["-----BEGIN PRIVATE KEY-----\nKEY"]
              }
            }
            """.trimIndent()
        )
        val parsedInline = parseSingBoxOutbound(inlineJson) as AnyTLSBean
        assertEquals("-----BEGIN CERTIFICATE-----\nCERT", parsedInline.clientCertificate)
        assertEquals("-----BEGIN PRIVATE KEY-----\nKEY", parsedInline.clientKey)

        val pathJson = JSONObject(
            """
            {
              "type": "anytls",
              "tag": "anytls-path",
              "server": "b.example.com",
              "server_port": 443,
              "password": "pw",
              "tls": {
                "enabled": true,
                "server_name": "b.example.com",
                "client_certificate_path": "/data/local/tmp/client.pem",
                "client_key_path": "/data/local/tmp/client.key"
              }
            }
            """.trimIndent()
        )
        val parsedPath = parseSingBoxOutbound(pathJson) as AnyTLSBean
        assertEquals("/data/local/tmp/client.pem", parsedPath.clientCertificate)
        assertEquals("/data/local/tmp/client.key", parsedPath.clientKey)
    }

    @Test
    fun parseAnytls_preservesColonPasswordAndQueryAliases() {
        val url = "ANYTLS://user:pass:extra@host.example:20450" +
            "?peer=sni.example&allowInsecure=1&alpn=h2,http/1.1&fingerprint=firefox&pbk=pubKey123&sid=0123abcd#node-1"
        val parsed = parseAnytls(url)
        assertEquals("host.example", parsed.serverAddress)
        assertEquals(20450, parsed.serverPort.toInt())
        assertEquals("user:pass:extra", parsed.password)
        assertEquals("sni.example", parsed.sni)
        assertTrue(parsed.allowInsecure)
        assertEquals("h2\nhttp/1.1", parsed.alpn)
        assertEquals("firefox", parsed.utlsFingerprint)
        assertEquals("pubKey123", parsed.realityPubKey)
        assertEquals("0123abcd", parsed.realityShortId)
        assertEquals("node-1", parsed.name)

        // Roundtrip preserves colon password and alpn
        val roundtrip = parseAnytls(parsed.toUri())
        assertEquals("user:pass:extra", roundtrip.password)
        assertEquals("h2\nhttp/1.1", roundtrip.alpn)
        assertEquals("sni.example", roundtrip.sni)
        assertTrue(roundtrip.allowInsecure)
        assertEquals("firefox", roundtrip.utlsFingerprint)

        // Plain password without colon & percent-encoded password & alternate aliases
        val plain = parseAnytls("anytls://plainpw@host.example:443?servername=alt.example&skip-cert-verify=true&fp=safari")
        assertEquals("plainpw", plain.password)
        assertEquals("alt.example", plain.sni)
        assertTrue(plain.allowInsecure)
        assertEquals("safari", plain.utlsFingerprint)

        val encoded = parseAnytls("anytls://p%3Aw%401@host.example:443?insecure=0")
        assertEquals("p:w@1", encoded.password)
        assertFalse(encoded.allowInsecure)
    }

    @Test
    fun rawUpdater_parsesClashYamlAnyTlsWithServernameRealityOptsAndGlobalFp() = kotlinx.coroutines.runBlocking {
        val yaml = """
            global-client-fingerprint: firefox
            proxies:
              - name: anytls-node
                type: anytls
                server: a.example.com
                port: 20450
                password: 001234
                servername: sni.example.com
                skip-cert-verify: true
                alpn:
                  - h2
                  - http/1.1
                reality-opts:
                  public-key: PubKeyExample
                  short-id: 01234567
        """.trimIndent()
        val parsed = checkNotNull(io.nekohasekai.sagernet.group.RawUpdater.parseRaw(yaml, strict = true))
        assertEquals(1, parsed.size)
        val bean = parsed.single() as AnyTLSBean
        assertEquals("001234", bean.password)
        assertEquals("sni.example.com", bean.sni)
        assertTrue(bean.allowInsecure)
        assertEquals("h2\nhttp/1.1", bean.alpn)
        assertEquals("PubKeyExample", bean.realityPubKey)
        assertEquals("01234567", bean.realityShortId)
        assertEquals("firefox", bean.utlsFingerprint)
    }
}
