package io.nekohasekai.sagernet.utils

import com.google.common.net.InetAddresses
import org.json.JSONObject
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

enum class RiskSource(val label: String) {
    SCAMALYTICS("Scamalytics"), IPPURE("IPPure"), PROXYCHECK("ProxyCheck")
}

data class IpRiskCheckItem(
    val group: IpRiskGroup,
    val key: String,
    val label: String,
    val hit: Boolean?,
    val observations: Map<String, Boolean> = emptyMap(),
    val failed: Boolean = false,
) {
    val conflict: Boolean get() = observations.values.distinct().size > 1
}

data class IpRiskReport(
    val ip: String,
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
    val scamalyticsScore: Int? = null,
    val residentialProxyScore: Int? = null,
    val residentialProxyProvider: String = "",
    val ippureScore: Int? = null,
    val proxyCheckScore: Int? = null,
    val proxyCheckType: String = "",
    val isBroadcastIp: Boolean? = null,
    val isResidentialIp: Boolean? = null,
    val residentialSource: String = "IPPure",
    val scamalyticsSeverity: IpRiskSeverity? = null,
    val proxyCheckConfidence: Int? = null,
    val sources: List<RiskSource> = emptyList(),
    val failedSources: List<RiskSource> = emptyList(),
) {
    // Provider scores measure different things. Never average them or adjust for hosting.
    val displayRating: IpDisplayRating? = when {
        scamalyticsScore != null && scamalyticsScore in 0..100 ->
            IpDisplayRating(scamalyticsScore, "Scamalytics", severity = scamalyticsSeverity
                ?: IpRiskParser.parseSeverity("", scamalyticsScore))
        ippureScore != null && ippureScore in 0..100 -> IpDisplayRating(ippureScore, "IPPure", isFraud = false)
        proxyCheckScore != null && proxyCheckScore in 0..100 ->
            IpDisplayRating(proxyCheckScore, "ProxyCheck", isFraud = false)
        else -> null
    }
    val score get() = displayRating?.value
    val severity get() = displayRating?.severity
    val blacklistChecks get() = checks.filter { it.group == IpRiskGroup.BLACKLIST }
    val hasConflictingResults: Boolean
        get() {
            if (checks.any { it.conflict }) return true
            val scores = listOfNotNull(scamalyticsScore, ippureScore, proxyCheckScore)
            return scores.size > 1 && scores.max() - scores.min() >= 30
        }

    fun isFresh(now: Long): Boolean {
        // A missing feed or a partially decoded page should not suppress a retry for five minutes.
        val partial = failedSources.isNotEmpty() || score == null || blacklistChecks.any { it.hit == null } ||
            (RiskSource.IPPURE in sources && ippureScore == null) ||
            (RiskSource.PROXYCHECK in sources && proxyCheckScore == null)
        return now - queryTimestamp in 0 until (if (partial) 30_000L else 300_000L)
    }
}

data class IpDisplayRating(
    val value: Int,
    val source: String,
    val isFraud: Boolean = true,
    val severity: IpRiskSeverity = IpRiskParser.parseSeverity("", value),
)

data class IpPureRiskSignal(
    val ip: String,
    val fraudScore: Int? = null,
    val isResidential: Boolean? = null,
    val isBroadcast: Boolean? = null,
    val countryCode: String = "",
    val country: String = "",
    val region: String = "",
    val city: String = "",
    val asn: String = "",
    val org: String = "",
)

data class ProxyCheckSignal(
    val ip: String,
    val risk: Int? = null,
    val isProxy: Boolean? = null,
    val type: String = "",
    val provider: String = "",
    val org: String = "",
    val vpn: Boolean? = null,
    val tor: Boolean? = null,
    val hosting: Boolean? = null,
    val confidence: Int? = null,
) {
    val hasDetections get() = (risk != null && risk in 0..100) || isProxy != null || vpn != null || tor != null || hosting != null
}

object IpRiskParser {

    internal fun sameAddress(first: String, second: String): Boolean {
        if (first == second) return first.isNotBlank()
        return InetAddresses.isInetAddress(first) && InetAddresses.isInetAddress(second) &&
            InetAddresses.forString(first) == InetAddresses.forString(second)
    }

