// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package moe.matsuri.nb4a.utils

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.net.URI
import java.util.Locale

data class RedactionStats(
    val redactedCredentials: Int = 0,
    val redactedServers: Int = 0,
    val redactedPathsAndUrls: Int = 0,
    val redactedTags: Int = 0,
    val outboundCount: Int = 0,
    val endpointCount: Int = 0,
    val dnsServerCount: Int = 0,
    val routeRuleCount: Int = 0,
    val ruleSetCount: Int = 0,
)

data class RedactedConfigResult(
    val json: String,
    val stats: RedactionStats,
)

/**
 * Structured, strict redactor for sing-box runtime configuration JSON.
 *
 * Operates on the parsed JSON AST so the output stays valid, pretty-printed JSON
 * while scrubbing credentials, keys, server addresses, SNI/hosts, private paths,
 * and sensitive custom tags with consistent pseudonymous placeholders.
 *
 * Kept free of Android framework dependencies for direct JVM unit testing.
 */
object RuntimeConfigRedactor {

    private val prettyGson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    private val structuralOutboundTypes = setOf(
        "direct",
        "block",
        "dns",
        "selector",
        "urltest",
        "autoselect",
        "loadbalance",
    )

    private val builtInTags = setOf(
        "proxy",
        "bypass",
        "direct",
        "block",
        "dns-out",
        "mixed-in",
        "tun-in",
        "dns-remote",
        "dns-direct",
        "dns-local",
        "dns-fake",
        "dns-hosts",
    )

    private val safeNumberedTagRegex = Regex(
        """^(?:proxy|balancer|selector|group|chain|out|wg|awg|plugin|entry|egress|member|node)[-_]?\d+$""",
        RegexOption.IGNORE_CASE,
    )

    private val safePrefixedTagRegex = Regex(
        """^(?:dns|in|out|rule)[-_][a-z0-9._-]+$""",
        RegexOption.IGNORE_CASE,
    )

    private val domainLikeRegex = Regex("""^[a-z0-9-]+(?:\.[a-z0-9-]+)+$""", RegexOption.IGNORE_CASE)

    private val credentialKeys = setOf(
        "password",
        "passwd",
        "uuid",
        "secret",
        "token",
        "auth",
        "auth_str",
        "username",
        "private_key",
        "public_key",
        "peer_public_key",
        "pre_shared_key",
        "short_id",
        "client_key",
        "client_key_path",
        "client_certificate",
        "client_certificate_path",
        "certificate",
        "certificate_path",
        "certificate_public_key_sha256",
        "pinned_certchain_sha256",
        "pin_cert_sha256",
        "credential",
        "api_key",
        "apikey",
        "reserved",
        "key",
        "key_path",
    )

    private val echSecretKeys = setOf("config", "config_path", "key", "key_path")

    private val userSecretKeys = setOf("username", "password", "uuid", "auth", "name")

    private val sensitiveHeaderKeys = setOf(
        "host",
        "authorization",
        "cookie",
        "set-cookie",
        "proxy-authorization",
        "x-forwarded-for",
        "x-real-ip",
    )

    private val publicDnsHosts = setOf(
        "223.5.5.5",
        "223.6.6.6",
        "119.29.29.29",
        "114.114.114.114",
        "1.1.1.1",
        "1.0.0.1",
        "8.8.8.8",
        "8.8.4.4",
        "9.9.9.9",
        "149.112.112.112",
        "94.140.14.14",
        "94.140.15.15",
        "2400:3200::1",
        "2400:3200:baba::1",
        "2606:4700:4700::1111",
        "2606:4700:4700::1001",
        "2001:4860:4860::8888",
        "2001:4860:4860::8844",
        "2620:fe::fe",
        "dns.alidns.com",
        "doh.pub",
        "dns.google",
        "cloudflare-dns.com",
        "dns.quad9.net",
        "dns.adguard-dns.com",
        "doh.dns.sb",
        "dns.nextdns.io",
        "freedns.controld.com",
        "mozilla.cloudflare-dns.com",
        "one.one.one.one",
    )

    private val publicDnsBootstrapHosts = setOf(
        "dns.alidns.com",
        "doh.pub",
        "dns.google",
        "cloudflare-dns.com",
        "dns.quad9.net",
        "dns.adguard-dns.com",
        "doh.dns.sb",
        "dns.nextdns.io",
        "freedns.controld.com",
        "mozilla.cloudflare-dns.com",
        "one.one.one.one",
    )

    private val publicDnsPaths = setOf("", "/", "/dns-query", "/resolve")

    private val publicRuleSetHosts = setOf(
        "github.com",
        "raw.githubusercontent.com",
        "fastly.jsdelivr.net",
        "cdn.jsdelivr.net",
        "testingcf.jsdelivr.net",
        "gcore.jsdelivr.net",
        "gh-proxy.com",
        "ghproxy.net",
        "mirror.ghproxy.com",
        "gitee.com",
    )

