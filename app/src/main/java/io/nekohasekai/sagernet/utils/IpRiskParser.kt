package io.nekohasekai.sagernet.utils

import java.util.Locale

enum class IpRiskSeverity(
    val zhLabel: String,
    val colorHex: String,
    val badgeBgLightHex: String,
    val badgeBgDarkHex: String,
) {
    LOW("低风险", "#16A34A", "#E8F7EE", "#163324"),
    MEDIUM("中度风险", "#D97706", "#FEF3C7", "#3B2A12"),
    HIGH("高风险", "#EA580C", "#FFEDD5", "#3D1F12"),
    VERY_HIGH("极高风险", "#DC2626", "#FEE2E2", "#3E1619"),
}

enum class IpRiskGroup {
    DATACENTER,
    BLACKLIST,
    PROXY,
}

data class IpRiskCheckItem(
    val group: IpRiskGroup,
    val key: String,
    val label: String,
    val hit: Boolean?,
)

data class IpRiskReport(
    val ip: String,
    val score: Int,
    val severity: IpRiskSeverity,
    val country: String,
    val countryCode: String,
    val countryFlag: String,
    val region: String,
    val city: String,
    val asn: String,
    val isp: String,
    val org: String,
    val hostname: String,
    val checks: List<IpRiskCheckItem>,
    val analysisNote: String,
    val source: String = "Scamalytics",
    val queryTimestamp: Long = System.currentTimeMillis(),
)

object IpRiskParser {

    private val COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val SCORE_REGEX = Regex("""Fraud Score:\s*(\d+)""")
    private val JSON_SCORE_REGEX = Regex("\"score\"\\s*:\\s*\"(\\d+)\"")
    private val JSON_RISK_REGEX = Regex("\"risk\"\\s*:\\s*\"([^\"]+)\"")
    private val PANEL_RISK_REGEX = Regex("""class="panel_title[^"]*"[^>]*>([^<]+)<""")
    private val ROW_REGEX = Regex(
        """<th\s+class="title[^"]*"[^>]*>([\s\S]*?)</th>|<th>([\s\S]*?)</th>\s*<td[^>]*>([\s\S]*?)</td>"""
    )
    private val TAG_REGEX = Regex("""<[^>]+>""")
    private val SPACE_REGEX = Regex("""\s+""")
    private val PANEL_BODY_REGEX = Regex("""<div class="panel_body">([\s\S]*?)</div>""")

    private val CANONICAL_DC_PROXY = listOf(
        "Datacenter" to "数据中心",
        "Residential Proxy" to "住宅代理",
    )

    private val CANONICAL_BLACKLISTS = listOf(
        "Firehol" to "Firehol",
        "IP2ProxyLite" to "IP2ProxyLite",
        "IPsum" to "IPsum",
        "Spamhaus" to "Spamhaus",
        "X4Bnet Spambot" to "X4Bnet Spambot",
    )

    private val CANONICAL_PROXY_TYPES = listOf(
        "Anonymizing VPN" to "匿名 VPN",
        "Tor Exit Node" to "Tor 出口节点",
        "Server" to "服务器",
        "Public Proxy" to "公共代理",
        "Web Proxy" to "Web 代理",
        "Search Engine Robot" to "搜索引擎爬虫",
    )

    private val HTML_ENTITIES = mapOf(
        "&amp;" to "&",
        "&nbsp;" to " ",
        "&lt;" to "<",
        "&gt;" to ">",
        "&quot;" to "\"",
        "&#39;" to "'",
        "&rsquo;" to "’",
    )

    fun normalizeCountryCode(raw: String?): String {
        val code = raw?.trim()?.uppercase(Locale.US)?.let {
            if (it == "UK") "GB" else it
        }.orEmpty()
        if (code == "XX") return ""
        return if (code.length == 2 && code[0] in 'A'..'Z' && code[1] in 'A'..'Z') code else ""
    }

    /**
     * Authoritative GeoIP databases always win over edge/trace guesses such as Cloudflare `loc=`.
     */
    fun resolvePreferredCountryCode(dbCountryCode: String?, traceCountryCode: String?): String {
        val db = normalizeCountryCode(dbCountryCode)
        if (db.isNotEmpty()) return db
        return normalizeCountryCode(traceCountryCode)
    }

    fun countryCodeToFlagEmoji(countryCode: String?): String {
        val code = normalizeCountryCode(countryCode)
        if (code.isEmpty()) return "🌐"
        val first = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
        val second = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }

