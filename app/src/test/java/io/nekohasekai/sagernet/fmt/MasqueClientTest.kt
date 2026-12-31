package io.nekohasekai.sagernet.fmt

import io.nekohasekai.sagernet.group.RawUpdater
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import kotlinx.coroutines.runBlocking
import moe.matsuri.nb4a.SingBoxOptions.MyOptions
import moe.matsuri.nb4a.SingBoxOptions.Outbound
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.utils.JavaUtil.gson
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MasqueClientTest {
    private val client = """{"type":"masque-client","tag":"WARP","server":"example.org","server_port":443,
        "tls":{"enabled":true,"server_name":"t.example.org","client_certificate":["a","b"]},
        "version":3,"headers":{"Host":"test.example.org"},"path":"/custom/","on_demand":false}"""

    @Test
    fun mixedImportPreservesOrderAndRoundTripsEndpoint() = runBlocking {
        val wireguard = """{"type":"wireguard","tag":"wg","address":["10.8.0.2/32"],"private_key":"test",
            "peers":[{"address":"wg.example.org","port":1234,"public_key":"peer"}]}"""
        val parsed = RawUpdater.parseRaw("""{"endpoints":[$client,$wireguard]}""")!!
        assertEquals(2, parsed.size)
        assertTrue(parsed[1] is WireGuardBean)
        val bean = (parsed.first() as ConfigBean).clone()
        assertEquals("MASQUE", bean.displayType())
        assertEquals("WARP", bean.displayName())
        assertEquals("example.org", bean.serverAddress)
        assertEquals(443, bean.serverPort.toInt())
        assertEquals(1, bean.type.toInt())
        val node = bean.singleNodeOption(false)
        node._hack_config_map["tag"] = "group-member"
        val options = MyOptions().apply {
            outbounds = mutableListOf(node, Outbound().apply { type = "direct"; tag = TAG_DIRECT })
        }
        val config = gson.toJsonTree(finalizeRootConfig(options)).asJsonObject
        val ep = config.getAsJsonArray("endpoints").single().asJsonObject
        assertEquals("group-member", ep["tag"].asString)
        assertEquals("masque-client", ep["type"].asString)
        assertEquals("direct", config.getAsJsonArray("outbounds").single().asJsonObject["type"].asString)
        assertEquals("b", ep["tls"].asJsonObject["client_certificate"].asJsonArray[1].asString)
        assertEquals("test.example.org", ep["headers"].asJsonObject["Host"].asString)
        assertEquals("/custom/", ep["path"].asString)
        assertFalse(ep["on_demand"].asBoolean)
        assertEquals(true, bean.singleNodeOption(true).asMap()["on_demand"])
        assertFalse(JSONObject(bean.config).getBoolean("on_demand"))
    }

    @Test
    fun cloudflareConnectIpRetainsCredentialsAndTransportOptions() = runBlocking {
        val converted = """{"type":"masque-client","server":"example.org","server_port":443,
            "protocol":"cf-connect-ip","path":"/","version":3,"http2_connect_mode":"plain",
            "disable_version_fallback":false,"disable_capsule_context_id":true,
            "headers":{"Host":"cloudflareaccess.com:443","cf-connect-proto":"cf-connect-ip","User-Agent":""},
            "tls":{"enabled":true,"engine":"go","server_name":"example.org",
                "client_certificate":["cert"],"client_key":["key"],"certificate_public_key_sha256":["pin"]},
            "address":["10.1.0.2/32","fd00::2/128"],"mtu":1280}"""
        val bean = RawUpdater.parseRaw("""{"endpoints":[$converted]}""")!!.single() as ConfigBean
        val result = gson.toJsonTree(bean.clone().singleNodeOption(false).asMap()).asJsonObject
        assertTrue(result.remove("on_demand").asBoolean)
        assertEquals(gson.fromJson(converted, com.google.gson.JsonObject::class.java), result)
    }

    @Test
    fun subscriptionAndStandaloneClient() = runBlocking {
        val standalone = RawUpdater.parseRaw(client)!!.single() as ConfigBean
        val subscription = RawUpdater.parseRaw("""{"endpoints":[$client]}""", strict = true)!!.single() as ConfigBean
        assertEquals(standalone.config, subscription.config)
        assertNull(parseMasqueClient(JSONObject(client).put("server_port", 0)))
        assertNull(parseMasqueClient(JSONObject(client).put("type", "masque-server")))
        assertNull(parseMasqueClient(JSONObject(client).apply { remove("server") }))
    }
}
