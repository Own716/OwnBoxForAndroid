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
    val scamalyticsScore: Int? = null,
    val residentialProxyScore: Int? = null,
    val residentialProxyProvider: String = "",
    val ippureScore: Int? = null,
    val proxyCheckScore: Int? = null,
    val proxyCheckType: String = "",
    val isBroadcastIp: Boolean? = null,
    val isResidentialIp: Boolean? = null,
    val scoreBreakdownNote: String = "",
) {
    val hasHigherRiskWarning: Boolean
        get() = severity >= IpRiskSeverity.HIGH && (displayRating?.severity ?: IpRiskSeverity.LOW) < IpRiskSeverity.HIGH

    // Only compare provider fraud scores. A risk-only response has a different label.
    val displayRating: IpDisplayRating?
        get() {
            val scam = scamalyticsScore?.takeIf { it in 0..100 }
            val pure = ippureScore?.takeIf { it in 0..100 }
            return when {
                scam != null && (pure == null || scam <= pure) -> IpDisplayRating(scam, "Scamalytics")
                pure != null -> IpDisplayRating(pure, "IPPure")
                proxyCheckScore != null && proxyCheckScore in 0..100 ->
                    IpDisplayRating(proxyCheckScore, "ProxyCheck", isFraud = false)
                else -> null
            }
        }
}

data class IpDisplayRating(val value: Int, val source: String, val isFraud: Boolean = true) {
    val severity: IpRiskSeverity get() = IpRiskParser.parseSeverity("", value)
}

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
)

object IpRiskParser {

