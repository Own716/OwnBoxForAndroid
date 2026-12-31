package io.nekohasekai.sagernet.route

import android.content.Context
import io.nekohasekai.sagernet.R
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.InflaterInputStream

object RuleSets {
    const val ADBLOCK_TAG = "throne-adblocksingbox"
    const val ADBLOCK_URL = "https://raw.githubusercontent.com/217heidai/adblockfilters/main/rules/adblocksingbox.srs"

    const val MIRROR_GITHUB = 0
    const val MIRROR_CLOUDFLARE = 1
    const val MIRROR_GCORE = 2
    const val MIRROR_QUANTIL = 3
    const val MIRROR_FASTLY = 4
    const val MIRROR_CDN = 5

    // A comma is valid in a URL. Preserve it inside query values, while accepting
    // legacy comma-separated lists (including pasted URLs).
    private val nextEntry = Regex(""",\s*(?=(?:(?:rsip|rssite):)?https?://|local:|geo(?:site|ip)[:-])""", RegexOption.IGNORE_CASE)
    fun entries(text: String): List<String> = buildList {
        fun appendEntry(value: String) {
            if (isUrl(value)) add(value.trim())
            else value.split(',').map { it.trim() }.filterTo(this) { it.isNotEmpty() }
        }
        for (line in text.lineSequence()) {
            var start = 0
            for (separator in nextEntry.findAll(line)) {
                val part = line.substring(start, separator.range.first)
                if (separator.value == "," && '?' in part && isUrl(part)) continue
                appendEntry(part)
                start = separator.range.last + 1
            }
            appendEntry(line.substring(start))
        }
    }

    fun isRemoteLink(entry: String): Boolean {
        val parsed = cleanUrl(entry).toHttpUrlOrNull() ?: return false
        return parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty()
    }

    /** Strips optional legacy `rsip:` / `rssite:` prefixes. */
    fun cleanUrl(entry: String): String {
        val trimmed = entry.trim()
        return when {
            trimmed.startsWith("rsip:", ignoreCase = true) -> trimmed.substring(5).trim()
            trimmed.startsWith("rssite:", ignoreCase = true) -> trimmed.substring(7).trim()
            else -> trimmed
        }
    }

    /** An http(s) URL (optionally prefixed with `rsip:` / `rssite:`) whose file name contains ".srs" or ".json" or is a valid web URL. */
    fun isUrl(entry: String): Boolean {
        val cleaned = cleanUrl(entry)
        val parts = UrlText.parse(cleaned) ?: return false
        if (parts.scheme != "http" && parts.scheme != "https") return false
        val fn = UrlText.fileName(cleaned).lowercase()
        return fn.contains(".srs") || fn.contains(".json") || fn.contains(".dat") || (parts.host.contains(".") && cleaned.contains("/"))
    }

    private val NON_IP_DIRS = setOf("geosite", "domain", "domains", "domainset", "non_ip", "non-ip")
    private val IP_DIRS = setOf("geoip", "ip", "ips", "ipcidr", "ip-cidr", "ip_cidr", "cidr", "asn")
    private val IP_TOKENS = setOf("geoip", "ip", "ipcidr", "cidr", "ipv4", "ipv6", "asn")

    private fun explicitIpKind(entry: String): Boolean? {
        val e = entry.trim().lowercase()
        if (e.startsWith("rsip:") || e.startsWith("geoip-") || e.startsWith("geoip:")) return true
        if (e.startsWith("rssite:") || e.startsWith("geosite-") || e.startsWith("geosite:")) return false
        return null
    }

