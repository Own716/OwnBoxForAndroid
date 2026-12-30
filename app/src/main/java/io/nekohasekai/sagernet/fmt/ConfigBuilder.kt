package io.nekohasekai.sagernet.fmt

import android.widget.Toast
import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.bg.VpnService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyEntity.Companion.TYPE_CONFIG
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.ConfigBuildResult.IndexEntity
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.buildSingBoxOutboundHysteriaBean
import io.nekohasekai.sagernet.fmt.internal.ChainBean
import io.nekohasekai.sagernet.fmt.internal.BalancerBean
import io.nekohasekai.sagernet.fmt.internal.BalancerMemberResolver
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.mieru.buildSingBoxOutboundMieruBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.buildSingBoxOutboundShadowsocksBean
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.socks.buildSingBoxOutboundSocksBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.ssh.buildSingBoxOutboundSSHBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.tuic.buildSingBoxOutboundTuicBean
import io.nekohasekai.sagernet.fmt.juicity.JuicityBean
import io.nekohasekai.sagernet.fmt.juicity.buildSingBoxOutboundJuicityBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.buildSingBoxOutboundStandardV2RayBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.buildSingBoxOutboundShadowsocksRBean
import io.nekohasekai.sagernet.fmt.snell.SnellBean
import io.nekohasekai.sagernet.fmt.snell.buildSingBoxOutboundSnellBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.buildAmneziaWGConfig
import io.nekohasekai.sagernet.fmt.wireguard.buildSingBoxEndpointWireGuardBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.isIpAddress
import io.nekohasekai.sagernet.ktx.isIpAddressV6
import io.nekohasekai.sagernet.ktx.unwrapIPV6Host
import io.nekohasekai.sagernet.ktx.mkPort
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher
import io.nekohasekai.sagernet.utils.LandingProbeSocketFactory
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector
import io.nekohasekai.sagernet.utils.PackageCache
import libcore.Libcore
import moe.matsuri.nb4a.*
import moe.matsuri.nb4a.SingBoxOptions.*
import moe.matsuri.nb4a.plugin.Plugins
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.anytls.buildSingBoxOutboundAnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.proxy.shadowtls.buildSingBoxOutboundShadowTLSBean
import moe.matsuri.nb4a.utils.JavaUtil.gson
import moe.matsuri.nb4a.utils.Util
import moe.matsuri.nb4a.utils.listByLineOrComma
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import io.nekohasekai.sagernet.route.RouteRuleEditor
import io.nekohasekai.sagernet.route.RouteTargetException
import io.nekohasekai.sagernet.route.referencesProfile
import io.nekohasekai.sagernet.route.RuleSets
import io.nekohasekai.sagernet.route.GeositeResolver
import java.util.UUID

private class EmptyUnselectedBalancerException(val balancerName: String) : RuntimeException()
const val TAG_MIXED = "mixed-in"

internal val GOOGLE_PLAY_DOMAIN_SUFFIXES: List<String> = listOf(
    "googleapis.cn",
    "google.cn",
    "play.googleapis.com",
    "play.google.com",
    "market.android.com",
    "android.clients.google.com",
    "playstoregatewayadapter-pa.googleapis.com",
    "firebaselogging-pa.googleapis.com",
    "dl.google.com",
    "dl-ssl.google.com",
    "mtalk.google.com",
    "googlezip.net",
    "xn--ngstr-lra8j.com",
    "xn--ngstr-cn-8za9o.com",
    "gvt1.com",
    "gvt2.com",
    "gvt3.com",
    "gvt4.com",
    "gvt5.com",
    "gvt6.com",
    "gvt7.com",
    "gvt8.com",
    "gvt9.com",
    "gvt1-cn.com",
    "gvt2-cn.com",
    "googleusercontent.com",
    "ggpht.com",
)

internal val LANDING_IP_PROBE_DOMAINS: List<String> = listOf(
    "my.ippure.com",
    "get.geojs.io",
    "iplocate.io",
    "api.ipquery.io",
    "proxycheck.io",
    "scamalytics.com",
    "ip-api.com",
    "api.ip.sb",
    "ident.me",
)

// A shared mixed listener cannot identify Android packages reliably. Match
// both the inbound and the probe source. A pure VPN can match our app UID
// through its package. Never create a domain-only fallback.
internal class LandingProbeScope private constructor(
    val inbound: List<String>,
    val sources: List<String>?,
    val packages: List<String>?,
) {
    companion object {
        fun create(mixed: Boolean, vpnPackage: String?): LandingProbeScope? = when {
            mixed -> LandingProbeScope(listOf(TAG_MIXED), listOf(LandingProbeSocketFactory.SOURCE + "/32"), null)
            !vpnPackage.isNullOrBlank() -> LandingProbeScope(listOf("tun-in"), null, listOf(vpnPackage))
            else -> null
        }
    }

    fun routeRule(target: String) = Rule_DefaultOptions().apply {
        inbound = this@LandingProbeScope.inbound
        source_ip_cidr = sources
        package_name = packages
        domain = LANDING_IP_PROBE_DOMAINS + "cloudflare.com"
        outbound = target
    }

    fun dnsRule() = DNSRule_DefaultOptions().apply {
        inbound = this@LandingProbeScope.inbound
        source_ip_cidr = sources
        package_name = packages
        domain = LANDING_IP_PROBE_DOMAINS
        server = "dns-remote"
    }
}

internal fun findFirstDirectDnsRuleIndex(rules: List<DNSRule>): Int =
    rules.indexOfFirst {
        it is DNSRule_DefaultOptions &&
            (it.server == "dns-direct" || it.server == RouteRuleEditor.DNS_SERVER_LOCAL)
    }

internal fun maybeInsertCustomRouteResolveBeforePublicIpRule(
    rules: MutableList<SingBoxOptions.Rule>,
    userRulesStartIndex: Int,
    ipRuleSetTags: Set<String>,
    strategy: String?,
): Boolean {
    if (userRulesStartIndex !in 0..rules.size) return false

    fun isPublicIpRuleSetTag(tag: String): Boolean {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return false
        return trimmed in ipRuleSetTags ||
            (trimmed != "geoip:private" &&
                trimmed != "geoip-private" &&
                (trimmed.startsWith("geoip:") || trimmed.startsWith("geoip-")))
    }

    fun jsonHasPublicIp(obj: org.json.JSONObject): Boolean {
        val hasIpCidr = when (val v = obj.opt("ip_cidr")) {
            is String -> v.isNotBlank()
            is org.json.JSONArray -> (0 until v.length()).any { objIdx -> v.optString(objIdx).isNotBlank() }
            else -> false
        }
        if (hasIpCidr) return true

        val hasIpRuleSet = when (val v = obj.opt("rule_set")) {
            is String -> isPublicIpRuleSetTag(v)
            is org.json.JSONArray -> (0 until v.length()).any { idx -> isPublicIpRuleSetTag(v.optString(idx)) }
            else -> false
        }
        if (hasIpRuleSet) return true

        val nested = obj.optJSONArray("rules") ?: return false
        for (i in 0 until nested.length()) {
            val child = nested.optJSONObject(i) ?: continue
            if (jsonHasPublicIp(child)) return true
        }
        return false
    }

    fun customJson(rule: SingBoxOptions.Rule): org.json.JSONObject? {
        val raw = rule._hack_custom_config?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { RouteRuleEditor.json(raw) }.getOrNull()
    }

    fun isResolveRule(rule: SingBoxOptions.Rule): Boolean {
        if (rule is Rule_DefaultOptions && rule.action == "resolve") return true
        return customJson(rule)?.optString("action") == "resolve"
    }

    fun hasPublicIpMatcher(rule: SingBoxOptions.Rule): Boolean {
        if (rule is Rule_DefaultOptions) {
            if (!rule.ip_cidr.isNullOrEmpty()) return true
            if (rule.rule_set?.any(::isPublicIpRuleSetTag) == true) return true
        }
        return customJson(rule)?.let(::jsonHasPublicIp) == true
    }

    for (idx in userRulesStartIndex until rules.size) {
        val rule = rules[idx]
        if (isResolveRule(rule)) return false
        if (hasPublicIpMatcher(rule)) {
            rules.add(idx, Rule_DefaultOptions().apply {
                action = "resolve"
                this.strategy = strategy
                _hack_config_map["route_only"] = true
            })
            return true
        }
    }
    return false
}

internal fun syncRuleSetDownloadDetours(
    ruleSets: List<RuleSet>?,
    availableOutboundTags: Set<String>,
    mainProxyTag: String,
) {
    if (mainProxyTag.isBlank()) return
    ruleSets.orEmpty().forEach { rs ->
        if (rs.type == "remote" && !rs.download_detour.isNullOrBlank() && rs.download_detour !in availableOutboundTags) {
            require(rs.download_detour == TAG_PROXY && mainProxyTag in availableOutboundTags) {
                "route.rule_set.download_detour: missing outbound"
            }
            rs.download_detour = mainProxyTag
        }
    }
}

private fun isLiteralIpHost(host: String): Boolean {
    val bare = host.removePrefix("[").removeSuffix("]")
    if (bare.contains(':')) return true
    val parts = bare.split('.')
    return parts.size == 4 && parts.all { part ->
        part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) && (part.toIntOrNull() in 0..255)
    }
}

