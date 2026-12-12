package io.nekohasekai.sagernet.fmt.wireguard

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

internal val awgParameterNames = listOf(
    "jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
    "i1", "i2", "i3", "i4", "i5", "header_protection_key",
)

internal val awgLegacyNumericFields = listOf("jc", "jmin", "jmax", "s1", "s2", "h1", "h2", "h3", "h4")

internal fun String.awgKey(): String = when (val key = lowercase(Locale.ROOT).replace('-', '_')) {
    "headerprotectionkey" -> "header_protection_key"
    else -> key
}

private val binaryPacket = Regex("""<b\s+(0x)?([0-9A-Fa-f\s]+)>""")
private val headerRange = Regex("""[0-9]+(-[0-9]+)?""")
private val headerKey = Regex("[0-9a-fA-F]{64}")

internal fun normalizeAwgValue(key: String, raw: String): String {
    val value = raw.trim()
    if (!key.startsWith("i")) return value
    // Copying long I packets from other clients may wrap a hexadecimal byte.
    return binaryPacket.replace(value) { tag ->
        "<b " + tag.groupValues[1] + tag.groupValues[2].filterNot(Char::isWhitespace) + ">"
    }.replace(Regex(""">\s+<"""), "><")
}

internal fun validAwgValue(key: String, raw: String): Boolean {
    val value = normalizeAwgValue(key, raw)
    if (value.isEmpty()) return true
    return when {
        key == "header_protection_key" -> headerKey.matches(value)
        key.startsWith("h") -> {
            if (!headerRange.matches(value)) return false
            val lo = value.substringBefore('-').toUIntOrNull() ?: return false
            val hi = value.substringAfter('-').toUIntOrNull() ?: return false
            lo <= hi
        }
        key.startsWith("i") -> value.length <= 4096 && value.startsWith('<') &&
            value.endsWith('>') && value.none { it == '\r' || it == '\n' }
        else -> (value.toIntOrNull() ?: return false) in 0..(if (key == "jc") 128 else 65247)
    }
}

internal fun WireGuardBean.replaceAwgParameters(values: Map<String, String>) {
    for (key in awgParameterNames) {
        val value = normalizeAwgValue(key, values[key].orEmpty())
        if (value.isBlank()) awgParameters.remove(key) else awgParameters[key] = value
    }
    // Older backups keep numeric fields separately. Never revive a cleared header.
    jc = awgParameters["jc"]?.toIntOrNull() ?: 0
    jmin = awgParameters["jmin"]?.toIntOrNull() ?: 0
    jmax = awgParameters["jmax"]?.toIntOrNull() ?: 0
    s1 = awgParameters["s1"]?.toIntOrNull() ?: 0
    s2 = awgParameters["s2"]?.toIntOrNull() ?: 0
    h1 = awgParameters["h1"]?.toLongOrNull() ?: 0L
    h2 = awgParameters["h2"]?.toLongOrNull() ?: 0L
    h3 = awgParameters["h3"]?.toLongOrNull() ?: 0L
    h4 = awgParameters["h4"]?.toLongOrNull() ?: 0L
}

internal fun WireGuardBean.awgRuntimeParameters(): Map<String, String> = buildMap {
    val legacyValues = listOf(jc, jmin, jmax, s1, s2, h1, h2, h3, h4)
    for ((key, value) in awgLegacyNumericFields.zip(legacyValues)) {
        if (value != null && value.toLong() != 0L) put(key, value.toString())
    }
    for (key in awgParameterNames) awgParameters[key]?.let { put(key, it) }
}

internal fun WireGuardBean.buildAmneziaWGConfig(mappingPort: Int): String = JsonObject().apply {
    add("addresses", JsonArray().apply { localAddress.listByLineOrComma().forEach { add(it) } })
    add("dns", JsonArray().apply { tunnelDns.orEmpty().listByLineOrComma().forEach { add(it) } })
    addProperty("privateKey", privateKey)
    addProperty("publicKey", peerPublicKey)
    addProperty("presharedKey", peerPreSharedKey)
    addProperty("reserved", genReserved(reserved.orEmpty()))
    addProperty("mtu", mtu)
    addProperty("port", mappingPort)
    addProperty("listenPort", listenPort)
    addProperty("keepalive", persistentKeepaliveInterval)
    add("parameters", JsonObject().apply {
        awgRuntimeParameters().forEach { (name, value) -> addProperty(name, value) }
    })
}.toString()