    internal fun parseProxyCheck(ip: String, body: String): ProxyCheckSignal? {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        if (json.optString("status").lowercase(Locale.ROOT) !in listOf("ok", "warning")) return null
        val key = json.keys().asSequence().firstOrNull { sameAddress(ip, it) } ?: return null
        val entry = json.optJSONObject(key) ?: return null
        val detections = entry.optJSONObject("detections") ?: return null
        val network = entry.optJSONObject("network")
        fun networkField(name: String) = (network?.opt(name) as? String)?.trim().orEmpty()
        fun score(name: String) = detections.optString(name).trim().toIntOrNull()?.takeIf { it in 0..100 }
        val result = ProxyCheckSignal(
            ip = ip,
            risk = score("risk"),
            isProxy = detections.opt("proxy") as? Boolean,
            vpn = detections.opt("vpn") as? Boolean,
            tor = detections.opt("tor") as? Boolean,
            hosting = detections.opt("hosting") as? Boolean,
            confidence = score("confidence"),
            type = networkField("type"),
            provider = networkField("provider"),
            org = networkField("organisation"),
        )
        return result.takeIf { it.hasDetections }
    }

    private val PRIVACY_SOURCES = setOf("iplocate.io", "ip-api.com", "ipquery.io")
    private val PAGE_IP = Regex("""<h1\b[^>]*>\s*([0-9a-fA-F:.]+)\s+Fraud Risk""", RegexOption.IGNORE_CASE)
    private val JSON_IP = Regex(""""ip"\s*:\s*"([0-9a-fA-F:.]+)"""")
    private val COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val SCORE_REGEX = Regex("""Fraud Score:\s*(\d+)(?![.\d])""")
    private val JSON_SCORE_REGEX = Regex("\"score\"\\s*:\\s*\"(\\d+)\"")
    private val JSON_RISK_REGEX = Regex("\"risk\"\\s*:\\s*\"([^\"]+)\"")
    private val PANEL_RISK_REGEX = Regex("""class="panel_title[^"]*"[^>]*>([^<]+)<""")
    private val ROW_REGEX = Regex(
        """<th\s+class="title[^"]*"[^>]*>([\s\S]*?)</th>|<th\b[^>]*>([^<]*(?:<(?!/th>|th\b)[^>]*>[^<]*)*)</th>\s*<td[^>]*>([\s\S]*?)</td>""", RegexOption.IGNORE_CASE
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

    /**
     * Picks the country code with the most votes across authoritative sources.
     * Ties break toward [expectedCountryCode] when it is among the top-voted codes;
     * otherwise the first top-voted code wins (preserving source priority).
     */
    fun selectMajorityCountryCode(
        candidates: List<String?>,
        expectedCountryCode: String = "",
    ): String {
        val normalized = candidates.map { normalizeCountryCode(it) }.filter { it.isNotEmpty() }
        if (normalized.isEmpty()) return ""
        val counts = LinkedHashMap<String, Int>()
        for (code in normalized) {
            counts[code] = (counts[code] ?: 0) + 1
        }
        val maxVotes = counts.values.max()
        val expected = normalizeCountryCode(expectedCountryCode)
        if (expected.isNotEmpty() && counts[expected] == maxVotes) {
            return expected
        }
        return counts.entries.first { it.value == maxVotes }.key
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
        val addresses = listOfNotNull(PAGE_IP.find(body), JSON_IP.find(body))
        if (addresses.any { !sameAddress(it.groupValues[1], ip) }) return null
        val rawScore = SCORE_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: JSON_SCORE_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: return null
        val score = rawScore.toIntOrNull()?.takeIf { it in 0..100 } ?: return null

        val riskText = JSON_RISK_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: PANEL_RISK_REGEX.find(body)?.groupValues?.getOrNull(1)
            ?: ""
        val severity = parseSeverity(riskText, score)

        val info = LinkedHashMap<String, String>()
        val parsedChecks = LinkedHashMap<Pair<IpRiskGroup, String>, Boolean?>()
        var residentialProxyScore: Int? = null
        var residentialProxyProvider = ""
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
                if (section == "residential proxy") {
                    if (name.equals("Score", ignoreCase = true)) {
                        residentialProxyScore = value.toIntOrNull()?.takeIf { it in 0..100 }
                    } else if (name.equals("Last Proxy Provider", ignoreCase = true) &&
                        !value.equals("n/a", ignoreCase = true)
                    ) {
                        residentialProxyProvider = value
                    } else if (name.equals("Datacenter", ignoreCase = true) &&
                        parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] == null
                    ) {
                        when (value.lowercase(Locale.US)) {
                            "yes" -> parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] = true
                            "no" -> parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] = false
                        }
                    }
                    continue
                }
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
            val labels = when (group) {
                IpRiskGroup.DATACENTER -> CANONICAL_DC_PROXY
                IpRiskGroup.BLACKLIST -> CANONICAL_BLACKLISTS
                IpRiskGroup.PROXY -> CANONICAL_PROXY_TYPES
            }
            val canonical = labels.firstOrNull { it.first.equals(name, ignoreCase = true) } ?: continue
            parsedChecks[group to canonical.first] = hit
        }

        val orderedChecks = buildCanonicalChecks(parsedChecks)

        val rawAsn = info["ASN"].orEmpty().trim()
        val asn = formatAsn(rawAsn)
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
            scamalyticsSeverity = severity,
            sources = listOf(RiskSource.SCAMALYTICS),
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
            scamalyticsScore = score,
            residentialProxyScore = residentialProxyScore,
            residentialProxyProvider = residentialProxyProvider,
        )
    }

    fun fuseRiskReport(
        ip: String,
        scamalytics: IpRiskReport?,
        ipPure: IpPureRiskSignal?,
        proxyCheck: ProxyCheckSignal?,
        basicInfo: LandingIpInfo? = null,
        expectIpPure: Boolean = ipPure != null,
        expectedCountryCode: String = "",
    ): IpRiskReport? {
        val scam = scamalytics?.takeIf { sameAddress(ip, it.ip) }
        val pure = ipPure?.takeIf {
            expectIpPure && sameAddress(ip, it.ip) &&
                (it.fraudScore?.let { score -> score in 0..100 } == true || it.isResidential != null || it.isBroadcast != null)
        }
        val pc = proxyCheck?.takeIf { sameAddress(ip, it.ip) && it.hasDetections }
        val basic = basicInfo?.takeIf { sameAddress(ip, it.ip) }
        if (scam == null && pure == null && pc == null) return null

        val sources = buildList {
            if (scam != null) add(RiskSource.SCAMALYTICS)
            if (pure != null) add(RiskSource.IPPURE)
            if (pc != null) add(RiskSource.PROXYCHECK)
        }
        val failed = RiskSource.entries.filterNot {
            it in sources || (it == RiskSource.IPPURE && !expectIpPure)
        }

        // Only compare equivalent fields. A generic proxy is not necessarily public or web-based.
        val items = (scam?.checks ?: buildCanonicalChecks(emptyMap())).toMutableList()
        if (pc?.isProxy != null || basic?.isProxy != null) {
            items.add(IpRiskCheckItem(IpRiskGroup.PROXY, "Proxy", "代理", null))
        }
        val orderedChecks = items.map { check ->
            val observations = linkedMapOf<String, Boolean>()
            check.hit?.let { observations[RiskSource.SCAMALYTICS.label] = it }
            val pcValue = when (check.key) {
                "Datacenter" -> pc?.hosting
                "Anonymizing VPN" -> pc?.vpn
                "Tor Exit Node" -> pc?.tor
                "Proxy" -> pc?.isProxy
                else -> null
            }
            if (pcValue != null) observations[RiskSource.PROXYCHECK.label] = pcValue
            val extra = when (check.key) {
                "Datacenter" -> basic?.isHosting
                "Anonymizing VPN" -> basic?.isVpn
                "Tor Exit Node" -> basic?.isTor
                "Proxy" -> basic?.isProxy
                else -> null
            }
            if (basic != null && extra != null && basic.source in PRIVACY_SOURCES) {
                observations[basic.source] = extra
            }
            val unavailable = when (check.key) {
                "Datacenter", "Anonymizing VPN", "Tor Exit Node" -> scam == null && pc == null
                "Proxy" -> pc == null
                else -> scam == null
            }
            check.copy(
                hit = observations.values.distinct().singleOrNull(),
                observations = observations,
                failed = observations.isEmpty() && unavailable,
            )
        }

        val rawCountryCode = selectMajorityCountryCode(
            listOf(scam?.countryCode, pure?.countryCode, basic?.countryCode),
            expectedCountryCode = expectedCountryCode,
        )

        val locCandidates = listOf(
            Triple(normalizeCountryCode(scam?.countryCode), scam?.country, Pair(scam?.region, scam?.city)),
            Triple(normalizeCountryCode(pure?.countryCode), pure?.country, Pair(pure?.region, pure?.city)),
            Triple(normalizeCountryCode(basic?.countryCode), basic?.country, Pair(basic?.region, basic?.city)),
        )
        val matchedLocCandidates = if (rawCountryCode.isNotEmpty()) {
            locCandidates.filter { it.first == rawCountryCode }
        } else {
            locCandidates
        }

        val rawCountry = matchedLocCandidates.asSequence()
            .map { it.second?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: rawCountryCode.ifEmpty {
                locCandidates.asSequence().map { it.second?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            }

        val region = matchedLocCandidates.asSequence()
            .map { it.third.first?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: if (rawCountryCode.isEmpty()) {
                locCandidates.asSequence().map { it.third.first?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            } else ""

        val city = matchedLocCandidates.asSequence()
            .map { it.third.second?.trim().orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            ?: if (rawCountryCode.isEmpty()) {
                locCandidates.asSequence().map { it.third.second?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            } else ""

        val asn = sequenceOf(
            scam?.asn,
            pure?.asn?.let { formatAsn(it) },
            basic?.asn,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val isp = sequenceOf(
            scam?.isp,
            pc?.provider,
            pure?.org,
            basic?.isp,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val org = sequenceOf(
            scam?.org,
            pc?.org,
            pure?.org,
            basic?.org,
            isp,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        return IpRiskReport(
            ip = ip,
            country = rawCountry,
            countryCode = rawCountryCode,
            countryFlag = countryCodeToFlagEmoji(rawCountryCode),
            region = region,
            city = city,
            asn = asn,
            isp = isp,
            org = org,
            hostname = scam?.hostname.orEmpty(),
            checks = orderedChecks,
            analysisNote = scam?.analysisNote.orEmpty(),
            sources = sources,
            failedSources = failed,
            source = sources.joinToString(" · ") { it.label },
            scamalyticsScore = scam?.scamalyticsScore?.takeIf { it in 0..100 },
            scamalyticsSeverity = scam?.scamalyticsSeverity,
            residentialProxyScore = scam?.residentialProxyScore,
            residentialProxyProvider = scam?.residentialProxyProvider.orEmpty(),
            ippureScore = pure?.fraudScore?.takeIf { it in 0..100 },
            proxyCheckScore = pc?.risk?.takeIf { it in 0..100 },
            proxyCheckType = pc?.type.orEmpty(),
            proxyCheckConfidence = pc?.confidence,
            isBroadcastIp = pure?.isBroadcast,
            isResidentialIp = pure?.isResidential ?: true.takeIf { pc?.type.equals("Residential", true) },
            residentialSource = if (pure?.isResidential != null) "IPPure" else "ProxyCheck",
        )
    }

    fun emptyChecks(): List<IpRiskCheckItem> = buildCanonicalChecks(emptyMap())

    private fun buildCanonicalChecks(
        parsedChecks: Map<Pair<IpRiskGroup, String>, Boolean?>,
    ): List<IpRiskCheckItem> = buildList {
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

    private fun formatAsn(rawAsn: String): String {
        val trimmed = rawAsn.trim()
        return when {
            trimmed.isEmpty() -> ""
            trimmed.startsWith("AS", ignoreCase = true) -> trimmed.uppercase(Locale.US)
            else -> "AS$trimmed"
        }
    }

    private val CHINA_EXPLICIT_MARKERS = listOf(
        "🇨🇳", "中国", "中國", "回国", "回國", "国内", "國內", "大陆", "大陸",
    )

    private val OVERSEAS_REGION_PATTERNS: List<Pair<String, List<String>>> = listOf(
        "HK" to listOf("🇭🇰", "香港", "hong kong", "hongkong", "hk"),
        "JP" to listOf("🇯🇵", "日本", "东京", "東京", "大阪", "名古屋", "japan", "tokyo", "osaka", "jp"),
        "SG" to listOf("🇸🇬", "新加坡", "狮城", "獅城", "singapore", "sg"),
        "TW" to listOf("🇹🇼", "台湾", "台灣", "台北", "高雄", "taiwan", "taipei", "tw"),
        "US" to listOf("🇺🇸", "美国", "美國", "洛杉矶", "硅谷", "西雅图", "纽约", "芝加哥", "达拉斯", "圣何塞", "united states", "america", "los angeles", "silicon valley", "usa", "us"),
        "KR" to listOf("🇰🇷", "韩国", "韓國", "首尔", "首爾", "korea", "seoul", "kr"),
        "GB" to listOf("🇬🇧", "英国", "英國", "伦敦", "倫敦", "united kingdom", "great britain", "london", "uk", "gb"),
        "DE" to listOf("🇩🇪", "德国", "德國", "法兰克福", "法蘭克福", "germany", "frankfurt", "de"),
        "FR" to listOf("🇫🇷", "法国", "法國", "巴黎", "france", "paris", "fr"),
        "CA" to listOf("🇨🇦", "加拿大", "多伦多", "温哥华", "canada", "toronto", "vancouver", "ca"),
        "AU" to listOf("🇦🇺", "澳大利亚", "澳洲", "悉尼", "墨尔本", "australia", "sydney", "au"),
        "NL" to listOf("🇳🇱", "荷兰", "荷蘭", "阿姆斯特丹", "netherlands", "amsterdam", "nl"),
        "RU" to listOf("🇷🇺", "俄罗斯", "俄羅斯", "莫斯科", "russia", "moscow", "ru"),
        "TR" to listOf("🇹🇷", "土耳其", "伊斯坦布尔", "turkey", "istanbul", "tr"),
        "IN" to listOf("🇮🇳", "印度", "孟买", "india", "mumbai"),
        "MY" to listOf("🇲🇾", "马来西亚", "馬來西亞", "大马", "malaysia", "my"),
        "TH" to listOf("🇹🇭", "泰国", "泰國", "曼谷", "thailand", "bangkok", "th"),
        "VN" to listOf("🇻🇳", "越南", "胡志明", "vietnam", "vn"),
        "PH" to listOf("🇵🇭", "菲律宾", "菲律賓", "philippines", "ph"),
        "AR" to listOf("🇦🇷", "阿根廷", "argentina", "ar"),
        "BR" to listOf("🇧🇷", "巴西", "brazil", "br"),
        "CH" to listOf("🇨🇭", "瑞士", "苏黎世", "switzerland", "zurich", "ch"),
        "SE" to listOf("🇸🇪", "瑞典", "斯德哥尔摩", "sweden", "stockholm", "se"),
        "IT" to listOf("🇮🇹", "意大利", "米兰", "罗马", "italy", "milan"),
        "ES" to listOf("🇪🇸", "西班牙", "马德里", "spain", "madrid", "es"),
        "ID" to listOf("🇮🇩", "印尼", "印度尼西亚", "雅加达", "indonesia", "jakarta"),
        "AE" to listOf("🇦🇪", "阿联酋", "迪拜", "dubai", "uae", "ae"),
    )

    private fun hasExplicitChinaMarker(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase(Locale.US)
        if (CHINA_EXPLICIT_MARKERS.any { lower.contains(it.lowercase(Locale.US)) }) return true
        return Regex("(?i)(^|[^a-z0-9])(cn|china)([^a-z0-9]|\$)").containsMatchIn(text)
    }

    private fun extractOverseasCodeFromText(text: String): String {
        if (text.isBlank()) return ""
        val cleaned = RegionExtractor.stripNonRegionMetadata(text)
        if (cleaned.isEmpty()) return ""
        val lower = cleaned.lowercase(Locale.US)
        for ((code, patterns) in OVERSEAS_REGION_PATTERNS) {
            for (pattern in patterns) {
                if (pattern.all { it.isLetter() && it.code < 128 }) {
                    val regex = Regex("(?i)(^|[^a-z0-9])${Regex.escape(pattern)}([^a-z0-9]|\$)")
                    if (regex.containsMatchIn(cleaned)) return code
                } else if (lower.contains(pattern)) {
                    return code
                }
            }
        }
        return ""
    }

    fun expectedOverseasCountryCode(profileName: String?, groupName: String? = null): String {
        val pName = profileName.orEmpty().trim()
        val gName = groupName.orEmpty().trim()
        if (hasExplicitChinaMarker(pName)) return ""
        val fromProfile = extractOverseasCodeFromText(pName)
        if (fromProfile.isNotEmpty()) return fromProfile
        if (hasExplicitChinaMarker(gName)) return ""
        return extractOverseasCodeFromText(gName)
    }

    fun shouldGuardUnexpectedCn(
        detectedCountryCode: String?,
        profileName: String?,
        groupName: String? = null,
    ): Boolean {
        if (normalizeCountryCode(detectedCountryCode) != "CN") return false
        return expectedOverseasCountryCode(profileName, groupName).isNotEmpty()
    }

    fun shouldCrossCheckCountryMismatch(
        detectedCountryCode: String?,
        profileName: String?,
        groupName: String? = null,
    ): Boolean {
        val detected = normalizeCountryCode(detectedCountryCode)
        if (detected.isEmpty()) return false
        val expected = expectedOverseasCountryCode(profileName, groupName)
        return expected.isNotEmpty() && detected != expected
    }

    internal fun parseSeverity(text: String, score: Int): IpRiskSeverity {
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