internal fun extractEchQueryDomains(outboundMaps: List<Map<String, *>>): List<String> {
    val domains = LinkedHashSet<String>()
    for (outbound in outboundMaps) {
        val tls = outbound["tls"] as? Map<*, *> ?: continue
        if (tls["enabled"] as? Boolean == false) continue
        val ech = tls["ech"] as? Map<*, *> ?: continue
        if (ech["enabled"] as? Boolean != true) continue

        val hasStaticConfig = when (val cfg = ech["config"]) {
            is String -> cfg.isNotBlank()
            is Collection<*> -> cfg.any { it?.toString()?.isNotBlank() == true }
            else -> false
        } || ech["config_path"]?.toString()?.isNotBlank() == true
        if (hasStaticConfig) continue

        val candidate = ech["query_server_name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: tls["server_name"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: outbound["server"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ?: continue
        val normalized = candidate.trimEnd('.').lowercase()
        if (normalized.isEmpty() || isLiteralIpHost(normalized)) continue
        domains.add(normalized)
    }
    return domains.toList()
}

internal fun shouldWarnPackageRuleNeedsVpn(rule: RuleEntity): Boolean {
    if (rule.name == "Smart-Foreign-Apps" || rule.name.startsWith("Smart-Domestic-Apps")) {
        return false
    }
    return true
}

internal fun shouldUseFakeDns(
    enableFakeDns: Boolean,
    forTest: Boolean,
    serviceMode: String,
    proxyApps: Boolean,
    bypass: Boolean,
): Boolean {
    if (!enableFakeDns || forTest) return false
    return serviceMode == Key.MODE_VPN
}

const val TAG_PROXY = "proxy"
const val TAG_DIRECT = "direct"
const val TAG_BYPASS = "bypass"
const val TAG_BLOCK = "block"
const val TAG_FRAGMENT = "fragment"
const val TAG_DNS_HOSTS = "dns-hosts"

const val LOCALHOST = "127.0.0.1"

// Only types backed by the target sing-box endpoint registry belong here. Keeping this
// whitelist explicit prevents a user-supplied legacy/custom outbound from being silently
// reinterpreted as an endpoint.
private val ENDPOINT_TYPES = setOf("wireguard", MASQUE_CLIENT)

internal fun nodeOption(bean: AbstractBean, forTest: Boolean, applyGlobalTls: Boolean = true): SingBoxOption = when (bean) {
    is ConfigBean -> bean.singleNodeOption(forTest)
    is ShadowTLSBean -> buildSingBoxOutboundShadowTLSBean(bean, applyGlobalTls)
    is StandardV2RayBean -> buildSingBoxOutboundStandardV2RayBean(bean, applyGlobalTls)
    is HysteriaBean -> buildSingBoxOutboundHysteriaBean(bean, applyGlobalTls)
    is MieruBean -> buildSingBoxOutboundMieruBean(bean)
    is TuicBean -> buildSingBoxOutboundTuicBean(bean, applyGlobalTls)
    is JuicityBean -> buildSingBoxOutboundJuicityBean(bean, applyGlobalTls)
    is SOCKSBean -> buildSingBoxOutboundSocksBean(bean)
    is ShadowsocksBean -> buildSingBoxOutboundShadowsocksBean(bean)
    is ShadowsocksRBean -> buildSingBoxOutboundShadowsocksRBean(bean)
    is WireGuardBean -> buildSingBoxEndpointWireGuardBean(bean)
    is SSHBean -> buildSingBoxOutboundSSHBean(bean)
    is AnyTLSBean -> buildSingBoxOutboundAnyTLSBean(bean, applyGlobalTls && DataStore.globalAllowInsecure)
    is SnellBean -> buildSingBoxOutboundSnellBean(bean)
    else -> throw IllegalStateException("can't reach")
}

private fun SingBoxOption.isGeneratedEndpoint(): Boolean {
    return this is Endpoint && type in ENDPOINT_TYPES
}

internal fun SingBoxOption.detourTo(nextTag: String) {
    if (this is Endpoint_WireGuardOptions) {
        val effectiveOptions = asMap()
        val listenPort = when (val value = effectiveOptions["listen_port"]) {
            is Number -> value.toInt()
            else -> value?.toString()?.toIntOrNull() ?: 0
        }
        if (listenPort > 0) {
            val endpointTag = effectiveOptions["tag"]?.toString()?.takeIf { it.isNotBlank() }
                ?: "<untagged>"
            throw IllegalArgumentException(
                "WireGuard endpoint '$endpointTag' cannot detour to '$nextTag' while " +
                    "listen_port is enabled; set listen_port to 0 or use WireGuard only " +
                    "in a chain position that does not require another hop."
            )
        }

        // sing-box exposes endpoints through OutboundManager, so selectors, URL tests and
        // other dialers can reference this tag directly. WireGuard also embeds DialerOptions,
        // allowing its own outbound connection to follow the existing T4A chain direction.
        detour = nextTag
        return
    }

    _hack_config_map["detour"] = nextTag
}

internal data class ChainHopTag(
    val tag: String,
    val reused: Boolean,
)

internal fun resolveChainHopTag(
    profileId: Long,
    proposedTag: String,
    needGlobal: Boolean,
    globalOutbounds: MutableMap<Long, String>,
): ChainHopTag {
    if (!needGlobal) return ChainHopTag(proposedTag, reused = false)

    val existingTag = globalOutbounds[profileId]
    if (existingTag != null) return ChainHopTag(existingTag, reused = true)

    globalOutbounds[profileId] = proposedTag
    return ChainHopTag(proposedTag, reused = false)
}

internal fun RouteOptions.ensureMainRouteFinal(mainProxyTag: String) {
    if (final_.isNullOrBlank()) final_ = mainProxyTag
}

internal fun buildSelectorOutbound(defaultTag: String?, memberTags: List<String>, customTag: String? = null) =
    Outbound_SelectorOptions().apply {
        type = "selector"
        tag = customTag?.takeIf { it.isNotBlank() } ?: TAG_PROXY
        val uniqueTags = memberTags.distinct()
        default_ = defaultTag?.takeIf { it in uniqueTags }
        // Endpoint tags are valid outbound references in sing-box 1.13; keep them as direct
        // group members instead of wrapping WireGuard in a removed outbound.
        outbounds = uniqueTags
        // 确保手动/策略组切换时不掐断存量连接
        interrupt_exist_connections = false
    }

internal fun resolveOutboundTcpKeepAlive(acquireWakeLock: Boolean): Pair<String, String> =
    if (acquireWakeLock) "45s" to "30s" else "180s" to "60s"

internal fun buildLoadBalanceOutbound(
    memberTags: List<String>,
    strategy: String? = null,
    testUrl: String? = null,
    intervalSec: Long? = null,
    toleranceMs: Int? = null,
    idleTimeoutStr: String? = null,
    interruptExist: Boolean? = null,
    customTag: String? = null
) =
    Outbound_SelectorOptions().apply {
        type = "loadbalance"
        tag = customTag?.takeIf { it.isNotBlank() } ?: TAG_PROXY
        outbounds = memberTags.distinct()
        // 默认一致性哈希，避免轮询引发出口 IP 突变断流
        this.strategy = strategy ?: "consistent_hash"
        url = testUrl?.takeIf { it.isNotBlank() }
            ?: runCatching { DataStore.connectionTestURL }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "https://cp.cloudflare.com/generate_204"
        val iv = (intervalSec?.takeIf { it > 0 } ?: 60L).coerceAtLeast(10L)
        interval = "${iv}s"
        tolerance = toleranceMs?.takeIf { it >= 0 } ?: 50
        idle_timeout = idleTimeoutStr?.takeIf { it.isNotBlank() } ?: "${iv}s"
        interrupt_exist_connections = interruptExist ?: false
    }

internal fun buildAutoSelectOutbound(
    balancer: BalancerBean,
    memberEntities: List<ProxyEntity>,
    memberTags: List<String>,
    customTag: String? = null,
    defaultTestUrl: String? = null,
    cacheKey: String = "",
): Outbound_AutoSelectOptions = Outbound_AutoSelectOptions().apply {
    type = "autoselect"
    tag = customTag?.takeIf { it.isNotBlank() } ?: TAG_PROXY
    cache_key = cacheKey.takeIf { it.isNotBlank() }

    val initialDelays = HashMap<String, Int>()
    val statusByTag = HashMap<String, Int>()
    memberEntities.forEachIndexed { idx, member ->
        val mTag = memberTags.getOrNull(idx) ?: return@forEachIndexed
        statusByTag.putIfAbsent(mTag, member.status)
        val isHealthyStatus = member.status != 2 && member.status != 3 && member.status >= 0
        if (isHealthyStatus && member.ping > 0) {
            initialDelays[mTag] = member.ping.coerceAtMost(65535)
        }
    }
    if (initialDelays.isNotEmpty()) {
        initial_delays = initialDelays
    }

    val uniqueTags = if (balancer.isPriorityMode() || balancer.isFallbackMode()) {
        memberTags.distinct()
    } else {
        memberTags.distinct().sortedWith(compareBy<String> { tag ->
            val status = statusByTag[tag] ?: 0
            val isFailed = status == 2 || status == 3 || status < 0
            val p = initialDelays[tag] ?: 0
            when {
                !isFailed && status == 1 && p > 0 -> 0
                !isFailed && p > 0 -> 1
                !isFailed -> 2
                else -> 3
            }
        }.thenBy { tag ->
            initialDelays[tag] ?: Int.MAX_VALUE
        })
    }
    outbounds = uniqueTags
    val fallbackUrl = defaultTestUrl?.takeIf { it.isNotBlank() }
        ?: (if (SagerNet.isInitialized()) runCatching { DataStore.connectionTestURL }.getOrNull()?.takeIf { it.isNotBlank() } else null)
        ?: "https://cp.cloudflare.com/generate_204"
    url = balancer.testUrl?.takeIf { it.isNotBlank() } ?: fallbackUrl
    selection_mode = when {
        balancer.isFallbackMode() -> BalancerBean.SELECTION_FALLBACK
        balancer.isPriorityMode() -> BalancerBean.SELECTION_PRIORITY
        else -> BalancerBean.SELECTION_LATENCY
    }
    balance_enabled = if (balancer.isFallbackMode()) false else balancer.balanceEnabled
    balance_mode = balancer.balanceMode?.takeIf { it == BalancerBean.BALANCE_PER_CONNECTION }
        ?: BalancerBean.BALANCE_TIMED_ROTATION
    balance_interval = "${balancer.balanceIntervalSec.coerceAtLeast(1)}s"
    check_interval = "${balancer.interval.coerceAtLeast(5)}s"
    tolerance = balancer.calculateToleranceMs().coerceIn(0L, 65535L).toInt()
    interrupt_exist_connections = balancer.interruptOnSwitch
    learn_from_connections = balancer.learnFromConnections
    site_memory = balancer.siteMemory
    site_memory_minutes = balancer.siteMemoryMinutes.coerceIn(1, 1440)
    if (balancer.isFallbackMode()) {
        fallback_auto_revert = balancer.fallbackAutoRevert
        fallback_max_fails = balancer.fallbackMaxFails.coerceIn(1, 20)
        probe_timeout_ms = 3000
    }

    if (balancer.isPriorityMode() && !balancer.tiers.isNullOrEmpty() && memberEntities.size == memberTags.size) {
        val (tierMap, _) = BalancerMemberResolver.assignTierIndices(memberEntities, balancer.tiers)
        val tierCount = balancer.tiers.size
        val buckets = List(tierCount) { ArrayList<String>() }
        val seenTags = HashSet<String>()
        memberEntities.forEachIndexed { idx, member ->
            val mTag = memberTags[idx]
            val tIdx = tierMap[member.id] ?: tierCount
            if (mTag in uniqueTags && tIdx in 0 until tierCount && seenTags.add(mTag)) {
                buckets[tIdx].add(mTag)
            }
        }
        tiers = buckets
    }
}

// AWG transport can itself use UDP 443. Exempt only our loopback mappings
// from automatic QUIC blocking, leaving their normal chain routing intact.
internal fun Rule_DefaultOptions.excludeAwgTransport(tags: Set<String>): SingBoxOptions.Rule {
    if (tags.isEmpty()) return this
    val match = asMap().toMutableMap().apply { remove("action") }
    return SingBoxOptions.Rule().apply {
        type = "logical"
        _hack_config_map["mode"] = "and"
        _hack_config_map["rules"] = listOf(match, mapOf("inbound" to tags.toList(), "invert" to true))
        _hack_config_map["action"] = "reject"
    }
}

internal data class ChainGraphTestResult(
    val mainProxyTag: String,
    val outbounds: List<Map<String, Any?>>,
    val balancerMemberMap: Map<Long, List<Long>>,
    val balancerTagMap: Map<Long, String>,
    val outboundTagProfileMap: Map<String, Long>,
    val activeStrategyTag: String,
    val activeStrategyId: Long,
)

internal fun assembleChainGraphForTest(
    root: ProxyEntity,
    entitiesById: Map<Long, ProxyEntity>,
    groupProfiles: Map<Long, List<ProxyEntity>> = emptyMap(),
    groupsById: Map<Long, ProxyGroup> = emptyMap(),
): ChainGraphTestResult {
    val ctx = ChainGraphContext(
        forTest = false,
        ipv6Mode = IPv6Mode.ENABLE,
        defaultServerDomainStrategy = "",
        outbounds = mutableListOf(),
        inbounds = mutableListOf(),
        route = RouteOptions().apply { rules = mutableListOf() },
        trafficMap = HashMap(),
        customChainTagMap = HashMap(),
        balancerMemberMap = HashMap(),
        balancerTagMap = HashMap(),
        outboundTagProfileMap = HashMap(),
        globalOutbounds = HashMap(),
        readableNames = mutableSetOf(TAG_DIRECT, TAG_BYPASS, TAG_BLOCK, TAG_FRAGMENT, TAG_MIXED, TAG_PROXY),
        bypassDNSBeans = hashSetOf(),
        perGroupResolver = HashMap(),
        perGroupServerHosts = HashMap(),
        hostResolvers = HashMap(),
        nonCustomFinalHosts = hashSetOf(),
        groupCache = HashMap(),
        externalIndexMap = ArrayList(),
        domainListDNSDirectForce = mutableListOf(),
        getById = { id -> entitiesById[id] },
        getEntities = { ids -> ids.mapNotNull { entitiesById[it] } },
        getByGroup = { gid -> groupProfiles[gid].orEmpty() },
        getGroup = { gid -> groupsById[gid] },
        isGroupDisabled = { false },
    )
    val mainProxyTag = ctx.buildChain(0L, root)
    val activeStrategyId = when {
        root.type == ProxyEntity.TYPE_BALANCER -> root.id
        root.type == ProxyEntity.TYPE_CHAIN && ctx.mainChainBalancerId > 0L -> ctx.mainChainBalancerId
        else -> 0L
    }
    return ChainGraphTestResult(
        mainProxyTag = mainProxyTag,
        outbounds = ctx.outbounds.map { it.asMap() },
        balancerMemberMap = ctx.balancerMemberMap,
        balancerTagMap = ctx.balancerTagMap,
        outboundTagProfileMap = ctx.outboundTagProfileMap,
        activeStrategyTag = ctx.balancerTagMap[activeStrategyId].orEmpty(),
        activeStrategyId = if (ctx.balancerTagMap.containsKey(activeStrategyId)) activeStrategyId else 0L,
    )
}

private class InvalidChainException(message: String) : IllegalArgumentException(message)

private fun invalidChain(id: Long, reason: Int, fallback: String, role: Int = R.string.proxy_chain): Nothing {
    val message = if (SagerNet.isInitialized()) {
        app.getString(role) + " · " + app.getString(reason) + " #" + id
    } else fallback
    throw InvalidChainException(message)
}

private fun chainCycle(id: Long): Nothing =
    invalidChain(id, R.string.circular_reference, "Chain cycle or excessive nesting at profile $id")

// Validate proposed links in the editors before the owning profile is saved.
// Group inheritance is only applied to a root, never to a nested hop.
internal fun wouldCreateChainCycle(
    ownerId: Long,
    candidate: ProxyEntity,
    lookup: (List<Long>) -> List<ProxyEntity> = { ids -> SagerDatabase.proxyDao.getEntities(ids) },
    members: (ProxyEntity) -> List<ProxyEntity> = { profile ->
        profile.balancerBean?.let { BalancerMemberResolver.resolve(it, selfId = profile.id).members }.orEmpty()
    },
): Boolean {
    val path = hashSetOf<Long>()
    val checked = hashSetOf<Long>()
    fun visit(node: ProxyEntity): Boolean {
        if (ownerId > 0L && node.id == ownerId) return true
        if (node.type != ProxyEntity.TYPE_CHAIN && node.type != ProxyEntity.TYPE_BALANCER) return false
        if (node.id in checked) return false
        if (path.size >= 64 || !path.add(node.id)) return true
        val refs = if (node.type == ProxyEntity.TYPE_CHAIN) {
            node.chainBean?.proxies.orEmpty()
        } else {
            val bean = node.balancerBean
            listOfNotNull(bean?.frontProxy, bean?.landingProxy).filter { it > 0L }
        }
        if (ownerId > 0L && ownerId in refs) return true
        if (refs.isNotEmpty() && lookup(refs).any { visit(it) }) return true
        if (node.type == ProxyEntity.TYPE_BALANCER && members(node).any { visit(it) }) return true
        path.remove(node.id)
        checked.add(node.id)
        return false
    }
    return visit(candidate)
}

// Only the current path participates in cycle detection. Reusing the same
// subchain in another part of the graph must not drop its hops.
internal fun resolveChainMembers(
    entity: ProxyEntity,
    lookup: (List<Long>) -> List<ProxyEntity>,
    path: MutableSet<Long> = hashSetOf(),
): MutableList<ProxyEntity> {
    val chain = entity.requireBean() as? ChainBean ?: return mutableListOf(entity)
    if (path.size >= 64 || !path.add(entity.id)) chainCycle(entity.id)
    try {
        if (chain.proxies.isNullOrEmpty()) {
            invalidChain(entity.id, R.string.chain_detail_empty, "Empty chain " + entity.id)
        }
        val byId = lookup(chain.proxies).associateBy { it.id }
        val members = ArrayList<ProxyEntity>()
        // The editor stores dial order. Build detours from exit to entry, keeping
        // the internal order of each already-expanded child intact.
        for (position in chain.proxies.indices.reversed()) {
            val id = chain.proxies[position]
            val child = byId[id] ?: invalidChain(
                id, R.string.rl_missing, "Missing chain hop " + (position + 1) + " in profile " + entity.id,
            )
            members.addAll(resolveChainMembers(child, lookup, path))
        }
        return members
    } finally {
        path.remove(entity.id)
    }
}

internal class ChainGraphContext(
    private val forTest: Boolean,
    private val ipv6Mode: Int,
    private val defaultServerDomainStrategy: String,
    val outbounds: MutableList<SingBoxOption>,
    val inbounds: MutableList<Inbound>,
    val route: RouteOptions,
    val trafficMap: HashMap<String, List<ProxyEntity>>,
    val customChainTagMap: HashMap<BalancerMemberChainKey, String>,
    val balancerMemberMap: HashMap<Long, List<Long>>,
    val balancerTagMap: HashMap<Long, String>,
    val outboundTagProfileMap: HashMap<String, Long>,
    val globalOutbounds: HashMap<Long, String>,
    val readableNames: MutableSet<String>,
    val bypassDNSBeans: HashSet<AbstractBean>,
    val perGroupResolver: HashMap<Long, String>,
    val perGroupServerHosts: HashMap<Long, MutableSet<String>>,
    val hostResolvers: HashMap<String, MutableSet<String>>,
    val nonCustomFinalHosts: HashSet<String>,
    val groupCache: HashMap<Long, ProxyGroup?>,
    val externalIndexMap: ArrayList<IndexEntity>,
    val domainListDNSDirectForce: MutableList<String>,
    private val getById: (Long) -> ProxyEntity? = { id -> SagerDatabase.proxyDao.getById(id) },
    private val getEntities: (List<Long>) -> List<ProxyEntity> = { ids -> SagerDatabase.proxyDao.getEntities(ids) },
    private val getByGroup: (Long) -> List<ProxyEntity> = { gid -> SagerDatabase.proxyDao.getByGroup(gid) },
    private val getGroup: (Long) -> ProxyGroup? = { gid -> SagerDatabase.groupDao.getById(gid) },
    private val isGroupDisabled: (Long) -> Boolean = { gid ->
        if (SagerNet.isInitialized()) DataStore.isGroupDisabled(gid) else false
    },
    private val forExport: Boolean = false,
    private val mainProfileId: Long = 0L,
) {
    val awgMappingTags = linkedSetOf<String>()
    var nextCustomChainId: Long = -1L
    var mainChainBalancerId: Long = 0L
    private val disabledGroupCache = HashMap<Long, Boolean>()

    private fun isGroupDisabledCached(gid: Long): Boolean {
        return disabledGroupCache.getOrPut(gid) { isGroupDisabled(gid) }
    }

    fun readableTag(name_: String): String {
        var name = name_
        var count = 0
        while (!readableNames.add(name)) {
            count++
            name = "$name_-$count"
        }
        return name
    }

    private fun requiredHop(id: Long, role: Int): ProxyEntity? {
        if (id <= 0L) return null
        return getById(id) ?: invalidChain(id, R.string.rl_missing, "Missing chain proxy #$id", role)
    }

    fun resolveChain(
        entity: ProxyEntity,
        useGroupFront: Boolean = true,
        useGroupLanding: Boolean = true,
    ): MutableList<ProxyEntity> {
        val list = resolveChainMembers(entity, getEntities)
        if (!useGroupFront && !useGroupLanding) return list
        val group = getGroup(entity.groupId) ?: return list
        val front = if (useGroupFront) requiredHop(group.frontProxy, R.string.front_proxy) else null
        val landing = if (useGroupLanding) requiredHop(group.landingProxy, R.string.landing_proxy) else null
        if (front == null && landing == null) return list

        // Deduplicate inherited references before expansion. A group hop may
        // itself be a manual chain, but never inherits another group's settings.
        appendGroupFrontAndLandingHops(
            list, front?.takeUnless { it.id == entity.id }, landing?.takeUnless { it.id == entity.id },
        )
        if (list.none { it.type == ProxyEntity.TYPE_CHAIN }) return list
        return list.flatMapTo(ArrayList<ProxyEntity>()) { hop ->
            if (hop.type != ProxyEntity.TYPE_CHAIN) listOf(hop)
            else resolveChainMembers(hop, getEntities, hashSetOf(entity.id)).also { children ->
                if (children.any { it.id == entity.id }) chainCycle(entity.id)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun buildChain(
        chainId: Long,
        entity: ProxyEntity,
        useGroupFront: Boolean = true,
        useGroupLanding: Boolean = true,
        externalDetour: String? = null,
        visitedBalancerIds: Set<Long> = emptySet(),
        isMainChain: Boolean = (chainId == 0L),
    ): String {
        if (entity.type == ProxyEntity.TYPE_BALANCER) {
            if (visitedBalancerIds.size >= 64 || entity.id in visitedBalancerIds) chainCycle(entity.id)
            val nextVisited = visitedBalancerIds + entity.id
            if (isMainChain && mainChainBalancerId == 0L) {
                mainChainBalancerId = entity.id
            }

            val balancerBean = entity.balancerBean ?: (entity.requireBean() as? BalancerBean) ?: BalancerBean()
            if (entity.id > 0L && (balancerBean.frontProxy == entity.id || balancerBean.landingProxy == entity.id)) {
                chainCycle(entity.id)
            }
            val balancerFrontEntity = requiredHop(balancerBean.frontProxy, R.string.front_proxy)
            val balancerLandingEntity = requiredHop(balancerBean.landingProxy, R.string.landing_proxy)

            val resolvedResult = BalancerMemberResolver.resolve(
                balancer = balancerBean,
                selfId = entity.id,
                frontProxyId = balancerFrontEntity?.id ?: 0L,
                landingProxyId = balancerLandingEntity?.id ?: 0L,
                groupProfilesProvider = getByGroup,
                entitiesByIdsProvider = getEntities,
                isGroupDisabled = ::isGroupDisabledCached,
            )
            val memberEntities = if (balancerBean.isPriorityMode() || balancerBean.isFallbackMode()) {
                resolvedResult.members
            } else {
                BalancerMemberResolver.sortForColdStart(resolvedResult.members)
            }
            val inChain = chainId < 0L || balancerFrontEntity != null || balancerLandingEntity != null
            if (memberEntities.isEmpty() && inChain) {
                invalidChain(entity.id, R.string.balancer_match_summary_empty, "Empty strategy in chain #" + entity.id)
            }
            if (memberEntities.isEmpty() && (!forExport || resolvedResult.excludedCount > 0 || resolvedResult.filteredByInclusion)) {
                if (forExport || isMainChain || (mainProfileId > 0L && entity.id == mainProfileId)) {
                    if (resolvedResult.excludedCount > 0) {
                        throw IllegalStateException(app.getString(R.string.balancer_exclusions_empty))
                    }
                    if (resolvedResult.filteredByInclusion) {
                        throw IllegalStateException(app.getString(R.string.node_filter_no_matches))
                    }
                    throw IllegalStateException("策略组「${entity.displayName()}」未匹配到任何可用节点，请检查筛选条件")
                }
                throw EmptyUnselectedBalancerException(entity.displayName())
            }

            val balancerFrontTag = balancerFrontEntity?.let { front ->
                buildChain(
                    chainId = nextCustomChainId--,
                    entity = front,
                    useGroupFront = false,
                    useGroupLanding = false,
                    externalDetour = externalDetour,
                    visitedBalancerIds = nextVisited,
                    isMainChain = false,
                )
            }

            val memberEffectiveDetour = balancerFrontTag ?: externalDetour

            val memberTags = memberEntities.map { member ->
                val chainKey = BalancerMemberChainKey(
                    profileId = member.id,
                    useGroupFront = false,
                    useGroupLanding = false,
                    externalDetour = memberEffectiveDetour,
                )
                val memberTag = customChainTagMap.getOrPut(chainKey) {
                    buildChain(
                        chainId = nextCustomChainId--,
                        entity = member,
                        useGroupFront = false,
                        useGroupLanding = false,
                        externalDetour = memberEffectiveDetour,
                        visitedBalancerIds = nextVisited,
                        isMainChain = false,
                    )
                }
                outboundTagProfileMap[memberTag] = member.id
                memberTag
            }.ifEmpty {
                // Only the legacy export of an empty, standalone strategy can reach this fallback.
                listOf(TAG_DIRECT)
            }

            val balancerTag = readableTag(entity.displayName())
            val balancerOutbound = buildAutoSelectOutbound(
                balancer = balancerBean,
                memberEntities = memberEntities,
                memberTags = memberTags,
                customTag = balancerTag,
                cacheKey = "group_${entity.id}",
            )
            outbounds.add(balancerOutbound)
            trafficMap[balancerTag] = listOf(entity)
            balancerMemberMap[entity.id] = memberEntities.map { it.id }
            balancerTagMap[entity.id] = balancerTag

            return if (balancerLandingEntity != null) {
                buildChain(
                    chainId = nextCustomChainId--,
                    entity = balancerLandingEntity,
                    useGroupFront = false,
                    useGroupLanding = false,
                    externalDetour = balancerTag,
                    visitedBalancerIds = nextVisited,
                    isMainChain = false,
                )
            } else {
                balancerTag
            }
        }

        val profileList = resolveChain(entity, useGroupFront, useGroupLanding)
        return buildHopSequence(
            seqId = chainId,
            rootEntity = entity,
            profileList = profileList,
            useGroupFront = useGroupFront,
            useGroupLanding = useGroupLanding,
            externalDetour = externalDetour,
            visitedBalancerIds = visitedBalancerIds,
            isMainChain = isMainChain,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun buildHopSequence(
        seqId: Long,
        rootEntity: ProxyEntity,
        profileList: List<ProxyEntity>,
        useGroupFront: Boolean,
        useGroupLanding: Boolean,
        externalDetour: String?,
        visitedBalancerIds: Set<Long>,
        isMainChain: Boolean,
    ): String {
        if (profileList.isEmpty()) {
            invalidChain(rootEntity.id, R.string.chain_detail_empty, "Empty chain " + rootEntity.id)
        }
        if (forExport && profileList.any { it.wgBean?.isAwg == true }) {
            throw IllegalArgumentException(app.getString(R.string.amneziawg_config_export))
        }

        // profileList 的顺序即应用流量经过各 outbound 的顺序：前一跳通过
        // detour 交给后一跳拨号，最后一项直接连接物理网络。
        if (SagerNet.isInitialized()) {
            Logs.d(
                "Outbound chain id=$seqId forTest=$forTest appToEgress=" +
                    profileList.joinToString(" -> ") { hop ->
                        val hopBean = hop.requireBean()
                        val host = serverHostOf(hopBean) ?: "<unknown>"
                        val endpoint = hopBean.displayAddress().takeIf { it.isNotBlank() }
                            ?: "$host:${hopBean.serverPort}"
                        "${hop.id}:${hop.displayType()}@$endpoint"
                    }
            )
        }
        val chainTrafficSet = HashSet<ProxyEntity>().apply {
            plusAssign(profileList)
            add(rootEntity)
        }

        var currentOutbound: SingBoxOption
        lateinit var pastOutbound: SingBoxOption
        lateinit var pastInboundTag: String
        var pastEntity: ProxyEntity? = null
        val externalChainMap = LinkedHashMap<Int, ProxyEntity>()
        val amneziaWG = mutableMapOf<Int, ConfigBuildResult.AmneziaWGAdapter>()
        externalIndexMap.add(IndexEntity(externalChainMap, amneziaWG))
        var terminalUsesMapping = false
        val chainOutbounds = ArrayList<SingBoxOption>()

        var chainTagOut = ""
        val chainTag = if (seqId < 0) "c-m${-seqId}" else "c-$seqId"
        var muxApplied = false
        val isCustomChainContext = !externalDetour.isNullOrBlank() || !useGroupFront || !useGroupLanding

        for (index in profileList.indices) {
            val proxyEntity = profileList[index]

            // Nested strategy group inside a ChainBean: build suffix hops first so members detour via tail,
            // then connect any prefix landing hop(s) -> balancerTag.
            if (proxyEntity.type == ProxyEntity.TYPE_BALANCER) {
                val tailHops = if (index < profileList.lastIndex) {
                    profileList.subList(index + 1, profileList.size)
                } else {
                    emptyList()
                }
                val tailEntryTag = if (tailHops.isNotEmpty()) {
                    buildHopSequence(
                        seqId = nextCustomChainId--,
                        rootEntity = rootEntity,
                        profileList = tailHops,
                        useGroupFront = !isCustomChainContext,
                        useGroupLanding = !isCustomChainContext,
                        externalDetour = externalDetour,
                        visitedBalancerIds = visitedBalancerIds,
                        isMainChain = false,
                    )
                } else {
                    externalDetour
                }
                val balancerEffectiveTag = buildChain(
                    chainId = nextCustomChainId--,
                    entity = proxyEntity,
                    useGroupFront = false,
                    useGroupLanding = false,
                    externalDetour = tailEntryTag,
                    visitedBalancerIds = visitedBalancerIds,
                    isMainChain = isMainChain,
                )
                chainTrafficSet.add(proxyEntity)
                chainTrafficSet.addAll(tailHops)
                if (index == 0) {
                    trafficMap[balancerEffectiveTag] =
                        (trafficMap[balancerEffectiveTag].orEmpty() + chainTrafficSet).distinct()
                    return balancerEffectiveTag
                }
                if (pastEntity?.needExternal() == true) {
                    route.rules.add(Rule_DefaultOptions().apply {
                        inbound = listOf(pastInboundTag)
                        outbound = balancerEffectiveTag
                    })
                } else {
                    pastOutbound.detourTo(balancerEffectiveTag)
                }
                trafficMap[chainTagOut] = chainTrafficSet.toList()
                return chainTagOut
            }

            val bean = proxyEntity.requireBean()
            bypassDNSBeans += bean

            var tagOut = "$chainTag-${proxyEntity.id}"
            var needGlobal = false

            if (index == profileList.lastIndex) {
                if (!isCustomChainContext) {
                    needGlobal = true
                    tagOut = "g-" + proxyEntity.id
                }

                val ownerGid = rootEntity.groupId
                val ownerGroup = groupCache.getOrPut(ownerGid) {
                    getGroup(ownerGid)
                }
                val resolver = ownerGroup
                    ?.takeIf { it.type == GroupType.SUBSCRIPTION }
                    ?.subscription?.serverDnsResolver
                    ?.let { sanitizeDnsEntry(it) }
                    ?.takeIf { it.isNotBlank() }

                if (resolver != null) {
                    profileList.filter { it.type != ProxyEntity.TYPE_BALANCER }.forEach { hop ->
                        val host = serverHostOf(hop.requireBean())
                        if (host != null && !host.isIpAddress()) {
                            if (hop.groupId == ownerGid) {
                                perGroupResolver[ownerGid] = resolver
                                perGroupServerHosts.getOrPut(ownerGid) { mutableSetOf() }
                                    .add(host)
                                hostResolvers.getOrPut(host) { mutableSetOf() }.add(resolver)
                            } else {
                                nonCustomFinalHosts.add(host)
                            }
                        }
                    }
                } else {
                    profileList.filter { it.type != ProxyEntity.TYPE_BALANCER }.forEach { hop ->
                        val host = serverHostOf(hop.requireBean())
                        if (host != null && !host.isIpAddress()) {
                            nonCustomFinalHosts.add(host)
                        }
                    }
                }
            }

            if (index == 0) {
                tagOut = readableTag(bean.displayName())
            } else if (!needGlobal) {
                // A shared subchain can legitimately occur twice in this path.
                tagOut = readableTag(tagOut)
            }

            val resolvedTag = resolveChainHopTag(
                proxyEntity.id,
                tagOut,
                needGlobal,
                globalOutbounds,
            )
            tagOut = resolvedTag.tag

            if (index > 0) {
                if (pastEntity!!.needExternal()) {
                    route.rules.add(Rule_DefaultOptions().apply {
                        inbound = listOf(pastInboundTag)
                        outbound = tagOut
                    })
                } else {
                    pastOutbound.detourTo(tagOut)
                }
            } else {
                chainTagOut = tagOut
            }

            if (resolvedTag.reused) continue

            val awgBean = (bean as? WireGuardBean)?.takeIf { it.isAwg }
            val localAdapterPort = if (proxyEntity.needExternal()) mkPort() else null
            if (localAdapterPort != null) {
                externalChainMap[localAdapterPort] = proxyEntity
                currentOutbound = Outbound_SocksOptions().apply {
                    type = "socks"
                    server = LOCALHOST
                    server_port = localAdapterPort
                }
            } else {
                if (bean is WireGuardBean) {
                    val endpointMtu = bean.mtu?.takeIf { it > 0 }
                    val peerAddressFamily = when {
                        bean.serverAddress?.contains(':') == true -> "ipv6"
                        bean.serverAddress?.isNotBlank() == true -> "ipv4-or-domain"
                        else -> "missing"
                    }
                    Logs.i(
                        "WireGuardEndpointTrace profileId=${proxyEntity.id} forTest=$forTest " +
                            "endpointMtu=${endpointMtu ?: "default(1408)"} " +
                            "tunMtu=${if (SagerNet.isInitialized()) DataStore.mtu else 9000} peerAddressFamily=$peerAddressFamily " +
                            "peerPort=${bean.serverPort}"
                    )
                }
                currentOutbound = nodeOption(bean, forTest)

                if (!muxApplied) {
                    val muxObj = proxyEntity.singMux()
                    if (muxObj != null && muxObj.enabled) {
                        muxApplied = true
                        currentOutbound._hack_config_map["multiplex"] = muxObj.asMap()
                    }
                }

                if ((needGlobal || (index == profileList.lastIndex && externalDetour.isNullOrBlank())) &&
                    SagerNet.isInitialized() && DataStore.enableTLSFragment
                ) {
                    val outboundMap = currentOutbound.asMap()
                    val tlsOptions = outboundMap["tls"] as? Map<*, *>
                    if (tlsOptions?.get("enabled") == true) {
                        val delay = DataStore.fragmentInterval.let {
                            val first = it.split("-").firstOrNull()?.trim()
                            val num = (first?.toLongOrNull() ?: 20L).coerceIn(1L, 1000L)
                            "${num}ms"
                        }
                        val mergedTls = LinkedHashMap<String, Any?>()
                        tlsOptions.forEach { (k, v) ->
                            if (k is String) mergedTls[k] = v
                        }
                        // Beta 2 accepts one method. Preserve explicit per-node TLS options.
                        if ("fragment" !in mergedTls && "record_fragment" !in mergedTls) {
                            mergedTls["fragment"] = "segment"
                            mergedTls.putIfAbsent("fragment_fallback_delay", delay)
                        }
                        currentOutbound._hack_config_map["tls"] = mergedTls
                    }
                }
            }

            currentOutbound.apply {
                try {
                    val sUoT = bean.javaClass.getField("sUoT").get(bean)
                    if (sUoT is Boolean && sUoT) {
                        _hack_config_map["udp_over_tcp"] = true
                    }
                } catch (_: Exception) {
                }

                pastEntity?.requireBean()?.apply {
                    if (defaultServerDomainStrategy != "" && !serverAddress.isIpAddress()) {
                        domainListDNSDirectForce.add("full:$serverAddress")
                    }
                }
                if (this is Endpoint && type == MASQUE_CLIENT) {
                    // Do not replace imported transport settings with outbound defaults.
                    if ("detour" !in _hack_config_map) {
                        val resolver = if (perGroupResolver.containsKey(proxyEntity.groupId)) {
                            "dns-sub-${proxyEntity.groupId}"
                        } else "dns-direct"
                        _hack_config_map.putIfAbsent("domain_resolver", resolver)
                    }
                    _hack_config_map["tag"] = tagOut
                    _hack_custom_config = bean.customOutboundJson
                    return@apply
                }
                _hack_config_map["domain_strategy"] = defaultServerDomainStrategy
                _hack_config_map["fallback_delay"] = "100ms"
                val wakeLockEnabled = if (!forTest && SagerNet.isInitialized()) {
                    runCatching { DataStore.acquireWakeLock }.getOrDefault(false)
                } else {
                    false
                }
                val (keepAlive, keepAliveInterval) = resolveOutboundTcpKeepAlive(wakeLockEnabled)
                _hack_config_map["tcp_keep_alive"] = keepAlive
                _hack_config_map["tcp_keep_alive_interval"] = keepAliveInterval
                _hack_config_map["connect_timeout"] = "5s"

                val outboundResolver = if (perGroupResolver.containsKey(proxyEntity.groupId)) {
                    "dns-sub-${proxyEntity.groupId}"
                } else {
                    "dns-direct"
                }
                _hack_config_map["domain_resolver"] = outboundResolver

                _hack_config_map["tag"] = tagOut
                _hack_config_map["tcp_multi_path"] = false
                // Avoid forcing tcp_fast_open=true globally because mobile/carrier middleboxes
                // frequently drop TFO SYNs, causing 1-3s handshake stalls on new connections.
                _hack_config_map.remove("tcp_fast_open")
                if (bean is HysteriaBean || bean is TuicBean || bean is JuicityBean ||
                    (bean is MieruBean && bean.protocol.equals("UDP", ignoreCase = true))
                ) {
                    // UDP/QUIC connect() is 0-RTT in Linux: under hybrid/fallback multi-interface racing,
                    // standby cellular interfaces can outrace Wi-Fi and bind to a blackholed socket.
                    _hack_config_map["network_strategy"] = "default"
                }

                _hack_custom_config = bean.customOutboundJson
            }

            bean.finalAddress = bean.serverAddress
            bean.finalPort = bean.serverPort
            terminalUsesMapping = false
            if (bean.canMapping() && proxyEntity.needExternal()) {
                var needExternal = true
                if (index == profileList.lastIndex) {
                    val pluginId = when (bean) {
                        is HysteriaBean -> if (bean.protocolVersion == 1) "hysteria-plugin" else "hysteria2-plugin"
                        else -> ""
                    }
                    if (Plugins.isUsingMatsuriExe(pluginId)) {
                        needExternal = false
                    } else if (Plugins.getPluginExternal(pluginId) != null) {
                        throw Exception("You are using an unsupported $pluginId, please download the correct plugin.")
                    }
                }
                if (needExternal) {
                    val mappingPort = mkPort()
                    bean.finalAddress = LOCALHOST
                    bean.finalPort = mappingPort
                    if (awgBean != null && localAdapterPort != null) {
                        val password = UUID.randomUUID().toString()
                        amneziaWG[localAdapterPort] = ConfigBuildResult.AmneziaWGAdapter(
                            awgBean.buildAmneziaWGConfig(mappingPort), password,
                            (isMainChain && rootEntity.type != ProxyEntity.TYPE_BALANCER) ||
                                proxyEntity.id == mainProfileId,
                        )
                        (currentOutbound as Outbound_SocksOptions).apply {
                            username = "ownbox"
                            this.password = password
                            udp_over_tcp = UDPOverTCPOptions().apply {
                                enabled = true
                                version = 2
                            }
                        }
                        terminalUsesMapping = true
                    }

                    inbounds.add(Inbound_DirectOptions().apply {
                        type = "direct"
                        listen = LOCALHOST
                        listen_port = mappingPort
                        tag = "$chainTag-mapping-${proxyEntity.id}"

                        override_address = bean.serverAddress
                        override_port = bean.serverPort

                        pastInboundTag = tag
                        if (awgBean != null) awgMappingTags.add(tag)

                        if (index == profileList.lastIndex) {
                            route.rules.add(Rule_DefaultOptions().apply {
                                inbound = listOf(tag)
                                outbound = if (awgBean != null) externalDetour ?: TAG_DIRECT else TAG_DIRECT
                            })
                        }
                    })
                }
            }

            outbounds.add(currentOutbound)
            chainOutbounds.add(currentOutbound)
            pastOutbound = currentOutbound
            pastEntity = proxyEntity
        }

        if (!externalDetour.isNullOrBlank() && chainOutbounds.isNotEmpty() && !terminalUsesMapping) {
            chainOutbounds.last().detourTo(externalDetour)
        }

        trafficMap[chainTagOut] = chainTrafficSet.toList()
        return chainTagOut
    }
}

private fun endpointTag(value: Any?): String? {
    return (value as? Map<*, *>)?.get("tag")?.toString()?.takeIf { it.isNotBlank() }
}

internal fun appendGroupFrontAndLandingHops(
    hops: MutableList<ProxyEntity>,
    frontProxy: ProxyEntity?,
    landingProxy: ProxyEntity?,
): MutableList<ProxyEntity> {
    val existingIds = hops.mapNotNullTo(HashSet()) { it.id.takeIf { id -> id > 0L } }
    if (frontProxy != null && (frontProxy.id <= 0L || existingIds.add(frontProxy.id))) {
        hops.add(frontProxy)
    }
    if (landingProxy != null && (landingProxy.id <= 0L || existingIds.add(landingProxy.id))) {
        hops.add(0, landingProxy)
    }
    return hops
}

private fun mergeEndpointList(
    existing: List<*>, incoming: List<*>, prependNew: Boolean = false
): MutableList<Any?> {
    val result = existing.toMutableList()
    val additions = mutableListOf<Any?>()

    incoming.forEach { endpoint ->
        val tag = endpointTag(endpoint)
        val existingIndex = tag?.let { candidate ->
            result.indexOfFirst { endpointTag(it) == candidate }
        } ?: -1
        val additionIndex = tag?.let { candidate ->
            additions.indexOfFirst { endpointTag(it) == candidate }
        } ?: -1

        when {
            existingIndex >= 0 -> result[existingIndex] = endpoint
            additionIndex >= 0 -> additions[additionIndex] = endpoint
            else -> additions.add(endpoint)
        }
    }

    if (prependNew) result.addAll(0, additions) else result.addAll(additions)
    return result
}

@Suppress("UNCHECKED_CAST")
private fun mergeRootConfig(dst: MutableMap<String, Any?>, json: String) {
    if (json.isBlank()) return
    val source = gson.fromJson(json, dst.javaClass) as? Map<String, Any?> ?: return
    val remaining = source.toMutableMap()

    // Root custom config precedence is automatic < global < selected profile. For endpoints,
    // a later non-empty tag replaces the earlier object in place; distinct/untagged objects
    // coexist. The existing +key/key+ list extension syntax remains prepend/append respectively.
    val replacement = remaining.remove("endpoints")
    val prepended = remaining.remove("+endpoints")
    val appended = remaining.remove("endpoints+")
    Util.mergeMap(dst, remaining)

    fun merge(value: Any?, prependNew: Boolean = false) {
        if (value !is List<*>) {
            if (value != null) dst["endpoints"] = value
            return
        }
        val current = dst["endpoints"] as? List<*> ?: emptyList<Any?>()
        dst["endpoints"] = mergeEndpointList(current, value, prependNew)
    }

    merge(replacement)
    merge(prepended, prependNew = true)
    merge(appended)
}

internal fun extractOutboundReferenceTag(value: Any?): String? {
    return when (value) {
        is String -> value.trim().takeIf { it.isNotEmpty() }
        is Map<*, *> -> (value["tag"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }
}

internal fun finalizeRootConfig(
    options: MyOptions,
    globalCustomConfig: String = "",
    profileCustomConfig: String = "",
): MutableMap<String, Any?> {
    val generatedEndpoints = options.outbounds.orEmpty().filter { it.isGeneratedEndpoint() }
    generatedEndpoints
        .filterIsInstance<Endpoint_WireGuardOptions>()
        .filter { endpoint -> extractOutboundReferenceTag(endpoint.asMap()["detour"]) == null }
        .forEach { endpoint -> endpoint.detourTo(TAG_DIRECT) }
    options.endpoints = options.endpoints.orEmpty() + generatedEndpoints.map { it as Endpoint }
    options.outbounds = options.outbounds.orEmpty().filterNot { it.isGeneratedEndpoint() }

    val configMap = options.asMap()
    mergeRootConfig(configMap, globalCustomConfig)
    mergeRootConfig(configMap, profileCustomConfig)
    return configMap
}

internal data class BalancerMemberChainKey(
    val profileId: Long,
    val useGroupFront: Boolean,
    val useGroupLanding: Boolean,
    val externalDetour: String?,
)

class ConfigBuildResult(
    var config: String,
    var externalIndex: List<IndexEntity>,
    var mainEntId: Long,
    var trafficMap: Map<String, List<ProxyEntity>>,
    var profileTagMap: Map<Long, String>,
    val selectorGroupId: Long,
    val balancerMemberMap: Map<Long, List<Long>> = emptyMap(),
    val balancerTagMap: Map<Long, String> = emptyMap(),
    val outboundTagProfileMap: Map<String, Long> = emptyMap(),
    val activeStrategyTag: String = "",
    val activeStrategyKind: String = "",
    val activeStrategyId: Long = 0L,
    val testDnsPolicy: TestDnsPolicy? = null,
) {
    data class TestDnsPolicy(val mode: Int, val strategy: String)

    data class IndexEntity(
        var chain: LinkedHashMap<Int, ProxyEntity>,
        val amneziaWG: Map<Int, AmneziaWGAdapter> = emptyMap(),
    )

    data class AmneziaWGAdapter(val config: String, val password: String, val prepare: Boolean)
}

internal fun sanitizeDnsEntry(value: String): String {
    return value.filterNot { it.isISOControl() }.trim()
}

internal fun directResolverAddress(directDNS: List<String>, ipv6Mode: Int, forExport: Boolean): String {
    val rawDirectAddress = directDNS.firstOrNull()?.takeIf { it.isNotBlank() } ?: "https://223.5.5.5/dns-query"
    return if (ipv6Mode == IPv6Mode.ONLY && !forExport && rawDirectAddress.trim() == "https://223.5.5.5/dns-query") {
        val netCaps = runCatching { NetworkIPv6Detector.inspectDefaultPhysicalNetwork() }.getOrNull()
        if (netCaps != null && netCaps.hasPublicIPv6 && !netCaps.hasIPv4) {
            "https://[2400:3200::1]/dns-query"
        } else {
            rawDirectAddress
        }
    } else {
        rawDirectAddress
    }
}

internal fun configuredDirectDns(): List<String> = DataStore.directDns.lineSequence()
    .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()

internal fun configuredDnsHosts(): Map<String, List<String>> =
    BUILTIN_DNS_BOOTSTRAP_HOSTS + parseDnsHosts(DataStore.dnsHosts)

internal fun extractDnsHost(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isBlank() || trimmed.startsWith("#")) return null
    if (trimmed == "local" || trimmed == "hosts" || trimmed == "fakeip" || trimmed.startsWith("dhcp://", ignoreCase = true)) {
        return null
    }
    val host: String? = if (trimmed.contains("://")) {
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
        uri?.host ?: trimmed.substringAfter("://").substringBefore("/").substringBefore(":")
    } else {
        val rawNoPath = trimmed.substringBefore("/")
        if (rawNoPath.startsWith("[") && rawNoPath.contains("]")) {
            rawNoPath.substringAfter("[").substringBefore("]")
        } else if (rawNoPath.contains(":") && rawNoPath.indexOf(":") == rawNoPath.lastIndexOf(":")) {
            rawNoPath.substringBefore(":")
        } else {
            rawNoPath
        }
    }
    return host?.trim()?.unwrapIPV6Host()?.lowercase()?.takeIf { it.isNotBlank() }
}

internal fun extractDnsTargets(
    dnsList: List<String>,
    isRemote: Boolean,
    ipv6Mode: Int,
    includeDefaultPublicDns: Boolean,
): Pair<Set<String>, Set<String>> {
    val domains = linkedSetOf<String>()
    val ips = linkedSetOf<String>()

    if (includeDefaultPublicDns) {
        if (isRemote) {
            domains.addAll(
                listOf(
                    "dns.google",
                    "cloudflare-dns.com",
                    "one.one.one.one",
                    "dns.quad9.net",
                    "dns.adguard-dns.com",
                    "dns.opendns.com"
                )
            )
            ips.addAll(
                listOf(
                    "8.8.8.8", "8.8.4.4",
                    "1.1.1.1", "1.0.0.1",
                    "9.9.9.9", "149.112.112.112",
                    "94.140.14.14", "94.140.15.15",
                    "208.67.222.222", "208.67.220.220",
                    "2001:4860:4860::8888", "2001:4860:4860::8844",
                    "2606:4700:4700::1111", "2606:4700:4700::1001",
                    "2620:fe::fe", "2620:fe::9",
                    "2620:119:35::35", "2620:119:53::53"
                )
            )
        } else {
            domains.addAll(
                listOf(
                    "dns.alidns.com",
                    "doh.pub",
                    "dot.pub",
                    "doh.360.cn",
                    "dot.360.cn"
                )
            )
            ips.addAll(
                listOf(
                    "223.5.5.5", "223.6.6.6",
                    "119.29.29.29", "1.12.12.12", "120.53.53.53",
                    "114.114.114.114", "114.114.115.115",
                    "180.76.76.76",
                    "1.2.4.8", "210.2.4.8",
                    "2400:3200::1", "2400:3200:baba::1"
                )
            )
        }
    }

    dnsList.forEach { raw ->
        val cleanHost = extractDnsHost(raw) ?: return@forEach
        if (cleanHost.isIpAddress()) {
            ips.add(cleanHost)
        } else {
            domains.add(cleanHost)
        }
    }

    val formattedCidrs = ips.mapNotNull { ip ->
        val clean = ip.trim().unwrapIPV6Host()
        if (ipv6Mode == IPv6Mode.DISABLE && clean.isIpAddressV6()) return@mapNotNull null
        if (ipv6Mode == IPv6Mode.ONLY && !clean.isIpAddressV6()) return@mapNotNull null
        if (clean.contains("/")) clean
        else if (clean.isIpAddressV6()) "$clean/128"
        else "$clean/32"
    }.toSet()

    return Pair(domains, formattedCidrs)
}

internal fun buildDnsHostsMap(
    customHostsRaw: String,
    activeDnsAddresses: Iterable<String>,
    includeAllBuiltinBootstrap: Boolean,
): Map<String, List<String>> {
    val customHosts = parseDnsHosts(customHostsRaw)
    if (includeAllBuiltinBootstrap) {
        return BUILTIN_DNS_BOOTSTRAP_HOSTS + customHosts
    }
    val activeHosts = activeDnsAddresses.mapNotNull { extractDnsHost(it) }
        .filterNot { it.isIpAddress() }
        .toSet()
    return BUILTIN_DNS_BOOTSTRAP_HOSTS.filterKeys { it in activeHosts } + customHosts
}

internal fun resolveDnsServerDomainResolver(
    address: String,
    dnsHosts: Map<String, List<String>>,
    ipv6Mode: Int,
    fallbackResolver: String,
): String {
    val host = extractDnsHost(address) ?: return fallbackResolver
    if (host.isIpAddress()) return fallbackResolver
    val candidates = dnsHosts[host] ?: return fallbackResolver
    val hasCompatibleIp = when (ipv6Mode) {
        IPv6Mode.DISABLE -> candidates.any { !it.contains(':') }
        IPv6Mode.ONLY -> candidates.any { it.contains(':') }
        else -> candidates.isNotEmpty()
    }
    return if (hasCompatibleIp) TAG_DNS_HOSTS else fallbackResolver
}

private fun parseDnsHosts(value: String): Map<String, List<String>> {
    val hosts = linkedMapOf<String, MutableList<String>>()
    value.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#")) return@forEach
        val tokens = trimmed.split("\\s+".toRegex())
        if (tokens.size < 2) return@forEach
        val domain = tokens.first().lowercase()
        val addresses = tokens.drop(1).filter { it.isIpAddress() }
        if (addresses.isEmpty()) return@forEach
        hosts.getOrPut(domain) { mutableListOf() }.addAll(addresses)
    }
    return hosts.mapValues { (_, addresses) -> addresses.distinct() }
}

private val BUILTIN_DNS_BOOTSTRAP_HOSTS: Map<String, List<String>> = mapOf(
    "dns.google" to listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"),
    "cloudflare-dns.com" to listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
    "one.one.one.one" to listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
    "dns.quad9.net" to listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9"),
    "dns.adguard-dns.com" to listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff"),
    "dns.alidns.com" to listOf("223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1"),
    "doh.pub" to listOf("1.12.12.12", "120.53.53.53"),
    "dot.pub" to listOf("1.12.12.12", "120.53.53.53")
)

private fun serverHostOf(bean: AbstractBean): String? {
    val fallback = bean.serverAddress?.takeIf { it.isNotBlank() }
    if (bean is ConfigBean) {
        return try {
            val map = gson.fromJson(bean.config, mutableMapOf<String, Any>().javaClass)
            map["server"]?.toString()?.takeIf { it.isNotBlank() } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }
    return fallback
}

fun sanitizeSingBoxConfig(rawConfig: String): String {
    if (rawConfig.isBlank()) return rawConfig
    return rawConfig.replace(
        Regex(""""stack"\s*:\s*"(?:gvisor|mixed)"""", RegexOption.IGNORE_CASE),
        """"stack": "go""""
    )
}

fun buildConfig(
    proxy: ProxyEntity, forTest: Boolean = false, forExport: Boolean = false
): ConfigBuildResult = buildConfigInternal(proxy, forTest, forExport, emptySet())

private fun buildConfigInternal(
    proxy: ProxyEntity, forTest: Boolean, forExport: Boolean, excludedChains: Set<Long>,
): ConfigBuildResult {

    if (proxy.type == TYPE_CONFIG) {
        val bean = proxy.requireBean() as ConfigBean
        if (bean.type == 0) {
            val tagProxy = proxy.displayName()
            val sanitized = sanitizeSingBoxConfig(bean.config)
            return ConfigBuildResult(
                sanitized,
                listOf(),
                proxy.id, //
                mapOf(tagProxy to listOf(proxy)), //
                mapOf(proxy.id to tagProxy), //
                -1L
            )
        }
    }

    val trafficMap = HashMap<String, List<ProxyEntity>>()
    val tagMap = HashMap<Long, String>()
    val customChainTagMap = HashMap<BalancerMemberChainKey, String>()
    val balancerMemberMap = HashMap<Long, List<Long>>()
    val balancerTagMap = HashMap<Long, String>()
    var mainChainBalancerId = 0L
    val outboundTagProfileMap = HashMap<String, Long>()
    val globalOutbounds = HashMap<Long, String>()
    val readableNames = mutableSetOf(TAG_DIRECT, TAG_BYPASS, TAG_BLOCK, TAG_FRAGMENT, TAG_MIXED, TAG_PROXY)
    val group = SagerDatabase.groupDao.getById(proxy.groupId)
    val groupTag = group?.name?.trim()?.takeIf { it.isNotBlank() } ?: TAG_PROXY
    readableNames.add(groupTag)

    val globalMode = !forTest && DataStore.globalMode
    val isSmartRouting = !forTest && DataStore.smartMode && !globalMode
    val extraRules = when {
        forTest || globalMode -> listOf()
        isSmartRouting -> io.nekohasekai.sagernet.route.SmartRouteRules.buildSmartRules(DataStore.smartRouteCountry)
        else -> SagerDatabase.rulesDao.enabledRules()
    }
    val extraProxies =
        if (forTest) mapOf() else SagerDatabase.proxyDao.getEntities(extraRules.mapNotNull { rule ->
            rule.outbound.takeIf { it != proxy.id && rule.referencesProfile() }
        }.toHashSet().toList()).associateBy { it.id }
    val buildSelector = !forTest && group?.isSelector == true && !forExport
    val userDNSRuleList = mutableListOf<DNSRule_DefaultOptions>()
    val domainListDNSDirectForce = mutableListOf<String>()
    val bypassDNSBeans = hashSetOf<AbstractBean>()
    val perGroupResolver = HashMap<Long, String>()
    val perGroupServerHosts = HashMap<Long, MutableSet<String>>()
    val hostResolvers = HashMap<String, MutableSet<String>>()
    val nonCustomFinalHosts = hashSetOf<String>()
    val groupCache = HashMap<Long, ProxyGroup?>()
    val serviceMode = DataStore.serviceMode
    val isVPN = serviceMode == Key.MODE_VPN
    val tunInboundTags = listOf("tun-in")
    val bind = if (!forTest && DataStore.allowAccess) "0.0.0.0" else LOCALHOST
    val remoteDns = DataStore.remoteDns.split("\n")
        .mapNotNull { dns -> dns.trim().takeIf { it.isNotBlank() && !it.startsWith("#") } }
    val directDNS = configuredDirectDns()
    val enableDnsRouting = DataStore.enableDnsRouting
    val useFakeDns = shouldUseFakeDns(
        enableFakeDns = DataStore.enableFakeDns,
        forTest = forTest,
        serviceMode = DataStore.serviceMode,
        proxyApps = DataStore.proxyApps,
        bypass = DataStore.bypass,
    )
    // sing-box 1.13 已移除 sniff_override_destination（sniff 规则动作不再覆盖目标地址），
    // trafficSniffing 退化为开关语义（>0 即启用）。
    val needSniff = DataStore.trafficSniffing > 0
    val externalIndexMap = ArrayList<IndexEntity>()
    // 测速配置必须与正式连接一致（对齐 husi）：沿用用户的 IPv6 模式。
    // 曾强制 ENABLE——测速拨号的协议族选择与真实路径不同，
    // v6 不通的网络里测速假 err（节点实际可用），反之假成功。
    val ipv6Mode = DataStore.ipv6Mode
    val rawDirectDomainStrategy = SingBoxOptionsUtil.domainStrategy("dns-direct")
    if (!forTest && !forExport) {
        runCatching { Libcore.setDirectIPv6Policy(ipv6Mode, rawDirectDomainStrategy) }
        runCatching { NetworkIPv6Detector.syncToCore() }
    }

    fun genDomainStrategy(noAsIs: Boolean): String {
        return when {
            !noAsIs -> ""
            ipv6Mode == IPv6Mode.DISABLE -> "ipv4_only"
            ipv6Mode == IPv6Mode.PREFER -> "prefer_ipv6"
            ipv6Mode == IPv6Mode.ONLY -> "ipv6_only"
            else -> "prefer_ipv4"
        }
    }

    // 旧 fork 的 "hosts" DNS 地址 = 系统解析器；官方内核无此 scheme，对应 "local"
    // （官方 legacy 升级会把裸 "hosts" 误判为 UDP 服务器域名，静默失败）。
    // 仅用于 dns-direct / 订阅 resolver 等"本就应本机直解"的场景，远程 DNS 禁止走此函数。
    fun normalizeDnsAddress(address: String): String = if (address == "hosts") "local" else address

    // 远程 DNS 必须由节点代访问（配合下方 detour=当前节点），绝不能归一化为本机直解的 local：
    // 官方内核下 local/hosts/fakeip 都是本机解析占位符（Android 上 local 走平台接口经物理网卡
    // 直连系统 DNS），用作远程即 DNS 泄露，与 fork 时代 hosts 语义不对齐。
    // 统一回退为公共 DoH 并 Toast 提示用户修改设置。
    fun normalizeRemoteDnsAddress(address: String): String {
        return when (address) {
            "hosts", "local", "localhost", "fakeip" -> {
                runOnMainDispatcher {
                    Toast.makeText(
                        SagerNet.application,
                        "Warning: \"$address\" is not supported as remote DNS and has been replaced with https://8.8.8.8/dns-query. Please update your remote DNS setting.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                "https://8.8.8.8/dns-query"
            }

            else -> address
        }
    }

    fun buildDnsServer(
        address: String,
        tag: String,
        detour: String? = null,
        domainResolver: String? = null,
        domainStrategy: String? = null
    ): DNSServerOptions {
        val trimmed = address.trim()
        if (trimmed == "local" || trimmed == "hosts") {
            return DNSServerOptions().apply {
                this.type = "local"
                this.tag = tag
                this.detour = detour
            }
        }
        if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("http://", ignoreCase = true)) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val host = uri?.host ?: trimmed.removePrefix("https://").removePrefix("http://").substringBefore("/").substringBefore(":")
            val port = if (uri != null && uri.port != -1) uri.port else 443
            val path = if (uri != null && !uri.rawPath.isNullOrEmpty()) uri.rawPath else "/dns-query"
            return DNSServerOptions().apply {
                this.type = "https"
                this.tag = tag
                this.server = host
                this.server_port = port
                this.path = path
                this.detour = detour
                if (!host.isIpAddress()) {
                    this.domain_resolver = domainResolver
                    this.domain_strategy = domainStrategy
                }
            }
        }
        if (trimmed.startsWith("h3://", ignoreCase = true)) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val host = uri?.host ?: trimmed.removePrefix("h3://").substringBefore("/").substringBefore(":")
            val port = if (uri != null && uri.port != -1) uri.port else 443
            val path = if (uri != null && !uri.rawPath.isNullOrEmpty()) uri.rawPath else "/dns-query"
            return DNSServerOptions().apply {
                this.type = "h3"
                this.tag = tag
                this.server = host
                this.server_port = port
                this.path = path
                this.detour = detour
                if (!host.isIpAddress()) {
                    this.domain_resolver = domainResolver
                    this.domain_strategy = domainStrategy
                }
            }
        }
        if (trimmed.startsWith("tls://", ignoreCase = true)) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val host = uri?.host ?: trimmed.removePrefix("tls://").substringBefore("/").substringBefore(":")
            val port = if (uri != null && uri.port != -1) uri.port else 853
            return DNSServerOptions().apply {
                this.type = "tls"
                this.tag = tag
                this.server = host
                this.server_port = port
                this.detour = detour
                if (!host.isIpAddress()) {
                    this.domain_resolver = domainResolver
                    this.domain_strategy = domainStrategy
                }
            }
        }
        if (trimmed.startsWith("quic://", ignoreCase = true)) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val host = uri?.host ?: trimmed.removePrefix("quic://").substringBefore("/").substringBefore(":")
            val port = if (uri != null && uri.port != -1) uri.port else 853
            return DNSServerOptions().apply {
                this.type = "quic"
                this.tag = tag
                this.server = host
                this.server_port = port
                this.detour = detour
                if (!host.isIpAddress()) {
                    this.domain_resolver = domainResolver
                    this.domain_strategy = domainStrategy
                }
            }
        }
        if (trimmed.startsWith("tcp://", ignoreCase = true)) {
            val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
            val host = uri?.host ?: trimmed.removePrefix("tcp://").substringBefore("/").substringBefore(":")
            val port = if (uri != null && uri.port != -1) uri.port else 53
            return DNSServerOptions().apply {
                this.type = "tcp"
                this.tag = tag
                this.server = host
                this.server_port = port
                this.detour = detour
                if (!host.isIpAddress()) {
                    this.domain_resolver = domainResolver
                    this.domain_strategy = domainStrategy
                }
            }
        }
        val raw = if (trimmed.startsWith("udp://", ignoreCase = true)) trimmed.removePrefix("udp://") else trimmed
        val host: String
        val port: Int
        if (raw.startsWith("[") && raw.contains("]")) {
            host = raw.substringAfter("[").substringBefore("]")
            val after = raw.substringAfter("]")
            port = if (after.startsWith(":") && after.length > 1) after.substring(1).toIntOrNull() ?: 53 else 53
        } else if (raw.contains(":") && raw.indexOf(":") == raw.lastIndexOf(":")) {
            host = raw.substringBefore(":")
            port = raw.substringAfter(":").toIntOrNull() ?: 53
        } else {
            host = raw
            port = 53
        }
        return DNSServerOptions().apply {
            this.type = "udp"
            this.tag = tag
            this.server = host
            this.server_port = port
            this.detour = detour
            if (!host.isIpAddress()) {
                this.domain_resolver = domainResolver
                this.domain_strategy = domainStrategy
            }
        }
    }

    return MyOptions().apply {
        // forTest 不配 experimental：Go 侧 NewTestSingBoxInstance 不注册
        // PlatformLogWriter，官方内核据此不再强制创建 CacheFile/ClashServer
        // （官方 box.go 的 needCacheFile/needClashAPI 分支），测速完全不产生
        // cache.db——曾因此引发主进程并发共享 bbolt 文件损坏闪退，现从根上移除。
        if (!forTest) {
            experimental = ExperimentalOptions().apply {
                cache_file = CacheFile().apply {
                    enabled = true
                    path = "../cache/cache.db"
                    store_fakeip = true
                    store_dns = true
                }

                if (DataStore.enableClashAPI || DataStore.allowAccess) {
                    clash_api = ClashAPIOptions().apply {
                        external_controller = "127.0.0.1:9090"
                        external_ui = "../files/yacd"
                        secret = DataStore.clashApiSecret
                    }
                }
            }
        }

        log = LogOptions().apply {
            level = when (DataStore.logLevel) {
                0 -> "panic"
                1 -> "warn"
                2 -> "info"
                3 -> "debug"
                4 -> "trace"
                else -> "info"
            }
        }

        dns = DNSOptions().apply {
            servers = mutableListOf()
            rules = mutableListOf()
            independent_cache = true
            cache_capacity = 8192L
            optimistic = true
        }

        fun autoDnsDomainStrategy(s: String, isProxied: Boolean = false): String? {
            if (ipv6Mode == IPv6Mode.DISABLE) {
                return "ipv4_only"
            }
            if (ipv6Mode == IPv6Mode.ONLY) {
                return "ipv6_only"
            }
            if (s.isNotEmpty()) {
                return s
            }
            return when (ipv6Mode) {
                IPv6Mode.DISABLE -> "ipv4_only"
                IPv6Mode.ENABLE -> "prefer_ipv4"
                IPv6Mode.PREFER -> if (isProxied) "prefer_ipv4" else "prefer_ipv6"
                IPv6Mode.ONLY -> "ipv6_only"
                else -> null
            }
        }

        inbounds = mutableListOf()

        if (!forTest) {
            if (isVPN) inbounds.add(Inbound_TunOptions().apply {
                type = "tun"
                tag = "tun-in"
                interface_name = "tun0"
                // sing-box 1.15 官方全面废弃 stack 字段，底层统一采用高性能原生 sing-tun 协议栈
                stack = null
                // MTU 双端与 VpnService 严格 100% 对齐，完全遵从用户自主配置（默认 1360 安全基准，RFC 8200 限制 1280..9000），
                // 杜绝双端脱节引发的 PMTUD 丢包黑洞，保障全网大文件与视频上传稳定满速。
                mtu = DataStore.mtu.coerceIn(1280, 9000)
                auto_route = true
                strict_route = DataStore.strictRoute
                udp_timeout = 300L
                // 分应用代理防御：同步注入应用包名白名单/黑名单
                if (DataStore.proxyApps) {
                    val individualPkgs = DataStore.individual.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    if (individualPkgs.isNotEmpty()) {
                        if (DataStore.bypass) {
                            exclude_package = individualPkgs
                        } else {
                            include_package = individualPkgs
                        }
                    }
                }
                // sing-box 1.13 移除了入站 sniff/domain_strategy 字段，
                // 改由路由规则动作实现（见下方 route.rules 构建处）；
                // inet4_address/inet6_address 与 endpoint_independent_nat 已于 1.12 移除（构造函数硬报错），
                // address 为合并后的新字段。
                address = when (ipv6Mode) {
                    IPv6Mode.DISABLE -> listOf(VpnService.PRIVATE_VLAN4_CLIENT + "/30")
                    else -> listOf(
                        VpnService.PRIVATE_VLAN4_CLIENT + "/30",
                        VpnService.PRIVATE_VLAN6_CLIENT + "/126"
                    )
                }
            })
            if (!DataStore.mixedInboundDisabled) inbounds.add(Inbound_MixedOptions().apply {
                type = "mixed"
                tag = TAG_MIXED
                listen = bind
                listen_port = DataStore.mixedPort
                if (DataStore.allowAccess) {
                    // Recycle idle shared UDP sessions faster so disconnected peer states clear promptly.
                    udp_timeout = 60L
                }
                if (DataStore.mixedInboundNeedsAuth) {
                    users = listOf(User().also { u ->
                        u.username = DataStore.mixedUsername
                        u.password = DataStore.mixedPassword
                    })
                }
            })
        }

        endpoints = mutableListOf()
        outbounds = mutableListOf()

        // init routing object
        route = RouteOptions().apply {
            auto_detect_interface = true
            override_android_vpn = true
            find_process = !forTest && (
                (isVPN && !DataStore.globalMode) ||
                    extraRules.any { it.packages.isNotEmpty() } ||
                    DataStore.enableClashAPI
                )
            rules = mutableListOf()
            rule_set = mutableListOf()

            // 默认域名解析器强制走加密抗污染直连 DNS，彻底消除出站节点服务器域名被移动运营商 DNS 劫持污染与死锁
            default_domain_resolver = "dns-direct"

            // 优化 Happy Eyeballs 并发拨号回退延迟（RFC 8305 推荐 100ms，消除上游默认 300ms 累积等待导致的建连迟钝）
            default_fallback_delay = "100ms"

            // 双网络加速与并发拨号策略
            // hybrid: 在所有可用接口并发传输；fallback: 并发快速容灾拨号（Happy Eyeballs）
            if (DataStore.dualNetworkAcceleration) {
                default_network_strategy = "hybrid"
            } else if (DataStore.concurrentDial) {
                default_network_strategy = "fallback"
            }
        }

        val defaultServerDomainStrategy = when (ipv6Mode) {
            IPv6Mode.DISABLE -> "ipv4_only"
            IPv6Mode.ONLY -> "ipv6_only"
            else -> SingBoxOptionsUtil.domainStrategy("server")
        }
        val chainCtx = ChainGraphContext(
            forTest = forTest,
            ipv6Mode = ipv6Mode,
            defaultServerDomainStrategy = defaultServerDomainStrategy,
            outbounds = outbounds,
            inbounds = inbounds,
            route = route,
            trafficMap = trafficMap,
            customChainTagMap = customChainTagMap,
            balancerMemberMap = balancerMemberMap,
            balancerTagMap = balancerTagMap,
            outboundTagProfileMap = outboundTagProfileMap,
            globalOutbounds = globalOutbounds,
            readableNames = readableNames,
            bypassDNSBeans = bypassDNSBeans,
            perGroupResolver = perGroupResolver,
            perGroupServerHosts = perGroupServerHosts,
            hostResolvers = hostResolvers,
            nonCustomFinalHosts = nonCustomFinalHosts,
            groupCache = groupCache,
            externalIndexMap = externalIndexMap,
            domainListDNSDirectForce = domainListDNSDirectForce,
            forExport = forExport,
            mainProfileId = proxy.id,
        )

        fun buildChain(
            chainId: Long,
            entity: ProxyEntity,
            useGroupFront: Boolean = true,
            useGroupLanding: Boolean = true,
            externalDetour: String? = null,
            isMainChain: Boolean = (chainId == 0L),
        ): String {
            val tag = chainCtx.buildChain(
                chainId = chainId,
                entity = entity,
                useGroupFront = useGroupFront,
                useGroupLanding = useGroupLanding,
                externalDetour = externalDetour,
                isMainChain = isMainChain,
            )
            if (mainChainBalancerId == 0L && chainCtx.mainChainBalancerId > 0L) {
                mainChainBalancerId = chainCtx.mainChainBalancerId
            }
            return tag
        }

        // build outbounds
        val emptyBalancers = hashMapOf<Long, String>()
        if (buildSelector) {
            val list = if (group != null && group.id != 0L) {
                SagerDatabase.proxyDao.getByGroup(group.id)
            } else {
                val all = SagerDatabase.proxyDao.getAll()
                if (all.size > 1) all else listOf(proxy)
            }.filter { entity ->
                !DataStore.isGroupDisabled(entity.groupId)
            }.ifEmpty { listOf(proxy) }

            val invalidChains = mutableSetOf<Long>()
            list.forEach {
                if (it.id in excludedChains) return@forEach
                val builtTag = try {
                    buildChain(it.id, it, isMainChain = (it.id == proxy.id))
                } catch (error: InvalidChainException) {
                    if (it.id == proxy.id || it.id in extraProxies || excludedChains.isNotEmpty()) throw error
                    invalidChains.add(it.id)
                    return@forEach
                } catch (empty: EmptyUnselectedBalancerException) {
                    emptyBalancers[it.id] = empty.balancerName
                    return@forEach
                }
                tagMap[it.id] = builtTag
                if (it.type != ProxyEntity.TYPE_BALANCER) {
                    outboundTagProfileMap[builtTag] = it.id
                }
            }
            // A broken, unselected chain may have already emitted partial outbounds.
            // Rebuild once from clean state, keeping fast switching for all valid peers.
            if (invalidChains.isNotEmpty()) {
                return buildConfigInternal(proxy, forTest, forExport, invalidChains)
            }
            if (tagMap.isEmpty()) {
                val mainTag = buildChain(0, proxy)
                tagMap[proxy.id] = mainTag
            }
            outbounds.add(0, buildSelectorOutbound(tagMap[proxy.id], tagMap.values.toList(), customTag = TAG_PROXY))
            trafficMap[TAG_PROXY] = listOf(proxy)
        } else {
            val mainTag = buildChain(0, proxy)
            tagMap[proxy.id] = mainTag
        }
        // build outbounds from route item
        extraProxies.forEach { (key, p) ->
            try {
                tagMap[key] = buildChain(key, p, isMainChain = false)
            } catch (empty: EmptyUnselectedBalancerException) {
                emptyBalancers[key] = empty.balancerName
            }
        }

        val mainProxyTag = (if (buildSelector) TAG_PROXY else tagMap[proxy.id]) ?: TAG_PROXY

        if (!forTest) {
            // 关键安全隔离：本地回环与链路本地地址强制直连，
            // 彻底防止 TUN 内部回环（TX/RX 对称空耗 50kB/s、CPU 狂飙 340% 的根本原因）
            route.rules.add(Rule_DefaultOptions().apply {
                ip_cidr = listOf(
                    "127.0.0.0/8",
                    "::1/128",
                    "169.254.0.0/16",
                    "fe80::/10"
                )
                outbound = TAG_DIRECT
            })

            // 统一拦截不可路由的 IPv4/IPv6 组播及保留网段，避免关闭「绕过局域网」时进入用户规则或代理；
            // 开启「绕过局域网」时 224.0.0.0/3 本身不经 TUN，不影响局域网投屏与 mDNS。
            route.rules.add(Rule_DefaultOptions().apply {
                ip_cidr = listOf("224.0.0.0/3", "ff00::/8")
                action = "reject"
            })

            // 绕过内部网络（无论全局还是规则模式，只要开启绕过局域网均生效）
            if (DataStore.bypassLan) {
                route.rules.add(Rule_DefaultOptions().apply {
                    ip_cidr = listOf(
                        "10.0.0.0/8",
                        "172.16.0.0/12",
                        "192.168.0.0/16",
                        "fc00::/7"
                    )
                    outbound = TAG_DIRECT
                })
            }
        }

        val invalidRuleNames = linkedSetOf<String>()
        val userRulesStartIndex = route.rules.size
        val customIpRuleSetTags = hashSetOf<String>()

        // 在应用用户规则之前检查全局模式
        if (globalMode) {
            // 全局模式下的规则处理
            route.rules.add(Rule_DefaultOptions().apply {
                inbound = tunInboundTags
                outbound = mainProxyTag
            })

            // 禁用混合入站时不生成入站系的规则
            if (!DataStore.mixedInboundDisabled) route.rules.add(Rule_DefaultOptions().apply {
                inbound = listOf(TAG_MIXED)
                outbound = mainProxyTag
            })

            route.final_ = mainProxyTag
        } else {
            // 应用用户规则
            val geosite = GeositeResolver.current()
            for (rule in extraRules) {
                if (rule.packages.isNotEmpty()) {
                    PackageCache.awaitLoadSync()
                }
                val effectivePackages = rule.packages.toMutableSet()
                val officialTelegramPackages = setOf(
                    "org.telegram.messenger",
                    "org.telegram.messenger.web",
                    "org.telegram.messenger.beta"
                )
                if (effectivePackages.any { it in officialTelegramPackages }) {
                    effectivePackages.addAll(officialTelegramPackages)
                }
                if (!isVPN && effectivePackages.isNotEmpty() && shouldWarnPackageRuleNeedsVpn(rule)) {
                    runOnMainDispatcher {
                        Toast.makeText(
                            SagerNet.application,
                            SagerNet.application.getString(R.string.route_need_vpn, rule.displayName()),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                val uidList = effectivePackages.mapNotNull {
                    (PackageCache[it] ?: runCatching {
                        SagerNet.application.packageManager.getApplicationInfo(it, 0).uid
                    }.getOrNull())?.takeIf { uid -> uid >= 1000 }
                }.toHashSet().toList()
                val ruleSets = mutableListOf<RuleSet>()

                val domainList = if (rule.domains.isNotBlank()) rule.domains.listByLineOrComma() else null
                val ipList = if (rule.ip.isNotBlank()) rule.ip.listByLineOrComma() else null
                val inlineDomainList = domainList?.filterNot { it.startsWith("geosite:") || it.startsWith("geosite-") }
                // Resolve old country templates at runtime without rewriting user rules or remote SRS tags.
                val legacyGeositeList = domainList?.filter { it.startsWith("geosite:") || it.startsWith("geosite-") }
                    ?.map { if (isSmartRouting) it else geosite.resolveLegacy(it) }
                val inlineIpList = ipList?.filter {
                    it == "geoip:private" || it == "geoip-private" || (!it.startsWith("geoip:") && !it.startsWith("geoip-"))
                }
                val legacyGeoipList = ipList?.filter {
                    it != "geoip:private" && it != "geoip-private" && (it.startsWith("geoip:") || it.startsWith("geoip-"))
                }
                val hasConfigDomainCriteria = RouteRuleEditor.hasDomainMatchFields(rule.config)

                // 存储ruleset标签和类型信息: Pair(tag, isIPRuleset)
                val rulesetTags = mutableListOf<Pair<String, Boolean>>()
                if (rule.ruleset.isNotBlank()) {
                    val rulesetUrls = RuleSets.entries(rule.ruleset)
                    rulesetUrls.forEach { origUrl ->
                        val (url, isIPRuleset, preferredTag) = io.nekohasekai.sagernet.route.RuleSetCatalog.resolveEntry(origUrl)
                        val tag = generateRemoteRuleSet(url, ruleSets, DataStore.rulesUpdateInterval, preferredTag)
                        rulesetTags.add(Pair(tag, isIPRuleset))
                    }
                }

                val hasInlineDomainCriteria = !inlineDomainList.isNullOrEmpty() || hasConfigDomainCriteria
                val domainRulesetTags = (rulesetTags.filter { !it.second }.map { it.first } + legacyGeositeList.orEmpty()).distinct()
                val hasDomainRuleset = domainRulesetTags.isNotEmpty()
                val hasDomainCriteria = hasInlineDomainCriteria || legacyGeositeList?.isNotEmpty() == true
                val hasInlineIpCriteria = !inlineIpList.isNullOrEmpty()
                val ipRulesetTags = (rulesetTags.filter { it.second }.map { it.first } + legacyGeoipList.orEmpty()).distinct()
                customIpRuleSetTags.addAll(ipRulesetTags)
                val hasIpRuleset = ipRulesetTags.isNotEmpty()
                val hasIpCriteria = hasInlineIpCriteria || hasIpRuleset
                val isAppOnlyDns =
                    (uidList.isNotEmpty() || effectivePackages.isNotEmpty()) &&
                        !hasDomainCriteria &&
                        !hasIpCriteria &&
                        !hasDomainRuleset &&
                        rule.port.isBlank() &&
                        rule.sourcePort.isBlank() &&
                        rule.network.isBlank() &&
                        rule.source.isBlank() &&
                        rule.protocol.isBlank()
                val routingAction = RouteRuleEditor.action(rule.config, rule.outbound)
                val rawOutId = rule.outbound
                val isEmptyBalancerOutbound = rawOutId in emptyBalancers
                val targetOutbound = when (rawOutId) {
                    0L -> mainProxyTag
                    -1L -> TAG_BYPASS
                    -2L -> TAG_BLOCK
                    else -> when {
                        rawOutId == proxy.id -> mainProxyTag
                        isEmptyBalancerOutbound -> ""
                        else -> tagMap[rawOutId] ?: ""
                    }
                }
                if (RouteRuleEditor.needsOutbound(rule.config, rule.outbound) && targetOutbound.isBlank()) {
                    throw RouteTargetException(rule, emptyBalancers[rawOutId])
                }
                val extendedMatch = RouteRuleEditor.json(rule.config)
                val scopedMatch = RouteRuleEditor.DNS_SCOPED_MATCH_EXCLUDED
                val usesDnsOutbound = routingAction in setOf("route", "reject") && scopedMatch.none { extendedMatch.has(it) }
                val shouldAddDnsRule = usesDnsOutbound && (hasDomainCriteria || isAppOnlyDns)
                val customDnsServer = RouteRuleEditor.resolveDnsServerOverride(rule.config, routingAction, rule.outbound)

                fun makeDomainDnsRuleObj(): DNSRule_DefaultOptions? {
                    if (!hasInlineDomainCriteria) return null
                    return DNSRule_DefaultOptions().apply {
                        inlineDomainList?.takeIf { it.isNotEmpty() }?.let { makeSingBoxRule(it) }
                        if (hasConfigDomainCriteria) {
                            RouteRuleEditor.mergeDomainMatchersInto(this, rule.config)
                        }
                    }
                }

                fun makeAppDnsRuleObj(): List<DNSRule_DefaultOptions> {
                    val list = mutableListOf<DNSRule_DefaultOptions>()
                    if (effectivePackages.isNotEmpty()) {
                        list.add(DNSRule_DefaultOptions().apply {
                            package_name = effectivePackages.toList()
                        })
                    }
                    if (uidList.isNotEmpty()) {
                        list.add(DNSRule_DefaultOptions().apply {
                            user_id = uidList
                        })
                    }
                    return list
                }

                when (if (routingAction == "reject") -2L else rule.outbound) {
                    -1L -> {
                        if (usesDnsOutbound) {
                            val directDnsServer = customDnsServer ?: "dns-direct"
                            makeDomainDnsRuleObj()?.let { userDNSRuleList += it.apply { server = directDnsServer } }
                            if (isAppOnlyDns) {
                                makeAppDnsRuleObj().forEach { userDNSRuleList += it.apply { server = directDnsServer } }
                            }
                            for (tag in domainRulesetTags) {
                                userDNSRuleList += DNSRule_DefaultOptions().apply {
                                    rule_set = mutableListOf(tag)
                                    server = directDnsServer
                                }
                            }
                        }
                    }

                    -2L -> {
                        if (usesDnsOutbound) {
                            makeDomainDnsRuleObj()?.let { userDNSRuleList += it.apply { action = "reject" } }
                            if (isAppOnlyDns) {
                                makeAppDnsRuleObj().forEach { userDNSRuleList += it.apply { action = "reject" } }
                            }
                            for (tag in domainRulesetTags) {
                                userDNSRuleList += DNSRule_DefaultOptions().apply {
                                    rule_set = mutableListOf(tag)
                                    action = "reject"
                                }
                            }
                        }
                    }

                    else -> {
                        if (usesDnsOutbound) {
                            val useFakeForRule = useFakeDns && customDnsServer != RouteRuleEditor.DNS_SERVER_REMOTE
                            makeDomainDnsRuleObj()?.let {
                                if (useFakeForRule) {
                                    userDNSRuleList += it.apply {
                                        server = "dns-fake"
                                        inbound = tunInboundTags
                                        query_type = listOf("A", "AAAA")
                                    }
                                } else {
                                    userDNSRuleList += it.apply { server = "dns-remote" }
                                }
                            }
                            if (isAppOnlyDns) {
                                makeAppDnsRuleObj().forEach {
                                    if (useFakeForRule) {
                                        userDNSRuleList += it.apply {
                                            server = "dns-fake"
                                            inbound = tunInboundTags
                                            query_type = listOf("A", "AAAA")
                                        }
                                    } else {
                                        userDNSRuleList += it.apply { server = "dns-remote" }
                                    }
                                }
                            }
                            for (tag in domainRulesetTags) {
                                if (useFakeForRule) {
                                    userDNSRuleList += DNSRule_DefaultOptions().apply {
                                        rule_set = mutableListOf(tag)
                                        server = "dns-fake"
                                        inbound = tunInboundTags
                                        query_type = listOf("A", "AAAA")
                                    }
                                } else {
                                    userDNSRuleList += DNSRule_DefaultOptions().apply {
                                        rule_set = mutableListOf(tag)
                                        server = "dns-remote"
                                    }
                                }
                            }
                        }
                    }
                }

                fun applyCommonFilters(ruleObj: Rule_DefaultOptions) {
                    if (rule.port.isNotBlank()) {
                        ruleObj.port = mutableListOf<Int>()
                        ruleObj.port_range = mutableListOf<String>()
                        rule.port.listByLineOrComma().forEach {
                            if (it.contains(":")) {
                                ruleObj.port_range.add(it)
                            } else {
                                it.toIntOrNull()?.let { p -> ruleObj.port.add(p) }
                            }
                        }
                    }
                    if (rule.sourcePort.isNotBlank()) {
                        ruleObj.source_port = mutableListOf<Int>()
                        ruleObj.source_port_range = mutableListOf<String>()
                        rule.sourcePort.listByLineOrComma().forEach {
                            if (it.contains(":")) {
                                ruleObj.source_port_range.add(it)
                            } else {
                                it.toIntOrNull()?.let { p -> ruleObj.source_port.add(p) }
                            }
                        }
                    }
                    if (rule.network.isNotBlank()) {
                        ruleObj.network = rule.network.listByLineOrComma()
                    }
                    if (rule.source.isNotBlank()) {
                        ruleObj.source_ip_cidr = rule.source.listByLineOrComma()
                    }
                    if (rule.protocol.isNotBlank()) {
                        ruleObj.protocol = rule.protocol.listByLineOrComma()
                    }
                    if (targetOutbound == TAG_BLOCK) {
                        ruleObj.outbound = null
                        ruleObj.action = "reject"
                    } else {
                        ruleObj.outbound = targetOutbound
                    }
                    RouteRuleEditor.applyAction(ruleObj, rule.config)
                    if (hasConfigDomainCriteria) {
                        RouteRuleEditor.stripDomainMatchFromCustomConfig(ruleObj)
                    }
                }

                val generatedSubRules = mutableListOf<Rule_DefaultOptions>()
                val hasDomain = hasInlineDomainCriteria || hasDomainRuleset
                val hasIp = hasInlineIpCriteria || hasIpRuleset
                val hasApp = uidList.isNotEmpty() || rule.packages.isNotEmpty()

                // Generate independent sub-rules to achieve true OR semantics in sing-box:
                // Inline Domain / Domain RuleSet / Inline IP / IP RuleSet / App each match independently (OR),
                // without unintended AND deadlocks when users combine e.g. rule_set + domain/domain_suffix.
                if (hasDomain) {
                    if (hasInlineDomainCriteria) {
                        val domainSubRule = Rule_DefaultOptions().apply {
                            inlineDomainList?.takeIf { it.isNotEmpty() }?.let { makeSingBoxRule(it, false) }
                            if (hasConfigDomainCriteria) {
                                RouteRuleEditor.mergeDomainMatchersInto(this, rule.config)
                            }
                            applyCommonFilters(this)
                        }
                        if (!domainSubRule.checkEmpty()) generatedSubRules.add(domainSubRule)
                    }

                    if (hasDomainRuleset) {
                        val domainRulesetSubRule = Rule_DefaultOptions().apply {
                            rule_set = domainRulesetTags.toMutableList()
                            generateRuleSet(rule_set, ruleSets)
                            applyCommonFilters(this)
                        }
                        if (!domainRulesetSubRule.checkEmpty()) generatedSubRules.add(domainRulesetSubRule)
                    }
                }

                if (hasIp) {
                    if (hasInlineIpCriteria) {
                        val ipSubRule = Rule_DefaultOptions().apply {
                            inlineIpList?.takeIf { it.isNotEmpty() }?.let { makeSingBoxRule(it, true) }
                            applyCommonFilters(this)
                        }
                        if (!ipSubRule.checkEmpty()) generatedSubRules.add(ipSubRule)
                    }

                    if (hasIpRuleset) {
                        val ipRulesetSubRule = Rule_DefaultOptions().apply {
                            rule_set = ipRulesetTags.toMutableList()
                            generateRuleSet(rule_set, ruleSets)
                            applyCommonFilters(this)
                        }
                        if (!ipRulesetSubRule.checkEmpty()) generatedSubRules.add(ipRulesetSubRule)
                    }
                }

                if (hasApp) {
                    val appSubRule = Rule_DefaultOptions().apply {
                        if (uidList.isNotEmpty()) {
                            user_id = uidList
                        }
                        applyCommonFilters(this)
                    }
                    if (!appSubRule.checkEmpty()) generatedSubRules.add(appSubRule)

                    if (effectivePackages.isNotEmpty()) {
                        val pkgSubRule = Rule_DefaultOptions().apply {
                            package_name = effectivePackages.toList()
                            applyCommonFilters(this)
                        }
                        if (!pkgSubRule.checkEmpty()) generatedSubRules.add(pkgSubRule)
                    }
                }

                if (!hasDomain && !hasIp && !hasApp) {
                    val fallbackRule = Rule_DefaultOptions().apply {
                        applyCommonFilters(this)
                    }
                    if (!fallbackRule.checkEmpty()) generatedSubRules.add(fallbackRule)
                }

                // 按用户排列顺序追加整条规则，包括屏蔽和反选条件。
                val invertedGroup = RouteRuleEditor.invertedGroup(generatedSubRules)
                if (invertedGroup != null) {
                    route.rules.add(invertedGroup)
                    route.rule_set.addAll(ruleSets)
                    continue
                }
                for (subRule in generatedSubRules) {
                    if (subRule.action !in setOf("reject", "sniff", "resolve", "hijack-dns", "route-options") && subRule.outbound.isNullOrBlank()) {
                        invalidRuleNames += rule.displayName()
                    } else {
                        if (isSmartRouting &&
                            DataStore.blockQuic &&
                            subRule.action == null &&
                            subRule.outbound == mainProxyTag
                        ) {
                            val hasSelectors = subRule.package_name?.isNotEmpty() == true ||
                                subRule.user_id?.isNotEmpty() == true ||
                                subRule.rule_set?.isNotEmpty() == true ||
                                subRule.domain?.isNotEmpty() == true ||
                                subRule.domain_suffix?.isNotEmpty() == true
                            if (hasSelectors) {
                                route.rules.add(Rule_DefaultOptions().apply {
                                    package_name = subRule.package_name
                                    user_id = subRule.user_id
                                    rule_set = subRule.rule_set
                                    domain = subRule.domain
                                    domain_suffix = subRule.domain_suffix
                                    network = listOf("udp")
                                    port = listOf(443)
                                    action = "reject"
                                }.excludeAwgTransport(chainCtx.awgMappingTags))
                            }
                        }
                        route.rules.add(subRule)
                        route.rule_set.addAll(ruleSets)
                        Logs.d("[ConfigBuilder] Route rule '${rule.displayName()}' condition added -> ${subRule.outbound ?: subRule.action}")
                    }
                }
            }
        }

        // 对 rule_set tag 去重
        if (route.rule_set != null) {
            route.rule_set = route.rule_set.distinctBy { it.tag }
            // Only OwnBox-generated runtime entries use the shared, validated file.
            // Exported JSON and user-supplied JSON keep standard sing-box semantics.
            if (!forExport && !forTest) route.rule_set.forEach { set ->
                if (set.type == "remote") set.initial_path = Libcore.remoteRulePath(set.tag, set.url)
            }
        }

        val directOutboundStrategy = when {
            ipv6Mode == IPv6Mode.DISABLE -> "ipv4_only"
            ipv6Mode == IPv6Mode.ONLY -> "ipv6_only"
            rawDirectDomainStrategy in setOf("ipv4_only", "ipv6_only", "prefer_ipv4", "prefer_ipv6") -> rawDirectDomainStrategy
            ipv6Mode == IPv6Mode.PREFER -> "prefer_ipv6"
            else -> "prefer_ipv4"
        }
        for (freedom in arrayOf(TAG_DIRECT, TAG_BYPASS)) {
            outbounds.add(Outbound().apply {
                tag = freedom
                type = "direct"
                // Ensure both direct and bypass outbounds bind to Android default physical network interface
                _hack_config_map["network_strategy"] = "default"
                _hack_config_map["domain_strategy"] = directOutboundStrategy
            })
        }

        fun isExclusiveCustomHost(host: String): Boolean {
            return hostResolvers[host]?.size == 1 && !nonCustomFinalHosts.contains(host)
        }

        // Bypass Lookup for the first profile
        bypassDNSBeans.forEach {
            var serverAddr = it.serverAddress

            if (it is ConfigBean) {
                var config = mutableMapOf<String, Any>()
                config = gson.fromJson(it.config, config.javaClass)
                config["server"]?.apply {
                    serverAddr = toString()
                }
            }

            if (!serverAddr.isIpAddress()) {
                if (!isExclusiveCustomHost(serverAddr)) {
                    domainListDNSDirectForce.add("full:${serverAddr}")
                }
            }
        }

        val directAddress = directResolverAddress(directDNS, ipv6Mode, forExport)
        val normalizedDirect = normalizeDnsAddress(directAddress)
        val remoteAddress = remoteDns.firstOrNull()?.takeIf { it.isNotBlank() } ?: "https://dns.google/dns-query"
        val normalizedRemote = normalizeRemoteDnsAddress(remoteAddress)
        val activeDirectDnsInputs = (directDNS + listOf(normalizedDirect) + perGroupResolver.values).distinct()
        val activeRemoteDnsInputs = (remoteDns + listOf(normalizedRemote)).distinct()
        val dnsHosts = buildDnsHostsMap(
            customHostsRaw = DataStore.dnsHosts,
            activeDnsAddresses = activeDirectDnsInputs + activeRemoteDnsInputs,
            includeAllBuiltinBootstrap = isSmartRouting,
        )

        remoteDns.forEach {
            var address = it
            if (address.contains("://")) {
                address = address.substringAfter("://")
            }
            "https://$address".toHttpUrlOrNull()?.apply {
                if (!host.isIpAddress() && !dnsHosts.containsKey(host.lowercase())) {
                    domainListDNSDirectForce.add("full:$host")
                }
            }
        }

        dns.servers.add(DNSServerOptions().apply {
            type = "local"
            tag = RouteRuleEditor.DNS_SERVER_LOCAL
            detour = TAG_DIRECT
        })

        val directDomainResolver = resolveDnsServerDomainResolver(
            address = normalizedDirect,
            dnsHosts = dnsHosts,
            ipv6Mode = ipv6Mode,
            fallbackResolver = "dns-local",
        )
        dns.servers.add(
            buildDnsServer(
                address = normalizedDirect,
                tag = RouteRuleEditor.DNS_SERVER_DIRECT,
                detour = TAG_DIRECT,
                domainResolver = directDomainResolver,
                domainStrategy = autoDnsDomainStrategy(SingBoxOptionsUtil.domainStrategy("dns-direct"))
            )
        )

        val remoteDomainResolver = resolveDnsServerDomainResolver(
            address = normalizedRemote,
            dnsHosts = dnsHosts,
            ipv6Mode = ipv6Mode,
            fallbackResolver = "dns-direct",
        )
        dns.servers.add(
            buildDnsServer(
                address = normalizedRemote,
                tag = RouteRuleEditor.DNS_SERVER_REMOTE,
                detour = mainProxyTag,
                domainResolver = remoteDomainResolver,
                domainStrategy = autoDnsDomainStrategy(SingBoxOptionsUtil.domainStrategy("dns-remote"), isProxied = true)
            )
        )
        val effectiveDnsHosts = dnsHosts
        if (effectiveDnsHosts.isNotEmpty()) {
            dns.servers.add(DNSServerOptions().apply {
                type = "hosts"
                tag = TAG_DNS_HOSTS
                _hack_config_map["predefined"] = effectiveDnsHosts
            })
        }

        perGroupResolver.forEach { (gid, resolver) ->
            val serverTag = "dns-sub-$gid"
            val address = normalizeDnsAddress(resolver)
            val subDomainResolver = resolveDnsServerDomainResolver(
                address = address,
                dnsHosts = dnsHosts,
                ipv6Mode = ipv6Mode,
                fallbackResolver = "dns-direct",
            )
            dns.servers.add(
                buildDnsServer(
                    address = address,
                    tag = serverTag,
                    detour = TAG_DIRECT,
                    domainResolver = subDomainResolver,
                    domainStrategy = autoDnsDomainStrategy(SingBoxOptionsUtil.domainStrategy("server"))
                )
            )
        }

        dns.final_ = if (forTest) "dns-direct" else "dns-remote"
        dns.strategy = when (ipv6Mode) {
            IPv6Mode.DISABLE -> "ipv4_only"
            IPv6Mode.ONLY -> "ipv6_only"
            IPv6Mode.PREFER -> "prefer_ipv6"
            else -> "prefer_ipv4"
        }

        // dns object user rules
        if (enableDnsRouting) {
            userDNSRuleList.forEach {
                if (it.server == "dns-block") {
                    it.server = null
                    it.action = "reject"
                }
                if (!it.checkEmpty()) dns.rules.add(it)
            }
        }

        if (forTest) {
            val testRules = mutableListOf<DNSRule_DefaultOptions>()
            if (ipv6Mode == IPv6Mode.DISABLE) {
                testRules.add(DNSRule_DefaultOptions().apply {
                    query_type = listOf("AAAA")
                    action = "reject"
                })
            } else if (ipv6Mode == IPv6Mode.ONLY) {
                testRules.add(DNSRule_DefaultOptions().apply {
                    query_type = listOf("A")
                    action = "reject"
                })
            }
            if (effectiveDnsHosts.isNotEmpty()) {
                testRules.add(DNSRule_DefaultOptions().apply {
                    server = TAG_DNS_HOSTS
                    makeSingBoxRule(effectiveDnsHosts.keys.map { "full:$it" })
                })
            }
            perGroupResolver.forEach { (gid, _) ->
                val hosts = perGroupServerHosts[gid]
                    ?.filter { it.isNotBlank() && isExclusiveCustomHost(it) }
                    ?.map { "full:$it" }
                if (hosts.isNullOrEmpty()) return@forEach
                testRules.add(DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(hosts)
                    server = "dns-sub-$gid"
                    disable_cache = true
                })
            }
            // 预解析未命中时回退至 dns-direct（移除 disable_cache），避免 60+ 独立测试盒在 4G 下重复 DoH 握手超时
            if (domainListDNSDirectForce.isNotEmpty()) {
                testRules.add(DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
                    server = "dns-direct"
                })
            }
            // 兜底直连与系统出站解析，覆盖所有测试出站，杜绝死锁回退至 dns-remote
            testRules.add(DNSRule_DefaultOptions().apply {
                outbound = mutableListOf("any")
                server = "dns-direct"
            })
            dns.rules = testRules
        } else {
            val landingProbe = LandingProbeScope.create(
                mixed = !DataStore.mixedInboundDisabled,
                vpnPackage = if (isVPN && SagerNet.isInitialized()) SagerNet.application.packageName else null,
            )
            // 自定义模式下由用户规则和 DNS 设置决定 Google 域名的解析路径。
            val protectedDnsRules = buildList {
                if (isSmartRouting || globalMode) {
                    add(DNSRule_DefaultOptions().apply {
                        domain_suffix = GOOGLE_PLAY_DOMAIN_SUFFIXES
                        server = "dns-remote"
                    })
                }
                landingProbe?.let { add(it.dnsRule()) }
            }
            val firstDirectDnsIdx = findFirstDirectDnsRuleIndex(dns.rules)
            dns.rules.addAll(if (firstDirectDnsIdx >= 0) firstDirectDnsIdx else dns.rules.size, protectedDnsRules)

            // 所属国家/地区核心应用与常用域名后缀静态直连保底名单（仅在智能分流模式下附加，避免覆盖自定义路由）
            val domesticCoreDomainSuffixes = io.nekohasekai.sagernet.route.SmartRouteRules.domesticCoreDomainSuffixes(DataStore.smartRouteCountry)
            if (isSmartRouting) {
                dns.rules.add(DNSRule_DefaultOptions().apply {
                    domain_suffix = domesticCoreDomainSuffixes
                    server = "dns-direct"
                })
            }

            // 提取 directDNS 与 remoteDns 的域名及 IP/CIDR 目标（自定义模式仅保护实际配置的 DNS）
            val (rawDirectDomains, rawDirectIps) = extractDnsTargets(
                dnsList = activeDirectDnsInputs,
                isRemote = false,
                ipv6Mode = ipv6Mode,
                includeDefaultPublicDns = isSmartRouting,
            )
            val (rawRemoteDomains, remoteIps) = extractDnsTargets(
                dnsList = activeRemoteDnsInputs,
                isRemote = true,
                ipv6Mode = ipv6Mode,
                includeDefaultPublicDns = isSmartRouting,
            )
            val directDomains = rawDirectDomains - rawRemoteDomains
            val directIps = rawDirectIps - remoteIps
            val remoteDomains = rawRemoteDomains

            // 构建基础设施前置路由规则（仅保留协议嗅探、DNS 隔离与显式 reject）
            val topRouteRules = mutableListOf<SingBoxOptions.Rule>()

            // 1. hijack-dns 拦截入站 DNS 流量进入内置 DNS 引擎（最高优先级，确保 DNS 解析不被后续嗅探/解析规则阻塞干扰）
            topRouteRules.add(Rule_DefaultOptions().apply {
                port = listOf(53)
                action = "hijack-dns"
            })
            topRouteRules.add(Rule_DefaultOptions().apply {
                protocol = listOf("dns")
                action = "hijack-dns"
            })

            // 顶层秒级硬拦截 QUIC (UDP 443)：在网络层 0ms 瞬间拒绝 UDP 443 握手包（返回 ICMP 端口不可达），
            // 无需等待 100ms 嗅探超时，迫使 TikTok / YouTube / Instagram 等海外客户端无缝秒级回退至
            // 高速稳定、无丢包的 TCP TLS HTTP/2 链路。
            // 用户可在 核心设置 -> 拦截 QUIC (UDP 443) 自由开关（默认开启）。
            if (DataStore.blockQuic) {
                if (!isSmartRouting) {
                    topRouteRules.add(Rule_DefaultOptions().apply {
                        network = listOf("udp")
                        port = listOf(443)
                        action = "reject"
                    }.excludeAwgTransport(chainCtx.awgMappingTags))
                }
            }

            // Telegram 官方数据中心（DC 1~5）及核心媒体 CDN 纯 IP 段
            val telegramDcIps = listOf(
                "91.105.192.0/23",
                "91.108.4.0/22",
                "91.108.8.0/22",
                "91.108.12.0/22",
                "91.108.16.0/22",
                "91.108.20.0/22",
                "91.108.56.0/22",
                "95.161.64.0/20",
                "149.154.160.0/20",
                "185.76.151.0/24",
                "2001:67c:4e8::/48",
                "2001:b28:f23c::/46",
                "2001:b88::/32",
                "2a0a:f280::/32"
            )

            // 2. sing-box 1.13+：sniff（必须置于所有域名规则之前，否则直连/海外域名规则匹配时流量尚未完成域名嗅探）
            // 显式指定 timeout = "35ms" 与 sniffer = ["tls", "http", "quic"]，并通过 ip_cidr + invert 跳过 Telegram 纯 IP MTProto 流量嗅探
            if (needSniff) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    ip_cidr = telegramDcIps
                    invert = true
                    action = "sniff"
                    timeout = "35ms"
                    sniffer = listOf("tls", "http", "quic")
                })
            }

            // 3. resolve 动作：仅当用户显式开启“解析目标地址”时执行
            if (DataStore.resolveDestination) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    action = "resolve"
                    strategy = genDomainStrategy(true)
                })
            }

            // 4. IP 版本禁用规则
            if (ipv6Mode == IPv6Mode.DISABLE) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    ip_version = 6
                    action = "reject"
                })
            } else if (ipv6Mode == IPv6Mode.ONLY) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    ip_version = 4
                    action = "reject"
                })
            }

            // 5. 直连 DNS 硬隔离规则（锁定 direct，绝不走代理）
            if (directDomains.isNotEmpty()) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    domain = directDomains.toList()
                    outbound = TAG_DIRECT
                })
            }
            if (directIps.isNotEmpty()) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    ip_cidr = directIps.toList()
                    outbound = TAG_DIRECT
                })
            }

            // 6. 远程 DNS 硬隔离规则（强制锁定 mainProxyTag，绝不回退或走国内直连）
            if (remoteDomains.isNotEmpty()) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    domain = remoteDomains.toList()
                    outbound = mainProxyTag
                })
            }
            if (remoteIps.isNotEmpty()) {
                topRouteRules.add(Rule_DefaultOptions().apply {
                    ip_cidr = remoteIps.toList()
                    outbound = mainProxyTag
                })
            }

            // 7. 仅应用内检测使用主出站，普通应用访问同一站点仍遵循分流规则。
            landingProbe?.let { topRouteRules.add(it.routeRule(mainProxyTag)) }

            // 8. 仅智能分流内置 Play 保护。自定义路由中的商店和推送预设与普通规则同序匹配。
            if (isSmartRouting) {
                val googlePlayRouteRules = buildList {
                    add(Rule_DefaultOptions().apply {
                        domain_suffix = GOOGLE_PLAY_DOMAIN_SUFFIXES
                        outbound = mainProxyTag
                    })
                    if (isVPN) {
                        add(Rule_DefaultOptions().apply {
                            package_name = listOf(
                                "com.android.vending",
                                "com.google.android.gms",
                                "com.google.android.gsf",
                            )
                            outbound = mainProxyTag
                        })
                    }
                }
                val firstUserDirectIdx = (userRulesStartIndex until route.rules.size).firstOrNull { idx ->
                    val r = route.rules[idx] as? Rule_DefaultOptions
                    r != null && (r.outbound == TAG_BYPASS || r.outbound == TAG_DIRECT)
                } ?: route.rules.size
                route.rules.addAll(firstUserDirectIdx, googlePlayRouteRules)
            }

            // 9. 智能分流模式下本国主流服务静态直连兜底规则与未知域名按需解析真实 IP 规则
            if (isSmartRouting) {
                route.rules.add(Rule_DefaultOptions().apply {
                    domain_suffix = domesticCoreDomainSuffixes
                    outbound = TAG_DIRECT
                })
                val smartCountryCode = DataStore.smartRouteCountry.trim().lowercase().ifBlank { "cn" }
                val smartGeoipTag = "geoip:$smartCountryCode"
                val geoipIdx = (userRulesStartIndex until route.rules.size).firstOrNull { idx ->
                    val r = route.rules[idx] as? Rule_DefaultOptions
                    r != null && (r.rule_set?.contains(smartGeoipTag) == true || r.ip_cidr?.contains(smartGeoipTag) == true)
                }
                if (geoipIdx != null) {
                    val geoipRule = route.rules.removeAt(geoipIdx)
                    route.rules.add(Rule_DefaultOptions().apply {
                        action = "resolve"
                        server = "dns-remote"
                        strategy = genDomainStrategy(true)
                    })
                    route.rules.add(geoipRule)
                } else {
                    route.rules.add(Rule_DefaultOptions().apply {
                        action = "resolve"
                        server = "dns-remote"
                        strategy = genDomainStrategy(true)
                    })
                }
            } else if (!globalMode && useFakeDns && !DataStore.resolveDestination) {
                maybeInsertCustomRouteResolveBeforePublicIpRule(
                    rules = route.rules,
                    userRulesStartIndex = userRulesStartIndex,
                    ipRuleSetTags = customIpRuleSetTags,
                    strategy = genDomainStrategy(true),
                )
            }

            route.rules.addAll(0, topRouteRules)

            // Telegram 官方数据中心（DC 1~5）兜底规则：仅在智能分流模式下追加（置于所有用户自定义分流规则之后），
            // 自定义路由模式由用户规则与 final 自行决定，避免塞入隐藏业务规则。
            if (isSmartRouting) {
                if (DataStore.blockQuic) {
                    route.rules.add(Rule_DefaultOptions().apply {
                        ip_cidr = telegramDcIps
                        network = listOf("udp")
                        port = listOf(443)
                        action = "reject"
                    }.excludeAwgTransport(chainCtx.awgMappingTags))
                }
                route.rules.add(Rule_DefaultOptions().apply {
                    ip_cidr = telegramDcIps
                    outbound = mainProxyTag
                })
            }

            if (DataStore.bypassLanInCore) {
                route.rules.add(Rule_DefaultOptions().apply {
                    outbound = TAG_BYPASS
                    ip_is_private = true
                })
            }
            if (isSmartRouting && DataStore.blockQuic) {
                route.rules.add(Rule_DefaultOptions().apply {
                    network = listOf("udp")
                    port = listOf(443)
                    action = "reject"
                }.excludeAwgTransport(chainCtx.awgMappingTags))
            }
            // FakeDNS obj (sing-box 1.14: fakeip configured as a server in dns.servers)
            if (useFakeDns) {
                dns.servers.add(DNSServerOptions().apply {
                    type = "fakeip"
                    tag = RouteRuleEditor.DNS_SERVER_FAKE
                    inet4_range = "198.18.0.0/15"
                    if (ipv6Mode != IPv6Mode.DISABLE) {
                        inet6_range = "fc00::/18"
                    }
                })
                dns.rules.add(DNSRule_DefaultOptions().apply {
                    inbound = tunInboundTags
                    server = "dns-fake"
                    disable_cache = true
                    query_type = when (ipv6Mode) {
                        IPv6Mode.DISABLE -> listOf("A")
                        IPv6Mode.ONLY -> listOf("AAAA")
                        else -> listOf("A", "AAAA")
                    }
                })
            }
            if (dnsHosts.isNotEmpty()) {
                dns.rules.add(0, DNSRule_DefaultOptions().apply {
                    server = TAG_DNS_HOSTS
                    makeSingBoxRule(dnsHosts.keys.map { "full:$it" })
                })
            }
            // avoid loopback
            dns.rules.add(0, DNSRule_DefaultOptions().apply {
                outbound = mutableListOf("any")
                server = "dns-direct"
            })
            // force bypass (always top DNS rule)
            if (domainListDNSDirectForce.isNotEmpty()) {
                dns.rules.add(0, DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(domainListDNSDirectForce.toHashSet().toList())
                    server = "dns-direct"
                    disable_cache = true
                })
            }
            perGroupResolver.forEach { (gid, _) ->
                val hosts = perGroupServerHosts[gid]
                    ?.filter { it.isNotBlank() && isExclusiveCustomHost(it) }
                    ?.map { "full:$it" }
                if (hosts.isNullOrEmpty()) return@forEach

                val serverTag = "dns-sub-$gid"
                dns.rules.add(0, DNSRule_DefaultOptions().apply {
                    makeSingBoxRule(hosts)
                    server = serverTag
                })
            }
        }

        if (!forTest && ipv6Mode == IPv6Mode.DISABLE) {
            dns.rules.add(0, DNSRule_DefaultOptions().apply {
                query_type = listOf("AAAA")
                action = "reject"
            })
        } else if (!forTest && ipv6Mode == IPv6Mode.ONLY) {
            dns.rules.add(0, DNSRule_DefaultOptions().apply {
                query_type = listOf("A")
                action = "reject"
            })
        }
        if (!forTest) {
            // Return empty NOERROR for HTTPS (Type 65) and SVCB (Type 64) DNS queries immediately
            // so Chrome/Android do not stall waiting for remote DoH roundtrips on page loads.
            dns.rules.add(0, DNSRule_DefaultOptions().apply {
                query_type = listOf("HTTPS", "SVCB")
                action = "predefined"
            })
        }

        val outboundMaps = outbounds.map { it.asMap() }
        val echQueryDomains = extractEchQueryDomains(outboundMaps)
        if (echQueryDomains.isNotEmpty()) {
            // Allow outbound ECH HTTPS/SVCB (Type 65/64) lookups via dns-direct, bypassing both
            // the predefined empty NOERROR rule and any dns-remote proxy bootstrap deadlock.
            dns.rules.add(0, DNSRule_DefaultOptions().apply {
                domain = echQueryDomains
                query_type = listOf("HTTPS", "SVCB")
                server = "dns-direct"
            })
        }

        // Synchronize route.rules, route.rule_set.download_detour and route.final_ against available outbound tags
        val availableOutboundTags = outboundMaps.mapNotNull { it["tag"]?.toString() }.toSet()
        syncRuleSetDownloadDetours(route.rule_set, availableOutboundTags, mainProxyTag)
        route.rules.filterIsInstance<Rule_DefaultOptions>().forEach { r ->
            val out = r.outbound
            if (!out.isNullOrBlank() && out !in availableOutboundTags) {
                if (out == TAG_PROXY && availableOutboundTags.contains(groupTag)) {
                    r.outbound = groupTag
                } else if (out == groupTag && availableOutboundTags.contains(TAG_PROXY)) {
                    r.outbound = TAG_PROXY
                } else if (group?.name?.isNotBlank() == true && out == group.name && availableOutboundTags.contains(groupTag)) {
                    r.outbound = groupTag
                } else {
                    error("route.rules: missing outbound")
                }
            }
        }
        require(invalidRuleNames.isEmpty()) { "route.rules: missing outbound action" }
        require(route.final_.isNullOrBlank() || route.final_ in availableOutboundTags) {
            "route.final: missing outbound"
        }

        // Legacy outbounds implicitly used their first item as the default route. Endpoints are
        // partitioned out of that list, so an unset final would silently fall back to direct.
        route.ensureMainRouteFinal(mainProxyTag)
        val routeFinalState = when (route.final_) {
            null, "" -> "unset"
            mainProxyTag -> "main"
            else -> "other"
        }
        Logs.i(
            "RouteFinalTrace profileId=${proxy.id} forTest=$forTest " +
                "globalMode=$globalMode selector=$buildSelector " +
                "finalState=$routeFinalState ruleCount=${route.rules.size}"
        )

    }.let { options ->
        val configMap = finalizeRootConfig(
            options,
            globalCustomConfig = if (forTest) "" else DataStore.globalCustomConfig,
            profileCustomConfig = proxy.requireBean().customConfigJson,
        )
        val endpointTags = (configMap["endpoints"] as? List<*>)
            .orEmpty()
            .mapNotNull { (it as? Map<*, *>)?.get("tag")?.toString() }
        val outboundNodes = (configMap["outbounds"] as? List<*>)
            .orEmpty()
            .mapNotNull { it as? Map<*, *> }
        val outboundTags = outboundNodes.mapNotNull { it["tag"]?.toString() }
        val availableTags = (endpointTags + outboundTags).toSet()
        val references = buildList {
            val endpointNodes = (configMap["endpoints"] as? List<*>)
                .orEmpty()
                .mapNotNull { it as? Map<*, *> }
            (endpointNodes + outboundNodes).forEach { node ->
                val source = node["tag"]?.toString() ?: "<untagged>"
                extractOutboundReferenceTag(node["detour"])?.let {
                    add("$source->$it")
                }
                if (node["type"] in setOf("selector", "urltest", "loadbalance", "autoselect")) {
                    (node["outbounds"] as? List<*>)?.forEach { target ->
                        extractOutboundReferenceTag(target)?.let {
                            add("$source=>$it")
                        }
                    }
                }
            }
            val route = configMap["route"] as? Map<*, *>
            extractOutboundReferenceTag(route?.get("final"))?.let {
                add("route.final->$it")
            }
        }
        val unresolvedTargets = references.mapNotNull { reference ->
            reference.substringAfterLast("->", reference.substringAfterLast("=>"))
                .takeUnless { it in availableTags }
        }.distinct()
        Logs.i(
            "ChainTopologyTrace profileId=${proxy.id} forTest=$forTest " +
                "endpoints=$endpointTags outbounds=$outboundTags " +
                "references=$references unresolved=$unresolvedTargets"
        )
        val effectiveStrategyBalancerId = when {
            proxy.type == ProxyEntity.TYPE_BALANCER -> proxy.id
            proxy.type == ProxyEntity.TYPE_CHAIN && mainChainBalancerId > 0L -> mainChainBalancerId
            else -> 0L
        }
        val (activeStrategyTag, activeStrategyKind, activeStrategyId) = when {
            !forTest && !forExport && effectiveStrategyBalancerId > 0L && balancerTagMap[effectiveStrategyBalancerId] != null ->
                Triple(balancerTagMap[effectiveStrategyBalancerId].orEmpty(), "balancer", effectiveStrategyBalancerId)
            else -> Triple("", "", 0L)
        }

        ConfigBuildResult(
            if (forExport) gson.toJson(configMap) else moe.matsuri.nb4a.utils.JavaUtil.compactGson.toJson(configMap),
            externalIndexMap,
            proxy.id,
            trafficMap,
            tagMap,
            if (buildSelector) group?.id ?: 0L else -1L,
            balancerMemberMap,
            balancerTagMap,
            outboundTagProfileMap,
            activeStrategyTag,
            activeStrategyKind,
            activeStrategyId,
            if (forTest) ConfigBuildResult.TestDnsPolicy(ipv6Mode, rawDirectDomainStrategy) else null,
        )
    }

}