private const val BASE64_ALPHABET =
    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

private class IniSection(val name: String) {
    private val entries = LinkedHashMap<String, MutableList<String>>()

    fun add(key: String, value: String) {
        entries.getOrPut(key.awgKey()) { mutableListOf() }.add(value)
    }

    fun appendPacket(key: String, fragment: String) {
        val parts = entries.getValue(key)
        val last = parts.last()
        if (!last.endsWith('>') || fragment.startsWith('<')) {
            require(last.length + fragment.length <= 8192) { "AmneziaWG: invalid $key" }
            parts[parts.lastIndex] = last + " " + fragment
        }
    }

    operator fun get(key: String): String? = getAll(key)?.lastOrNull()

    fun getAll(key: String): List<String>? = entries[key.lowercase(Locale.ROOT)]
}

private fun parseIniSections(conf: String): Map<String, List<IniSection>> {
    val sections = LinkedHashMap<String, MutableList<IniSection>>()
    var current: IniSection? = null
    var packetKey: String? = null
    conf.lineSequence().forEach { rawLine ->
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) return@forEach
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length > 2) {
            packetKey = null
            val sectionName = trimmed.substring(1, trimmed.length - 1).trim()
            current = IniSection(sectionName).also {
                sections.getOrPut(sectionName) { mutableListOf() }.add(it)
            }
            return@forEach
        }
        val eqIdx = trimmed.indexOf('=')
        if (eqIdx < 0) {
            packetKey?.let { current?.appendPacket(it, trimmed) }
            return@forEach
        }
        packetKey = null
        if (eqIdx > 0 && current != null) {
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isNotEmpty()) {
                current!!.add(key, value)
                if (current?.name == "Interface" && key.lowercase() in setOf("i1", "i2", "i3", "i4", "i5")) {
                    packetKey = key.lowercase()
                }
            }
        }
    }
    return sections
}

