package io.nekohasekai.sagernet.fmt.hysteria

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.fmt.LOCALHOST
import io.nekohasekai.sagernet.ktx.*
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File
import java.util.Base64

internal fun parseBoolFlag(value: String?): Boolean {
    return when (value?.trim()?.lowercase()) {
        "1", "true", "yes" -> true
        else -> false
    }
}

private fun HttpUrl.queryParamIgnoreCase(vararg names: String): String? {
    for (name in names) {
        queryParameter(name)?.let { return it }
    }
    for (i in 0 until querySize) {
        val paramName = queryParameterName(i)
        if (names.any { it.equals(paramName, ignoreCase = true) }) {
            return queryParameterValue(i)
        }
    }
    return null
}

/**
 * Normalizes user- or subscription-supplied SHA-256 certificate pin values into
 * standard Base64-encoded 32-byte digests accepted by sing-box `certificate_sha256`.
 * Invalid values (e.g. uTLS browser names like "chrome") are ignored.
 */
fun normalizeHysteriaPinSha256(raw: String?): List<String> {
    if (raw.isNullOrBlank()) return emptyList()
    return raw.split('\n', ',')
        .mapNotNull { normalizeSinglePinSha256(it) }
        .distinct()
}

private fun normalizeSinglePinSha256(token: String): String? {
    var s = token.trim()
    if (s.isEmpty()) return null
    if (s.startsWith("sha256/", ignoreCase = true) || s.startsWith("sha256:", ignoreCase = true)) {
        s = s.substring(7).trim()
    }
    val hexCandidate = s.replace(":", "").replace("-", "").replace(Regex("\\s+"), "")
    if (hexCandidate.length == 64 && hexCandidate.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        val bytes = ByteArray(32) { idx ->
            hexCandidate.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
        return Base64.getEncoder().encodeToString(bytes)
    }
    var b64Candidate = s.replace(Regex("\\s+"), "").replace('-', '+').replace('_', '/')
    when (b64Candidate.length % 4) {
        1 -> return null
        2 -> b64Candidate += "=="
        3 -> b64Candidate += "="
    }
    val decoded = runCatching { Base64.getDecoder().decode(b64Candidate) }.getOrNull() ?: return null
    if (decoded.size != 32) return null
    return Base64.getEncoder().encodeToString(decoded)
}


// hysteria://host:port?auth=123456&peer=sni.domain&insecure=1|0&upmbps=100&downmbps=100&alpn=hysteria&obfs=xplus&obfsParam=123456#remarks
fun parseHysteria1(url: String): HysteriaBean {
    val link = url.replace("hysteria://", "https://").toHttpUrlOrNull() ?: error(
        "invalid hysteria link $url"
    )
    return HysteriaBean().apply {
        protocolVersion = 1
        serverAddress = link.host
        serverPorts = link.port.toString()
        name = link.fragment

        link.queryParameter("mport")?.also {
            serverPorts = it
        }
        link.queryParameter("peer")?.also {
            sni = it
        }
        link.queryParameter("auth")?.takeIf { it.isNotBlank() }?.also {
            authPayloadType = HysteriaBean.TYPE_STRING
            authPayload = it
        }
        link.queryParamIgnoreCase("insecure", "allowInsecure", "allow_insecure", "skip-cert-verify", "skip_cert_verify")?.also {
            allowInsecure = parseBoolFlag(it)
        }
        link.queryParameter("upmbps")?.also {
            uploadMbps = it.toIntOrNull() ?: uploadMbps
        }
        link.queryParameter("downmbps")?.also {
            downloadMbps = it.toIntOrNull() ?: downloadMbps
        }
        link.queryParameter("alpn")?.also {
            if (it != "none") alpn = it
        }
        link.queryParameter("obfsParam")?.also {
            obfuscation = it
        }
        link.queryParameter("protocol")?.also {
            when (it) {
                "faketcp" -> {
                    protocol = HysteriaBean.PROTOCOL_FAKETCP
                }

                "wechat-video" -> {
                    protocol = HysteriaBean.PROTOCOL_WECHAT_VIDEO
                }
            }
        }
    }
}

// hysteria2://[auth@]hostname[:port]/?[key=value]&[key=value]...
internal fun requireHy2CertificatePins(raw: String) {
    if (raw.isBlank()) return
    require(raw.split(',', '\n').all { normalizeSinglePinSha256(it) != null }) {
        "Invalid Hysteria2 certificate pin"
    }
}

fun parseHysteria2(url: String): HysteriaBean = parseHysteria2(url, false)

internal fun parseHysteria2(url: String, strict: Boolean): HysteriaBean {
    val link = url
        .replace("hysteria2://", "https://")
        .replace("hy2://", "https://")
        .toHttpUrlOrNull() ?: error("invalid hysteria link")
    return HysteriaBean().apply {
        protocolVersion = 2
        serverAddress = link.host
        serverPorts = link.port.toString()
        authPayload = if (link.password.isNotBlank()) {
            link.username + ":" + link.password
        } else {
            link.username
        }
        name = link.fragment

        link.queryParameter("mport")?.also {
            serverPorts = it
        }
        link.queryParamIgnoreCase("sni", "peer")?.takeIf { it.isNotBlank() }?.also {
            sni = it
        }
        link.queryParamIgnoreCase("insecure", "allowInsecure", "allow_insecure", "skip-cert-verify", "skip_cert_verify")?.also {
            allowInsecure = parseBoolFlag(it)
        }
        link.queryParamIgnoreCase("alpn")?.takeIf { it.isNotBlank() && !it.equals("none", ignoreCase = true) }?.also {
            alpn = it
        }
//        link.queryParameter("upmbps")?.also {
//            uploadMbps = it.toIntOrNull() ?: uploadMbps
//        }
//        link.queryParameter("downmbps")?.also {
//            downloadMbps = it.toIntOrNull() ?: downloadMbps
//        }
        link.queryParameter("obfs")?.takeIf { it.isNotBlank() }?.also {
            obfsType = it
        }
        link.queryParameter("obfs-password")?.also {
            obfuscation = it
        }
        // "fingerprint" can denote a browser type. Explicit certificate
        // fields, however, must never be silently dropped in a subscription.
        if (strict) {
            for (i in 0 until link.querySize) {
                when (link.queryParameterName(i).lowercase()) {
                    "pinsha256", "pin_sha256", "pin-sha256", "certificate_sha256" ->
                        requireHy2CertificatePins(link.queryParameterValue(i).orEmpty())
                }
            }
        }
        link.queryParamIgnoreCase("pinSHA256", "pin_sha256", "pin-sha256", "certificate_sha256", "fingerprint")?.trim()?.takeIf {
            normalizeHysteriaPinSha256(it).isNotEmpty()
        }?.also {
            pinSha256 = it
        }
        link.queryParamIgnoreCase("ca", "cert")?.takeIf { it.contains("BEGIN CERTIFICATE") }?.also {
            caText = it
        }
    }
}

fun HysteriaBean.toUri(): String {
    var un = ""
    var pw = ""
    val auth = authPayload.orEmpty()
    if (protocolVersion == 2) {
        if (auth.contains(":")) {
            un = auth.substringBefore(":")
            pw = auth.substringAfter(":")
        } else {
            un = auth
        }
    }
    //
    val builder = linkBuilder()
        .host(serverAddress)
        .port(getFirstPort(serverPorts))
        .username(un)
        .password(pw)
    if (isMultiPort(displayAddress())) {
        builder.addQueryParameter("mport", serverPorts)
    }
    if (!name.isNullOrBlank()) {
        builder.encodedFragment(name.urlSafe())
    }
    if (allowInsecure == true) {
        builder.addQueryParameter("insecure", "1")
    }
    if (protocolVersion == 1) {
        if (!sni.isNullOrBlank()) {
            builder.addQueryParameter("peer", sni)
        }
        if (auth.isNotBlank()) {
            builder.addQueryParameter("auth", auth)
        }
        builder.addQueryParameter("upmbps", "$uploadMbps")
        builder.addQueryParameter("downmbps", "$downloadMbps")
        if (!alpn.isNullOrBlank()) {
            builder.addQueryParameter("alpn", alpn)
        }
        if (!obfuscation.isNullOrBlank()) {
            builder.addQueryParameter("obfs", "xplus")
            builder.addQueryParameter("obfsParam", obfuscation)
        }
        when (protocol) {
            HysteriaBean.PROTOCOL_FAKETCP -> {
                builder.addQueryParameter("protocol", "faketcp")
            }

            HysteriaBean.PROTOCOL_WECHAT_VIDEO -> {
                builder.addQueryParameter("protocol", "wechat-video")
            }
        }
    } else {
        if (!sni.isNullOrBlank()) {
            builder.addQueryParameter("sni", sni)
        }
        if (!pinSha256.isNullOrBlank()) {
            builder.addQueryParameter("pinSHA256", pinSha256)
        }
        if (!obfuscation.isNullOrBlank()) {
            val effObfsType = obfsType?.takeIf { it.isNotBlank() } ?: "salamander"
            builder.addQueryParameter("obfs", effObfsType)
            builder.addQueryParameter("obfs-password", obfuscation)
        }
    }
    return builder.toLink(if (protocolVersion == 2) "hy2" else "hysteria")
}

fun JSONObject.parseHysteria1Json(): HysteriaBean {
    // TODO parse HY2 JSON+YAML
    return HysteriaBean().apply {
        protocolVersion = 1
        serverAddress = optString("server").substringBeforeLast(":")
        serverPorts = optString("server").substringAfterLast(":")
        uploadMbps = getIntNya("up_mbps")
        downloadMbps = getIntNya("down_mbps")
        obfuscation = getStr("obfs")
        getStr("auth")?.also {
            authPayloadType = HysteriaBean.TYPE_BASE64
            authPayload = it
        }
        getStr("auth_str")?.also {
            authPayloadType = HysteriaBean.TYPE_STRING
            authPayload = it
        }
        getStr("protocol")?.also {
            when (it) {
                "faketcp" -> {
                    protocol = HysteriaBean.PROTOCOL_FAKETCP
                }

                "wechat-video" -> {
                    protocol = HysteriaBean.PROTOCOL_WECHAT_VIDEO
                }
            }
        }
        sni = getStr("server_name")
        getStr("alpn")?.also { if (it != "none") alpn = it }
        allowInsecure = getBool("insecure")

        streamReceiveWindow = getIntNya("recv_window_conn")
        connectionReceiveWindow = getIntNya("recv_window")
        disableMtuDiscovery = getBool("disable_mtu_discovery")
    }
}

fun HysteriaBean.buildHysteria1Config(port: Int, cacheFile: (() -> File)?): String {
    if (protocolVersion != 1) {
        throw Exception("error version: $protocolVersion")
    }
    return JSONObject().apply {
        put("server", displayAddress())
        when (protocol) {
            HysteriaBean.PROTOCOL_FAKETCP -> {
                put("protocol", "faketcp")
            }

            HysteriaBean.PROTOCOL_WECHAT_VIDEO -> {
                put("protocol", "wechat-video")
            }
        }
        put("up_mbps", uploadMbps)
        put("down_mbps", downloadMbps)
        put(
            "socks5", JSONObject(
                mapOf(
                    "listen" to "$LOCALHOST:$port",
                )
            )
        )
        put("retry", 5)
        put("fast_open", true)
        put("lazy_start", true)
        put("obfs", obfuscation)
        when (authPayloadType) {
            HysteriaBean.TYPE_BASE64 -> put("auth", authPayload)
            HysteriaBean.TYPE_STRING -> put("auth_str", authPayload)
        }
        if (sni.isBlank() && finalAddress == LOCALHOST && !serverAddress.isIpAddress()) {
            sni = serverAddress
        }
        if (sni.isNotBlank()) {
            put("server_name", sni)
        }
        if (alpn.isNotBlank()) put("alpn", alpn)
        if (caText.isNotBlank() && cacheFile != null) {
            val caFile = cacheFile()
            caFile.writeText(caText)
            put("ca", caFile.absolutePath)
        }

        if (allowInsecure) put("insecure", true)
        if (streamReceiveWindow > 0) put("recv_window_conn", streamReceiveWindow)
        if (connectionReceiveWindow > 0) put("recv_window", connectionReceiveWindow)
        if (disableMtuDiscovery) put("disable_mtu_discovery", true)

        put("hop_interval", hopInterval)
    }.toStringPretty()
}

fun isMultiPort(hyAddr: String): Boolean {
    if (!hyAddr.contains(":")) return false
    val p = hyAddr.substringAfterLast(":")
    if (p.contains("-") || p.contains(",")) return true
    return false
}

fun getFirstPort(portStr: String): Int {
    return portStr.substringBefore(":").substringBefore("-").substringBefore(",").trim().toIntOrNull() ?: 443
}

fun HysteriaBean.canUseSingBox(): Boolean {
    if (protocol != HysteriaBean.PROTOCOL_UDP) return false
    return true
}

fun buildSingBoxOutboundHysteriaBean(bean: HysteriaBean, applyGlobalTls: Boolean = true): SingBoxOptions.SingBoxOption {
    return when (bean.protocolVersion) {
        1 -> SingBoxOptions.Outbound_HysteriaOptions().apply {
            type = "hysteria"
            server = bean.serverAddress
            val port = bean.serverPorts.toIntOrNull()
            if (port != null) {
                server_port = port
            } else {
                server_ports = hopPortsToSingboxList(bean.serverPorts)
            }
            hop_interval = "${bean.hopInterval}s"
            up_mbps = bean.uploadMbps
            down_mbps = bean.downloadMbps
            obfs = bean.obfuscation
            disable_mtu_discovery = bean.disableMtuDiscovery == true
            when (bean.authPayloadType) {
                HysteriaBean.TYPE_BASE64 -> auth = bean.authPayload
                HysteriaBean.TYPE_STRING -> auth_str = bean.authPayload
            }
            if (bean.streamReceiveWindow != null && bean.streamReceiveWindow > 0) {
                recv_window_conn = bean.streamReceiveWindow.toLong()
            }
            if (bean.connectionReceiveWindow != null && bean.connectionReceiveWindow > 0) {
                recv_window_conn = bean.connectionReceiveWindow.toLong()
            }
            tls = SingBoxOptions.OutboundTLSOptions().apply {
                val effectiveSni = bean.sni?.takeIf { it.isNotBlank() } ?: bean.serverAddress
                if (!effectiveSni.isNullOrBlank()) {
                    server_name = effectiveSni
                }
                if (!bean.alpn.isNullOrBlank()) {
                    alpn = bean.alpn.listByLineOrComma()
                } else {
                    alpn = listOf("h3")
                }
                val effectiveInsecure = bean.allowInsecure == true || (applyGlobalTls && runCatching { DataStore.globalAllowInsecure }.getOrDefault(false))
                if (!bean.caText.isNullOrBlank()) {
                    certificate = bean.caText
                } else if (!effectiveInsecure) {
                    val pinned = normalizeHysteriaPinSha256(bean.pinSha256)
                    if (pinned.isNotEmpty()) {
                        certificate_sha256 = pinned
                    }
                }
                insecure = effectiveInsecure
                enabled = true
            }
        }

        2 -> SingBoxOptions.Outbound_Hysteria2Options().apply {
            type = "hysteria2"
            server = bean.serverAddress
            val port = bean.serverPorts?.toIntOrNull()
            if (port != null) {
                server_port = port
            } else {
                val hopList = bean.serverPorts?.let { hopPortsToSingboxList(it) } ?: emptyList()
                if (hopList.isNotEmpty()) {
                    server_ports = hopList
                    val interval = if (bean.hopInterval != null && bean.hopInterval > 0) bean.hopInterval else 30
                    hop_interval = "${interval}s"
                } else {
                    server_port = getFirstPort(bean.serverPorts)
                }
            }
            up_mbps = bean.uploadMbps
            down_mbps = bean.downloadMbps
            if (!bean.obfuscation.isNullOrBlank()) {
                obfs = SingBoxOptions.Hysteria2Obfs().apply {
                    type = bean.obfsType?.takeIf { it.isNotBlank() } ?: "salamander"
                    password = bean.obfuscation
                }
            }
            password = bean.authPayload
            udp_fragment = true

            // QUIC & Mobile network resilience optimizations:
            keep_alive_period = "15s"
            idle_timeout = "30s"
            if (bean.disableMtuDiscovery == true) {
                disable_path_mtu_discovery = true
            }
            if (bean.streamReceiveWindow != null && bean.streamReceiveWindow > 0) {
                stream_receive_window = bean.streamReceiveWindow.toLong()
            } else {
                stream_receive_window = 16L * 1024L * 1024L
            }
            if (bean.connectionReceiveWindow != null && bean.connectionReceiveWindow > 0) {
                connection_receive_window = bean.connectionReceiveWindow.toLong()
            } else {
                connection_receive_window = 64L * 1024L * 1024L
            }
            bbr_profile = "standard"

            tls = SingBoxOptions.OutboundTLSOptions().apply {
                val effectiveSni = bean.sni?.takeIf { it.isNotBlank() } ?: bean.serverAddress
                if (!effectiveSni.isNullOrBlank()) {
                    server_name = effectiveSni
                }
                if (!bean.alpn.isNullOrBlank()) {
                    alpn = bean.alpn.listByLineOrComma()
                } else {
                    alpn = listOf("h3")
                }
                val effectiveInsecure = bean.allowInsecure == true || (applyGlobalTls && runCatching { DataStore.globalAllowInsecure }.getOrDefault(false))
                if (!bean.caText.isNullOrBlank()) {
                    certificate = bean.caText
                } else if (!effectiveInsecure) {
                    val pinned = normalizeHysteriaPinSha256(bean.pinSha256)
                    if (pinned.isNotEmpty()) {
                        certificate_sha256 = pinned
                    }
                }
                insecure = effectiveInsecure
                enabled = true
            }
        }

        else -> error("error_version $bean.protocolVersion")
    }
}

fun hopPortsToSingboxList(s: String): List<String> {
    return s.split(",").mapNotNull { item ->
        val trimmed = item.trim()
        if (trimmed.isEmpty()) return@mapNotNull null
        if (trimmed.contains(":") || trimmed.contains("-")) {
            val delimiter = if (trimmed.contains(":")) ":" else "-"
            val parts = trimmed.split(delimiter).map { it.trim() }
            if (parts.size == 2 && parts[0].toIntOrNull() != null && parts[1].toIntOrNull() != null) {
                "${parts[0]}:${parts[1]}"
            } else {
                null
            }
        } else if (trimmed.toIntOrNull() != null) {
            "${trimmed}:${trimmed}"
        } else {
            null
        }
    }
}
