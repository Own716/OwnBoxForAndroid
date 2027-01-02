package moe.matsuri.nb4a.utils

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeConfigRedactorTest {

    @Test
    fun redactsCredentialsServersTagsAndPathsWhileKeepingValidStructure() {
        val raw = """
            {
              "log": {"level": "info"},
              "inbounds": [
                {
                  "type": "tun",
                  "tag": "tun-in",
                  "address": ["172.19.0.1/30"],
                  "stack": "go"
                }
              ],
              "outbounds": [
                {
                  "type": "vless",
                  "tag": "我的机场-HK01",
                  "server": "hk1.secret-airport.com",
                  "server_port": 443,
                  "uuid": "11111111-2222-3333-4444-555555555555",
                  "flow": "xtls-rprx-vision",
                  "tls": {
                    "enabled": true,
                    "server_name": "hk1.secret-airport.com",
                    "alpn": ["h2"],
                    "utls": {"enabled": true, "fingerprint": "chrome"},
                    "reality": {
                      "enabled": true,
                      "public_key": "REALITY_PUBLIC_KEY_SAMPLE",
                      "short_id": "aabbccdd"
                    },
                    "ech": {
                      "enabled": true,
                      "config": ["-----BEGIN ECH CONFIGS-----", "AAAA", "-----END ECH CONFIGS-----"]
                    }
                  },
                  "transport": {
                    "type": "ws",
                    "path": "/private-token-path",
                    "headers": {
                      "Host": "cdn.secret-host.example",
                      "Authorization": "Bearer super-secret-jwt"
                    }
                  }
                },
                {
                  "type": "hysteria2",
                  "tag": "proxy-1",
                  "server": "203.0.113.77",
                  "server_port": 8443,
                  "password": "hy2-password-123",
                  "obfs": {"type": "salamander", "password": "obfs-password-456"},
                  "tls": {
                    "enabled": true,
                    "server_name": "hy.secret.example",
                    "certificate_public_key_sha256": ["deadbeef=="]
                  }
                },
                {
                  "type": "socks",
                  "tag": "plugin-1",
                  "server": "127.0.0.1",
                  "server_port": 10809,
                  "username": "localuser",
                  "password": "localpassword"
                },
                {
                  "type": "selector",
                  "tag": "proxy",
                  "outbounds": ["我的机场-HK01", "proxy-1"],
                  "default": "我的机场-HK01"
                },
                {
                  "type": "direct",
                  "tag": "bypass"
                }
              ],
              "endpoints": [
                {
                  "type": "wireguard",
                  "tag": "wg-1",
                  "private_key": "WG_PRIVATE_KEY_BASE64",
                  "peers": [
                    {
                      "address": "198.51.100.55",
                      "port": 51820,
                      "public_key": "WG_PEER_PUBKEY",
                      "pre_shared_key": "WG_PSK",
                      "reserved": [1, 2, 3]
                    }
                  ]
                }
              ],
              "dns": {
                "servers": [
                  {
                    "type": "https",
                    "tag": "dns-direct",
                    "server": "223.5.5.5",
                    "server_port": 443,
                    "path": "/dns-query"
                  },
                  {
                    "type": "https",
                    "tag": "dns-remote",
                    "server": "dns.nextdns.io",
                    "server_port": 443,
                    "path": "/abcdef123456",
                    "detour": "我的机场-HK01"
                  },
                  {
                    "type": "hosts",
                    "tag": "dns-hosts",
                    "predefined": {
                      "dns.alidns.com": ["223.5.5.5"],
                      "hk1.secret-airport.com": ["192.0.2.88"]
                    }
                  }
                ]
              },
              "route": {
                "final": "proxy",
                "rules": [
                  {"domain": ["hk1.secret-airport.com"], "outbound": "我的机场-HK01"},
                  {"domain_suffix": ["google.com"], "outbound": "proxy"}
                ],
                "rule_set": [
                  {
                    "type": "remote",
                    "tag": "geosite-cn",
                    "url": "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-cn.srs",
                    "initial_path": "/data/user/0/com.ownbox.app/cache/remote-rules/geosite-cn.srs",
                    "download_detour": "我的机场-HK01"
                  },
                  {
                    "type": "remote",
                    "tag": "private-rs",
                    "url": "https://user:pass@rules.private.example/secret/list.srs?token=xyz",
                    "path": "/data/data/com.ownbox.app/files/custom.srs"
                  }
                ]
              }
            }
        """.trimIndent()

        val result = RuntimeConfigRedactor.redact(raw)
        val json = result.json

        val secrets = listOf(
            "11111111-2222-3333-4444-555555555555",
            "REALITY_PUBLIC_KEY_SAMPLE",
            "aabbccdd",
            "private-token-path",
            "super-secret-jwt",
            "cdn.secret-host.example",
            "hy2-password-123",
            "obfs-password-456",
            "deadbeef==",
            "localuser",
            "localpassword",
            "WG_PRIVATE_KEY_BASE64",
            "WG_PEER_PUBKEY",
            "WG_PSK",
            "hk1.secret-airport.com",
            "hy.secret.example",
            "203.0.113.77",
            "198.51.100.55",
            "abcdef123456",
            "我的机场-HK01",
            "rules.private.example",
            "token=xyz",
            "user:pass@",
            "/data/user/0/com.ownbox.app/cache",
            "/data/data/com.ownbox.app/files",
        )
        for (secret in secrets) {
            assertFalse("Secret leaked: $secret", json.contains(secret))
        }

        // Output must remain valid JSON with preserved troubleshooting fields.
        val root = JsonParser.parseString(json).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds")
        val vless = outbounds.get(0).asJsonObject
        val mappedTag = vless.get("tag").asString
        val mappedServer = vless.get("server").asString
        assertEquals("server-01.redacted.invalid", mappedServer)
        assertEquals(mappedServer, vless.getAsJsonObject("tls").get("server_name").asString)
        assertEquals("xtls-rprx-vision", vless.get("flow").asString)
        assertEquals(443, vless.get("server_port").asInt)
        assertEquals("/[REDACTED_PATH]", vless.getAsJsonObject("transport").get("path").asString)

        // Loopback local hop stays intact.
        assertEquals("127.0.0.1", outbounds.get(2).asJsonObject.get("server").asString)

        // Consistent tag remapping across selector, DNS detour, route rule, and rule_set download_detour.
        val selector = outbounds.get(3).asJsonObject
        assertEquals(mappedTag, selector.get("default").asString)
        assertEquals(mappedTag, selector.getAsJsonArray("outbounds").get(0).asString)
        val route = root.getAsJsonObject("route")
        assertEquals(mappedTag, route.getAsJsonArray("rules").get(0).asJsonObject.get("outbound").asString)
        assertEquals(mappedServer, route.getAsJsonArray("rules").get(0).asJsonObject.getAsJsonArray("domain").get(0).asString)
        assertEquals("google.com", route.getAsJsonArray("rules").get(1).asJsonObject.getAsJsonArray("domain_suffix").get(0).asString)

        val ruleSets = route.getAsJsonArray("rule_set")
        val publicRs = ruleSets.get(0).asJsonObject
        assertEquals(
            "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-cn.srs",
            publicRs.get("url").asString,
        )
        assertEquals("<app_cache>/remote-rules/geosite-cn.srs", publicRs.get("initial_path").asString)
        assertEquals(mappedTag, publicRs.get("download_detour").asString)
        assertEquals("<app_files>/custom.srs", ruleSets.get(1).asJsonObject.get("path").asString)

        // Public DNS preserved; private DNS path scrubbed.
        val dnsServers = root.getAsJsonObject("dns").getAsJsonArray("servers")
        assertEquals("223.5.5.5", dnsServers.get(0).asJsonObject.get("server").asString)
        assertEquals("/dns-query", dnsServers.get(0).asJsonObject.get("path").asString)
        assertEquals("dns.nextdns.io", dnsServers.get(1).asJsonObject.get("server").asString)
        assertEquals("/[REDACTED_PATH]", dnsServers.get(1).asJsonObject.get("path").asString)
        assertEquals(mappedTag, dnsServers.get(1).asJsonObject.get("detour").asString)

        // Hosts bootstrap for public DNS preserved; custom server host remapped consistently.
        val predefined = dnsServers.get(2).asJsonObject.getAsJsonObject("predefined")
        assertTrue(predefined.has("dns.alidns.com"))
        assertTrue(predefined.has(mappedServer))

        assertTrue(result.stats.redactedCredentials >= 10)
        assertTrue(result.stats.redactedServers >= 5)
        assertEquals(5, result.stats.outboundCount)
        assertEquals(1, result.stats.endpointCount)
        assertEquals(3, result.stats.dnsServerCount)
        assertEquals(2, result.stats.routeRuleCount)
        assertEquals(2, result.stats.ruleSetCount)
    }

    @Test
    fun malformedJsonFallsBackToTextRedaction() {
        val raw = """{"password":"my-secret","uuid":"abc-123" broken"""
        val result = RuntimeConfigRedactor.redact(raw)
        assertFalse(result.json.contains("my-secret"))
        assertFalse(result.json.contains("abc-123"))
        assertTrue(result.stats.redactedCredentials > 0)
    }
}