    /**
     * Determines whether a rule-set entry represents an IP rule-set (`geoip` / `/ip/` / `*-ip.srs`)
     * vs a domain/general rule-set using explicit prefixes, directory segments, and filename tokens.
     */
    fun isIpEntry(entry: String, resolvedUrl: String = ""): Boolean {
        explicitIpKind(entry)?.let { return it }
        val target = resolvedUrl.ifEmpty { cleanUrl(entry) }.trim()
        val noQuery = target.substringBefore('#').substringBefore('?')
        val parsed = UrlText.parse(noQuery)
        val rawSegments = if (parsed != null && (parsed.scheme == "http" || parsed.scheme == "https")) {
            val pathSegs = parsed.path.split('/').filter { it.isNotEmpty() }.map { UrlText.percentDecode(it).lowercase() }
            when {
                (parsed.host == "raw.githubusercontent.com" || parsed.host == "github.com") &&
                    pathSegs.size > 5 && pathSegs[2] == "refs" -> pathSegs.drop(5)
                (parsed.host == "raw.githubusercontent.com" || parsed.host == "github.com") &&
                    pathSegs.size > 3 -> pathSegs.drop(3)
                parsed.host.endsWith(".jsdelivr.net") &&
                    pathSegs.firstOrNull() == "gh" && pathSegs.size > 3 -> pathSegs.drop(3)
                else -> pathSegs
            }
        } else {
            val localPath = noQuery
                .replace(Regex("^(?:local:|file://)", RegexOption.IGNORE_CASE), "")
                .replace('\\', '/')
            localPath.split('/').filter { it.isNotEmpty() }.map { it.lowercase() }
        }
        if (rawSegments.isEmpty()) return false

        for (dir in rawSegments.dropLast(1).asReversed()) {
            if (dir in NON_IP_DIRS) return false
            if (dir in IP_DIRS) return true
        }

        val fileName = rawSegments.last()
        val stem = when {
            fileName.endsWith(".srs") -> fileName.removeSuffix(".srs")
            fileName.endsWith(".json") -> fileName.removeSuffix(".json")
            fileName.endsWith(".dat") -> fileName.removeSuffix(".dat")
            else -> fileName
        }
        if (stem.startsWith("geosite-") || stem.startsWith("geosite_")) return false
        if (stem == "noip" || stem == "no-ip" || stem == "no_ip" || stem.startsWith("non_ip") || stem.startsWith("non-ip")) {
            return false
        }
        if (stem.startsWith("geoip")) return true
        val tokens = stem.split('-', '_', '.').filter { it.isNotEmpty() }
        return tokens.any { it in IP_TOKENS }
    }

    /**
     * Content-first IP rule-set detection: honors explicit prefixes, then checks downloaded/local
     * rule-set contents via `Libcore.inspectRuleSetKind`, falling back to [isIpEntry] when empty/missing.
     */
    fun isIpRuleSet(entry: String, resolvedUrlOrPath: String = "", tag: String = ""): Boolean {
        explicitIpKind(entry)?.let { return it }
        val target = resolvedUrlOrPath.ifEmpty { cleanUrl(entry) }.trim()
        val effectiveTag = tag.ifBlank { tagFor(entry) }
        val kind = runCatching { libcore.Libcore.inspectRuleSetKind(effectiveTag, target) }
            .getOrDefault(libcore.Libcore.RuleSetKindUnknown)
        return when (kind) {
            libcore.Libcore.RuleSetKindPureIP -> true
            libcore.Libcore.RuleSetKindNonIPOrMixed -> false
            else -> isIpEntry(entry, target)
        }
    }

    /**
     * The rule-set tag of a rule_set entry: catalog names are normalized (`:` -> `-`);
     * URLs become `<file with .srs/-json>-<crc32 of the URL>`.
     */
    fun tagFor(entry: String): String {
        val e = entry.trim()
        if (!isUrl(e)) return e.replace(':', '-')
        val cleaned = cleanUrl(e)
        val crc = CRC32().apply { update(cleaned.toByteArray(Charsets.UTF_8)) }.value
        val rawBase = UrlText.fileName(cleaned).ifEmpty { "ruleset" }
            .replace(".srs", "-srs", ignoreCase = true)
            .replace(".json", "-json", ignoreCase = true)
        val base = rawBase.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "$base-" + java.lang.Long.toHexString(crc).padStart(8, '0')
    }

