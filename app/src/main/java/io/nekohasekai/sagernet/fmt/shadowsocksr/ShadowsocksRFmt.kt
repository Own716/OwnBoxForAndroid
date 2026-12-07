package io.nekohasekai.sagernet.fmt.shadowsocksr

import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.ktx.decodeBase64UrlSafe
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.Util
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.util.Locale

fun parseShadowsocksR(url: String): ShadowsocksRBean {
    val decoded = url.trim().substringAfter("ssr://").decodeBase64UrlSafe()
    val slashIndex = decoded.indexOf('/')
    val mainPart = if (slashIndex >= 0) decoded.substring(0, slashIndex) else decoded
    val queryPart = if (slashIndex >= 0) decoded.substring(slashIndex) else ""

    val parts = mainPart.split(":")
    if (parts.size < 6) {
        error("Invalid ssr url")
    }
    val tailStart = parts.size - 5
    val rawServer = parts.subList(0, tailStart).joinToString(":")
    val normalizedServer = rawServer.removePrefix("[").removeSuffix("]")

    val bean = ShadowsocksRBean().apply {
        serverAddress = normalizedServer
        serverPort = parts[tailStart].toInt()
        protocol = parts[tailStart + 1]
        method = parts[tailStart + 2]
        obfs = parts[tailStart + 3]
        password = parts[tailStart + 4].decodeBase64UrlSafe()
    }

    if (queryPart.contains("?")) {
        val httpUrl = ("https://localhost$queryPart").toHttpUrl()

        runCatching {
            httpUrl.queryParameter("obfsparam")?.let {
                bean.obfsParam = it.decodeBase64UrlSafe()
            }
        }
        runCatching {
            httpUrl.queryParameter("protoparam")?.let {
                bean.protocolParam = it.decodeBase64UrlSafe()
            }
        }

        val remarks = httpUrl.queryParameter("remarks")
        if (!remarks.isNullOrBlank()) {
            bean.name = remarks.decodeBase64UrlSafe()
        }
    }

    return bean
}

fun ShadowsocksRBean.toUri(): String {
    return "ssr://" + Util.b64EncodeUrlSafe(
        "%s:%d:%s:%s:%s:%s/?obfsparam=%s&protoparam=%s&remarks=%s".format(
            Locale.ENGLISH,
            serverAddress,
            serverPort,
            protocol,
            method,
            obfs,
            Util.b64EncodeUrlSafe("%s".format(Locale.ENGLISH, password)),
            Util.b64EncodeUrlSafe("%s".format(Locale.ENGLISH, obfsParam)),
            Util.b64EncodeUrlSafe("%s".format(Locale.ENGLISH, protocolParam)),
            Util.b64EncodeUrlSafe(
                "%s".format(
                    Locale.ENGLISH, name ?: ""
                )
            )
        )
    )
}

fun JSONObject.parseShadowsocksR(): ShadowsocksRBean {
    return ShadowsocksRBean().applyDefaultValues().apply {
        serverAddress = optString("server", serverAddress)
        serverPort = optInt("server_port", serverPort)
        method = optString("method", method)
        password = optString("password", password)
        protocol = optString("protocol", protocol)
        protocolParam = optString("protocol_param", protocolParam)
        obfs = optString("obfs", obfs)
        obfsParam = optString("obfs_param", obfsParam)
        name = optString("remarks", name)
    }
}

fun buildSingBoxOutboundShadowsocksRBean(bean: ShadowsocksRBean): SingBoxOptions.Outbound_ShadowsocksROptions {
    return SingBoxOptions.Outbound_ShadowsocksROptions().apply {
        type = "shadowsocksr"
        server = bean.serverAddress
        server_port = bean.serverPort
        method = bean.method?.trim()?.ifEmpty { "none" } ?: "none"
        password = bean.password
        protocol = bean.protocol?.trim()?.ifEmpty { "origin" } ?: "origin"
        protocol_param = bean.protocolParam
        obfs = bean.obfs?.trim()?.ifEmpty { "plain" } ?: "plain"
        obfs_param = bean.obfsParam
        // do NOT set network field here
    }
}
