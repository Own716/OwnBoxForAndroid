package io.nekohasekai.sagernet.group

import android.annotation.SuppressLint
import io.nekohasekai.sagernet.fmt.KryoConverters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SubscriptionFilterMode
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.internal.NodeNameFilter
import io.nekohasekai.sagernet.fmt.parseSingBoxOutbound
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.hysteria.Hy2PinPolicy
import io.nekohasekai.sagernet.fmt.hysteria.normalizeHysteriaPinSha256
import io.nekohasekai.sagernet.fmt.hysteria.requireHy2CertificatePins
import io.nekohasekai.sagernet.fmt.hysteria.parseHysteria1Json
import io.nekohasekai.sagernet.fmt.juicity.JuicityBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.shadowsocks.ShadowsocksBean
import io.nekohasekai.sagernet.fmt.shadowsocks.parseShadowsocks
import io.nekohasekai.sagernet.fmt.shadowsocksr.ShadowsocksRBean
import io.nekohasekai.sagernet.fmt.shadowsocksr.parseShadowsocksR
import io.nekohasekai.sagernet.fmt.snell.parseClashSnell
import io.nekohasekai.sagernet.fmt.socks.SOCKSBean
import io.nekohasekai.sagernet.fmt.ssh.SSHBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.parseTrojanGo
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.VMessBean
import io.nekohasekai.sagernet.fmt.v2ray.XhttpExtraConverter
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.fmt.v2ray.normalizeXhttpMode
import io.nekohasekai.sagernet.fmt.v2ray.setTLS
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.fmt.wireguard.awgKey
import io.nekohasekai.sagernet.fmt.wireguard.replaceAwgParameters
import io.nekohasekai.sagernet.fmt.wireguard.parseWireGuardConfig
import io.nekohasekai.sagernet.fmt.wireguard.parseWireGuardEndpoint
import io.nekohasekai.sagernet.fmt.parseMasqueClient
import io.nekohasekai.sagernet.ktx.*
import io.nekohasekai.sagernet.ktx.SubscriptionEntryErrorKind
import io.nekohasekai.sagernet.utils.DeviceHwidManager
import libcore.Libcore
import moe.matsuri.nb4a.Protocols
import moe.matsuri.nb4a.proxy.anytls.AnyTLSBean
import moe.matsuri.nb4a.proxy.config.ConfigBean
import moe.matsuri.nb4a.proxy.shadowtls.ShadowTLSBean
import moe.matsuri.nb4a.utils.JavaUtil
import moe.matsuri.nb4a.utils.Util
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.Tag
import androidx.core.net.toUri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val YAML_RAW_STRING_KEYS = setOf(
    "short-id",
    "reality-short-id",
    "public-key",
    "reality-pub-key",
    "uuid",
    "password",
    "obfs-password",
    "token",
    "psk",
    "userkey",
    "private-key",
    "pre-shared-key",
    "username",
    "name",
    "sni",
    "servername",
    "client-fingerprint",
    "global-client-fingerprint",
)

internal fun parseYamlBool(value: Any?): Boolean {
    return when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        else -> value?.toString()?.trim()?.lowercase() in setOf("true", "1", "yes")
    }
}

@Suppress("EXPERIMENTAL_API_USAGE")
object RawUpdater : GroupUpdater() {

    private class HwidRejectedException(message: String) : IllegalStateException(message)

    private fun detectHwidErrorFromMessage(message: String?, sendHwidEnabled: Boolean): String? {
        if (message.isNullOrBlank()) return null
        val lower = message.lowercase()
        if (lower.contains("x-hwid-max-devices-reached") || lower.contains("x-hwid-limit")) {
            return app.getString(R.string.subscription_hwid_max_devices_reached)
        }
        if (lower.contains("x-hwid-not-supported") && !sendHwidEnabled) {
            return app.getString(R.string.subscription_hwid_not_supported)
        }
        return null
    }

