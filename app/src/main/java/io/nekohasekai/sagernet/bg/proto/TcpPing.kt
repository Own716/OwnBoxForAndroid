package io.nekohasekai.sagernet.bg.proto

import android.os.Build
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.IPv6Mode
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.fmt.configuredDirectDns
import io.nekohasekai.sagernet.fmt.configuredDnsHosts
import io.nekohasekai.sagernet.fmt.directResolverAddress
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.juicity.JuicityBean
import io.nekohasekai.sagernet.fmt.mieru.MieruBean
import io.nekohasekai.sagernet.fmt.sanitizeDnsEntry
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.isIpAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libcore.Libcore
import moe.matsuri.nb4a.SingBoxOptionsUtil
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/** One instance per batch. Never reuse resolved addresses across batches or networks. */
internal class TcpPing(service: ISagerNetService? = null) {
    private val timeout = DataStore.connectionTestTimeout.coerceAtLeast(1)
    private val urlTest = UrlTest(service = service)
    private val mode = DataStore.ipv6Mode
    private val strategy = SingBoxOptionsUtil.domainStrategy("server").ifBlank {
        if (mode == IPv6Mode.PREFER) "prefer_ipv6" else "prefer_ipv4"
    }
    private val direct by lazy { directResolverAddress(configuredDirectDns(), mode, false) }
    private val hosts by lazy { configuredDnsHosts() }
    private val resolvers = ConcurrentHashMap<Long, String>()

    private fun usesUrlTest(profile: ProxyEntity): Boolean = when (val bean = profile.requireBean()) {
        is HysteriaBean, is TuicBean, is WireGuardBean, is JuicityBean -> true
        is MieruBean -> bean.protocol.equals("UDP", ignoreCase = true)
        else -> profile.type == ProxyEntity.TYPE_CHAIN || profile.type == ProxyEntity.TYPE_BALANCER ||
                profile.type == ProxyEntity.TYPE_CONFIG
    }

    suspend fun doTest(profile: ProxyEntity): LatencyOutcome = withContext(Dispatchers.IO) {
        val probe: suspend () -> TcpHandshake = {
            withTimeoutOrNull(timeout + 1500L) { connect(profile) }
                ?: throw SocketTimeoutException("TCP timeout")
        }
        measureLatency(if (usesUrlTest(profile)) null else probe) {
            currentCoroutineContext().ensureActive()
            Logs.d("TcpPing id=${profile.id}: verifying via URLTest")
            withTimeoutOrNull(urlTest.totalTimeoutMillis(profile)) { urlTest.doTest(profile) }
                ?: throw SocketTimeoutException("URLTest timeout")
        }
    }

    private suspend fun connect(profile: ProxyEntity): TcpHandshake {
        val bean = profile.requireBean()
        val host = (bean.finalAddress?.takeIf { it.isNotBlank() } ?: bean.serverAddress)
            ?.trim()?.removeSurrounding("[", "]").orEmpty()
        val port = if (bean.finalPort != 0) bean.finalPort else bean.serverPort ?: 443
        require(host.isNotBlank() && port in 1..65535)
        val network = SagerNet.underlyingNetwork
        val addresses = when {
            host.isIpAddress() -> listOf(InetAddress.getByName(host))
            hosts.containsKey(host) -> hosts.getValue(host).map { InetAddress.getByName(it) }
            else -> {
                val resolver = resolvers.getOrPut(profile.groupId) {
                    SagerDatabase.groupDao.getById(profile.groupId)
                        ?.takeIf { it.type == GroupType.SUBSCRIPTION }
                        ?.subscription?.serverDnsResolver?.let { sanitizeDnsEntry(it) }
                        ?.takeIf { it.isNotBlank() } ?: direct
                }
                if (resolver == "local" || resolver == "hosts") {
                    (network?.getAllByName(host) ?: InetAddress.getAllByName(host)).toList()
                } else {
                    queryResolver(host, resolver)
                }
            }
        }
        val context = currentCoroutineContext()
        return tcpHandshake(
            orderedCandidates(addresses, strategy), port, timeout,
            prepare = { socket ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) network?.bindSocket(socket)
                if (DataStore.vpnService?.protect(socket) == false) throw IOException("VPN protect failed")
            },
            checkActive = { context.ensureActive() },
            rejected = { family, e -> Logs.d("TcpPing id=${profile.id} $family failed: ${e.message}") },
        ).also { Logs.d("TcpPing id=${profile.id} ${it.family} ${it.ms}ms") }
    }

    // Use the existing protected DNS transport. A failed AAAA query must not discard valid A answers.
    private suspend fun queryResolver(host: String, server: String): List<InetAddress> = coroutineScope {
        val types = when (strategy) {
            "ipv4_only" -> listOf("A")
            "ipv6_only" -> listOf("AAAA")
            else -> listOf("A", "AAAA")
        }
        val addresses = types.map { type ->
            async<List<InetAddress>>(Dispatchers.IO) {
                try {
                    val params = JSONObject().put("domain", host).put("server", server)
                        .put("mode", "custom").put("type", type).put("direct", true)
                        .put("timeout-ms", minOf(timeout, 1500))
                    val response = JSONObject(Libcore.queryDns(params.toString()))
                    val answers = response.optJSONArray("answers")
                    buildList<InetAddress> {
                        if (answers != null && response.optString("rcode") == "NOERROR") {
                            for (i in 0 until answers.length()) {
                                val record = answers.getJSONObject(i)
                                val ip = record.optString("data")
                                if (record.optString("type") == type && ip.isIpAddress()) {
                                    add(InetAddress.getByName(ip))
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.d("TcpPing DNS $type failed: ${e.javaClass.simpleName}")
                    emptyList()
                }
            }
        }.awaitAll().flatten()
        if (addresses.isEmpty()) throw UnknownHostException("DNS lookup failed")
        addresses
    }
}