    fun parseScamalyticsHtml(ip: String, html: String): IpRiskReport? {
        if (html.isBlank()) return null
        val body = COMMENT_REGEX.replace(html, "")
        val rawScore = SCORE_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: JSON_SCORE_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: return null
        val score = rawScore.toIntOrNull()?.coerceIn(0, 100) ?: return null

        val riskText = JSON_RISK_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: PANEL_RISK_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: ""
        val severity = parseSeverity(riskText, score)

        val info = LinkedHashMap<String, String>()
        val parsedChecks = LinkedHashMap<Pair<IpRiskGroup, String>, Boolean?>()
        var section = ""

        for (match in ROW_REGEX.findAll(body)) {
            val sectionTitle = match.groups[1]?.value
            if (sectionTitle != null) {
                section = cleanHtmlText(sectionTitle).lowercase(Locale.US)
                continue
            }
            val name = cleanHtmlText(match.groups[2]?.value.orEmpty())
            val value = cleanHtmlText(match.groups[3]?.value.orEmpty())
            if (name.isEmpty() || value.isEmpty()) continue

            val group = when {
                section == "datacenter" -> IpRiskGroup.DATACENTER
                section == "external blacklists" -> IpRiskGroup.BLACKLIST
                section == "proxies" -> IpRiskGroup.PROXY
                section == "residential proxy" && name == "Residential Proxy" -> IpRiskGroup.DATACENTER
                else -> null
            }

            if (group == null) {
                if (!value.equals("n/a", ignoreCase = true) && !info.containsKey(name)) {
                    info[name] = value
                }
                continue
            }

            val hit = when (value.lowercase(Locale.US)) {
                "yes" -> true
                "no" -> false
                else -> null
            }
            parsedChecks[group to name] = hit
        }

        val serverHit = parsedChecks[IpRiskGroup.PROXY to "Server"] == true
        if (serverHit && parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] == null) {
            parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] = true
        }

        val orderedChecks = buildList {
            for ((key, label) in CANONICAL_DC_PROXY) {
                add(IpRiskCheckItem(IpRiskGroup.DATACENTER, key, label, parsedChecks[IpRiskGroup.DATACENTER to key]))
            }
            for ((key, label) in CANONICAL_BLACKLISTS) {
                add(IpRiskCheckItem(IpRiskGroup.BLACKLIST, key, label, parsedChecks[IpRiskGroup.BLACKLIST to key]))
            }
            for ((key, label) in CANONICAL_PROXY_TYPES) {
                add(IpRiskCheckItem(IpRiskGroup.PROXY, key, label, parsedChecks[IpRiskGroup.PROXY to key]))
            }
        }

        val rawAsn = info["ASN"].orEmpty().trim()
        val asn = when {
            rawAsn.isEmpty() -> ""
            rawAsn.startsWith("AS", ignoreCase = true) -> rawAsn.uppercase(Locale.US)
            else -> "AS$rawAsn"
        }
        val countryCode = normalizeCountryCode(info["Country Code"])
        val rawCountry = info["Country Name"].orEmpty().trim()
        val country = rawCountry.ifBlank { countryCode }
        val region = info["State / Province"].orEmpty().trim()
        val city = info["City"].orEmpty().trim()
        val analysisNote = PANEL_BODY_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?.let { cleanHtmlText(it) }
            .orEmpty()

        return IpRiskReport(
            ip = ip,
            score = score,
            severity = severity,
            country = country,
            countryCode = countryCode,
            countryFlag = countryCodeToFlagEmoji(countryCode),
            region = region,
            city = city,
            asn = asn,
            isp = info["ISP Name"].orEmpty().trim(),
            org = info["Organization Name"].orEmpty().trim(),
            hostname = info["Hostname"].orEmpty().trim(),
            checks = orderedChecks,
            analysisNote = analysisNote,
        )
    }

    private fun parseSeverity(text: String, score: Int): IpRiskSeverity {
        val value = text.lowercase(Locale.US)
        return when {
            value.contains("very high") -> IpRiskSeverity.VERY_HIGH
            value.contains("high") -> IpRiskSeverity.HIGH
            value.contains("medium") -> IpRiskSeverity.MEDIUM
            value.contains("low") -> IpRiskSeverity.LOW
            score >= 90 -> IpRiskSeverity.VERY_HIGH
            score >= 60 -> IpRiskSeverity.HIGH
            score >= 30 -> IpRiskSeverity.MEDIUM
            else -> IpRiskSeverity.LOW
        }
    }

    private fun cleanHtmlText(raw: String): String {
        var text = TAG_REGEX.replace(raw, " ")
        for ((entity, replacement) in HTML_ENTITIES) {
            text = text.replace(entity, replacement)
        }
        return SPACE_REGEX.replace(text, " ").trim()
    }
}
