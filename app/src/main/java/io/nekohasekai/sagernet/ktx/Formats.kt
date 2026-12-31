package io.nekohasekai.sagernet.ktx

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.Serializable
import io.nekohasekai.sagernet.fmt.http.parseHttp
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria2
import io.nekohasekai.sagernet.fmt.mieru.parseMieru
import io.nekohasekai.sagernet.fmt.naive.parseNaive
import io.nekohasekai.sagernet.fmt.parseUniversal
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.shadowsocksr.parseShadowsocksR
import io.nekohasekai.sagernet.fmt.snell.parseSnell
import io.nekohasekai.sagernet.fmt.socks.parseSOCKS
import io.nekohasekai.sagernet.fmt.trojan.parseTrojan
import io.nekohasekai.sagernet.fmt.tuic.parseTuic
import io.nekohasekai.sagernet.fmt.juicity.parseJuicity
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.v2ray.parseV2Ray
import moe.matsuri.nb4a.proxy.anytls.parseAnytls
import moe.matsuri.nb4a.utils.JavaUtil.gson
import moe.matsuri.nb4a.utils.Util
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// JSON & Base64

fun JSONObject.toStringPretty(): String {
    return gson.toJson(JsonParser.parseString(this.toString()))
}

inline fun <reified T : Any> JSONArray.filterIsInstance(): List<T> {
    val list = mutableListOf<T>()
    for (i in 0 until this.length()) {
        if (this[i] is T) list.add(this[i] as T)
    }
    return list
}

inline fun JSONArray.forEach(action: (Int, Any) -> Unit) {
    for (i in 0 until this.length()) {
        action(i, this[i])
    }
}

inline fun JSONObject.forEach(action: (String, Any) -> Unit) {
    for (k in this.keys()) {
        action(k, this.get(k))
    }
}

fun isJsonObjectValid(j: Any): Boolean {
    if (j is JSONObject) return true
    if (j is JSONArray) return true
    try {
        JSONObject(j as String)
    } catch (ex: JSONException) {
        try {
            JSONArray(j)
        } catch (ex1: JSONException) {
            return false
        }
    }
    return true
}

// wtf hutool
fun JSONObject.getStr(name: String): String? {
    val obj = this.opt(name) ?: return null
    if (obj is String) {
        if (obj.isBlank()) {
            return null
        }
        return obj
    } else {
        return null
    }
}

fun JSONObject.getBool(name: String): Boolean? {
    return try {
        getBoolean(name)
    } catch (ignored: Exception) {
        null
    }
}


// 重名了喵
fun JSONObject.getIntNya(name: String): Int? {
    return try {
        getInt(name)
    } catch (ignored: Exception) {
        null
    }
}


fun String.decodeBase64UrlSafe(): String {
    return String(Util.b64Decode(this))
}

// Sub

class SubscriptionFoundException(val link: String) : RuntimeException()

internal enum class SubscriptionEntryErrorKind { GENERIC, XRAY_JSON }

internal class InvalidSubscriptionEntry(
    val source: String,
    val position: Int,
    val kind: SubscriptionEntryErrorKind = SubscriptionEntryErrorKind.GENERIC,
) : IllegalArgumentException("Invalid subscription entry ($source #$position)")

