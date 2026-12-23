package io.nekohasekai.sagernet.fmt.wireguard

import com.esotericsoftware.kryo.io.ByteBufferOutput
import io.nekohasekai.sagernet.fmt.KryoConverters
import moe.matsuri.nb4a.utils.JavaUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class WireGuardFmtTest {

    @Test
    fun buildEndpointMapsCompleteFieldsAndOmitsDeprecatedAllowedIps() {
        val endpoint = buildSingBoxEndpointWireGuardBean(completeBean("[0, 1, 2]"))

        assertEquals("wireguard", endpoint.type)
        assertEquals(listOf("10.0.0.2/32", "fd00::2/128"), endpoint.address)
        assertTrue(TEST_PRIVATE_KEY == endpoint.private_key)
        assertEquals(1380, endpoint.mtu)
        assertEquals(51821, endpoint.listen_port)

        assertEquals(1, endpoint.peers.size)
        val peer = endpoint.peers.single()
        assertEquals("198.51.100.10", peer.address)
        assertEquals(51820, peer.port)
        assertEquals(TEST_PUBLIC_KEY, peer.public_key)
        assertTrue(TEST_PRE_SHARED_KEY == peer.pre_shared_key)
        assertNull(peer.allowed_ips)
        assertEquals(25, peer.persistent_keepalive_interval)
        assertEquals("AAEC", peer.reserved)

        val peerJson = JavaUtil.gson.toJsonTree(endpoint).asJsonObject
            .getAsJsonArray("peers").single().asJsonObject
        assertFalse(peerJson.has("allowed_ips"))
    }

    @Test
    fun buildEndpointOmitsOptionalZeroAndBlankFieldsFromJson() {
        val bean = completeBean("").apply {
            serverAddress = ""
            serverPort = 0
            peerPreSharedKey = ""
            mtu = 0
            listenPort = 0
            persistentKeepaliveInterval = 0
        }

        val endpointJson = JavaUtil.gson.toJsonTree(buildSingBoxEndpointWireGuardBean(bean)).asJsonObject
        assertFalse(endpointJson.has("mtu"))
        assertFalse(endpointJson.has("listen_port"))

        val peerJson = endpointJson.getAsJsonArray("peers").single().asJsonObject
        assertFalse(peerJson.has("address"))
        assertFalse(peerJson.has("port"))
        assertFalse(peerJson.has("pre_shared_key"))
        assertFalse(peerJson.has("persistent_keepalive_interval"))
        assertFalse(peerJson.has("reserved"))
    }

    @Test
    fun genReservedConvertsThreeByteListFormsToBase64() {
        assertEquals("AAEC", genReserved("[0, 1, 2]"))
        assertEquals("AAEC", genReserved("0,\n1 2"))
    }

    @Test
    fun genReservedPreservesExistingBase64() {
        assertEquals("AAEC", genReserved("AAEC"))
    }

    @Test
    fun parseWireGuardConfigSplitsPeersAndMapsIpv4AndIpv6Endpoints() {
        val beans = parseWireGuardConfig(
            """
                [Interface]
                Address = 10.0.0.2/32, fd00::2/128
                PrivateKey = $TEST_PRIVATE_KEY
                MTU = 1380
                ListenPort = 51821

                [Peer]
                Endpoint = 198.51.100.10:51820
                PublicKey = $TEST_PUBLIC_KEY
                PresharedKey = $TEST_PRE_SHARED_KEY
                PersistentKeepalive = 25
                Reserved = 0, 1, 2

                [Peer]
                Endpoint = [2001:db8::10]:51822
                PublicKey = $TEST_SECOND_PUBLIC_KEY

                [Peer]
                Endpoint = invalid.example:51823
            """.trimIndent()
        )

        assertEquals(2, beans.size)
        val ipv4 = beans[0]
        assertEquals("10.0.0.2/32\nfd00::2/128", ipv4.localAddress)
        assertTrue(TEST_PRIVATE_KEY == ipv4.privateKey)
        assertEquals(1380, ipv4.mtu)
        assertEquals(51821, ipv4.listenPort)
        assertEquals("198.51.100.10", ipv4.serverAddress)
        assertEquals(51820, ipv4.serverPort)
        assertEquals(TEST_PUBLIC_KEY, ipv4.peerPublicKey)
        assertTrue(TEST_PRE_SHARED_KEY == ipv4.peerPreSharedKey)
        assertEquals(25, ipv4.persistentKeepaliveInterval)
        assertEquals("0, 1, 2", ipv4.reserved)

        val ipv6 = beans[1]
        assertEquals("2001:db8::10", ipv6.serverAddress)
        assertEquals(51822, ipv6.serverPort)
        assertEquals(TEST_SECOND_PUBLIC_KEY, ipv6.peerPublicKey)
        assertEquals(0, ipv6.persistentKeepaliveInterval)
    }

    @Test
    fun endpointJsonRoundTripPreservesWireGuardFields() {
        val endpoint = buildSingBoxEndpointWireGuardBean(completeBean("[0, 1, 2]")).apply {
            tag = "wireguard-round-trip"
        }
        val json = JavaUtil.gson.toJsonTree(endpoint).asJsonObject

        val bean = requireNotNull(parseWireGuardEndpoint(json))

        assertEquals("wireguard-round-trip", bean.name)
        assertEquals("10.0.0.2/32\nfd00::2/128", bean.localAddress)
        assertTrue(TEST_PRIVATE_KEY == bean.privateKey)
        assertEquals(1380, bean.mtu)
        assertEquals(51821, bean.listenPort)
        assertEquals("198.51.100.10", bean.serverAddress)
        assertEquals(51820, bean.serverPort)
        assertEquals(TEST_PUBLIC_KEY, bean.peerPublicKey)
        assertTrue(TEST_PRE_SHARED_KEY == bean.peerPreSharedKey)
        assertEquals(25, bean.persistentKeepaliveInterval)
        assertEquals("AAEC", bean.reserved)
    }

    @Test
    fun endpointJsonAcceptsStringNumbersAndRejectsMalformedPeers() {
        val json = JavaUtil.gson.fromJson(
            """
                {
                  "type": "wireguard",
                  "address": "10.0.0.2/32",
                  "private_key": "$TEST_PRIVATE_KEY",
                  "mtu": "1380",
                  "listen_port": "51821",
                  "peers": [{
                    "address": "198.51.100.10",
                    "port": "51820",
                    "public_key": "$TEST_PUBLIC_KEY",
                    "persistent_keepalive_interval": "25",
                    "reserved": [0, 1, 2]
                  }]
                }
            """.trimIndent(),
            com.google.gson.JsonObject::class.java
        )

        val bean = requireNotNull(parseWireGuardEndpoint(json))
        assertEquals(1380, bean.mtu)
        assertEquals(51821, bean.listenPort)
        assertEquals(51820, bean.serverPort)
        assertEquals(25, bean.persistentKeepaliveInterval)
        assertEquals("0, 1, 2", bean.reserved)

        assertNull(parseWireGuardEndpoint(json.deepCopy().apply { remove("peers") }))
        assertNull(parseWireGuardEndpoint(json.deepCopy().apply { addProperty("peers", "wrong") }))
        assertNull(parseWireGuardEndpoint(json.deepCopy().apply {
            getAsJsonArray("peers").set(0, com.google.gson.JsonPrimitive("wrong"))
        }))
        assertNull(parseWireGuardEndpoint(json.deepCopy().apply {
            getAsJsonArray("peers")[0].asJsonObject.remove("public_key")
        }))

        val root = com.google.gson.JsonObject().apply {
            add("endpoints", com.google.gson.JsonArray().apply {
                add(json)
                add(com.google.gson.JsonPrimitive("wrong"))
                add(json.deepCopy().apply { remove("peers") })
            })
        }
        val endpoints = parseWireGuardEndpoints(root)
        assertEquals(1, endpoints.size)
        assertEquals(TEST_PUBLIC_KEY, endpoints.single().peerPublicKey)
    }

    @Test
    fun wireGuardBeanDeserializesVersionTwoWithNewFieldsDefaulted() {
        val bean = KryoConverters.deserialize(WireGuardBean(), versionTwoFixture())

        assertEquals("198.51.100.10", bean.serverAddress)
        assertEquals(51820, bean.serverPort)
        assertEquals("10.0.0.2/32", bean.localAddress)
        assertTrue(TEST_PRIVATE_KEY == bean.privateKey)
        assertEquals(TEST_PUBLIC_KEY, bean.peerPublicKey)
        assertTrue(TEST_PRE_SHARED_KEY == bean.peerPreSharedKey)
        assertEquals(1380, bean.mtu)
        assertEquals("AAEC", bean.reserved)
        assertEquals(0, bean.listenPort)
        assertEquals(0, bean.persistentKeepaliveInterval)

        val resaved = KryoConverters.deserialize(
            WireGuardBean(),
            KryoConverters.serialize(bean.apply {
                listenPort = 51821
                persistentKeepaliveInterval = 25
            })
        )
        assertEquals("10.0.0.2/32", resaved.localAddress)
        assertTrue(TEST_PRIVATE_KEY == resaved.privateKey)
        assertEquals(TEST_PUBLIC_KEY, resaved.peerPublicKey)
        assertTrue(TEST_PRE_SHARED_KEY == resaved.peerPreSharedKey)
        assertEquals(1380, resaved.mtu)
        assertEquals("AAEC", resaved.reserved)
        assertEquals(51821, resaved.listenPort)
        assertEquals(25, resaved.persistentKeepaliveInterval)
    }

    @Test
    fun buildEndpointMapsAwgFieldsWhenConfigured() {
        val bean = completeBean("").apply {
            jc = 4
            jmin = 40
            jmax = 70
            s1 = 15
            s2 = 39
            h1 = 1000000001L
            h2 = 1000000002L
            h3 = 1000000003L
            h4 = 1000000004L
        }
        val endpoint = buildSingBoxEndpointWireGuardBean(bean)
        assertEquals(Integer.valueOf(4), endpoint.jc)
        assertEquals(Integer.valueOf(40), endpoint.jmin)
        assertEquals(Integer.valueOf(70), endpoint.jmax)
        assertEquals(Integer.valueOf(15), endpoint.s1)
        assertEquals(Integer.valueOf(39), endpoint.s2)
        assertEquals(java.lang.Long.valueOf(1000000001L), endpoint.h1)
        assertEquals(java.lang.Long.valueOf(1000000002L), endpoint.h2)
        assertEquals(java.lang.Long.valueOf(1000000003L), endpoint.h3)
        assertEquals(java.lang.Long.valueOf(1000000004L), endpoint.h4)
        assertTrue(bean.isAwg)
    }

    @Test
    fun dualStackAwgWithStandardHeadersRetainsExplicitZeroesAndDns() {
        val bean = parseWireGuardConfig(
            """
            [Interface]
            PrivateKey = $TEST_PRIVATE_KEY
            Address = 172.16.0.2/32, 2001:db8::2/128
            DNS = 1.1.1.1, 1.0.0.1, 2606:4700:4700::1111, 2606:4700:4700::1001
            MTU = 1280
            Jc = 6
            Jmin = 40
            Jmax = 70
            S1 = 0
            S2 = 0
            S3 = 0
            S4 = 0
            H1 = 1
            H2 = 2
            H3 = 3
            H4 = 4
            [Peer]
            PublicKey = $TEST_PUBLIC_KEY
            Endpoint = example.org:2408
            AllowedIPs = 0.0.0.0/0, ::/0
            PersistentKeepalive = 5
            """.trimIndent()
        ).single()
        assertTrue(bean.isAwg)
        val config = JavaUtil.gson.fromJson(bean.buildAmneziaWGConfig(12345), com.google.gson.JsonObject::class.java)
        assertEquals(2, config.getAsJsonArray("addresses").size())
        assertEquals(4, config.getAsJsonArray("dns").size())
        assertEquals(5, config["keepalive"].asInt)
        assertEquals(1280, config["mtu"].asInt)
        val params = config.getAsJsonObject("parameters")
        for (i in 1..4) {
            assertEquals("0", params["s$i"].asString)
            assertEquals(i.toString(), params["h$i"].asString)
        }
        assertEquals(6, params["jc"].asInt)
    }

    @Test
    fun parseWireGuardConfigParsesAwgFields() {
        val conf = """
            [Interface]
            Address = 10.0.0.2/32
            PrivateKey = $TEST_PRIVATE_KEY
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 15
            S2 = 39
            H1 = 1000000001
            H2 = 1000000002
            H3 = 1000000003
            H4 = 1000000004

            [Peer]
            Endpoint = 198.51.100.10:51820
            PublicKey = $TEST_PUBLIC_KEY
        """.trimIndent()
        val beans = parseWireGuardConfig(conf)
        assertEquals(1, beans.size)
        val bean = beans[0]
        assertTrue(bean.isAwg)
        assertEquals(Integer.valueOf(4), bean.jc)
        assertEquals(Integer.valueOf(40), bean.jmin)
        assertEquals(Integer.valueOf(70), bean.jmax)
        assertEquals(Integer.valueOf(15), bean.s1)
        assertEquals(Integer.valueOf(39), bean.s2)
        assertEquals(java.lang.Long.valueOf(1000000001L), bean.h1)
        assertEquals(java.lang.Long.valueOf(1000000002L), bean.h2)
        assertEquals(java.lang.Long.valueOf(1000000003L), bean.h3)
        assertEquals(java.lang.Long.valueOf(1000000004L), bean.h4)
    }

    @Test
    fun wireGuardBeanRoundTripPreservesAwgFields() {
        val bean = completeBean("").apply {
            jc = 4
            jmin = 40
            jmax = 70
            s1 = 15
            s2 = 39
            h1 = 1000000001L
            h2 = 1000000002L
            h3 = 1000000003L
            h4 = 1000000004L
        }
        val bytes = KryoConverters.serialize(bean)
        val deserialized = KryoConverters.deserialize(WireGuardBean(), bytes)
        assertTrue(deserialized.isAwg)
        assertEquals(Integer.valueOf(4), deserialized.jc)
        assertEquals(Integer.valueOf(40), deserialized.jmin)
        assertEquals(Integer.valueOf(70), deserialized.jmax)
        assertEquals(Integer.valueOf(15), deserialized.s1)
        assertEquals(Integer.valueOf(39), deserialized.s2)
        assertEquals(java.lang.Long.valueOf(1000000001L), deserialized.h1)
        assertEquals(java.lang.Long.valueOf(1000000002L), deserialized.h2)
        assertEquals(java.lang.Long.valueOf(1000000003L), deserialized.h3)
        assertEquals(java.lang.Long.valueOf(1000000004L), deserialized.h4)
    }

    @Test
    fun toUriExportsAwgSchemeWhenAwg() {
        val bean = completeBean("").apply {
            name = "Test AWG"
            jc = 4
            jmin = 40
            jmax = 70
            s1 = 15
            s2 = 39
            h1 = 1000000001L
            h2 = 1000000002L
            h3 = 1000000003L
            h4 = 1000000004L
        }
        val uri = bean.toUri()
        assertTrue(uri.startsWith("awg://"))
        assertTrue(uri.contains("jc=4"))
        assertTrue(uri.contains("jmin=40"))
        assertTrue(uri.contains("jmax=70"))
        assertTrue(uri.contains("s1=15"))
        assertTrue(uri.contains("s2=39"))
        assertTrue(uri.contains("h1=1000000001"))
        assertTrue(uri.contains("h2=1000000002"))
        assertTrue(uri.contains("h3=1000000003"))
        assertTrue(uri.contains("h4=1000000004"))

        val parsed = parseWireGuardLink(uri)
        requireNotNull(parsed)
        assertTrue(parsed.isAwg)
        assertEquals(Integer.valueOf(4), parsed.jc)
        assertEquals(Integer.valueOf(40), parsed.jmin)
        assertEquals(Integer.valueOf(70), parsed.jmax)
        assertEquals(Integer.valueOf(15), parsed.s1)
        assertEquals(Integer.valueOf(39), parsed.s2)
        assertEquals(java.lang.Long.valueOf(1000000001L), parsed.h1)
        assertEquals(java.lang.Long.valueOf(1000000002L), parsed.h2)
        assertEquals(java.lang.Long.valueOf(1000000003L), parsed.h3)
        assertEquals(java.lang.Long.valueOf(1000000004L), parsed.h4)
    }

    @Test
    fun amneziaWgRangesAndDnsSurviveImportBackupAndExport() {
        val imported = parseWireGuardConfig(
            """
            [Interface]
            Address = 10.0.0.2/32
            PrivateKey = $TEST_PRIVATE_KEY
            DNS = 10.0.0.1
            h1 = 710001-710019
            S4 = 12
            I1 = <b 0x1122><r 12>
            [Peer]
            PublicKey = $TEST_PUBLIC_KEY
            Endpoint = [2001:db8::1]:51820
            PersistentKeepalive = 25
            """.trimIndent()
        ).single()
        val restored = imported.clone()
        val fromLink = requireNotNull(parseWireGuardLink(restored.toUri()))

        assertTrue(fromLink.isAwg)
        assertEquals("2001:db8::1", fromLink.serverAddress)
        assertEquals("10.0.0.1", fromLink.tunnelDns)
        assertEquals(25, fromLink.persistentKeepaliveInterval)
        assertEquals("710001-710019", fromLink.awgParameters["h1"])
        assertEquals("12", fromLink.awgParameters["s4"])
        assertEquals("<b 0x1122><r 12>", fromLink.awgParameters["i1"])
    }

    @Test
    fun longPacketsAndHeaderProtectionSurviveEditingAndSharing() {
        val key = "ab".repeat(32)
        val raw = """
            [Interface]
            Address = 10.0.0.2/32
            PrivateKey = $TEST_PRIVATE_KEY
            S1 = 12
            S2 = 13
            S3 = 14
            S4 = 15
            H1 = 4294967290-4294967295
            H2 = 2
            I1 = <b
              0x494e56
              495445>
              <r 16>
            I2 = <b 0x534950>
            I3 = <t>
            I4 = <rd 2>
            I5 = <rc 6>
            HeaderProtectionKey = $key
            [Peer]
            PublicKey = $TEST_PUBLIC_KEY
            Endpoint = example.org:443
        """.trimIndent()
        val bean = parseWireGuardConfig(raw).single()
        val before = bean.awgRuntimeParameters()
        assertEquals("<b 0x494e56495445><r 16>", before["i1"])
        assertEquals(key, before["header_protection_key"])
        bean.replaceAwgParameters(before + ("h2" to "200-230"))
        val restored = requireNotNull(parseWireGuardLink(bean.clone().toUri()))
        assertEquals(before + ("h2" to "200-230"), restored.awgRuntimeParameters())
        val params = JavaUtil.gson.fromJson(restored.buildAmneziaWGConfig(12345),
            com.google.gson.JsonObject::class.java).getAsJsonObject("parameters")
        assertEquals("4294967290-4294967295", params["h1"].asString)
        assertEquals("200-230", params["h2"].asString)
        assertEquals("14", params["s3"].asString)
        assertEquals("<rc 6>", params["i5"].asString)
        assertEquals(key, params["header_protection_key"].asString)
    }

    @Test
    fun editingDoesNotTurnPlainWireGuardIntoAwgOrRestoreClearedValues() {
        val bean = completeBean("")
        bean.replaceAwgParameters(awgParameterNames.associateWith { "" })
        assertFalse(bean.isAwg)
        bean.h1 = 33L
        assertEquals("33", bean.awgRuntimeParameters()["h1"])
        bean.replaceAwgParameters(mapOf("h1" to "", "s4" to "0"))
        assertEquals(mapOf("s4" to "0"), bean.awgRuntimeParameters())
        assertTrue(validAwgValue("h3", "4294967294-4294967295"))
        assertFalse(validAwgValue("h3", "4294967296"))
        assertFalse(validAwgValue("h2", "40-30"))
        assertFalse(validAwgValue("header_protection_key", "bad"))
        assertFalse(validAwgValue("i2", "<b 0x11>\nkey=secret"))
    }

    @Test
    fun jsonAndLinkNormalizeCaseAndAlternateKeySpellings() {
        val endpoint = buildSingBoxEndpointWireGuardBean(completeBean(""))
        val json = JavaUtil.gson.toJsonTree(endpoint.asMap()).asJsonObject
        json.addProperty("type", "awg")
        json.addProperty("H1", "50-60")
        json.addProperty("S3", 12)
        json.addProperty("I2", "<b 0x1122>")
        json.addProperty("header-protection-key", "ab".repeat(32))
        val bean = requireNotNull(parseWireGuardEndpoint(json))
        assertTrue(bean.isAwg)
        assertEquals("<b 0x1122>", bean.awgParameters["i2"])
        assertEquals("50-60", bean.awgParameters["h1"])
        assertEquals("12", bean.awgParameters["s3"])
        assertEquals("ab".repeat(32), bean.awgParameters["header_protection_key"])
        val link = bean.toUri().replace("header_protection_key=", "HeaderProtectionKey=").replace("h1=", "H1=")
        assertEquals(bean.awgParameters, requireNotNull(parseWireGuardLink(link)).awgParameters)
    }

    @Test
    fun clashOptionsOverridePeerAndKeepExplicitZero() = kotlinx.coroutines.runBlocking {
        val text = """
            proxies:
              - name: test
                type: wireguard
                server: example.org
                port: 443
                ip: 10.0.0.2
                private-key: "$TEST_PRIVATE_KEY"
                public-key: "$TEST_PUBLIC_KEY"
                H1: 55
                amnezia-wg-option:
                  H1: "100-110"
                  S4: 0
                  I2: "<b 0x534950>"
                  HeaderProtectionKey: "${"ac".repeat(32)}"
        """.trimIndent()
        val bean = io.nekohasekai.sagernet.group.RawUpdater.parseRaw(text)!!.single() as WireGuardBean
        assertTrue(bean.isAwg)
        assertEquals("100-110", bean.awgParameters["h1"])
        assertEquals("0", bean.awgParameters["s4"])
        assertEquals("<b 0x534950>", bean.awgParameters["i2"])
        assertEquals("ac".repeat(32), bean.awgParameters["header_protection_key"])
    }

    private fun completeBean(reservedValue: String) = WireGuardBean().apply {
        serverAddress = "198.51.100.10"
        serverPort = 51820
        localAddress = "10.0.0.2/32, fd00::2/128"
        privateKey = TEST_PRIVATE_KEY
        peerPublicKey = TEST_PUBLIC_KEY
        peerPreSharedKey = TEST_PRE_SHARED_KEY
        mtu = 1380
        reserved = reservedValue
        listenPort = 51821
        persistentKeepaliveInterval = 25
    }

    private fun versionTwoFixture(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val output = ByteBufferOutput(bytes)

        // WireGuardBean v2 payload. This deliberately does not call the current serializer.
        output.writeInt(2)
        output.writeString("198.51.100.10")
        output.writeInt(51820)
        output.writeString("10.0.0.2/32")
        output.writeString(TEST_PRIVATE_KEY)
        output.writeString(TEST_PUBLIC_KEY)
        output.writeString(TEST_PRE_SHARED_KEY)
        output.writeInt(1380)
        output.writeString("AAEC")

        // AbstractBean extra payload.
        output.writeInt(1)
        output.writeString("legacy-wireguard-test")
        output.writeString("")
        output.writeString("")
        output.flush()
        output.close()
        return bytes.toByteArray()
    }

    private companion object {
        // Deliberately invalid-for-production, deterministic fixture material.
        const val TEST_PRIVATE_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        const val TEST_PUBLIC_KEY = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        const val TEST_SECOND_PUBLIC_KEY = "DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD="
        const val TEST_PRE_SHARED_KEY = "CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC="
    }
}
