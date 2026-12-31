package io.nekohasekai.sagernet.fmt

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeJsonTest {
    @Test
    fun anyTlsKeepsTheProfilesOwnVerificationPolicyAndPort() {
        val bean = AnyTLSBean().apply {
            name = "Example"
            serverAddress = "node.example.org"
            serverPort = 8443
            password = "private-value"
            sni = "cdn.example.org"
            allowInsecure = false
            applyDefaultValues()
        }
        val node = ProxyEntity().apply { putBean(bean) }.nodeJson()
        val json = JsonParser.parseString(node.full).asJsonObject
        assertEquals("anytls", json["type"].asString)
        assertEquals(8443, json["server_port"].asInt)
        assertFalse(json.getAsJsonObject("tls")["insecure"].asBoolean)
        assertEquals("cdn.example.org", json.getAsJsonObject("tls")["server_name"].asString)
        assertFalse(node.masked.contains("private-value"))
    }

    @Test
    fun credentialsMaskedRecursivelyButCopyRemainsIntact() {
        val data = JsonParser.parseString("""{
            "type":"anytls","password":"p1","tls":{"client_key":"secret"},
            "peers":[{"pre_shared_key":"secret"}],"transport":{"headers":{"X-API":"secret"}},
            "uuid":"secret","server":"example.org","server_port":443
        }""").asJsonObject
        val json = formatNodeJson(data)
        assertFalse(json.masked.contains("secret"))
        assertFalse(json.masked.contains("p1"))
        assertTrue(json.masked.contains("example.org"))
        assertEquals(data, JsonParser.parseString(json.full))
        assertTrue(json.full.contains("secret"))
    }

    @Test
    fun excludesWholeConfigsAndCompositeProfiles() {
        for (type in listOf(ProxyEntity.TYPE_CHAIN, ProxyEntity.TYPE_BALANCER, ProxyEntity.TYPE_NEKO)) {
            assertFalse(ProxyEntity(type = type).canShowNodeJson())
        }
        val custom = ProxyEntity(type = ProxyEntity.TYPE_CONFIG, configBean = ConfigBean().apply { type = 0 })
        assertFalse(custom.canShowNodeJson())
        for (field in listOf("outbounds", "endpoints", "dns", "route", "inbounds")) {
            assertThrows(IllegalArgumentException::class.java) {
                formatNodeJson(JsonParser.parseString("""{"type":"test","$field":[]}""").asJsonObject)
            }
        }
    }

    @Test
    fun protocolBuilderPreservesTagAndNodeOverridesWithoutRuntimeFields() {
        val bean = SOCKSBean().apply {
            name = "Local demo"
            serverAddress = "test.example.org"
            serverPort = 1080
            password = "test-secret"
            username = "demo"
            customOutboundJson = """{"server_port":1088}"""
            applyDefaultValues()
        }
        val entity = ProxyEntity().apply { putBean(bean) }
        val json = entity.nodeJson()
        val full = JsonParser.parseString(json.full).asJsonObject
        assertEquals("Local demo", full["tag"].asString)
        assertEquals(1088, full["server_port"].asInt)
        assertFalse(full.has("domain_resolver"))
        assertFalse(json.masked.contains("test-secret"))
        assertEquals("test-secret", full["password"].asString)
    }
}