fun parseWireGuardConfig(conf: String): List<WireGuardBean> {
    val sections = parseIniSections(conf)
    val iface = sections["Interface"]?.firstOrNull() ?: error("Missing 'Interface' selection")
    val parameters = awgParameterNames.mapNotNull { name -> iface[name]?.let { name to it } }
    val isAwg = parameters.isNotEmpty()
    val localAddresses = iface.getAll("Address")
        ?.flatMap { value -> value.split(',') }
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
    if (localAddresses.isEmpty()) error("Empty address in 'Interface' selection")

    val baseBean = WireGuardBean().applyDefaultValues().apply {
        name = if (isAwg) "[AWG-Compat]" else ""
        localAddress = localAddresses.joinToString("\n")
        privateKey = iface["PrivateKey"]?.trim().orEmpty()
        iface["MTU"]?.trim()?.toIntOrNull()?.let { mtu = it }
        listenPort = iface["ListenPort"]?.trim()?.toIntOrNull() ?: 0
        amneziaWG = isAwg
        if (isAwg) tunnelDns = iface.getAll("DNS").orEmpty().joinToString(",")
        replaceAwgParameters(parameters.toMap())
    }

    val peers = sections["Peer"]
    if (peers.isNullOrEmpty()) error("Missing 'Peer' selections")

    val beans = peers.mapNotNull { peer ->
        val (serverAddress, serverPort) = parseEndpoint(peer["Endpoint"] ?: return@mapNotNull null)
            ?: return@mapNotNull null
        val publicKey = peer["PublicKey"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null

        baseBean.clone().apply {
            this.serverAddress = serverAddress
            this.serverPort = serverPort
            peerPublicKey = publicKey
            peerPreSharedKey = peer["PresharedKey"]?.trim().orEmpty()
            persistentKeepaliveInterval =
                peer["PersistentKeepalive"]?.trim()?.toIntOrNull() ?: 0
            reserved = peer["Reserved"]?.trim().orEmpty()
        }.applyDefaultValues()
    }
    if (beans.isEmpty()) error("Empty available peer list")
    return beans
}

private fun parseEndpoint(value: String): Pair<String, Int>? {
    val endpoint = value.trim()
    val address: String
    val portValue: String
    if (endpoint.startsWith('[')) {
        val closingBracket = endpoint.indexOf(']')
        if (closingBracket <= 1 || endpoint.getOrNull(closingBracket + 1) != ':') return null
        address = endpoint.substring(1, closingBracket).trim()
        portValue = endpoint.substring(closingBracket + 2).trim()
    } else {
        val separator = endpoint.lastIndexOf(':')
        if (separator <= 0) return null
        address = endpoint.substring(0, separator).trim()
        portValue = endpoint.substring(separator + 1).trim()
    }
    val port = portValue.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    return address.takeIf { it.isNotEmpty() }?.let { it to port }
}

fun parseWireGuardEndpoint(json: JsonObject): WireGuardBean? {
    val type = json.stringValue("type")?.lowercase()
    if (type !in setOf("wireguard", "amneziawg", "awg")) return null
    val peer = json.arrayValue("peers")
        ?.firstOrNull()
        ?.takeIf(JsonElement::isJsonObject)
        ?.asJsonObject
        ?: return null

    val localAddresses = json.listableStrings("address") ?: return null
    val privateKey = json.stringValue("private_key") ?: return null
    val serverAddress = peer.stringValue("address") ?: return null
    val serverPort = peer.intValue("port")?.takeIf { it in 1..65535 } ?: return null
    val publicKey = peer.stringValue("public_key") ?: return null

    return WireGuardBean().apply {
        name = json.stringValue("tag").orEmpty()
        localAddress = localAddresses.joinToString("\n")
        this.privateKey = privateKey
        mtu = json.intValue("mtu") ?: 0
        listenPort = json.intValue("listen_port") ?: 0
        this.serverAddress = serverAddress
        this.serverPort = serverPort
        peerPublicKey = publicKey
        peerPreSharedKey = peer.stringValue("pre_shared_key").orEmpty()
        persistentKeepaliveInterval = peer.intValue("persistent_keepalive_interval") ?: 0
        reserved = peer.reservedValue().orEmpty()
        amneziaWG = type != "wireguard"
        val parameters = mutableMapOf<String, String>()
        val nested = json.get("amnezia-wg-option") ?: json.get("amnezia_wg_option")
        for (source in listOf(peer, json, nested?.takeIf { it.isJsonObject }?.asJsonObject)) {
            source?.entrySet()?.forEach { (name, value) ->
                if (value.isJsonPrimitive) parameters[name.awgKey()] = value.asString
            }
        }
        replaceAwgParameters(parameters)
        if (isAwg) tunnelDns = json.listableStrings("dns").orEmpty().joinToString(",")
    }.applyDefaultValues()
}

fun parseWireGuardEndpoints(root: JsonObject): List<WireGuardBean> {
    return root.arrayValue("endpoints")
        ?.mapNotNull { endpoint ->
            endpoint.takeIf { it.isJsonObject }
                ?.asJsonObject
                ?.let(::parseWireGuardEndpoint)
        }
        .orEmpty()
}

private fun JsonObject.stringValue(name: String): String? {
    val value = get(name)?.takeUnless(JsonElement::isJsonNull) ?: return null
    if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return null
    return value.asString.trim().takeIf { it.isNotEmpty() }
}

private fun JsonObject.intValue(name: String): Int? {
    val value = get(name)?.takeUnless(JsonElement::isJsonNull) ?: return null
    if (!value.isJsonPrimitive) return null
    return value.asJsonPrimitive.asString.trim().toIntOrNull()
}

private fun JsonObject.arrayValue(name: String): JsonArray? {
    val value = get(name)?.takeUnless(JsonElement::isJsonNull) ?: return null
    return value.takeIf(JsonElement::isJsonArray)?.asJsonArray
}

private fun JsonObject.listableStrings(name: String): List<String>? {
    val value = get(name)?.takeUnless(JsonElement::isJsonNull) ?: return null
    val values = when {
        value.isJsonArray -> value.asJsonArray.toList()
        value.isJsonPrimitive && value.asJsonPrimitive.isString -> listOf(value)
        else -> return null
    }
    return values.mapNotNull { element ->
        element.takeIf(JsonElement::isJsonPrimitive)
            ?.asJsonPrimitive
            ?.takeIf { it.isString }
            ?.asString
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.takeIf { it.isNotEmpty() }
}

private fun JsonObject.reservedValue(): String? {
    val value = get("reserved")?.takeUnless(JsonElement::isJsonNull) ?: return null
    return when {
        value.isJsonPrimitive && value.asJsonPrimitive.isString -> value.asString.trim()
        value.isJsonArray -> value.asJsonArray.mapNotNull { element ->
            element.takeIf(JsonElement::isJsonPrimitive)?.asJsonPrimitive?.asString?.trim()
        }.joinToString(", ")
        else -> null
    }?.takeIf { it.isNotEmpty() }
}

fun genReserved(anyStr: String): String {
    val values = anyStr
        .trim()
        .removeSurrounding("[", "]")
        .split(Regex("[,\\s]+"))
        .filter { it.isNotEmpty() }
        .map { value -> value.toIntOrNull()?.takeIf { it in 0..255 } ?: return anyStr }
    if (values.size != 3) return anyStr
    val bits = (values[0] shl 16) or (values[1] shl 8) or values[2]
    return buildString(4) {
        append(BASE64_ALPHABET[(bits ushr 18) and 0x3F])
        append(BASE64_ALPHABET[(bits ushr 12) and 0x3F])
        append(BASE64_ALPHABET[(bits ushr 6) and 0x3F])
        append(BASE64_ALPHABET[bits and 0x3F])
    }
}

fun buildSingBoxEndpointWireGuardBean(bean: WireGuardBean): SingBoxOptions.Endpoint_WireGuardOptions {
    return SingBoxOptions.Endpoint_WireGuardOptions().apply {
        type = "wireguard"
        address = bean.localAddress.listByLineOrComma()
        private_key = bean.privateKey
        mtu = bean.mtu?.takeIf { it > 0 }
        listen_port = bean.listenPort?.takeIf { it > 0 }
        if (bean.isAwg) {
            jc = bean.jc?.takeIf { it > 0 }
            jmin = bean.jmin?.takeIf { it > 0 }
            jmax = bean.jmax?.takeIf { it > 0 }
            s1 = bean.s1?.takeIf { it > 0 }
            s2 = bean.s2?.takeIf { it > 0 }
            h1 = bean.h1?.takeIf { it > 0L }
            h2 = bean.h2?.takeIf { it > 0L }
            h3 = bean.h3?.takeIf { it > 0L }
            h4 = bean.h4?.takeIf { it > 0L }
        }
        peers = listOf(
            SingBoxOptions.Endpoint_WireGuardPeer().apply {
                address = bean.serverAddress?.takeIf { it.isNotBlank() }
                port = bean.serverPort?.takeIf { it > 0 }
                public_key = bean.peerPublicKey
                pre_shared_key = bean.peerPreSharedKey.takeIf { it.isNotBlank() }
                allowed_ips = listOf("0.0.0.0/0", "::/0")
                persistent_keepalive_interval = bean.persistentKeepaliveInterval?.takeIf { it > 0 }
                reserved = bean.reserved.takeIf { it.isNotBlank() }?.let(::genReserved)
            }
        )
    }
}

fun parseWireGuardLink(link: String): WireGuardBean? {
    val isAwg = link.startsWith("awg://", ignoreCase = true)
    if (!isAwg && !link.startsWith("wireguard://", ignoreCase = true)) return null

    val withoutScheme = link.substringAfter("://")
    if (!withoutScheme.contains("@") && !withoutScheme.contains("?")) {
        try {
            val decoded = String(android.util.Base64.decode(withoutScheme, android.util.Base64.DEFAULT or android.util.Base64.URL_SAFE))
            if (decoded.contains("[Interface]")) {
                val list = parseWireGuardConfig(decoded)
                if (list.isNotEmpty()) {
                    val bean = list.first()
                    bean.amneziaWG = isAwg || bean.amneziaWG
                    if (isAwg && !bean.name.startsWith("[AWG-Compat]")) {
                        bean.name = "[AWG-Compat] ${bean.name}".trim()
                    }
                    return bean
                }
            }
        } catch (_: Exception) {
        }
    }

    try {
        val raw = if (link.startsWith("awg://", ignoreCase = true)) {
            "https" + link.substring(3)
        } else {
            "https" + link.substring(9)
        }
        val uri = raw.toHttpUrlOrNull() ?: return null

        val serverAddress = uri.host
        val serverPort = uri.port
        val privateKey = uri.username.takeIf { it.isNotBlank() } ?: uri.queryParameter("private_key") ?: uri.queryParameter("privatekey") ?: ""
        val publicKey = uri.password?.takeIf { it.isNotBlank() } ?: uri.queryParameter("public_key") ?: uri.queryParameter("publickey") ?: uri.queryParameter("peer_public_key") ?: ""
        val address = uri.queryParameter("address") ?: uri.queryParameter("ip") ?: ""
        val psk = uri.queryParameter("preshared_key") ?: uri.queryParameter("presharedkey") ?: uri.queryParameter("psk") ?: ""
        val mtu = uri.queryParameter("mtu")?.toIntOrNull() ?: 1420
        val reserved = uri.queryParameter("reserved") ?: ""
        val tag = uri.fragment?.takeIf { it.isNotBlank() } ?: (if (isAwg) "AmneziaWG" else "WireGuard")

        val parameters = awgParameterNames.mapNotNull { name ->
            val key = uri.queryParameterNames.firstOrNull { it.awgKey() == name }
            key?.let { uri.queryParameter(it)?.trim() }?.takeIf { it.isNotEmpty() }?.let { name to it }
        }
        val hasAwgParams = isAwg || parameters.isNotEmpty()

        return WireGuardBean().apply {
            name = if (hasAwgParams && !tag.contains("AWG", ignoreCase = true) && !tag.contains("Amnezia", ignoreCase = true)) "[AWG-Compat] $tag" else tag
            this.serverAddress = serverAddress
            this.serverPort = serverPort
            this.localAddress = address.replace(",", "\n")
            this.privateKey = privateKey
            this.peerPublicKey = publicKey
            this.peerPreSharedKey = psk
            this.mtu = mtu
            this.reserved = reserved
            amneziaWG = hasAwgParams
            if (hasAwgParams) {
                tunnelDns = uri.queryParameter("dns").orEmpty()
                listenPort = uri.queryParameter("listen_port")?.toIntOrNull() ?: 0
                persistentKeepaliveInterval = uri.queryParameter("persistent_keepalive")?.toIntOrNull() ?: 0
                replaceAwgParameters(parameters.toMap())
            }
        }.applyDefaultValues()
    } catch (e: Exception) {
        return null
    }
}

fun WireGuardBean.toUri(): String {
    val scheme = if (isAwg) "awg" else "wireguard"
    val builder = StringBuilder("$scheme://")
    if (!privateKey.isNullOrBlank()) {
        builder.append(java.net.URLEncoder.encode(privateKey, "UTF-8"))
        builder.append("@")
    }
    val server = serverAddress.orEmpty()
    builder.append(if (server.contains(':')) "[$server]" else server)
    if (serverPort != null && serverPort > 0) {
        builder.append(":").append(serverPort)
    }
    builder.append("?")
    val params = mutableListOf<String>()
    if (!peerPublicKey.isNullOrBlank()) {
        params.add("public_key=${java.net.URLEncoder.encode(peerPublicKey, "UTF-8")}")
    }
    if (!localAddress.isNullOrBlank()) {
        params.add("address=${java.net.URLEncoder.encode(localAddress.replace("\n", ","), "UTF-8")}")
    }
    if (!peerPreSharedKey.isNullOrBlank()) {
        params.add("preshared_key=${java.net.URLEncoder.encode(peerPreSharedKey, "UTF-8")}")
    }
    if (mtu != null && mtu > 0) {
        params.add("mtu=$mtu")
    }
    if (!reserved.isNullOrBlank()) {
        params.add("reserved=${java.net.URLEncoder.encode(reserved, "UTF-8")}")
    }
    if (isAwg) {
        awgRuntimeParameters().forEach { (key, value) ->
            params.add("$key=${java.net.URLEncoder.encode(value, "UTF-8")}")
        }
        if (!tunnelDns.isNullOrBlank()) {
            params.add("dns=${java.net.URLEncoder.encode(tunnelDns, "UTF-8")}")
        }
        if (listenPort != null && listenPort > 0) params.add("listen_port=$listenPort")
        if (persistentKeepaliveInterval != null && persistentKeepaliveInterval > 0) {
            params.add("persistent_keepalive=$persistentKeepaliveInterval")
        }
    }
    builder.append(params.joinToString("&"))
    if (!name.isNullOrBlank()) {
        builder.append("#").append(java.net.URLEncoder.encode(name, "UTF-8"))
    }
    return builder.toString()
}