    /**
     * Checks whether a cached `.srs` / rule-set file actually contains rules, rejecting the empty
     * `PlainRuleSet{}` placeholder created by Go `prepareRemoteRuleSets` to avoid blocking VPN start.
     */
    fun isPopulatedSrsCache(file: File): Boolean {
        if (!file.isFile) return false
        val len = file.length()
        if (len <= 0L) return false
        if (len > 128L) return true
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size >= 4 &&
                bytes[0] == 0x53.toByte() &&
                bytes[1] == 0x52.toByte() &&
                bytes[2] == 0x53.toByte()
            ) {
                InflaterInputStream(ByteArrayInputStream(bytes, 4, bytes.size - 4)).use { inflater ->
                    readUnsignedVarint(inflater) > 0L
                }
            } else {
                bytes.size > 2
            }
        }.getOrDefault(false)
    }

    private fun readUnsignedVarint(input: InputStream): Long {
        var value = 0L
        var shift = 0
        while (shift < 64) {
            val b = input.read()
            if (b < 0) return 0L
            value = value or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return value
            shift += 7
        }
        return 0L
    }

    /** Looks up the first populated `.srs` cache file matching any supported tag filename variant. */
    fun findCachedSrsFile(srsDir: File, entry: String): File? {
        val tag = tagFor(entry)
        val candidates = LinkedHashSet<String>()
        candidates.add("$tag.srs")
        candidates.add("${tag.replace(':', '_')}.srs")
        if (entry.contains(':') || tag.startsWith("geoip-") || tag.startsWith("geosite-")) {
            candidates.add("${tag.replaceFirst('-', '_')}.srs")
        }
        val rawSafe = entry.trim().replace(Regex("[:/\\\\?&=]"), "_")
        if (rawSafe.isNotEmpty()) {
            candidates.add("$rawSafe.srs")
        }
        for (name in candidates) {
            val candidate = File(srsDir, name)
            if (isPopulatedSrsCache(candidate)) return candidate
        }
        return null
    }

    /** A rule-set name as is; an .srs URL as its file name. */
    fun shortName(entry: String): String {
        val e = entry.trim()
        if (isUrl(e)) {
            val cleaned = cleanUrl(e)
            return UrlText.fileName(cleaned).ifEmpty {
                UrlText.parse(cleaned)?.path?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
                    ?: cleaned
            }
        }
        return e
    }

    /** Where a rule-set comes from: "owner/repo" for GitHub/jsDelivr gh files, else the host. */
    fun source(url: String): String {
        val cleaned = cleanUrl(url)
        val parts = UrlText.parse(cleaned) ?: return cleaned
        val host = parts.host
        if (host.isEmpty()) return cleaned
        val segments = parts.path.split('/').filter { it.isNotEmpty() }.map { UrlText.percentDecode(it) }
        if ((host == "raw.githubusercontent.com" || host == "github.com") && segments.size >= 2) {
            return "${segments[0]}/${segments[1]}"
        }
        if (host.endsWith(".jsdelivr.net") && segments.firstOrNull()?.equals("gh", ignoreCase = true) == true && segments.size >= 3) {
            return "${segments[1]}/${segments[2].substringBefore('@')}"
        }
        return host
    }

    /** Parses and validates a single HTTPS remote rule-set link without embedded credentials. */
    fun parseSingleRemoteLink(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || '\n' in trimmed || '\r' in trimmed) return null
        if (entries(trimmed).size != 1) return null
        return trimmed.takeIf { isRemoteLink(it) }
    }

    /** Returns whether [target] is present as an exact rule-set entry in [rulesetText]. */
    fun containsEntry(rulesetText: String, target: String): Boolean {
        val needle = target.trim()
        return needle.isNotEmpty() && needle in entries(rulesetText)
    }

    /** Replaces exact trimmed [oldEntry] with trimmed [newEntry] in place, preserving order and deduplicating. */
    fun replaceEntry(items: List<String>, oldEntry: String, newEntry: String): List<String> {
        val oldTrimmed = oldEntry.trim()
        val newTrimmed = newEntry.trim()
        val result = LinkedHashSet<String>(items.size)
        for (item in items) {
            val trimmed = item.trim()
            if (trimmed.isEmpty()) continue
            result.add(if (trimmed == oldTrimmed) newTrimmed else trimmed)
        }
        return result.toList()
    }

    /** Replaces [oldEntry] with [newEntry] inside a serialized rule-set text, or returns null if absent. */
    fun replaceInRulesetText(rulesetText: String, oldEntry: String, newEntry: String): String? {
        val oldTrimmed = oldEntry.trim()
        if (oldTrimmed.isEmpty()) return null
        val current = entries(rulesetText)
        if (oldTrimmed !in current) return null
        return replaceEntry(current, oldTrimmed, newEntry).joinToString("\n")
    }

    /** Compact display label for collapsed previews: short name plus source for remote URLs. */
    fun previewLabel(entry: String): String {
        val e = entry.trim()
        if (!isUrl(e)) return e
        val name = shortName(e)
        val src = source(e)
        return if (src.isEmpty() || src.equals(name, ignoreCase = true)) name else "$name · $src"
    }

    /** Rewrites raw.githubusercontent.com URLs through the chosen jsDelivr mirror. */
    fun mirrorLink(url: String, mirror: Int): String {
        if (mirror == MIRROR_GITHUB) return url
        val parts = UrlText.parse(url) ?: return url
        if (parts.host != "raw.githubusercontent.com") return url
        val sb = StringBuilder(
            when (mirror) {
                MIRROR_GCORE -> "https://gcore.jsdelivr.net/gh"
                MIRROR_QUANTIL -> "https://quantil.jsdelivr.net/gh"
                MIRROR_FASTLY -> "https://fastly.jsdelivr.net/gh"
                MIRROR_CDN -> "https://cdn.jsdelivr.net/gh"
                else -> "https://testingcf.jsdelivr.net/gh"
            }
        )
        var index = 0
        for (segment in parts.path.split('/')) {
            if (segment.isEmpty()) continue
            sb.append(if (index == 2) '@' else '/').append(segment)
            index++
        }
        return sb.toString()
    }

    /**
     * Normalizes user-configured `rulesUpdateInterval` into a valid sing-box Go duration string
     * (e.g. `"30m"`, `"1h"`, `"24h"`), or `null` when auto-update is disabled (`"0"` / blank).
     */
    fun normalizeUpdateInterval(raw: String?): String? {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty() || t == "0" || t == "-1" || t.equals("off", true) || t.equals("false", true)) {
            return null
        }
        // Pure number -> treat as minutes (e.g. "30" -> "30m", "60" -> "60m")
        val asLong = t.toLongOrNull()
        if (asLong != null) {
            return if (asLong <= 0L) null else "${asLong}m"
        }
        // Convert days ("1d", "3d") to hours ("24h", "72h") for Go duration compatibility
        if (t.endsWith("d", ignoreCase = true)) {
            val days = t.dropLast(1).trim().toLongOrNull()
            if (days != null && days > 0L) return "${days * 24L}h"
        }
        if (t.matches(Regex("^\\d+[smhSMH]$"))) {
            val num = t.dropLast(1).toLongOrNull() ?: return null
            if (num <= 0L) return null
            return t.lowercase()
        }
        return t
    }

    /** Formats `rulesUpdateInterval` into a human-readable string for UI summaries and subtitles. */
    fun formatUpdateInterval(context: Context, raw: String?): String {
        val normalized = normalizeUpdateInterval(raw)
            ?: return context.getString(R.string.rule_set_auto_update_off)
        val unit = normalized.last().lowercaseChar()
        val value = normalized.dropLast(1).toLongOrNull()
        if (value != null) {
            return when (unit) {
                'm' -> if (value % 60L == 0L && value >= 60L) {
                    context.getString(R.string.rule_set_auto_update_every_hours, value / 60L)
                } else {
                    context.getString(R.string.rule_set_auto_update_every_minutes, value)
                }
                'h' -> context.getString(R.string.rule_set_auto_update_every_hours, value)
                's' -> if (value % 3600L == 0L && value >= 3600L) {
                    context.getString(R.string.rule_set_auto_update_every_hours, value / 3600L)
                } else if (value % 60L == 0L && value >= 60L) {
                    context.getString(R.string.rule_set_auto_update_every_minutes, value / 60L)
                } else {
                    normalized
                }
                else -> normalized
            }
        }
        return normalized
    }
}