    @SuppressLint("Recycle")
    override suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    ) {

        fun groupSnapshot(group: ProxyGroup) = KryoConverters.serialize(group.copy(order = 0, userOrder = 0))
        // Do not compare mutable traffic counters as if they were user edits.
        fun profilesSnapshot(entries: List<ProxyEntity>) = entries.associate {
            it.id to KryoConverters.serialize(it.copy(tx = 0L, rx = 0L, status = 0, ping = 0,
                error = null, speedTestMode = "", speedTestDownloadBitsPerSecond = 0L,
                speedTestUploadBitsPerSecond = 0L))
        }
        val originalGroup = groupSnapshot(proxyGroup)
        val exists = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
        val originalProfiles = profilesSnapshot(exists)
        val link = subscription.link
        var proxies: List<AbstractBean>
        if (link.startsWith("content://")) {
            val contentText = app.contentResolver.openInputStream(link.toUri())
                ?.bufferedReader()
                ?.use { reader ->
                    val chunk = CharArray(8192)
                    buildString {
                        while (true) {
                            val count = reader.read(chunk)
                            if (count < 0) break
                            check(length + count <= 16 * 1024 * 1024) { "Subscription payload too large" }
                            append(chunk, 0, count)
                        }
                    }
                }

            proxies = contentText?.let { parseSubscription(contentText) }
                ?: error(app.getString(R.string.no_proxies_found_in_subscription))
        } else {

            val preferredUa = subscription.customUserAgent?.takeIf { it.isNotBlank() }
                ?: DataStore.defaultSubscriptionUserAgent

            // Fallback UA candidates in order: user preferred UA -> ClashMetaForAndroid -> NekoBox ClashMeta -> clash-meta -> v2rayNG -> v2rayN -> sing-box -> Browser
            val candidateUas = linkedSetOf(
                preferredUa,
                "ClashMetaForAndroid/2.11.5.Meta",
                "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)",
                "clash-meta",
                "v2rayNG/1.9.39",
                "v2rayN/7.8.2",
                "sing-box/1.15.0",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )

            var fetchedProxies: List<AbstractBean>? = null
            var lastRespHeaderUserinfo: String? = null
            var lastRespHeaderFilename: String? = null
            var lastRespHeaderProfileTitle: String? = null
            var lastException: Throwable? = null

            // A queued proxy-only update must not dial directly after a disconnect.
            val mode = subscription.updateMode(DataStore.subscriptionUpdateConnectionMode)
            val connected = io.nekohasekai.sagernet.bg.SubscriptionUpdater.isServiceConnectedAcrossProcesses()
            val route = subscription.resolveDownloadRoute(DataStore.subscriptionUpdateConnectionMode, connected)
                ?: throw IllegalStateException(app.getString(R.string.subscription_proxy_only_not_connected))
            val download = SubscriptionDownload(route)

            suspend fun <T> executeRequest(ua: String, useProxy: Boolean, consume: suspend (libcore.HTTPResponse) -> T): T {
                val client = Libcore.newHttpClient().apply {
                    if (useProxy) {
                        // Direct fallback belongs to the update mode, never to the dialer.
                        requireProxy()
                        tryProxyOutbound()
                    } else {
                        forceDirect()
                    }
                    when (DataStore.appTLSVersion) {
                        "1.3" -> restrictedTLS()
                    }
                }
                try {
                    val request = client.newRequest().apply {
                        if (DataStore.allowInsecureOnRequest) {
                            allowInsecure()
                        }
                        setURL(subscription.link)
                        setUserAgent(ua)
                        if (DataStore.subscriptionSendHwidHeaders) {
                            DeviceHwidManager.buildSubscriptionHeaders().forEach { (key, value) ->
                                setHeader(key, value)
                            }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    val response = download.execute(useProxy) { request.execute() }
                    currentCoroutineContext().ensureActive()
                    return consume(response)
                } finally {
                    client.close()
                }
            }

            suspend fun processResponse(response: libcore.HTTPResponse): Boolean {
                val userInfo = response.getHeader("Subscription-Userinfo")
                    ?: response.getHeader("subscription-userinfo")
                    ?: response.getHeader("Subscription-UserInfo")
                val userInfoStr = Util.getStringBox(userInfo)
                val remoteName = Util.getStringBox(response.getHeader("content-disposition"))
                val profileTitle = Util.getStringBox(
                    response.getHeader("Profile-Title")
                        ?: response.getHeader("profile-title")
                        ?: response.getHeader("X-Profile-Title")
                        ?: response.getHeader("x-profile-title")
                )

                val contentStr = Util.getStringBox(response.contentString)
                if (contentStr.length > 16 * 1024 * 1024) {
                    error("Subscription payload exceeds maximum allowed size")
                }
                val parsed = parseSubscription(contentStr)
                if (!parsed.isNullOrEmpty()) {
                    // Commit the header set only with its own successfully parsed body.
                    lastRespHeaderUserinfo = userInfoStr.takeIf { it.isNotBlank() }
                    lastRespHeaderFilename = remoteName.takeIf { it.isNotBlank() }
                    lastRespHeaderProfileTitle = profileTitle.takeIf { it.isNotBlank() }
                    fetchedProxies = parsed
                    return true
                }

                val maxDevicesReached = Util.getStringBox(
                    response.getHeader("x-hwid-max-devices-reached")
                        ?: response.getHeader("x-hwid-limit")
                ).equals("true", ignoreCase = true)
                if (maxDevicesReached) {
                    throw HwidRejectedException(app.getString(R.string.subscription_hwid_max_devices_reached))
                }
                val hwidNotSupported = Util.getStringBox(
                    response.getHeader("x-hwid-not-supported")
                ).equals("true", ignoreCase = true)
                if (hwidNotSupported && !DataStore.subscriptionSendHwidHeaders) {
                    throw HwidRejectedException(app.getString(R.string.subscription_hwid_not_supported))
                }
                return false
            }

            for (ua in candidateUas) {
                try {
                    val found = download.fetch(
                        onFallback = { Logs.w("Subscription proxy transport failed, retrying direct") }
                    ) { useProxy ->
                        executeRequest(ua, useProxy, ::processResponse)
                    }

                    if (found) {
                        Logs.d("Subscription successfully parsed ${fetchedProxies?.size ?: 0} proxies")
                        break
                    } else {
                        Logs.w("Subscription returned 0 proxies, trying next candidate...")
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (e is HwidRejectedException) throw e
                    detectHwidErrorFromMessage(e.message, DataStore.subscriptionSendHwidHeaders)?.let {
                        throw HwidRejectedException(it)
                    }
                    val category = when {
                        SubscriptionDownload.isHttpStatus(e) -> "HTTP status"
                        e.message == "fail connect socks5" -> "proxy listener"
                        e.message == "HTTP request failed" -> "network"
                        else -> e.javaClass.simpleName
                    }
                    Logs.w("Subscription download failed (mode=$mode, reason=$category)")
                    lastException = e
                    if (!SubscriptionDownload.isHttpStatus(e)) {
                        break
                    }
                }
            }

            if (fetchedProxies.isNullOrEmpty()) {
                download.retryIfAllForbidden(candidateUas) { ua ->
                    // A subscription may have been edited or removed while trying the proxy.
                    val latest = SagerDatabase.groupDao.getById(proxyGroup.id)?.subscription
                    check(latest != null && latest.link == link &&
                        latest.updateMode(DataStore.subscriptionUpdateConnectionMode) == SubscriptionMode.AUTO
                    ) { "Subscription changed, retry" }
                    Logs.w("Subscription proxy returned HTTP 403 for all user agents, retrying direct once")
                    try {
                        if (!executeRequest(ua, false, ::processResponse)) {
                            error(app.getString(R.string.no_proxies_found))
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        detectHwidErrorFromMessage(e.message, DataStore.subscriptionSendHwidHeaders)?.let {
                            throw HwidRejectedException(it)
                        }
                        throw e
                    }
                }
            }
            if (fetchedProxies.isNullOrEmpty()) {
                throw lastException ?: IllegalStateException(app.getString(R.string.no_proxies_found))
            }

            proxies = checkNotNull(fetchedProxies)

            subscription.subscriptionUserinfo = lastRespHeaderUserinfo.orEmpty()

            // 自动提取机场名称（依次从 HTTP 响应头、URL query、二级域名、节点公共前缀提取）
            val extractedName = extractAirportName(
                subscription.link,
                lastRespHeaderFilename,
                lastRespHeaderProfileTitle,
                proxies
            )
            if (!extractedName.isNullOrBlank()) {
                val currentName = proxyGroup.name.orEmpty().trim()
                if (isDefaultGroupName(currentName)) {
                    proxyGroup.name = extractedName
                    Logs.i("RawUpdater: Auto-extracted airport name for group: $extractedName")
                }
            }
        }

        val proxiesMap = LinkedHashMap<String, AbstractBean>()
        for (proxy in proxies) {
            var index = 0
            var name = proxy.displayName()
            while (proxiesMap.containsKey(name)) {
                println("Exists name: $name")
                index++
                name = name.replace(" (${index - 1})", "")
                name = "$name ($index)"
                proxy.name = name
            }
            proxiesMap[proxy.displayName()] = proxy
        }
        proxies = proxiesMap.values.toList()

        if (subscription.forceResolve) forceResolve(proxies, proxyGroup.id)

        proxies = NodeNameFilter.filterSubscription(
            proxies, subscription.filterMode ?: SubscriptionFilterMode.DISABLED,
            subscription.filterCountries, subscription.filterRegex,
        ) { it.displayName() } ?: error(app.getString(R.string.subscription_nodes_empty))

        val duplicate = ArrayList<String>()
        if (subscription.deduplication) {
            Logs.d("Before deduplication: ${proxies.size}")
            val uniqueProxies = LinkedHashSet<Protocols.Deduplication>()
            val uniqueNames = HashMap<Protocols.Deduplication, String>()
            for (_proxy in proxies) {
                val proxy = Protocols.Deduplication(_proxy, _proxy.javaClass.toString())
                if (!uniqueProxies.add(proxy)) {
                    val index = uniqueProxies.indexOf(proxy)
                    if (uniqueNames.containsKey(proxy)) {
                        val name = uniqueNames[proxy]!!.replace(" ($index)", "")
                        if (name.isNotBlank()) {
                            duplicate.add("$name ($index)")
                            uniqueNames[proxy] = ""
                        }
                    }
                    duplicate.add(_proxy.displayName() + " ($index)")
                } else {
                    uniqueNames[proxy] = _proxy.displayName()
                }
            }
            uniqueProxies.retainAll(uniqueNames.keys)
            proxies = uniqueProxies.toList().map { it.bean }
        }

        Logs.d("New profiles: ${proxies.size}")

        // Resolve protected endpoints before the normal name fallback can consume a row
        // that belongs to another server. This step only uses the downloaded subscription.
        val beforeHy2 = exists.mapNotNull { row ->
            row.hysteriaBean?.takeIf { it.protocolVersion == 2 }?.let { row.id to it }
        }.toMap()
        val pinMatches = Hy2PinPolicy.Matches(beforeHy2.values.toList(), proxies.filterIsInstance<HysteriaBean>())
        check(!pinMatches.ambiguous()) { app.getString(R.string.hy2_pin_ambiguous) }
        val remainingExists = exists.toMutableList()
        val toInsert = mutableListOf<ProxyEntity>()
        val toUpdate = mutableListOf<ProxyEntity>()
        val added = mutableListOf<String>()
        val updated = mutableMapOf<String, String>()
        var userOrder = 1L
        var changed = 0

        for (bean in proxies) {
            val name = bean.displayName()
            val beanHash = runCatching {
                Protocols.Deduplication(bean, bean.javaClass.toString()).hash()
            }.getOrNull()

            // 阶段 1：首选端点核心特征（协议、服务器、端口、鉴权）哈希匹配
            val previousPin = pinMatches.source(bean as? HysteriaBean)
            var existingIndex = if (previousPin != null) {
                remainingExists.indexOfFirst { it.hysteriaBean === previousPin }
            } else if (beanHash != null) {
                remainingExists.indexOfFirst {
                    !pinMatches.reserved(it.hysteriaBean) && runCatching {
                        val eb = it.requireBean()
                        Protocols.Deduplication(eb, eb.javaClass.toString()).hash() == beanHash
                    }.getOrDefault(false)
                }
            } else -1

            // 阶段 2：回退至显示名称匹配
            if (existingIndex < 0) {
                existingIndex = remainingExists.indexOfFirst {
                    !pinMatches.reserved(it.hysteriaBean) && it.displayName() == name
                }
            }
            if (existingIndex >= 0) {
                val entity = remainingExists.removeAt(existingIndex)
                val oldName = entity.displayName()
                val existsBean = entity.requireBean()
                // 更新订阅，保留自定义覆写设置
                bean.customOutboundJson = existsBean.customOutboundJson
                bean.customConfigJson = existsBean.customConfigJson
                if (existsBean is HysteriaBean && bean is HysteriaBean && Hy2PinPolicy.protectedPin(existsBean)) {
                    val oldPins = normalizeHysteriaPinSha256(existsBean.pinSha256).toSet()
                    val newPins = normalizeHysteriaPinSha256(bean.pinSha256).toSet()
                    pinMatches.merge(existsBean, bean, oldPins.isNotEmpty() && oldPins == newPins)
                }
                when {
                    existsBean != bean || oldName != name -> {
                        changed++
                        entity.putBean(bean)
                        entity.userOrder = userOrder
                        toUpdate.add(entity)
                        updated[oldName] = if (bean is HysteriaBean && bean.pinReview) {
                            name + " · " + app.getString(if (Hy2PinPolicy.protectedPin(bean))
                                R.string.hy2_pin_preserved else R.string.hy2_pin_moved)
                        } else name
                        Logs.d("Updated profile: $name")
                    }
                    entity.userOrder != userOrder -> {
                        changed++
                        entity.putBean(bean)
                        entity.userOrder = userOrder
                        toUpdate.add(entity)
                        Logs.d("Reordered profile: $name")
                    }
                    else -> {
                        Logs.d("Ignored profile: $name")
                    }
                }
            } else {
                changed++
                toInsert.add(
                    ProxyEntity(
                        groupId = proxyGroup.id,
                        userOrder = userOrder
                    ).apply {
                        putBean(bean)
                    }
                )
                added.add(name)
                Logs.d("Inserted profile: $name")
            }
            userOrder++
        }

        val toDelete = mutableListOf<ProxyEntity>()
        val retained = mutableListOf<String>()

        fun shouldRetainProfile(entity: ProxyEntity): Boolean {
            // 1. 保护当前正在连接或选中的活跃节点
            if (entity.id == DataStore.currentProfile || entity.id == DataStore.selectedProxy) return true
            // 2. 上次测试成功的有效节点 (status == 1 且 ping > 0)
            if (entity.status == 1 && entity.ping > 0) return true
            // 3. 有数据传输记录的节点
            if (entity.rx > 0L || entity.tx > 0L) return true
            // 4. 其余节点（从未测速、测速失败或插件缺失）且已不在新订阅中，不保留并执行清理
            return false
        }

        if (subscription.retainValidNodes == true) {
            for (entity in remainingExists) {
                if (shouldRetainProfile(entity)) {
                    // 保留有效节点，顺延编排其显示次序
                    entity.userOrder = userOrder++
                    toUpdate.add(entity)
                    retained.add(entity.displayName())
                    Logs.d("Retained valid profile: ${entity.displayName()}")
                } else {
                    toDelete.add(entity)
                }
            }
        } else {
            toDelete.addAll(remainingExists)
        }

        if (toDelete.isNotEmpty()) {
            changed += toDelete.size
        }
        val deleted = toDelete.map { it.displayName() }

        Logs.d("toDelete profiles (orphans/removed): ${toDelete.size}")
        Logs.d("toInsert profiles: ${toInsert.size}")
        Logs.d("toUpdate profiles: ${toUpdate.size}")

        // 补充节点文本回退提取机制（正则匹配 剩余流量 / 已用流量 / 套餐到期 并持久化到 subscription 实体）
        if (subscription.bytesRemaining == null || subscription.bytesRemaining <= 0L ||
            subscription.expiryDate == null || subscription.expiryDate <= 0
        ) {
            var extractedExpireStr: String? = null
            var extractedTrafficStr: String? = null
            var extractedUsedStr: String? = null
            val expireRegex = Regex(".*(?:套餐到期|到期时间|过期时间|到期)[：:]\\s*([0-9]{4}[-/][0-9]{2}[-/][0-9]{2})", RegexOption.IGNORE_CASE)
            val trafficRegex = Regex(".*(?:剩余流量|可用流量|剩余)[：:]\\s*([0-9.]+\\s*[KMGT]?B|无限|不限|不限量)", RegexOption.IGNORE_CASE)
            val usedRegex = Regex(".*(?:已用流量|已用|已使用)[：:]\\s*([0-9.]+\\s*[KMGT]?B)", RegexOption.IGNORE_CASE)
            for (p in proxies) {
                val n = p.displayName()
                if (extractedExpireStr == null) {
                    val m = expireRegex.find(n)
                    if (m != null) extractedExpireStr = m.groupValues[1]
                }
                if (extractedTrafficStr == null) {
                    val m = trafficRegex.find(n)
                    if (m != null) extractedTrafficStr = m.groupValues[1].trim()
                }
                if (extractedUsedStr == null) {
                    val m = usedRegex.find(n)
                    if (m != null) extractedUsedStr = m.groupValues[1].trim()
                }
            }
            fun parseBytes(s: String): Long {
                val u = s.uppercase()
                val num = u.filter { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return 0L
                return when {
                    u.contains("TB") -> (num * 1024L * 1024L * 1024L * 1024L).toLong()
                    u.contains("GB") -> (num * 1024L * 1024L * 1024L).toLong()
                    u.contains("MB") -> (num * 1024L * 1024L).toLong()
                    u.contains("KB") -> (num * 1024L).toLong()
                    u.contains("B") -> num.toLong()
                    else -> 0L
                }
            }
            if (extractedTrafficStr != null && (subscription.bytesRemaining == null || subscription.bytesRemaining <= 0L)) {
                val b = parseBytes(extractedTrafficStr)
                if (b > 0L) subscription.bytesRemaining = b
            }
            if (extractedUsedStr != null && (subscription.bytesUsed == null || subscription.bytesUsed <= 0L)) {
                val b = parseBytes(extractedUsedStr)
                if (b > 0L) subscription.bytesUsed = b
            }
            if (extractedExpireStr != null && (subscription.expiryDate == null || subscription.expiryDate <= 0)) {
                try {
                    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                    val t = sdf.parse(extractedExpireStr.replace('/', '-'))?.time ?: 0L
                    if (t > 0L) subscription.expiryDate = (t / 1000L).toInt()
                } catch (_: Throwable) {}
            }
        }

        subscription.lastUpdated = (System.currentTimeMillis() / 1000).toInt()
        val job = currentCoroutineContext()
        job.ensureActive()
        val selection = DataStore.selectedProxy
        val active = DataStore.currentProfile
        SagerDatabase.instance.runInTransaction {
            val latest = checkNotNull(SagerDatabase.groupDao.getById(proxyGroup.id)) { "Group removed" }
            check(originalGroup.contentEquals(groupSnapshot(latest))) { "Subscription changed, retry" }
            val current = SagerDatabase.proxyDao.getByGroup(proxyGroup.id)
            val now = profilesSnapshot(current)
            check(now.size == originalProfiles.size && originalProfiles.all { (id, bytes) ->
                bytes.contentEquals(now[id])
            }) { app.getString(R.string.hy2_pin_refresh_conflict) }
            val byId = current.associateBy { it.id }
            if (subscription.retainValidNodes == true) {
                check(toDelete.none { old ->
                    val row = byId.getValue(old.id)
                    row.id == selection || row.id == active || row.tx > 0L || row.rx > 0L ||
                        (row.status == 1 && row.ping > 0)
                }) { "Protected profile changed, retry" }
            }
            toUpdate.forEach { row ->
                val saved = byId.getValue(row.id)
                row.rx = saved.rx
                row.tx = saved.tx
                row.status = saved.status
                row.ping = saved.ping
                row.error = saved.error
                row.speedTestMode = saved.speedTestMode
                row.speedTestDownloadBitsPerSecond = saved.speedTestDownloadBitsPerSecond
                row.speedTestUploadBitsPerSecond = saved.speedTestUploadBitsPerSecond
            }
            toInsert.forEach { check(SagerDatabase.proxyDao.addProxy(it) > 0L) }
            if (toUpdate.isNotEmpty()) check(SagerDatabase.proxyDao.updateProxy(toUpdate) == toUpdate.size)
            if (toDelete.isNotEmpty()) check(SagerDatabase.proxyDao.deleteProxy(toDelete) == toDelete.size)
            check(SagerDatabase.proxyDao.countByGroup(proxyGroup.id) == (proxies.size + retained.size).toLong())
            proxyGroup.order = latest.order
            proxyGroup.userOrder = latest.userOrder
            SagerDatabase.groupDao.updateGroup(proxyGroup)
            job.ensureActive()
        }
        if (toDelete.any { it.id == selection }) DataStore.clearRemovedSelection(selection)
        finishUpdate(proxyGroup)

        userInterface?.onUpdateSuccess(
            proxyGroup, changed, added, updated, deleted, duplicate, byUser, retained
        )
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun parseSubscription(text: String): List<AbstractBean>? = try {
        parseRaw(text, strict = true)
    } catch (e: InvalidSubscriptionEntry) {
        if (e.kind == SubscriptionEntryErrorKind.XRAY_JSON) {
            error(app.getString(R.string.subscription_unsupported_xray_json))
        }
        error(app.getString(R.string.subscription_bad_entry, e.source, e.position))
    }

    // A single editable WG bean cannot express multiple peers or scoped prefixes.
    // Accept a lossless default pair only. Never flatten a restricted subscription.
    private fun checkPrefixes(raw: Any?, source: String, position: Int) {
        if (raw == null) return
        val parts = when (raw) {
            is JSONArray -> (0 until raw.length()).map { raw.optString(it) }
            is List<*> -> raw.map { it.toString() }
            else -> raw.toString().split(',')
        }
        if (parts.map { it.trim() }.toSet() != setOf("0.0.0.0/0", "::/0")) {
            throw InvalidSubscriptionEntry(source, position)
        }
    }

    private fun validateJsonItems(value: Any, depth: Int = 0) {
        if (depth > 16) throw InvalidSubscriptionEntry("JSON", 1)
        if (value is JSONArray) {
            for (i in 0 until value.length()) {
                val item = value.optJSONObject(i) ?: throw InvalidSubscriptionEntry("JSON", i + 1)
                validateJsonItems(item, depth + 1)
                if (parseJSON(item).isEmpty()) throw InvalidSubscriptionEntry("JSON", i + 1)
            }
        }
        if (value !is JSONObject) return
        if (value.has("servers")) {
            validateJsonItems(value.optJSONArray("servers") ?: throw InvalidSubscriptionEntry("servers", 1), depth + 1)
        }
        for (key in listOf("outbounds", "endpoints")) {
            if (!value.has(key)) continue
            val entries = value.optJSONArray(key) ?: throw InvalidSubscriptionEntry(key, 1)
            for (i in 0 until entries.length()) {
                val item = entries.optJSONObject(i) ?: throw InvalidSubscriptionEntry(key, i + 1)
                val type = item.optString("type").trim().lowercase()
                if (type.isBlank()) {
                    val hasProtocol = (item.opt("protocol") as? String)?.trim()?.isNotEmpty() == true
                    if (key == "outbounds" && hasProtocol) {
                        throw InvalidSubscriptionEntry(key, i + 1, SubscriptionEntryErrorKind.XRAY_JSON)
                    }
                    throw InvalidSubscriptionEntry(key, i + 1)
                }
                if (key == "endpoints" && type == "masque-client" && parseMasqueClient(item) == null) {
                    throw InvalidSubscriptionEntry(key, i + 1)
                }
                if (key == "endpoints" && type in listOf("wireguard", "amneziawg", "awg")) {
                    val peers = item.optJSONArray("peers")
                    if (peers == null || peers.length() != 1 || item.has("listen_port") || item.has("detour")) {
                        throw InvalidSubscriptionEntry(key, i + 1)
                    }
                    val peer = peers.optJSONObject(0) ?: throw InvalidSubscriptionEntry(key, i + 1)
                    checkPrefixes(peer.opt("allowed_ips"), key, i + 1)
                    val valid = runCatching {
                        parseWireGuardEndpoint(
                            JavaUtil.gson.fromJson(item.toString(), com.google.gson.JsonObject::class.java)
                        )
                    }.getOrNull()
                    if (valid == null) throw InvalidSubscriptionEntry(key, i + 1)
                }
            }
        }
    }

    suspend fun parseRaw(text: String, fileName: String = "", depth: Int = 0, strict: Boolean = false): List<AbstractBean>? {

        val proxies = mutableListOf<AbstractBean>()

        if (text.contains("proxies:") || text.contains("\"proxies\":")) {

            // clash & meta

            try {
                val loaderOptions = LoaderOptions().apply {
                    setCodePointLimit(10 * 1024 * 1024)
                    setMaxAliasesForCollections(50)
                    setNestingDepthLimit(50)
                    setAllowRecursiveKeys(false)
                    setAllowDuplicateKeys(true)
                }
                val safeConstructor = object : SafeConstructor(loaderOptions) {
                    init {
                        yamlConstructors[Tag.STR]?.let { yamlConstructors[Tag("str")] = it }
                    }

                    override fun constructMapping2ndStep(
                        node: MappingNode,
                        mapping: MutableMap<Any, Any>,
                    ) {
                        flattenMapping(node)
                        for (tuple in node.value) {
                            val keyNode = tuple.keyNode as? ScalarNode ?: continue
                            val valueNode = tuple.valueNode as? ScalarNode ?: continue
                            if (valueNode.tag == Tag.NULL) continue
                            val normalizedKey = keyNode.value.trim().lowercase().replace('_', '-')
                            if (normalizedKey in YAML_RAW_STRING_KEYS) {
                                valueNode.tag = Tag.STR
                            }
                        }
                        super.constructMapping2ndStep(node, mapping)
                    }
                }
                val yaml = (Yaml(safeConstructor).load<Any?>(text) as? Map<String, Any?>)
                    ?: error(app.getString(R.string.no_proxies_found_in_file))

                val globalClientFingerprint = yaml["global-client-fingerprint"]?.toString() ?: ""

                var position = 0
                for (proxy in (yaml["proxies"] as? (List<Map<String, Any?>>) ?: error(
                    app.getString(R.string.no_proxies_found_in_file)
                ))) {
                    position++
                    val before = proxies.size
                    try {
                        val proxyType = (proxy["type"] as? String)?.lowercase() ?: error("Missing proxy type")
                        when (proxyType) {
                        "socks5", "socks" -> {
                            proxies.add(SOCKSBean().apply {
                                serverAddress = proxy["server"]?.toString() ?: ""
                                serverPort = proxy["port"]?.toString()?.toIntOrNull() ?: 1080
                                username = proxy["username"]?.toString()
                                password = proxy["password"]?.toString()
                                name = proxy["name"]?.toString()
                                sUoT = proxy["udp-over-tcp"]?.toString() == "true" || proxy["uot"]?.toString() == "true"
                            })
                        }

                        "http" -> {
                            proxies.add(HttpBean().apply {
                                serverAddress = proxy["server"]?.toString() ?: ""
                                serverPort = proxy["port"]?.toString()?.toIntOrNull() ?: 8080
                                username = proxy["username"]?.toString()
                                password = proxy["password"]?.toString()
                                setTLS(proxy["tls"]?.toString() == "true")
                                sni = proxy["sni"]?.toString()
                                name = proxy["name"]?.toString()
                                allowInsecure = parseYamlBool(proxy["skip-cert-verify"])
                            })
                        }

                        "ss", "shadowsocks" -> {
                            val ssPlugin = mutableListOf<String>()
                            if (proxy.contains("plugin")) {
                                val opts = (proxy["plugin-opts"] as? Map<String, Any?>) ?: emptyMap()
                                when (proxy["plugin"]?.toString()) {
                                    "obfs" -> {
                                        ssPlugin.apply {
                                            add("obfs-local")
                                            add("obfs=" + (opts["mode"]?.toString() ?: ""))
                                            add("obfs-host=" + (opts["host"]?.toString() ?: ""))
                                        }
                                    }

                                    "v2ray-plugin" -> {
                                        ssPlugin.apply {
                                            add("v2ray-plugin")
                                            val mode = opts["mode"]?.toString() ?: "websocket"
                                            if (mode.isNotBlank()) add("mode=$mode")
                                            if (opts["tls"]?.toString() == "true") add("tls")
                                            val host = opts["host"]?.toString()
                                            if (!host.isNullOrBlank()) add("host=$host")
                                            val path = opts["path"]?.toString()
                                            if (!path.isNullOrBlank()) add("path=$path")
                                            if (opts["mux"]?.toString() == "true") {
                                                add("mux=8")
                                            } else {
                                                add("mux=0")
                                            }
                                        }
                                    }
                                }
                            }
                            proxies.add(ShadowsocksBean().apply {
                                serverAddress = proxy["server"]?.toString() ?: ""
                                serverPort = proxy["port"]?.toString()?.toIntOrNull() ?: 8388
                                password = proxy["password"]?.toString()
                                method = clashCipher((proxy["cipher"] ?: proxy["method"])?.toString())
                                plugin = ssPlugin.joinToString(";")
                                name = proxy["name"]?.toString()
                                sUoT = proxy["udp-over-tcp"]?.toString() == "true" || proxy["uot"]?.toString() == "true"
                            })
                        }

                        "ssr", "shadowsocksr" -> {
                            proxies.add(ShadowsocksRBean().apply {
                                for (opt in proxy) {
                                    if (opt.value == null) continue
                                    when (opt.key) {
                                        "name" -> name = opt.value.toString()
                                        "server" -> serverAddress = opt.value.toString()
                                        "port" -> serverPort = opt.value.toString().toIntOrNull() ?: 8388
                                        "cipher", "method" -> method = clashCipher(opt.value.toString())
                                        "password" -> password = opt.value.toString()
                                        "obfs" -> obfs = opt.value.toString()
                                        "protocol" -> protocol = opt.value.toString()
                                        "obfs-param", "obfs_param", "obfsparam" -> obfsParam = opt.value.toString()
                                        "protocol-param", "protocol_param", "protocolparam" -> protocolParam = opt.value.toString()
                                    }
                                }
                            })
                        }

                        "vmess", "vless", "trojan", "xhttp", "splithttp" -> {
                            val bean = when (proxyType) {
                                "vmess" -> VMessBean()
                                "vless" -> VMessBean().apply {
                                    alterId = -1 // make it VLESS
                                    packetEncoding = 2 // clash meta default XUDP
                                }
                                "xhttp", "splithttp" -> VMessBean().apply {
                                    alterId = -1
                                    type = "xhttp"
                                    packetEncoding = 2
                                }
                                "trojan" -> TrojanBean().apply {
                                    security = "tls"
                                }

                                else -> error("impossible")
                            }

                            bean.serverAddress = proxy["server"]?.toString() ?: error("Missing server")
                            bean.serverPort = proxy["port"]?.toString()?.toIntOrNull() ?: error("Missing port")

                            for (opt in proxy) {
                                when (opt.key) {
                                    "name" -> bean.name = opt.value?.toString()
                                    "password" -> if (bean is TrojanBean) bean.password =
                                        opt.value?.toString()

                                    "uuid" -> if (bean is VMessBean) bean.uuid =
                                        opt.value?.toString()

                                    "alterId" -> if (bean is VMessBean && !bean.isVLESS) bean.alterId =
                                        opt.value?.toString()?.toIntOrNull()

                                    "cipher" -> if (bean is VMessBean && !bean.isVLESS) bean.encryption =
                                        (opt.value as? String)

                                    "flow" -> if (bean is VMessBean && bean.isVLESS) {
                                        (opt.value as? String)?.let {
                                            if (it.contains("xtls-rprx-vision")) {
                                                bean.encryption = "xtls-rprx-vision"
                                            }
                                        }
                                    }

                                    "encryption" -> if (bean is VMessBean && bean.isVLESS) {
                                        bean.vlessEncryption = opt.value?.toString() ?: ""
                                    }

                                    "packet-encoding" -> if (bean is VMessBean) {
                                        bean.packetEncoding = when ((opt.value as? String)) {
                                            "packetaddr" -> 1
                                            "xudp" -> 2
                                            else -> 0
                                        }
                                    }

                                    "tls" -> if (bean is VMessBean) {
                                        if (bean.realityPubKey.isNullOrBlank()) {
                                            bean.security = if (parseYamlBool(opt.value)) "tls" else ""
                                        }
                                    }

                                    "servername", "sni" -> bean.sni = opt.value?.toString()

                                    "alpn" -> bean.alpn =
                                        (opt.value as? List<Any>)?.joinToString("\n")

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        parseYamlBool(opt.value)

                                    "client-fingerprint" -> opt.value?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                        bean.utlsFingerprint = it
                                    }

                                    "reality-opts" -> (opt.value as? Map<*, *>)?.also {
                                        bean.security = "reality"
                                        for ((k, v) in it) {
                                            when (k?.toString()) {
                                                "public-key" -> bean.realityPubKey =
                                                    v?.toString()?.trim()

                                                "short-id" -> bean.realityShortId =
                                                    v?.toString()?.trim()

                                                "support-x25519mlkem768", "support_x25519mlkem768" ->
                                                    bean.realitySupportX25519MLKEM768 = parseYamlBool(v)
                                            }
                                        }
                                    }

                                    "network" -> {
                                        when (opt.value) {
                                            "h2", "http" -> bean.type = "http"
                                            "ws", "grpc" -> bean.type = opt.value as String
                                            "xhttp", "splithttp" -> bean.type = "xhttp"
                                        }
                                    }

                                    "ws-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (wsOpt in it) {
                                            when (wsOpt.key) {
                                                "headers" -> (wsOpt.value as? Map<Any, Any?>)?.forEach { (key, value) ->
                                                    when (key.toString().lowercase()) {
                                                        "host" -> {
                                                            bean.host = value?.toString()
                                                        }
                                                    }
                                                }

                                                "host" -> {
                                                    if (bean.host.isNullOrBlank()) {
                                                        bean.host = wsOpt.value?.toString()
                                                    }
                                                }

                                                "path" -> {
                                                    bean.path = wsOpt.value?.toString()
                                                }

                                                "max-early-data" -> {
                                                    bean.wsMaxEarlyData =
                                                        wsOpt.value?.toString()?.toIntOrNull()
                                                }

                                                "early-data-header-name" -> {
                                                    bean.earlyDataHeaderName =
                                                        wsOpt.value?.toString()
                                                }

                                                "v2ray-http-upgrade" -> {
                                                    if (wsOpt.value as? Boolean == true) {
                                                        bean.type = "httpupgrade"
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    "h2-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (h2Opt in it) {
                                            when (h2Opt.key) {
                                                "host" -> bean.host =
                                                    (h2Opt.value as? List<Any>)?.joinToString("\n")

                                                "path" -> bean.path = h2Opt.value?.toString()
                                            }
                                        }
                                    }

                                    "http-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (httpOpt in it) {
                                            when (httpOpt.key) {
                                                "path" -> bean.path =
                                                    (httpOpt.value as? List<Any>)?.joinToString("\n")

                                                "headers" -> {
                                                    (httpOpt.value as? Map<Any, List<Any>>)?.forEach { (key, value) ->
                                                        when (key.toString().lowercase()) {
                                                            "host" -> {
                                                                bean.host = value.joinToString("\n")
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    "grpc-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (grpcOpt in it) {
                                            when (grpcOpt.key) {
                                                "grpc-service-name", "service-name" -> bean.path =
                                                    grpcOpt.value?.toString()
                                            }
                                        }
                                    }

                                    "xhttp-opts", "splithttp-opts" -> {
                                        bean.type = "xhttp"
                                        (opt.value as? Map<String, Any?>)?.also { xhttpOpts ->
                                            xhttpOpts["host"]?.toString()?.let {
                                                bean.host = it
                                            }
                                            xhttpOpts["path"]?.toString()?.let {
                                                bean.path = it
                                            }
                                            xhttpOpts["mode"]?.toString()?.let {
                                                bean.xhttpMode = normalizeXhttpMode(it)
                                            }

                                            bean.xhttpExtra = XhttpExtraConverter.clashToSingBox(xhttpOpts)
                                        }
                                    }

                                    "smux" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (smuxOpt in it) {
                                            when (smuxOpt.key) {
                                                "enabled" -> bean.enableMux =
                                                    smuxOpt.value.toString() == "true"

                                                "max-streams" -> bean.muxConcurrency =
                                                    smuxOpt.value.toString().toInt()

                                                "padding" -> bean.muxPadding =
                                                    smuxOpt.value.toString() == "true"
                                            }
                                        }
                                    }

                                    "ech-opts" -> (opt.value as? Map<String, Any?>)?.also {
                                        for (echOpt in it) {
                                            when (echOpt.key) {
                                                "enable" -> bean.enableECH =
                                                    echOpt.value.toString() == "true"

                                                "config" -> bean.echConfig =
                                                    echOpt.value?.toString()
                                            }
                                        }
                                    }
                                }
                            }
                            proxies.add(bean)
                        }

                        "anytls" -> {
                            val bean = AnyTLSBean()
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPort = opt.value.toString().toInt()
                                    "password" -> bean.password = opt.value.toString()
                                    "client-fingerprint" -> opt.value?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                        bean.utlsFingerprint = it
                                    }

                                    "sni" -> bean.sni = opt.value.toString()
                                    "servername" -> if (bean.sni.isNullOrBlank()) {
                                        bean.sni = opt.value.toString()
                                    }
                                    "skip-cert-verify" -> bean.allowInsecure =
                                        parseYamlBool(opt.value)

                                    "alpn" -> {
                                        bean.alpn = when (val v = opt.value) {
                                            is List<*> -> v.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                                                .joinToString("\n")
                                            else -> v.toString().trim()
                                        }.takeIf { it.isNotEmpty() }
                                    }
                                    "client-certificate", "client-certificate-path" -> bean.clientCertificate =
                                        (opt.value as? List<*>)?.joinToString("\n") { it?.toString().orEmpty() }
                                            ?: opt.value.toString()
                                    "client-key", "client-key-path" -> bean.clientKey =
                                        (opt.value as? List<*>)?.joinToString("\n") { it?.toString().orEmpty() }
                                            ?: opt.value.toString()
                                    "reality-opts" -> (opt.value as? Map<*, *>)?.also {
                                        for ((k, v) in it) {
                                            when (k?.toString()?.replace("_", "-")) {
                                                "public-key" -> bean.realityPubKey =
                                                    v?.toString()?.trim()
                                                "short-id" -> bean.realityShortId =
                                                    v?.toString()?.trim()
                                            }
                                        }
                                    }
                                    "reality-pub-key", "public-key" -> bean.realityPubKey =
                                        opt.value.toString()
                                    "reality-short-id", "short-id" -> bean.realityShortId =
                                        opt.value.toString()
                                }
                            }
                            proxies.add(bean)
                        }

                        "wireguard", "amneziawg", "awg" -> {
                            val peers = proxy["peers"] as? List<Map<String, Any?>>
                            if (strict && "peers" in proxy && peers?.size != 1) {
                                throw InvalidSubscriptionEntry("YAML", position)
                            }
                            val configToUse = peers?.firstOrNull() ?: proxy
                            if (strict) {
                                for (source in listOf(proxy, configToUse)) {
                                    checkPrefixes(source["allowed-ips"] ?: source["allowed_ips"], "YAML", position)
                                }
                                val fields = proxy + configToUse
                                if (fields["server"]?.toString().isNullOrBlank() ||
                                    fields["port"]?.toString()?.toIntOrNull() !in 1..65535 ||
                                    (fields["public-key"] ?: fields["public_key"])?.toString().isNullOrBlank() ||
                                    (fields["private-key"] ?: fields["private_key"])?.toString().isNullOrBlank()
                                ) throw InvalidSubscriptionEntry("YAML", position)
                            }
                            val awgOptions = (proxy["amnezia-wg-option"] ?: proxy["amnezia_wg_option"])
                                as? Map<*, *>

                            val bean = WireGuardBean().apply {
                                name = proxy["name"].toString()
                                amneziaWG = proxyType != "wireguard" || awgOptions != null
                                val parameters = mutableMapOf<String, String>()
                                for (source in listOf(configToUse, proxy, awgOptions)) {
                                    source?.forEach { (field, value) ->
                                        if (value != null) parameters[field.toString().awgKey()] = value.toString()
                                    }
                                }
                                replaceAwgParameters(parameters)
                                if (isAwg) {
                                    tunnelDns = when (val value = proxy["dns"]) {
                                        is List<*> -> value.filterNotNull().joinToString(",")
                                        else -> value?.toString().orEmpty()
                                    }
                                }

                                for ((key, value) in proxy + configToUse) {
                                    when (key.replace("_", "-")) {
                                        "server" -> serverAddress = value.toString()
                                        "port" -> serverPort = value.toString().toIntOrNull() ?: 0
                                        "mtu" -> mtu = value.toString().toIntOrNull() ?: 0
                                        "ip" -> {
                                            val ipValue = value.toString()
                                            localAddress = if (!ipValue.contains("/")) {
                                                "$ipValue/32"
                                            } else {
                                                ipValue
                                            }
                                        }
                                        "ipv6" -> {
                                            val ipv6Value = value.toString()
                                            val processedIPv6Value = if (!ipv6Value.contains("/")) {
                                                "$ipv6Value/128"
                                            } else {
                                                ipv6Value
                                            }
                                            if (localAddress.isNullOrEmpty()) {
                                                localAddress = processedIPv6Value
                                            } else {
                                                localAddress += "\n$processedIPv6Value"
                                            }
                                        }
                                        "private-key" -> privateKey = value.toString()
                                        "public-key" -> peerPublicKey = value.toString()
                                        "pre-shared-key", "preshared-key" -> peerPreSharedKey = value.toString()
                                        "reserved" -> {
                                            val reservedValue = value
                                            when (reservedValue) {
                                                is List<*> -> {
                                                    if (reservedValue.size == 1) {
                                                        reserved = reservedValue[0].toString().replace("[\\[\\] ]".toRegex(), "")
                                                    } else {
                                                        reserved = reservedValue.joinToString("\n") { it.toString() }
                                                    }
                                                }
                                                else -> {
                                                    reserved = reservedValue.toString().replace("[\\[\\] ]".toRegex(), "")
                                                }
                                            }
                                        }
                                        "listen-port" -> listenPort = value.toString().toIntOrNull()
                                        "persistent-keepalive" -> persistentKeepaliveInterval = value.toString().toIntOrNull()
                                    }
                                }
                            }
                            proxies.add(bean)
                        }

                        "hysteria" -> {
                            val bean = HysteriaBean()
                            bean.protocolVersion = 1
                            var hopPorts = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPorts = opt.value.toString()
                                    "ports" -> hopPorts = opt.value.toString()

                                    "obfs" -> bean.obfuscation = opt.value.toString()

                                    "auth-str" -> {
                                        bean.authPayloadType = HysteriaBean.TYPE_STRING
                                        bean.authPayload = opt.value.toString()
                                    }

                                    "sni" -> bean.sni = opt.value.toString()

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        parseYamlBool(opt.value)

                                    "ca-str" -> bean.caText = opt.value.toString()

                                    "ca" -> opt.value.toString().takeIf { it.contains("BEGIN CERTIFICATE") }?.let {
                                        bean.caText = it
                                    }

                                    "up" -> bean.uploadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull()
                                            ?: 100

                                    "down" -> bean.downloadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull()
                                            ?: 100

                                    "recv-window-conn" -> bean.connectionReceiveWindow =
                                        opt.value.toString().toIntOrNull() ?: 0

                                    "recv-window" -> bean.streamReceiveWindow =
                                        opt.value.toString().toIntOrNull() ?: 0

                                    "disable-mtu-discovery" -> bean.disableMtuDiscovery =
                                        parseYamlBool(opt.value)

                                    "alpn" -> {
                                        val alpn = (opt.value as? (List<String>))
                                        bean.alpn = alpn?.joinToString("\n") ?: "h3"
                                    }
                                }
                            }
                            if (hopPorts.isNotBlank()) {
                                bean.serverPorts = hopPorts
                            }
                            proxies.add(bean)
                        }

                        "hysteria2", "hy2" -> {
                            val bean = HysteriaBean()
                            bean.protocolVersion = 2
                            var hopPorts = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-").lowercase()) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value as String
                                    "port" -> bean.serverPorts = opt.value.toString()
                                    "ports" -> hopPorts = opt.value.toString()

                                    "obfs" -> opt.value.toString().takeIf { it.isNotBlank() }?.let {
                                        bean.obfsType = it
                                    }

                                    "obfs-password" -> bean.obfuscation = opt.value.toString()

                                    "password" -> bean.authPayload = opt.value.toString()

                                    "sni" -> bean.sni = opt.value.toString()

                                    "alpn" -> {
                                        bean.alpn = when (val v = opt.value) {
                                            is List<*> -> v.mapNotNull {
                                                it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }
                                            }.joinToString("\n")
                                            else -> v.toString().trim()
                                        }
                                    }

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        parseYamlBool(opt.value)

                                    "ca-str" -> bean.caText = opt.value.toString()

                                    "ca" -> opt.value.toString().takeIf { it.contains("BEGIN CERTIFICATE") }?.let {
                                        bean.caText = it
                                    }

                                    "fingerprint", "pin-sha256", "pinsha256", "certificate-sha256" -> {
                                        val rawPin = when (val pins = opt.value) {
                                            is List<*> -> pins.mapNotNull { it?.toString()?.trim() }.joinToString("\n")
                                            else -> pins.toString().trim()
                                        }
                                        if (strict && !opt.key.equals("fingerprint", true)) {
                                            requireHy2CertificatePins(rawPin)
                                        }
                                        if (normalizeHysteriaPinSha256(rawPin).isNotEmpty()) {
                                            bean.pinSha256 = rawPin
                                        }
                                    }

                                    "disable-mtu-discovery" -> bean.disableMtuDiscovery =
                                        parseYamlBool(opt.value)

                                    "up" -> bean.uploadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull() ?: 0

                                    "down" -> bean.downloadMbps =
                                        opt.value.toString().substringBefore(" ").toIntOrNull() ?: 0
                                }
                            }
                            if (hopPorts.isNotBlank()) {
                                bean.serverPorts = hopPorts
                            }
                            proxies.add(bean)
                        }

                        "tuic" -> {
                            val bean = TuicBean()
                            var ip = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "ip" -> ip = opt.value.toString()
                                    "port" -> bean.serverPort = opt.value.toString().toInt()

                                    "token" -> {
                                        bean.protocolVersion = 4
                                        bean.token = opt.value.toString()
                                    }

                                    "uuid" -> bean.uuid = opt.value.toString()

                                    "password" -> bean.token = opt.value.toString()

                                    "skip-cert-verify" -> bean.allowInsecure =
                                        parseYamlBool(opt.value)

                                    "disable-sni" -> bean.disableSNI =
                                        opt.value.toString() == "true"

                                    "reduce-rtt" -> bean.reduceRTT =
                                        opt.value.toString() == "true"

                                    "sni" -> bean.sni = opt.value.toString()

                                    "alpn" -> {
                                        val alpn = (opt.value as? (List<String>))
                                        bean.alpn = alpn?.joinToString("\n")
                                    }

                                    "congestion-controller" -> bean.congestionController =
                                        opt.value.toString()

                                    "udp-relay-mode" -> bean.udpRelayMode = opt.value.toString()

                                }
                            }
                            if (ip.isNotBlank()) {
                                if (bean.sni.isNullOrBlank() && !bean.serverAddress.isNullOrBlank() && !bean.serverAddress.isIpAddress()) {
                                    bean.sni = bean.serverAddress
                                }
                                bean.serverAddress = ip
                            }
                            proxies.add(bean)
                        }

                        "snell" -> {
                            val bean = parseClashSnell(proxy)
                            proxies.add(bean)
                        }

                        "juicity" -> {
                            val bean = JuicityBean()
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "port" -> bean.serverPort = opt.value.toString().toIntOrNull() ?: 443
                                    "uuid" -> bean.uuid = opt.value.toString()
                                    "password" -> bean.password = opt.value.toString()
                                    "sni", "servername" -> bean.sni = opt.value.toString()
                                    "skip-cert-verify" -> bean.allowInsecure = parseYamlBool(opt.value)
                                    "pinned-certchain-sha256", "pin-cert" -> bean.pinnedCertchainSha256 = opt.value.toString()
                                }
                            }
                            proxies.add(bean)
                        }

                        "shadow-tls", "shadowtls" -> {
                            val bean = ShadowTLSBean()
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "port" -> bean.serverPort = opt.value.toString().toIntOrNull() ?: 443
                                    "password" -> bean.password = opt.value.toString()
                                    "sni", "host" -> bean.sni = opt.value.toString()
                                    "version" -> bean.version = opt.value.toString().toIntOrNull() ?: 3
                                    "client-fingerprint", "fingerprint" -> bean.utlsFingerprint = opt.value.toString()
                                }
                            }
                            proxies.add(bean)
                        }

                        "mieru" -> {
                            val bean = MieruBean()
                            var hasSinglePort = false
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "port" -> {
                                        opt.value.toString().toIntOrNull()?.let {
                                            bean.serverPort = it
                                            hasSinglePort = true
                                        }
                                    }
                                    "port-range", "ports" -> bean.portRange = opt.value.toString().trim().replace(':', '-')
                                    "transport" -> bean.protocol = if (opt.value.toString().equals("UDP", ignoreCase = true)) "UDP" else "TCP"
                                    "username" -> bean.username = opt.value.toString()
                                    "password" -> bean.password = opt.value.toString()
                                    "mtu" -> opt.value.toString().toIntOrNull()?.let { bean.mtu = it }
                                    "multiplexing" -> bean.multiplexing = opt.value.toString()
                                    "handshake-mode" -> bean.handshakeMode = opt.value.toString()
                                    "traffic-pattern" -> bean.trafficPattern = opt.value.toString()
                                }
                            }
                            if (!hasSinglePort && !bean.portRange.isNullOrBlank()) {
                                bean.serverPort = bean.portRange.substringBefore('-').trim().toIntOrNull() ?: 443
                            }
                            proxies.add(bean)
                        }

                        "ssh" -> {
                            val bean = SSHBean()
                            var privKey = ""
                            var pwd = ""
                            for (opt in proxy) {
                                if (opt.value == null) continue
                                when (opt.key.replace("_", "-")) {
                                    "name" -> bean.name = opt.value.toString()
                                    "server" -> bean.serverAddress = opt.value.toString()
                                    "port" -> bean.serverPort = opt.value.toString().toIntOrNull() ?: 22
                                    "username", "user" -> bean.username = opt.value.toString()
                                    "password" -> pwd = opt.value.toString()
                                    "private-key" -> privKey = opt.value.toString()
                                    "private-key-passphrase" -> bean.privateKeyPassphrase = opt.value.toString()
                                    "host-key" -> bean.publicKey = (opt.value as? List<*>)?.joinToString("\n") { it?.toString().orEmpty() }
                                        ?: opt.value.toString()
                                }
                            }
                            when {
                                privKey.isNotBlank() -> {
                                    bean.authType = SSHBean.AUTH_TYPE_PRIVATE_KEY
                                    bean.privateKey = privKey
                                }
                                pwd.isNotBlank() -> {
                                    bean.authType = SSHBean.AUTH_TYPE_PASSWORD
                                    bean.password = pwd
                                }
                                else -> bean.authType = SSHBean.AUTH_TYPE_NONE
                            }
                            proxies.add(bean)
                        }
                    }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        if (strict) throw InvalidSubscriptionEntry("YAML", position)
                    }
                    if (strict && proxies.size == before) throw InvalidSubscriptionEntry("YAML", position)
                }

                // Fix ent
                proxies.forEach {
                    it.initializeDefaultValues()
                    if (it is StandardV2RayBean) {
                        // 1. SNI
                        if (it.isTLS() && it.sni.isNullOrBlank() && !it.host.isNullOrBlank() && !it.host.isIpAddress()) {
                            it.sni = it.host
                        }
                        // 2. globalClientFingerprint
                        if (!it.realityPubKey.isNullOrBlank() && it.utlsFingerprint.isNullOrBlank()) {
                            it.utlsFingerprint = globalClientFingerprint
                            if (it.utlsFingerprint.isNullOrBlank()) it.utlsFingerprint = "chrome"
                        }
                    }
                    if (it is AnyTLSBean) {
                        if (it.utlsFingerprint.isNullOrBlank()) {
                            if (globalClientFingerprint.isNotBlank()) {
                                it.utlsFingerprint = globalClientFingerprint
                            } else if (!it.realityPubKey.isNullOrBlank()) {
                                it.utlsFingerprint = "chrome"
                            }
                        }
                    }
                }
                if (proxies.isNotEmpty()) {
                    return proxies
                }
            } catch (e: Exception) {
                if (e is InvalidSubscriptionEntry || e is CancellationException) throw e
                if (strict) throw InvalidSubscriptionEntry("YAML", 1)
            }
        } else if (text.contains("[Interface]")) {
            // wireguard / amneziawg
            try {
                if (strict) {
                    val peers = Regex("""(?mi)^\s*\[Peer\]\s*(?:[#;].*)?$""").findAll(text).count()
                    if (peers != 1) throw InvalidSubscriptionEntry("INI", 1)
                    Regex("""(?mi)^\s*AllowedIPs\s*=\s*([^\r\n#;]*)""").findAll(text).forEach {
                        checkPrefixes(it.groupValues[1], "INI", 1)
                    }
                }
                proxies.addAll(parseWireGuardConfig(text).map {
                    val prefix = if (it.isAwg) "[AWG-Compat] " else ""
                    if (fileName.isNotBlank()) it.name = prefix + fileName.removeSuffix(".conf")
                    it
                })
                if (proxies.isNotEmpty()) {
                    return proxies
                }
            } catch (e: Exception) {
                if (e is InvalidSubscriptionEntry || e is CancellationException) throw e
                if (strict) throw InvalidSubscriptionEntry("INI", 1)
            }
        }

        try {
            val json = JSONTokener(text).nextValue()
            if (strict) validateJsonItems(json)
            val jsonProxies = parseJSON(json)
            if (!jsonProxies.isNullOrEmpty()) {
                return jsonProxies
            }
            if (json is JSONObject) {
                for (wrapperKey in listOf("data", "result", "sub", "content")) {
                    val innerText = json.optString(wrapperKey).trim()
                    if (innerText.isNotEmpty() && innerText != text) {
                        if (depth >= 2) {
                            if (strict) throw InvalidSubscriptionEntry(wrapperKey, depth + 1)
                            continue
                        }
                        val innerParsed = parseRaw(innerText, fileName, depth + 1, strict)
                        if (!innerParsed.isNullOrEmpty()) {
                            return innerParsed
                        }
                    }
                }
            }
        } catch (ignored: Exception) {
            if (ignored is InvalidSubscriptionEntry || ignored is CancellationException) throw ignored
        }

        try {
            val base64Decoded = text.decodeBase64UrlSafe()
            if (base64Decoded.isNotBlank() && base64Decoded != text) {
                if (depth < 2) {
                    val recursiveParsed = parseRaw(base64Decoded, fileName, depth + 1, strict)
                    if (!recursiveParsed.isNullOrEmpty()) {
                        return recursiveParsed
                    }
                }
                val parsed = parseProxies(base64Decoded, strict)
                if (!parsed.isNullOrEmpty()) {
                    return parsed
                }
            }
        } catch (ignored: Exception) {
            if (ignored is InvalidSubscriptionEntry || ignored is CancellationException) throw ignored
        }

        try {
            val parsed = parseProxies(text, strict)
            if (!parsed.isNullOrEmpty()) {
                return parsed
            }
        } catch (e: SubscriptionFoundException) {
            throw e
        } catch (ignored: Exception) {
            if (ignored is InvalidSubscriptionEntry || ignored is CancellationException) throw ignored
        }

        return null
    }

    fun clashCipher(cipher: String?): String {
        if (cipher.isNullOrBlank()) return "aes-256-gcm"
        if (cipher == "dummy") return "none"
        return io.nekohasekai.sagernet.fmt.shadowsocks.normalizeShadowsocksCipher(cipher)
    }

    fun parseJSON(json: Any): List<AbstractBean> {
        val proxies = ArrayList<AbstractBean>()

        if (json is JSONObject) {
            when {
                json.has("server") && (json.has("up") || json.has("up_mbps")) -> {
                    return listOf(json.parseHysteria1Json())
                }

                json.has("method") && json.has("obfs") && json.has("protocol") -> {
                    return listOf(json.parseShadowsocksR())
                }

                json.has("method") -> {
                    return listOf(json.parseShadowsocks())
                }

                json.has("remote_addr") -> {
                    return listOf(json.parseTrojanGo())
                }

                json.has("servers") -> {
                    json.optJSONArray("servers")?.filterIsInstance<JSONObject>()?.forEach {
                        proxies.addAll(parseJSON(it))
                    }
                }

                json.has("outbounds") || json.has("endpoints") -> {
                    val outbounds = json.optJSONArray("outbounds")
                        ?: JSONArray()
                    return outbounds
                        .filterIsInstance<JSONObject>()
                        .mapNotNull {
                            val ty = it.getStr("type")
                            if (ty == null || ty == "" ||
                                ty == "dns" || ty == "block" || ty == "direct" || ty == "selector" || ty == "urltest"
                            ) {
                                null
                            } else {
                                it
                            }
                        }.map {
                            // 优先将 sing-box outbound 还原为原生协议 Bean，
                            // 不支持的类型或解析失败时回退为自定义 JSON
                            runCatching { parseSingBoxOutbound(it) }.getOrNull()
                                ?: ConfigBean().apply {
                                    applyDefaultValues()
                                    type = 1
                                    config = it.toStringPretty()
                                    name = it.getStr("tag")
                                }
                        }
                        .plus(json.optJSONArray("endpoints")?.filterIsInstance<JSONObject>().orEmpty().mapNotNull { item ->
                            when (item.getStr("type")?.lowercase()) {
                                "masque-client" -> parseMasqueClient(item)
                                "wireguard", "amneziawg", "awg" -> runCatching {
                                    parseWireGuardEndpoint(JavaUtil.gson.fromJson(item.toString(), com.google.gson.JsonObject::class.java))
                                }.getOrNull()
                                else -> null
                            }
                        })
                }

                json.getStr("type") == "masque-client" -> return listOfNotNull(parseMasqueClient(json))

                (json.has("server") || json.has("address")) &&
                    (json.has("server_port") || json.has("port") || json.has("port_range") || json.has("server_ports")) -> {
                    return listOf(
                        runCatching { parseSingBoxOutbound(json) }.getOrNull()
                            ?: ConfigBean().applyDefaultValues().apply {
                                type = 1
                                config = json.toStringPretty()
                            }
                    )
                }
            }
        } else {
            json as JSONArray
            json.forEach { _, it ->
                if (isJsonObjectValid(it)) {
                    proxies.addAll(parseJSON(it))
                }
            }
        }

        proxies.forEach { it.initializeDefaultValues() }
        return proxies
    }

    fun isDefaultGroupName(name: String?): Boolean {
        val currentName = name.orEmpty().trim()
        if (currentName.isEmpty()) return true
        val defaultKeywords = listOf(
            "My group",
            "MY GROUP",
            "我的分组",
            "Group",
            "分组",
            "Subscription",
            "订阅",
            "Default",
            "默认",
            "Ungrouped",
            "未分组",
            "PROXY",
            "Proxy",
            "节点选择"
        )
        if (defaultKeywords.any { currentName.equals(it, ignoreCase = true) }) return true
        if (currentName.startsWith("Subscription #") ||
            currentName.startsWith("订阅 #") ||
            currentName.startsWith("Group #") ||
            currentName.startsWith("分组 #")
        ) return true
        return false
    }

    fun extractAirportName(
        subscriptionLink: String,
        filenameHeader: String? = null,
        profileTitleHeader: String? = null,
        proxies: List<AbstractBean> = emptyList()
    ): String? {
        // 1. HTTP 响应头
        // 1.1 content-disposition 中的 filename
        if (!filenameHeader.isNullOrBlank()) {
            var extracted: String? = null
            if (filenameHeader.contains("filename*=", ignoreCase = true)) {
                val starPart = filenameHeader.substringAfter("filename*=", "").substringBefore(";").trim()
                val rawEncoded = starPart.substringAfter("''", starPart)
                try {
                    extracted = java.net.URLDecoder.decode(rawEncoded.replace("\"", ""), "UTF-8").trim()
                } catch (_: Throwable) {}
            }
            if (extracted.isNullOrBlank()) {
                extracted = Util.decodeFilename(filenameHeader).trim()
            }
            val cleanName = extracted.replace(Regex("\\.(ya?ml|txt|json|conf|sub)$", RegexOption.IGNORE_CASE), "").trim()
            val genericNames = setOf("subscription", "clash", "sub", "config", "nodes", "default", "proxies", "subscribe")
            if (cleanName.isNotBlank() && !genericNames.contains(cleanName.lowercase())) {
                return cleanName
            }
        }

        // 1.2 profile-title / x-profile-title
        if (!profileTitleHeader.isNullOrBlank()) {
            var title = profileTitleHeader.trim()
            if (title.startsWith("base64:", ignoreCase = true)) {
                try {
                    val decodedBytes = android.util.Base64.decode(title.substring(7), android.util.Base64.DEFAULT)
                    title = String(decodedBytes, Charsets.UTF_8).trim()
                } catch (_: Throwable) {
                }
            } else {
                try {
                    title = java.net.URLDecoder.decode(title, "UTF-8").trim()
                } catch (_: Throwable) {
                }
            }
            if (title.isNotBlank()) {
                return title
            }
        }

        // 2. URL Query 参数: name 或 title
        try {
            val httpUrl = subscriptionLink.toHttpUrlOrNull()
            if (httpUrl != null) {
                val nameParam = httpUrl.queryParameter("name")?.trim()
                if (!nameParam.isNullOrBlank()) return nameParam
                val titleParam = httpUrl.queryParameter("title")?.trim()
                if (!titleParam.isNullOrBlank()) return titleParam
            }
        } catch (_: Throwable) {
        }

        // 3. 订阅链接二级域名（过滤常用 CDN/OSS/平台域名）
        try {
            val httpUrl = subscriptionLink.toHttpUrlOrNull()
            val host = httpUrl?.host?.trim()
            if (!host.isNullOrBlank() && !host.isIpAddress() && host != "localhost") {
                val commonDomains = setOf(
                    "github.com", "raw.githubusercontent.com", "github.io", "gitlab.com", "gitlab.io",
                    "workers.dev", "pages.dev", "cloudflare.com", "cloudfront.net", "fastly.net",
                    "vercel.app", "netlify.app", "render.com", "herokuapp.com", "jsdelivr.net",
                    "aliyuncs.com", "myqcloud.com", "amazonaws.com", "azure.com", "google.com"
                )
                val isCommon = commonDomains.any { host.equals(it, ignoreCase = true) || host.endsWith(".$it", ignoreCase = true) }
                if (!isCommon) {
                    val parts = host.split(".")
                    if (parts.size >= 2) {
                        val candidate = if (parts.size >= 3) parts[parts.size - 2] else parts[0]
                        val genericNames = setOf("sub", "subscribe", "subscription", "api", "node", "link", "app", "v2", "clash")
                        if (!genericNames.contains(candidate.lowercase()) && candidate.length >= 2) {
                            return candidate
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        // 4. 提取全部节点共有的前缀标识（例如 [极速云] 或 【极速云】）
        if (proxies.isNotEmpty()) {
            val names = proxies.map { it.displayName().trim() }.filter { it.isNotBlank() }
            if (names.isNotEmpty()) {
                val bracketPattern = Regex("^\\[([^\\]]+)\\]|^【([^】]+)】|^\\(([^\\)]+)\\)")
                val firstMatch = bracketPattern.find(names.first())
                if (firstMatch != null) {
                    val tag = (firstMatch.groups[1] ?: firstMatch.groups[2] ?: firstMatch.groups[3])?.value?.trim()
                    if (!tag.isNullOrBlank() && names.all { it.startsWith("[${tag}]") || it.startsWith("【${tag}】") || it.startsWith("(${tag})") }) {
                        return tag
                    }
                }

                val first = names.first()
                for (sep in listOf(" - ", " | ", "-", "|", "_")) {
                    if (first.contains(sep)) {
                        val candidatePrefix = first.substringBefore(sep).trim()
                        if (candidatePrefix.length in 2..20 && names.all { it.startsWith(candidatePrefix) }) {
                            return candidatePrefix
                        }
                    }
                }
            }
        }

        return null
    }

}