    private val ipv4Regex = Regex("""^(?:\d{1,3}\.){3}\d{1,3}$""")
    private val cidrRegex = Regex("""^([^/]+)(/\d{1,3})$""")
    private val pemBlockRegex = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"""
    )
    private val anyPemRegex = Regex("""-----BEGIN [A-Z0-9 ]+-----""")
    private val ageSecretRegex = Regex("""AGE-SECRET-KEY-1[0-9A-Z]+""")
    private val urlAuthRegex = Regex("""([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s:@]+):([^/\s@]+)@""")
    private val bearerRegex = Regex("""(?i)\b(bearer)\s+[A-Za-z0-9\-._~+/]+=*""")
    private val basicRegex = Regex("""(?i)(authorization\s*[:=]\s*basic\s+)\S+""")
    private val fileExtensionRegex = Regex("""\.[A-Za-z0-9]{1,8}$""")

    private val androidCachePathRegex = Regex("""^/data/(?:user/\d+|data)/[^/]+/cache(?=/|$)""")
    private val androidFilesPathRegex = Regex("""^/data/(?:user/\d+|data)/[^/]+/files(?=/|$)""")
    private val androidNoBackupPathRegex = Regex("""^/data/(?:user/\d+|data)/[^/]+/no_backup(?=/|$)""")
    private val androidExternalPathRegex = Regex("""^/storage/emulated/\d+(?=/|$)""")

    fun redact(rawJson: String): RedactedConfigResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return RedactedConfigResult("", RedactionStats())
        }
        val rootElement = try {
            JsonParser.parseString(trimmed)
        } catch (_: Exception) {
            val fallback = SendLog.redactLogText(rawJson)
            return RedactedConfigResult(
                json = fallback,
                stats = RedactionStats(
                    redactedCredentials = if (fallback != rawJson) 1 else 0,
                ),
            )
        }
        if (!rootElement.isJsonObject) {
            val ctx = RedactionContext()
            val cleaned = ctx.scrubElementFallback(rootElement)
            return RedactedConfigResult(prettyGson.toJson(cleaned), ctx.buildStats())
        }
        val root = rootElement.asJsonObject
        val ctx = RedactionContext()
        ctx.collectStructuralCounts(root)
        ctx.collectServerAndTagMappings(root)
        ctx.redactRoot(root)
        ctx.finalSafetyPass(root)
        return RedactedConfigResult(
            json = prettyGson.toJson(root),
            stats = ctx.buildStats(),
        )
    }

    private fun isLoopbackHost(raw: String): Boolean {
        val bare = raw.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        return bare == "127.0.0.1" || bare == "::1" || bare == "localhost"
    }

    private fun isIPv4Literal(raw: String): Boolean {
        if (!ipv4Regex.matches(raw)) return false
        return raw.split('.').all { part ->
            val n = part.toIntOrNull() ?: return@all false
            n in 0..255
        }
    }

    private fun isIPv6Literal(raw: String): Boolean {
        val bare = raw.removePrefix("[").removeSuffix("]")
        return bare.contains(':') && bare.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it == ':' || it == '.' }
    }

    private fun isSafeTag(tag: String): Boolean {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in builtInTags) return true
        if (safeNumberedTagRegex.matches(trimmed)) return true
        if (trimmed.any { it.code > 127 } || trimmed.contains('@')) return false
        if (safePrefixedTagRegex.matches(trimmed)) {
            val suffix = trimmed.substringAfter('-').substringAfter('_')
            if (!domainLikeRegex.matches(suffix)) {
                return true
            }
        }
        return false
    }

    private fun normalizeAndroidPath(path: String): String {
        return path
            .replace(androidCachePathRegex, "<app_cache>")
            .replace(androidFilesPathRegex, "<app_files>")
            .replace(androidNoBackupPathRegex, "<app_no_backup>")
            .replace(androidExternalPathRegex, "<external_storage>")
    }

    private fun isSensitiveHeaderName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower in sensitiveHeaderKeys ||
            lower.contains("token") ||
            lower.contains("auth") ||
            lower.contains("key") ||
            lower.contains("secret") ||
            lower.contains("cookie")
    }

    private class RedactionContext {
        private var redactedCredentials = 0
        private var redactedServers = 0
        private var redactedPathsAndUrls = 0
        private var redactedTags = 0

        private var outboundCount = 0
        private var endpointCount = 0
        private var dnsServerCount = 0
        private var routeRuleCount = 0
        private var ruleSetCount = 0

        private val serverMap = LinkedHashMap<String, String>()
        private val sniMap = LinkedHashMap<String, String>()
        private val hostMap = LinkedHashMap<String, String>()
        private val dnsHostMap = LinkedHashMap<String, String>()
        private val ruleSetHostMap = LinkedHashMap<String, String>()
        private val tagMap = LinkedHashMap<String, String>()

        private var ipv4Seq = 0
        private var ipv6Seq = 0
        private var serverDomainSeq = 0
        private var sniSeq = 0
        private var hostSeq = 0
        private var dnsDomainSeq = 0
        private var ruleSetHostSeq = 0
        private var tagSeq = 0

        fun buildStats() = RedactionStats(
            redactedCredentials = redactedCredentials,
            redactedServers = redactedServers,
            redactedPathsAndUrls = redactedPathsAndUrls,
            redactedTags = redactedTags,
            outboundCount = outboundCount,
            endpointCount = endpointCount,
            dnsServerCount = dnsServerCount,
            routeRuleCount = routeRuleCount,
            ruleSetCount = ruleSetCount,
        )

        fun collectStructuralCounts(root: JsonObject) {
            outboundCount = root.getAsJsonArrayOrNull("outbounds")?.size() ?: 0
            endpointCount = root.getAsJsonArrayOrNull("endpoints")?.size() ?: 0
            dnsServerCount = root.getAsJsonObjectOrNull("dns")?.getAsJsonArrayOrNull("servers")?.size() ?: 0
            val route = root.getAsJsonObjectOrNull("route")
            routeRuleCount = route?.getAsJsonArrayOrNull("rules")?.size() ?: 0
            ruleSetCount = route?.getAsJsonArrayOrNull("rule_set")?.size() ?: 0
        }

        private fun nextIpPlaceholder(isIpv6: Boolean): String {
            return if (isIpv6) {
                ipv6Seq += 1
                "2001:db8::${ipv6Seq.toString(16)}"
            } else {
                ipv4Seq += 1
                if (ipv4Seq <= 254) {
                    "198.51.100.$ipv4Seq"
                } else {
                    val second = ((ipv4Seq - 255) % 254) + 1
                    "203.0.113.$second"
                }
            }
        }

        private fun mapServer(raw: String, countIfNew: Boolean = true): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || isLoopbackHost(trimmed)) return raw
            val hasBrackets = trimmed.startsWith("[") && trimmed.endsWith("]")
            val bare = trimmed.removePrefix("[").removeSuffix("]")
            val key = bare.lowercase(Locale.ROOT)
            val existing = serverMap[key]
            if (existing != null) {
                if (countIfNew) redactedServers += 1
                return if (hasBrackets && existing.contains(':')) "[$existing]" else existing
            }
            val placeholder = when {
                isIPv4Literal(bare) -> nextIpPlaceholder(isIpv6 = false)
                isIPv6Literal(bare) -> nextIpPlaceholder(isIpv6 = true)
                else -> {
                    serverDomainSeq += 1
                    String.format(Locale.ROOT, "server-%02d.redacted.invalid", serverDomainSeq)
                }
            }
            serverMap[key] = placeholder
            if (countIfNew) redactedServers += 1
            return if (hasBrackets && placeholder.contains(':')) "[$placeholder]" else placeholder
        }

        private fun mapSni(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || isLoopbackHost(trimmed)) return raw
            val key = trimmed.lowercase(Locale.ROOT)
            serverMap[key]?.let {
                redactedServers += 1
                return it
            }
            sniMap[key]?.let {
                redactedServers += 1
                return it
            }
            val placeholder = when {
                isIPv4Literal(trimmed) -> nextIpPlaceholder(isIpv6 = false)
                isIPv6Literal(trimmed) -> nextIpPlaceholder(isIpv6 = true)
                else -> {
                    sniSeq += 1
                    String.format(Locale.ROOT, "sni-%02d.redacted.invalid", sniSeq)
                }
            }
            sniMap[key] = placeholder
            redactedServers += 1
            return placeholder
        }

        private fun mapHost(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || isLoopbackHost(trimmed)) return raw
            val key = trimmed.lowercase(Locale.ROOT)
            serverMap[key]?.let {
                redactedServers += 1
                return it
            }
            sniMap[key]?.let {
                redactedServers += 1
                return it
            }
            hostMap[key]?.let {
                redactedServers += 1
                return it
            }
            val placeholder = when {
                isIPv4Literal(trimmed) -> nextIpPlaceholder(isIpv6 = false)
                isIPv6Literal(trimmed) -> nextIpPlaceholder(isIpv6 = true)
                else -> {
                    hostSeq += 1
                    String.format(Locale.ROOT, "host-%02d.redacted.invalid", hostSeq)
                }
            }
            hostMap[key] = placeholder
            redactedServers += 1
            return placeholder
        }

        private fun mapDnsServerHost(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || isLoopbackHost(trimmed)) return raw
            val hasBrackets = trimmed.startsWith("[") && trimmed.endsWith("]")
            val bare = trimmed.removePrefix("[").removeSuffix("]")
            val key = bare.lowercase(Locale.ROOT)
            if (key in publicDnsHosts) return raw
            serverMap[key]?.let {
                redactedServers += 1
                return if (hasBrackets && it.contains(':')) "[$it]" else it
            }
            dnsHostMap[key]?.let {
                redactedServers += 1
                return if (hasBrackets && it.contains(':')) "[$it]" else it
            }
            val placeholder = when {
                isIPv4Literal(bare) -> nextIpPlaceholder(isIpv6 = false)
                isIPv6Literal(bare) -> nextIpPlaceholder(isIpv6 = true)
                else -> {
                    dnsDomainSeq += 1
                    String.format(Locale.ROOT, "dns-%02d.redacted.invalid", dnsDomainSeq)
                }
            }
            dnsHostMap[key] = placeholder
            redactedServers += 1
            return if (hasBrackets && placeholder.contains(':')) "[$placeholder]" else placeholder
        }

        private fun mapRuleSetHost(rawHost: String): String {
            val key = rawHost.trim().lowercase(Locale.ROOT)
            if (key.isEmpty() || key in publicRuleSetHosts) return rawHost
            ruleSetHostMap[key]?.let {
                redactedPathsAndUrls += 1
                return it
            }
            ruleSetHostSeq += 1
            val placeholder = String.format(Locale.ROOT, "ruleset-%02d.redacted.invalid", ruleSetHostSeq)
            ruleSetHostMap[key] = placeholder
            redactedPathsAndUrls += 1
            return placeholder
        }

        private fun registerTag(rawTag: String) {
            val trimmed = rawTag.trim()
            if (trimmed.isEmpty() || isSafeTag(trimmed)) return
            if (trimmed !in tagMap) {
                tagSeq += 1
                tagMap[trimmed] = String.format(Locale.ROOT, "custom-outbound-%02d", tagSeq)
            }
        }

        private fun remapTag(rawTag: String, countUsage: Boolean = false): String {
            val mapped = tagMap[rawTag] ?: return rawTag
            if (countUsage) redactedTags += 1
            return mapped
        }

        private fun mapMatchingHostOrCidr(raw: String): String {
            val trimmed = raw.trim()
            val cidrMatch = cidrRegex.matchEntire(trimmed)
            if (cidrMatch != null) {
                val base = cidrMatch.groupValues[1].lowercase(Locale.ROOT)
                val suffix = cidrMatch.groupValues[2]
                val mapped = serverMap[base]
                if (mapped != null) {
                    redactedServers += 1
                    return mapped + suffix
                }
                return raw
            }
            val bare = trimmed.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
            val mapped = serverMap[bare]
            if (mapped != null) {
                redactedServers += 1
                return mapped
            }
            return raw
        }

        fun collectServerAndTagMappings(root: JsonObject) {
            root.getAsJsonArrayOrNull("outbounds")?.forEach { el ->
                val obj = el.asJsonObjectOrNull() ?: return@forEach
                val type = obj.getStringOrNull("type")?.lowercase(Locale.ROOT).orEmpty()
                obj.getStringOrNull("tag")?.let { registerTag(it) }
                if (type !in structuralOutboundTypes) {
                    obj.getStringOrNull("server")?.let { mapServer(it, countIfNew = false) }
                }
            }
            root.getAsJsonArrayOrNull("endpoints")?.forEach { el ->
                val obj = el.asJsonObjectOrNull() ?: return@forEach
                obj.getStringOrNull("tag")?.let { registerTag(it) }
                obj.getStringOrNull("server")?.let { mapServer(it, countIfNew = false) }
                obj.getAsJsonArrayOrNull("peers")?.forEach { peerEl ->
                    val peer = peerEl.asJsonObjectOrNull() ?: return@forEach
                    peer.getStringOrNull("address")?.let { mapServer(it, countIfNew = false) }
                    peer.getStringOrNull("server")?.let { mapServer(it, countIfNew = false) }
                }
            }
        }

        fun redactRoot(root: JsonObject) {
            root.getAsJsonArrayOrNull("inbounds")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactInbound(it) }
            }
            root.getAsJsonArrayOrNull("outbounds")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactOutbound(it) }
            }
            root.getAsJsonArrayOrNull("endpoints")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactEndpoint(it) }
            }
            root.getAsJsonObjectOrNull("dns")?.let { redactDns(it) }
            root.getAsJsonObjectOrNull("route")?.let { redactRoute(it) }
            root.getAsJsonObjectOrNull("experimental")?.let { redactGenericObject(it) }
            root.getAsJsonObjectOrNull("ntp")?.let { redactGenericObject(it) }
            root.getAsJsonObjectOrNull("certificate")?.let { redactGenericObject(it) }
            root.getAsJsonArrayOrNull("certificate_providers")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactGenericObject(it) }
            }
            root.getAsJsonArrayOrNull("http_clients")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactGenericObject(it) }
            }
            root.getAsJsonArrayOrNull("services")?.forEach { el ->
                el.asJsonObjectOrNull()?.let { redactGenericObject(it) }
            }
        }

        private fun redactInbound(obj: JsonObject) {
            redactGenericObject(obj)
        }

        private fun redactOutbound(obj: JsonObject) {
            val type = obj.getStringOrNull("type")?.lowercase(Locale.ROOT).orEmpty()
            obj.getStringOrNull("tag")?.let { tag ->
                val remapped = remapTag(tag, countUsage = true)
                if (remapped != tag) obj.addProperty("tag", remapped)
            }
            remapTagField(obj, "detour")
            remapTagField(obj, "default")
            obj.getAsJsonArrayOrNull("outbounds")?.let { arr ->
                for (i in 0 until arr.size()) {
                    val item = arr.get(i)
                    if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                        val remapped = remapTag(item.asString, countUsage = false)
                        if (remapped != item.asString) {
                            arr.set(i, JsonPrimitive(remapped))
                        }
                    }
                }
            }
            if (type !in structuralOutboundTypes) {
                obj.getStringOrNull("server")?.let { srv ->
                    val mapped = mapServer(srv, countIfNew = true)
                    if (mapped != srv) obj.addProperty("server", mapped)
                }
            }
            obj.getAsJsonObjectOrNull("tls")?.let { redactTls(it) }
            obj.getAsJsonObjectOrNull("transport")?.let { redactTransport(it) }
            obj.getAsJsonObjectOrNull("obfs")?.let { redactObfs(it) }
            redactGenericObject(obj, skipKeys = setOf("tls", "transport", "obfs", "tag", "detour", "default", "outbounds", "server"))
        }

        private fun redactEndpoint(obj: JsonObject) {
            obj.getStringOrNull("tag")?.let { tag ->
                val remapped = remapTag(tag, countUsage = true)
                if (remapped != tag) obj.addProperty("tag", remapped)
            }
            remapTagField(obj, "detour")
            obj.getStringOrNull("server")?.let { srv ->
                val mapped = mapServer(srv, countIfNew = true)
                if (mapped != srv) obj.addProperty("server", mapped)
            }
            obj.getAsJsonArrayOrNull("peers")?.forEach { peerEl ->
                val peer = peerEl.asJsonObjectOrNull() ?: return@forEach
                peer.getStringOrNull("address")?.let { addr ->
                    val mapped = mapServer(addr, countIfNew = true)
                    if (mapped != addr) peer.addProperty("address", mapped)
                }
                peer.getStringOrNull("server")?.let { srv ->
                    val mapped = mapServer(srv, countIfNew = true)
                    if (mapped != srv) peer.addProperty("server", mapped)
                }
                redactGenericObject(peer, skipKeys = setOf("address", "server"))
            }
            obj.getAsJsonObjectOrNull("tls")?.let { redactTls(it) }
            redactGenericObject(obj, skipKeys = setOf("tag", "detour", "server", "peers", "tls"))
        }

        private fun redactTls(tls: JsonObject) {
            tls.getStringOrNull("server_name")?.let { sni ->
                if (sni.isNotEmpty()) {
                    val mapped = mapSni(sni)
                    if (mapped != sni) tls.addProperty("server_name", mapped)
                }
            }
            tls.getAsJsonObjectOrNull("ech")?.let { ech ->
                for ((key, value) in ech.entrySet().toList()) {
                    if (key.lowercase(Locale.ROOT) in echSecretKeys) {
                        ech.add(key, redactSecretValue(value))
                    } else {
                        redactGenericElement(value)
                    }
                }
            }
            redactGenericObject(tls, skipKeys = setOf("server_name", "ech"))
        }

        private fun redactTransport(transport: JsonObject) {
            val hostEl = transport.get("host")
            if (hostEl != null) {
                when {
                    hostEl.isJsonPrimitive && hostEl.asJsonPrimitive.isString -> {
                        val mapped = mapHost(hostEl.asString)
                        if (mapped != hostEl.asString) transport.addProperty("host", mapped)
                    }
                    hostEl.isJsonArray -> {
                        val arr = hostEl.asJsonArray
                        for (i in 0 until arr.size()) {
                            val item = arr.get(i)
                            if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                                val mapped = mapHost(item.asString)
                                if (mapped != item.asString) arr.set(i, JsonPrimitive(mapped))
                            }
                        }
                    }
                }
            }
            transport.getAsJsonObjectOrNull("headers")?.let { headers ->
                for ((key, value) in headers.entrySet().toList()) {
                    val lower = key.lowercase(Locale.ROOT)
                    if (lower == "host") {
                        headers.add(key, redactHeaderHostValue(value))
                    } else if (isSensitiveHeaderName(key)) {
                        headers.add(key, redactSecretValue(value))
                    }
                }
            }
            transport.getStringOrNull("path")?.let { path ->
                if (path.isNotEmpty() && path != "/") {
                    transport.addProperty("path", "/[REDACTED_PATH]")
                    redactedPathsAndUrls += 1
                }
            }
            transport.getStringOrNull("service_name")?.let { svc ->
                if (svc.isNotEmpty()) {
                    transport.addProperty("service_name", "[REDACTED_SERVICE_NAME]")
                    redactedPathsAndUrls += 1
                }
            }
            redactGenericObject(transport, skipKeys = setOf("host", "headers", "path", "service_name"))
        }

        private fun redactHeaderHostValue(value: JsonElement): JsonElement {
            return when {
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                    val mapped = mapHost(value.asString)
                    JsonPrimitive(mapped)
                }
                value.isJsonArray -> {
                    val out = JsonArray()
                    value.asJsonArray.forEach { item ->
                        if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                            out.add(mapHost(item.asString))
                        } else {
                            out.add(item)
                        }
                    }
                    out
                }
                else -> value
            }
        }

        private fun redactObfs(obfs: JsonObject) {
            for ((key, value) in obfs.entrySet().toList()) {
                val lower = key.lowercase(Locale.ROOT)
                when {
                    lower == "password" || lower in credentialKeys -> obfs.add(key, redactSecretValue(value))
                    lower == "host" && value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                        val mapped = mapHost(value.asString)
                        if (mapped != value.asString) obfs.addProperty(key, mapped)
                    }
                }
            }
        }

        private fun redactDns(dns: JsonObject) {
            dns.getAsJsonArrayOrNull("servers")?.forEach { el ->
                val srv = el.asJsonObjectOrNull() ?: return@forEach
                val type = srv.getStringOrNull("type")?.lowercase(Locale.ROOT).orEmpty()
                remapTagField(srv, "detour")
                if (type == "hosts") {
                    srv.getAsJsonObjectOrNull("predefined")?.let { predefined ->
                        redactPredefinedHosts(predefined)
                    }
                } else {
                    srv.getStringOrNull("server")?.let { host ->
                        val mapped = mapDnsServerHost(host)
                        if (mapped != host) srv.addProperty("server", mapped)
                    }
                    srv.getStringOrNull("path")?.let { path ->
                        val cleanedPath = redactDnsPath(path)
                        if (cleanedPath != path) srv.addProperty("path", cleanedPath)
                    }
                    srv.getStringOrNull("address")?.let { addr ->
                        val cleanedAddr = redactDnsAddressUrl(addr)
                        if (cleanedAddr != addr) srv.addProperty("address", cleanedAddr)
                    }
                }
                srv.getAsJsonObjectOrNull("tls")?.let { tls ->
                    tls.getStringOrNull("server_name")?.let { sni ->
                        val lower = sni.trim().lowercase(Locale.ROOT)
                        if (lower.isNotEmpty() && lower !in publicDnsHosts) {
                            tls.addProperty("server_name", mapDnsServerHost(sni))
                        }
                    }
                    tls.getAsJsonObjectOrNull("ech")?.let { ech ->
                        for ((key, value) in ech.entrySet().toList()) {
                            if (key.lowercase(Locale.ROOT) in echSecretKeys) {
                                ech.add(key, redactSecretValue(value))
                            }
                        }
                    }
                }
                srv.getAsJsonObjectOrNull("headers")?.let { headers ->
                    for ((key, value) in headers.entrySet().toList()) {
                        if (isSensitiveHeaderName(key)) {
                            headers.add(key, redactSecretValue(value))
                        }
                    }
                }
                redactGenericObject(
                    srv,
                    skipKeys = setOf("detour", "predefined", "server", "path", "address", "tls", "headers"),
                )
            }
            dns.getAsJsonArrayOrNull("rules")?.forEach { el ->
                val rule = el.asJsonObjectOrNull() ?: return@forEach
                redactRuleMatchServers(rule)
                redactGenericObject(rule, skipKeys = setOf("domain", "ip_cidr"))
            }
        }

        private fun redactPredefinedHosts(predefined: JsonObject) {
            val replacement = LinkedHashMap<String, JsonElement>()
            for ((rawKey, value) in predefined.entrySet().toList()) {
                val lowerKey = rawKey.trim().lowercase(Locale.ROOT)
                val newKey = if (lowerKey in publicDnsBootstrapHosts) {
                    rawKey
                } else {
                    mapHost(rawKey)
                }
                val newValue = when {
                    value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                        val ip = value.asString
                        if (lowerKey in publicDnsBootstrapHosts && ip.lowercase(Locale.ROOT) in publicDnsHosts) {
                            value
                        } else {
                            JsonPrimitive(mapHost(ip))
                        }
                    }
                    value.isJsonArray -> {
                        val out = JsonArray()
                        value.asJsonArray.forEach { item ->
                            if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                                val ip = item.asString
                                if (lowerKey in publicDnsBootstrapHosts && ip.lowercase(Locale.ROOT) in publicDnsHosts) {
                                    out.add(ip)
                                } else {
                                    out.add(mapHost(ip))
                                }
                            } else {
                                out.add(item)
                            }
                        }
                        out
                    }
                    else -> value
                }
                replacement[newKey] = newValue
            }
            predefined.keySet().toList().forEach { predefined.remove(it) }
            replacement.forEach { (k, v) -> predefined.add(k, v) }
        }

        private fun redactDnsPath(path: String): String {
            val trimmed = path.trim()
            if (trimmed in publicDnsPaths) return path
            redactedPathsAndUrls += 1
            return if (trimmed.startsWith("/dns-query")) {
                "/dns-query/[REDACTED]"
            } else {
                "/[REDACTED_PATH]"
            }
        }

        private fun redactDnsAddressUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == "local" || trimmed == "hosts" || trimmed == "fakeip") return raw
            if (!trimmed.contains("://")) {
                return mapDnsServerHost(trimmed)
            }
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme ?: return raw
                val host = uri.host ?: return SendLog.redactLogText(raw)
                val mappedHost = mapDnsServerHost(host)
                val portPart = if (uri.port != -1) ":${uri.port}" else ""
                val rawPath = uri.rawPath.orEmpty()
                val cleanedPath = if (rawPath in publicDnsPaths) rawPath else redactDnsPath(rawPath)
                val queryPart = if (!uri.rawQuery.isNullOrEmpty()) {
                    redactedPathsAndUrls += 1
                    "?[REDACTED]"
                } else {
                    ""
                }
                if (uri.rawUserInfo != null) {
                    redactedCredentials += 1
                }
                "$scheme://$mappedHost$portPart$cleanedPath$queryPart"
            } catch (_: Exception) {
                redactedPathsAndUrls += 1
                "[REDACTED_URL]"
            }
        }

        private fun redactRoute(route: JsonObject) {
            remapTagField(route, "final")
            remapTagField(route, "default_domain_resolver")
            route.getAsJsonArrayOrNull("rules")?.forEach { el ->
                val rule = el.asJsonObjectOrNull() ?: return@forEach
                remapTagField(rule, "outbound")
                redactRuleMatchServers(rule)
                redactGenericObject(rule, skipKeys = setOf("outbound", "domain", "ip_cidr"))
            }
            route.getAsJsonArrayOrNull("rule_set")?.forEach { el ->
                val rs = el.asJsonObjectOrNull() ?: return@forEach
                remapTagField(rs, "download_detour")
                for (pathKey in listOf("path", "initial_path")) {
                    rs.getStringOrNull(pathKey)?.let { p ->
                        val normalized = normalizeAndroidPath(p)
                        if (normalized != p) {
                            rs.addProperty(pathKey, normalized)
                            redactedPathsAndUrls += 1
                        }
                    }
                }
                rs.getStringOrNull("url")?.let { url ->
                    val cleaned = redactRuleSetUrl(url)
                    if (cleaned != url) rs.addProperty("url", cleaned)
                }
                redactGenericObject(rs, skipKeys = setOf("download_detour", "path", "initial_path", "url"))
            }
        }

        private fun redactRuleMatchServers(rule: JsonObject) {
            for (field in listOf("domain", "ip_cidr")) {
                val el = rule.get(field) ?: continue
                when {
                    el.isJsonPrimitive && el.asJsonPrimitive.isString -> {
                        val mapped = mapMatchingHostOrCidr(el.asString)
                        if (mapped != el.asString) rule.addProperty(field, mapped)
                    }
                    el.isJsonArray -> {
                        val arr = el.asJsonArray
                        for (i in 0 until arr.size()) {
                            val item = arr.get(i)
                            if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                                val mapped = mapMatchingHostOrCidr(item.asString)
                                if (mapped != item.asString) arr.set(i, JsonPrimitive(mapped))
                            }
                        }
                    }
                }
            }
        }

        private fun redactRuleSetUrl(raw: String): String {
            return try {
                val uri = URI(raw.trim())
                val scheme = uri.scheme ?: return raw
                val host = uri.host ?: return raw
                val isPublicHost = host.lowercase(Locale.ROOT) in publicRuleSetHosts
                val mappedHost = if (isPublicHost) host else mapRuleSetHost(host)
                val portPart = if (uri.port != -1) ":${uri.port}" else ""
                val rawPath = uri.rawPath.orEmpty()
                val cleanedPath = if (isPublicHost) {
                    rawPath
                } else {
                    val ext = fileExtensionRegex.find(rawPath)?.value.orEmpty()
                    redactedPathsAndUrls += 1
                    "/[REDACTED_PATH]$ext"
                }
                val hasQuery = !uri.rawQuery.isNullOrEmpty()
                if (hasQuery) redactedPathsAndUrls += 1
                if (uri.rawUserInfo != null) redactedCredentials += 1
                val queryPart = if (hasQuery) "?[REDACTED]" else ""
                "$scheme://$mappedHost$portPart$cleanedPath$queryPart"
            } catch (_: Exception) {
                redactedPathsAndUrls += 1
                "[REDACTED_URL]"
            }
        }

        private fun remapTagField(obj: JsonObject, key: String) {
            val value = obj.get(key) ?: return
            when {
                value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                    val mapped = remapTag(value.asString, countUsage = false)
                    if (mapped != value.asString) obj.addProperty(key, mapped)
                }
                value.isJsonObject -> {
                    val sub = value.asJsonObject
                    sub.getStringOrNull("tag")?.let { tag ->
                        val mapped = remapTag(tag, countUsage = false)
                        if (mapped != tag) sub.addProperty("tag", mapped)
                    }
                }
            }
        }

        private fun redactGenericObject(obj: JsonObject, skipKeys: Set<String> = emptySet()) {
            for ((key, value) in obj.entrySet().toList()) {
                if (key in skipKeys) continue
                val lower = key.lowercase(Locale.ROOT)
                when {
                    lower == "users" && value.isJsonArray -> {
                        redactUsersArray(value.asJsonArray)
                    }
                    lower == "protect_path" && value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                        val normalized = normalizeAndroidPath(value.asString)
                        if (normalized != value.asString) {
                            obj.addProperty(key, normalized)
                            redactedPathsAndUrls += 1
                        }
                    }
                    lower == "path" && value.isJsonPrimitive && value.asJsonPrimitive.isString -> {
                        val v = value.asString
                        val normalized = normalizeAndroidPath(v)
                        if (normalized != v) {
                            obj.addProperty(key, normalized)
                            redactedPathsAndUrls += 1
                        }
                    }
                    lower in credentialKeys -> {
                        obj.add(key, redactSecretValue(value))
                    }
                    lower == "headers" && value.isJsonObject -> {
                        val headers = value.asJsonObject
                        for ((hk, hv) in headers.entrySet().toList()) {
                            if (isSensitiveHeaderName(hk)) {
                                headers.add(hk, redactSecretValue(hv))
                            }
                        }
                    }
                    else -> redactGenericElement(value)
                }
            }
        }

        private fun redactUsersArray(users: JsonArray) {
            for (i in 0 until users.size()) {
                val item = users.get(i)
                when {
                    item.isJsonObject -> {
                        val userObj = item.asJsonObject
                        for ((uk, uv) in userObj.entrySet().toList()) {
                            if (uk.lowercase(Locale.ROOT) in userSecretKeys) {
                                userObj.add(uk, redactSecretValue(uv))
                            } else {
                                redactGenericElement(uv)
                            }
                        }
                    }
                    item.isJsonPrimitive && item.asJsonPrimitive.isString && item.asString.isNotEmpty() -> {
                        users.set(i, JsonPrimitive("[REDACTED]"))
                        redactedCredentials += 1
                    }
                }
            }
        }

        private fun redactGenericElement(el: JsonElement) {
            when {
                el.isJsonObject -> redactGenericObject(el.asJsonObject)
                el.isJsonArray -> el.asJsonArray.forEach { redactGenericElement(it) }
            }
        }

        private fun redactSecretValue(value: JsonElement): JsonElement {
            return when {
                value.isJsonNull -> value
                value.isJsonPrimitive -> {
                    val prim = value.asJsonPrimitive
                    if (prim.isString) {
                        val text = prim.asString
                        if (text.isEmpty()) {
                            value
                        } else if (anyPemRegex.containsMatchIn(text)) {
                            redactedCredentials += 1
                            JsonPrimitive("[REDACTED_PEM]")
                        } else {
                            redactedCredentials += 1
                            JsonPrimitive("[REDACTED]")
                        }
                    } else {
                        redactedCredentials += 1
                        JsonPrimitive("[REDACTED]")
                    }
                }
                value.isJsonArray -> {
                    val arr = value.asJsonArray
                    if (arr.size() == 0) {
                        value
                    } else {
                        val joined = arr.joinToString("\n") {
                            if (it.isJsonPrimitive && it.asJsonPrimitive.isString) it.asString else ""
                        }
                        redactedCredentials += 1
                        val marker = if (anyPemRegex.containsMatchIn(joined)) "[REDACTED_PEM]" else "[REDACTED]"
                        JsonArray().apply { add(marker) }
                    }
                }
                value.isJsonObject -> {
                    if (value.asJsonObject.size() == 0) {
                        value
                    } else {
                        redactedCredentials += 1
                        JsonPrimitive("[REDACTED]")
                    }
                }
                else -> value
            }
        }

        fun finalSafetyPass(root: JsonObject) {
            scrubStringsInElement(root)
        }

        fun scrubElementFallback(el: JsonElement): JsonElement {
            scrubStringsInElement(el)
            return el
        }

        private fun scrubStringsInElement(el: JsonElement) {
            when {
                el.isJsonObject -> {
                    val obj = el.asJsonObject
                    for ((k, v) in obj.entrySet().toList()) {
                        if (v.isJsonPrimitive && v.asJsonPrimitive.isString) {
                            val original = v.asString
                            val scrubbed = scrubString(original)
                            if (scrubbed != original) {
                                obj.addProperty(k, scrubbed)
                            }
                        } else {
                            scrubStringsInElement(v)
                        }
                    }
                }
                el.isJsonArray -> {
                    val arr = el.asJsonArray
                    for (i in 0 until arr.size()) {
                        val item = arr.get(i)
                        if (item.isJsonPrimitive && item.asJsonPrimitive.isString) {
                            val original = item.asString
                            val scrubbed = scrubString(original)
                            if (scrubbed != original) {
                                arr.set(i, JsonPrimitive(scrubbed))
                            }
                        } else {
                            scrubStringsInElement(item)
                        }
                    }
                }
            }
        }

        private fun scrubString(input: String): String {
            if (input.isEmpty()) return input
            var out = input
            if (pemBlockRegex.containsMatchIn(out)) {
                out = pemBlockRegex.replace(out, "[REDACTED_PEM]")
                redactedCredentials += 1
            }
            if (ageSecretRegex.containsMatchIn(out)) {
                out = ageSecretRegex.replace(out, "[REDACTED_AGE_SECRET_KEY]")
                redactedCredentials += 1
            }
            if (urlAuthRegex.containsMatchIn(out)) {
                out = urlAuthRegex.replace(out, "$1$2:[REDACTED]@")
                redactedCredentials += 1
            }
            if (bearerRegex.containsMatchIn(out)) {
                out = bearerRegex.replace(out, "$1 [REDACTED]")
                redactedCredentials += 1
            }
            if (basicRegex.containsMatchIn(out)) {
                out = basicRegex.replace(out, "$1[REDACTED]")
                redactedCredentials += 1
            }
            return out
        }

        private fun JsonObject.getAsJsonObjectOrNull(key: String): JsonObject? {
            val el = get(key) ?: return null
            return if (el.isJsonObject) el.asJsonObject else null
        }

        private fun JsonObject.getAsJsonArrayOrNull(key: String): JsonArray? {
            val el = get(key) ?: return null
            return if (el.isJsonArray) el.asJsonArray else null
        }

        private fun JsonObject.getStringOrNull(key: String): String? {
            val el = get(key) ?: return null
            return if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString else null
        }

        private fun JsonElement.asJsonObjectOrNull(): JsonObject? {
            return if (isJsonObject) asJsonObject else null
        }
    }
}