    private val COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val SCORE_REGEX = Regex("""Fraud Score:\s*(\d+)(?![.\d])""")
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
                        value.toIntOrNull()?.let { residentialProxyScore = it.coerceIn(0, 100) }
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
            parsedChecks[group to name] = hit
        }

        val serverHit = parsedChecks[IpRiskGroup.PROXY to "Server"] == true
        if (serverHit && parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] == null) {
            parsedChecks[IpRiskGroup.DATACENTER to "Datacenter"] = true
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
    ): IpRiskReport? {
        if (scamalytics == null && ipPure == null && proxyCheck == null) return null

        val scamScore = scamalytics?.scamalyticsScore?.takeIf { it in 0..100 }
        val resProxyScore = scamalytics?.residentialProxyScore
        val ipPureScore = ipPure?.fraudScore?.takeIf { it in 0..100 }
        val pcScore = proxyCheck?.risk?.takeIf { it in 0..100 }
        val pcIsProxy = proxyCheck?.isProxy == true
        val pcTypeLower = proxyCheck?.type.orEmpty().lowercase(Locale.US)

        val checkMap = LinkedHashMap<Pair<IpRiskGroup, String>, Boolean?>()
        scamalytics?.checks?.forEach { checkMap[it.group to it.key] = it.hit }

        val pcDcOrVpn = pcTypeLower == "vpn" || pcTypeLower == "hosting" || pcTypeLower == "compromised server"
        val explicitNotDc = (checkMap[IpRiskGroup.DATACENTER to "Datacenter"] == false) ||
            (pcTypeLower == "residential" && !pcIsProxy)
        val trustedBasicHosting = basicInfo?.isHosting == true &&
            !basicInfo.source.equals("geojs.io", ignoreCase = true) &&
            !basicInfo.source.equals("ippure.com", ignoreCase = true) &&
            !explicitNotDc
        val isDcOrServer = (checkMap[IpRiskGroup.DATACENTER to "Datacenter"] == true) ||
            (checkMap[IpRiskGroup.PROXY to "Server"] == true) ||
            trustedBasicHosting ||
            pcDcOrVpn

        if (isDcOrServer && checkMap[IpRiskGroup.DATACENTER to "Datacenter"] == null) {
            checkMap[IpRiskGroup.DATACENTER to "Datacenter"] = true
        } else if ((ipPure?.isResidential == true || pcTypeLower == "residential") &&
            checkMap[IpRiskGroup.DATACENTER to "Datacenter"] == null &&
            !pcDcOrVpn
        ) {
            checkMap[IpRiskGroup.DATACENTER to "Datacenter"] = false
        }

        if (checkMap[IpRiskGroup.PROXY to "Server"] == null && (pcDcOrVpn || trustedBasicHosting)) {
            checkMap[IpRiskGroup.PROXY to "Server"] = true
        }
        if (checkMap[IpRiskGroup.PROXY to "Anonymizing VPN"] == null && basicInfo?.isVpn == true) {
            checkMap[IpRiskGroup.PROXY to "Anonymizing VPN"] = true
        }
        if (checkMap[IpRiskGroup.PROXY to "Tor Exit Node"] == null && basicInfo?.isTor == true) {
            checkMap[IpRiskGroup.PROXY to "Tor Exit Node"] = true
        }

        val isResProxy = (checkMap[IpRiskGroup.DATACENTER to "Residential Proxy"] == true) ||
            (resProxyScore != null && resProxyScore >= 25)
        if (isResProxy) {
            checkMap[IpRiskGroup.DATACENTER to "Residential Proxy"] = true
        }

        val blacklistHits = checkMap.entries.count { it.key.first == IpRiskGroup.BLACKLIST && it.value == true }
        val isTor = checkMap[IpRiskGroup.PROXY to "Tor Exit Node"] == true
        val isAnonVpn = checkMap[IpRiskGroup.PROXY to "Anonymizing VPN"] == true
        val isPublicOrWebProxy = (checkMap[IpRiskGroup.PROXY to "Public Proxy"] == true) ||
            (checkMap[IpRiskGroup.PROXY to "Web Proxy"] == true)
        val isBroadcast = ipPure?.isBroadcast == true

        val isCleanHomeWithResHistory = isResProxy &&
            !isDcOrServer &&
            !pcIsProxy &&
            blacklistHits == 0 &&
            (scamScore ?: 0) <= 5 &&
            (resProxyScore == null || resProxyScore < 75)

        val candidates = ArrayList<Int>(4)
        scamScore?.let { candidates.add(it) }
        ipPureScore?.let { candidates.add(it) }
        if (resProxyScore != null && resProxyScore > 0) {
            if (isCleanHomeWithResHistory) {
                candidates.add((resProxyScore * 0.42).toInt().coerceIn(15, 25))
            } else {
                candidates.add((resProxyScore * 0.68).toInt().coerceIn(30, 75))
            }
        }
        if (pcScore != null) {
            when {
                pcIsProxy && pcScore >= 60 -> {
                    val calibratedPc = if (scamScore != null && scamScore >= 15) {
                        ((scamScore * 0.45) + (pcScore * 0.55)).toInt()
                    } else {
                        minOf(pcScore, 52)
                    }
                    candidates.add(calibratedPc)
                }
                pcScore > 0 -> candidates.add(pcScore)
            }
        }

        var fused = candidates.maxOrNull() ?: 0
        if (isResProxy) {
            fused = maxOf(fused, if (isCleanHomeWithResHistory) 15 else 35)
        }
        if (isDcOrServer) fused = maxOf(fused, 35)
        if (isBroadcast) {
            fused = maxOf(fused, if (fused < 15) 22 else minOf(95, fused + 8))
        }
        if (isAnonVpn || isPublicOrWebProxy) fused = maxOf(fused, 60)
        if (blacklistHits >= 1) {
            fused = maxOf(fused, (72 + minOf(blacklistHits - 1, 3) * 7).coerceAtMost(95))
        }
        if (isTor) fused = maxOf(fused, 85)
        scamScore?.takeIf { it >= 70 }?.let { fused = maxOf(fused, it) }
        ipPureScore?.takeIf { it >= 70 }?.let { fused = maxOf(fused, it) }
        pcScore?.takeIf { it >= 80 }?.let { fused = maxOf(fused, it) }
        fused = fused.coerceIn(0, 100)

        val severity = parseSeverity("", fused)
        val orderedChecks = buildCanonicalChecks(checkMap)

        val rawCountryCode = sequenceOf(
            scamalytics?.countryCode,
            ipPure?.countryCode,
            basicInfo?.countryCode,
        ).map { normalizeCountryCode(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val rawCountry = sequenceOf(
            scamalytics?.country,
            ipPure?.country,
            basicInfo?.country,
            rawCountryCode,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val region = sequenceOf(
            scamalytics?.region,
            ipPure?.region,
            basicInfo?.region,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val city = sequenceOf(
            scamalytics?.city,
            ipPure?.city,
            basicInfo?.city,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val asn = sequenceOf(
            scamalytics?.asn,
            ipPure?.asn?.let { formatAsn(it) },
            basicInfo?.asn,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val isp = sequenceOf(
            scamalytics?.isp,
            proxyCheck?.provider,
            ipPure?.org,
            basicInfo?.isp,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val org = sequenceOf(
            scamalytics?.org,
            proxyCheck?.org,
            ipPure?.org,
            basicInfo?.org,
            isp,
        ).map { it?.trim().orEmpty() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        val sources = buildList {
            if (ipPure != null) add("IPPure")
            if (proxyCheck != null) add("ProxyCheck")
            if (scamalytics != null) add("Scamalytics")
        }.joinToString(" · ")

        val breakdown = buildString {
            append("主卡优先展示同一 IP 的最低有效欺诈分，机房属性单独列出。")
            if (scamScore != null || ipPureScore != null || pcScore != null) {
                append("\n综合风险评分（含代理和黑名单信号）：$fused / 100（${severity.zhLabel}）")
            }
            append("\n各数据源原始检测明细：")
            ipPure?.let {
                val scorePart = ipPureScore?.toString() ?: "未知"
                val typeParts = buildList {
                    when (it.isResidential) {
                        true -> add("住宅 IP")
                        false -> add("非住宅 IP")
                        null -> {}
                    }
                    when (it.isBroadcast) {
                        true -> add("广播 IP")
                        false -> add("原生 IP")
                        null -> {}
                    }
                }
                val suffix = if (typeParts.isNotEmpty()) "（${typeParts.joinToString(" · ")}）" else ""
                append("\n• IPPure 欺诈分：$scorePart$suffix")
            }
            proxyCheck?.let {
                val scorePart = pcScore?.toString() ?: "未知"
                val typePart = it.type.takeIf { t -> t.isNotBlank() }?.let { t -> "（类型：$t）" }.orEmpty()
                append("\n• ProxyCheck 风险分：$scorePart$typePart")
            }
            scamalytics?.let {
                append("\n• Scamalytics 欺诈分：${scamScore ?: "未知"}")
                resProxyScore?.let { rp ->
                    val prov = it.residentialProxyProvider.takeIf { p -> p.isNotBlank() }?.let { p -> " · $p" }.orEmpty()
                    append("（住宅代理子分：$rp$prov）")
                }
            }
            val rawNote = scamalytics?.analysisNote?.trim().orEmpty()
            if (rawNote.isNotEmpty()) {
                append("\n\nScamalytics 说明：\n$rawNote")
            }
        }

        return IpRiskReport(
            ip = ip,
            score = fused,
            severity = severity,
            country = rawCountry,
            countryCode = rawCountryCode,
            countryFlag = countryCodeToFlagEmoji(rawCountryCode),
            region = region,
            city = city,
            asn = asn,
            isp = isp,
            org = org,
            hostname = scamalytics?.hostname.orEmpty(),
            checks = orderedChecks,
            analysisNote = scamalytics?.analysisNote.orEmpty(),
            source = sources.ifBlank { "Scamalytics" },
            scamalyticsScore = scamScore,
            residentialProxyScore = resProxyScore,
            residentialProxyProvider = scamalytics?.residentialProxyProvider.orEmpty(),
            ippureScore = ipPureScore,
            proxyCheckScore = pcScore,
            proxyCheckType = proxyCheck?.type.orEmpty(),
            isBroadcastIp = ipPure?.isBroadcast,
            isResidentialIp = ipPure?.isResidential,
            scoreBreakdownNote = breakdown,
        )
    }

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
        val lower = text.lowercase(Locale.US)
        for ((code, patterns) in OVERSEAS_REGION_PATTERNS) {
            for (pattern in patterns) {
                if (pattern.all { it.isLetter() && it.code < 128 }) {
                    val regex = Regex("(?i)(^|[^a-z0-9])${Regex.escape(pattern)}([^a-z0-9]|\$)")
                    if (regex.containsMatchIn(text)) return code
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
