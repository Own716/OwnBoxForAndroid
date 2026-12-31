package moe.matsuri.nb4a.proxy.anytls

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.blankAsNull
import io.nekohasekai.sagernet.ktx.linkBuilder
import io.nekohasekai.sagernet.ktx.toLink
import io.nekohasekai.sagernet.ktx.urlSafe
import moe.matsuri.nb4a.SingBoxOptions
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun isCertificateFilePath(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.contains("-----BEGIN") || trimmed.contains('\n') || trimmed.contains('\r')) {
        return false
    }
    return trimmed.startsWith("/")
}

fun buildSingBoxOutboundAnyTLSBean(
    bean: AnyTLSBean,
    globalAllowInsecure: Boolean = DataStore.globalAllowInsecure,
): SingBoxOptions.Outbound_AnyTLSOptions {
    return SingBoxOptions.Outbound_AnyTLSOptions().apply {
        type = "anytls"
        server = bean.serverAddress
        server_port = bean.serverPort
        password = bean.password

        tls = SingBoxOptions.OutboundTLSOptions().apply {
            enabled = true
            server_name = bean.sni.blankAsNull()
            insecure = bean.allowInsecure || globalAllowInsecure
            alpn = bean.alpn.blankAsNull()?.listByLineOrComma()
            bean.certificates.blankAsNull()?.let {
                certificate = it
            }
            bean.clientCertificate.blankAsNull()?.trim()?.let { cert ->
                if (isCertificateFilePath(cert)) {
                    client_certificate_path = cert
                } else {
                    client_certificate = cert
                }
            }
            bean.clientKey.blankAsNull()?.trim()?.let { key ->
                if (isCertificateFilePath(key)) {
                    client_key_path = key
                } else {
                    client_key = key
                }
            }
            var fingerprint = bean.utlsFingerprint.blankAsNull()?.trim()?.lowercase()
            if (!bean.realityPubKey.isNullOrBlank()) {
                reality = SingBoxOptions.OutboundRealityOptions().apply {
                    enabled = true
                    public_key = bean.realityPubKey.trim()
                    short_id = bean.realityShortId?.trim()?.lowercase() ?: ""
                }
                if (fingerprint.isNullOrBlank() || fingerprint == "none" || fingerprint == "random" || fingerprint == "randomized") {
                    fingerprint = "chrome"
                }
            }
            fingerprint?.let {
                utls = SingBoxOptions.OutboundUTLSOptions().apply {
                    enabled = true
                    fingerprint = it
                }
            }
            bean.echConfig.blankAsNull()?.let {
                // In new version, some complex options will be deprecated, so we just do this.
                ech = SingBoxOptions.OutboundECHOptions().apply {
                    enabled = true
                    config = if (it.contains("BEGIN ECH CONFIGS")) {
                        listOf(it)
                    } else {
                        listOf("-----BEGIN ECH CONFIGS-----", it.trim(), "-----END ECH CONFIGS-----")
                    }
                }
            }
        }
    }
}

fun AnyTLSBean.toUri(): String {
    val builder = linkBuilder()
        .host(serverAddress)
        .port(serverPort)
        .username(password)
    if (!name.isNullOrBlank()) {
        builder.encodedFragment(name.urlSafe())
    }
    if (allowInsecure) {
        builder.addQueryParameter("insecure", "1")
    }
    if (!sni.isNullOrBlank()) {
        builder.addQueryParameter("sni", sni)
    }
    if (!alpn.isNullOrBlank()) {
        builder.addQueryParameter("alpn", alpn.listByLineOrComma().joinToString(","))
    }
    if (!utlsFingerprint.isNullOrBlank()) {
        builder.addQueryParameter("fp", utlsFingerprint)
    }
    if (!realityPubKey.isNullOrBlank()) {
        builder.addQueryParameter("pbk", realityPubKey)
    }
    if (!realityShortId.isNullOrBlank()) {
        builder.addQueryParameter("sid", realityShortId)
    }
    return builder.toLink("anytls")
}

private fun okhttp3.HttpUrl.queryParamAnyIgnoreCase(vararg names: String): String? {
    for (candidate in names) {
        for (i in 0 until querySize) {
            if (queryParameterName(i).equals(candidate, ignoreCase = true)) {
                return queryParameterValue(i)
            }
        }
    }
    return null
}

fun parseAnytls(url: String): AnyTLSBean {
    // https://github.com/anytls/anytls-go/blob/main/docs/uri_scheme.md
    val link = url.replaceFirst(Regex("^anytls://", RegexOption.IGNORE_CASE), "https://")
        .toHttpUrlOrNull() ?: error(
        "invalid anytls link $url"
    )
    return AnyTLSBean().apply {
        serverAddress = link.host
        serverPort = link.port
        name = link.fragment
        password = if (link.password.isNotEmpty()) {
            "${link.username}:${link.password}"
        } else {
            link.username
        }
        sni = link.queryParamAnyIgnoreCase("sni", "peer", "servername") ?: ""
        link.queryParamAnyIgnoreCase("insecure", "allowInsecure", "allow_insecure", "skip-cert-verify")?.also {
            val flag = it.trim().lowercase()
            allowInsecure = flag == "1" || flag == "true"
        }
        link.queryParamAnyIgnoreCase("alpn")?.takeIf { it.isNotBlank() }?.let { raw ->
            alpn = raw.split(',').mapNotNull { it.trim().takeIf(String::isNotEmpty) }.joinToString("\n")
        }
        link.queryParamAnyIgnoreCase("fp", "fingerprint")?.let {
            utlsFingerprint = it
        }
        link.queryParameter("pbk")?.let {
            realityPubKey = it
        }
        link.queryParameter("sid")?.let {
            realityShortId = it
        }
    }
}