suspend fun parseProxies(text: String, strict: Boolean = false): List<AbstractBean> {
    val rawLines = text.split('\n').map { it.trim() }.filter { it.isNotBlank() }
    val isSingleLink = rawLines.size == 1

    val schemes = listOf("ss://", "ssr://", "vmess://", "vless://", "xhttp://", "splithttp://", "trojan://", "trojan-go://", "socks://", "socks5://", "hysteria://", "hysteria2://", "hy2://", "tuic://", "juicity://", "mierus://", "snell://", "anytls://", "awg://", "wireguard://", "sn://")
    fun splitLinks(line: String): List<String> {
        val indices = mutableListOf<Int>()
        for (s in schemes) {
            var idx = line.indexOf(s)
            while (idx >= 0) {
                // 防止 vless:// 或 vmess:// 内部的 "ss://" 被误判为独立链接起点
                val isSubSchemeMatch = idx > 0 && (line[idx - 1].isLetterOrDigit() || line[idx - 1] == '-' || line[idx - 1] == '+')
                if (!isSubSchemeMatch) {
                    indices.add(idx)
                }
                idx = line.indexOf(s, idx + s.length)
            }
        }
        val uniqueIndices = indices.distinct().sorted()
        if (uniqueIndices.size <= 1) return listOf(line)
        val result = mutableListOf<String>()
        for (i in uniqueIndices.indices) {
            val start = uniqueIndices[i]
            val end = if (i + 1 < uniqueIndices.size) uniqueIndices[i + 1] else line.length
            val sub = line.substring(start, end).trim()
            if (sub.isNotBlank()) result.add(sub)
        }
        return result
    }

    val links = rawLines.flatMap { splitLinks(it) }
    val linksByLine = rawLines

    val entities = ArrayList<AbstractBean>()
    val entitiesByLine = ArrayList<AbstractBean>()

    fun String.parseLink(entities: ArrayList<AbstractBean>) {
        if (startsWith("clash://install-config?") || startsWith("sn://subscription?")) {
            if (isSingleLink) {
                throw SubscriptionFoundException(this)
            } else {
                return
            }
        }

        if (startsWith("sn://")) {

            runCatching {
                entities.add(parseUniversal(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("socks://") || startsWith("socks4://") || startsWith("socks4a://") || startsWith(
                "socks5://"
            )
        ) {

            runCatching {
                entities.add(parseSOCKS(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (matches("(http|https)://.*".toRegex())) {
            val parsedHttpUrl = runCatching { this.toHttpUrlOrNull() }.getOrNull()
            val hasOnlyProxyQuery = parsedHttpUrl != null &&
                parsedHttpUrl.queryParameterNames.let { it.isEmpty() || it == setOf("sni") }
            val isLikelySubscriptionUrl = parsedHttpUrl != null &&
                (parsedHttpUrl.encodedPath != "/" || !hasOnlyProxyQuery) &&
                parsedHttpUrl.username.isEmpty() &&
                parsedHttpUrl.password.isEmpty()

            if (isLikelySubscriptionUrl) {
                if (isSingleLink) {
                    val clashUrl = HttpUrl.Builder()
                        .scheme("https")
                        .host("install-config")
                        .addQueryParameter("url", this)
                        .build()
                        .toString()
                        .replaceFirst("https://", "clash://")
                    throw SubscriptionFoundException(clashUrl)
                }
                return
            }

            runCatching {
                entities.add(parseHttp(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                if (isSingleLink) {
                    val clashUrl = HttpUrl.Builder()
                        .scheme("https")
                        .host("install-config")
                        .addQueryParameter("url", this)
                        .build()
                        .toString()
                        .replaceFirst("https://", "clash://")
                    throw (SubscriptionFoundException(clashUrl))
                }
            }
        } else if (startsWith("vmess://")) {

            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("vless://") || startsWith("xhttp://", ignoreCase = true) || startsWith("splithttp://", ignoreCase = true)) {

            runCatching {
                entities.add(parseV2Ray(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("trojan://")) {

            runCatching {
                entities.add(parseTrojan(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("trojan-go://")) {

            runCatching {
                entities.add(parseTrojanGo(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("ss://")) {

            runCatching {
                entities.add(parseShadowsocks(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("ssr://")) {

            runCatching {
                entities.add(parseShadowsocksR(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("naive+")) {

            runCatching {
                entities.add(parseNaive(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("hysteria://")) {

            runCatching {
                entities.add(parseHysteria1(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("hysteria2://") || startsWith("hy2://")) {

            runCatching {
                entities.add(parseHysteria2(this, strict))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("tuic://")) {

            runCatching {
                entities.add(parseTuic(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("juicity://")) {

            runCatching {
                entities.add(parseJuicity(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("mierus://", ignoreCase = true)) {

            runCatching {
                entities.add(parseMieru(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("snell://")) {

            runCatching {
                entities.add(parseSnell(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("anytls://")) {

            runCatching {
                entities.add(parseAnytls(this))
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        } else if (startsWith("awg://") || startsWith("wireguard://")) {

            runCatching {
                io.nekohasekai.sagernet.fmt.wireguard.parseWireGuardLink(this)?.let { entities.add(it) }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        }
    }

    for ((index, link) in links.withIndex()) {
        val previous = entities.size
        link.parseLink(entities)
        if (strict && previous == entities.size && schemes.any { link.startsWith(it, true) } &&
            !link.startsWith("sn://subscription?")) {
            throw InvalidSubscriptionEntry("URI", index + 1)
        }
    }
    for (link in linksByLine) {
        link.parseLink(entitiesByLine)
    }
//    var isBadLink = false
    if (entities.onEach { it.initializeDefaultValues() }.size == entitiesByLine.onEach { it.initializeDefaultValues() }.size) run test@{
        entities.forEachIndexed { index, bean ->
            val lineBean = entitiesByLine[index]
            if (bean == lineBean && bean.displayName() != lineBean.displayName()) {
//                isBadLink = true
                return@test
            }
        }
    }
    val chosen = if (entitiesByLine.size >= entities.size) entitiesByLine else entities
    return chosen
}

fun <T : Serializable> T.applyDefaultValues(): T {
    initializeDefaultValues()
    return this
}


fun AbstractBean.dedupKey(): String {
    return runCatching {
        moe.matsuri.nb4a.Protocols.Deduplication(this, javaClass.simpleName).hash()
    }.getOrNull() ?: "${javaClass.simpleName}:${serverAddress}:${serverPort}:${displayName()}"
}

fun <T : AbstractBean> List<T>.deduplicateProxies(): List<T> {
    return distinctBy { it.dedupKey() }
}
