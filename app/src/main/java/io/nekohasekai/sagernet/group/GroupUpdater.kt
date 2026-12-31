package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.*
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.GroupManager
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.http.HttpBean
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.naive.NaiveBean
import io.nekohasekai.sagernet.fmt.trojan.TrojanBean
import io.nekohasekai.sagernet.fmt.trojan_go.TrojanGoBean
import io.nekohasekai.sagernet.fmt.v2ray.StandardV2RayBean
import io.nekohasekai.sagernet.fmt.v2ray.isTLS
import io.nekohasekai.sagernet.ktx.*
import kotlinx.coroutines.*
import io.nekohasekai.sagernet.database.SagerDatabase
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.*
import java.util.concurrent.atomic.AtomicInteger

@Suppress("EXPERIMENTAL_API_USAGE")
abstract class GroupUpdater {

    abstract suspend fun doUpdate(
        proxyGroup: ProxyGroup,
        subscription: SubscriptionBean,
        userInterface: GroupManager.Interface?,
        byUser: Boolean
    )

    data class Progress(
        var max: Int
    ) {
        var progress by AtomicInteger()
    }

    protected suspend fun forceResolve(
        profiles: List<AbstractBean>, groupId: Long?
    ) = coroutineScope {
        val ipv6Mode = DataStore.ipv6Mode
        val lookupPool = newFixedThreadPoolContext(5, "DNS Lookup")
        val lookupJobs = mutableListOf<Job>()
        val progress = Progress(profiles.size)
        if (groupId != null) {
            GroupUpdater.progress[groupId] = progress
            GroupManager.postReload(groupId)
        }
        val ipv6First = ipv6Mode >= IPv6Mode.PREFER

        for (profile in profiles) {
            when (profile) {
                // SNI rewrite unsupported
                is NaiveBean -> continue
            }

            if (profile.serverAddress.isIpAddress()) continue

            lookupJobs.add(launch(lookupPool) {
                try {
                    val physicalNet = if (
                        DataStore.enableFakeDns &&
                        DataStore.serviceState.started &&
                        DataStore.serviceMode == Key.MODE_VPN
                    ) {
                        SagerNet.resolveActivePhysicalNetwork()
                    } else {
                        null
                    }
                    val results = if (physicalNet != null) {
                        // FakeDNS
                        physicalNet
                            .getAllByName(profile.serverAddress)
                            .filterNotNull()
                    } else {
                        // System DNS is enough (when VPN connected, it uses v2ray-core)
                        InetAddress.getAllByName(profile.serverAddress).filterNotNull()
                    }
                    if (results.isEmpty()) error("empty response")
                    rewriteAddress(profile, results, ipv6First)
                } catch (e: Exception) {
                    Logs.d("Lookup ${profile.serverAddress} failed: ${e.readableMessage}", e)
                }
                if (groupId != null) {
                    progress.progress++
                    GroupManager.postReload(groupId)
                }
            })
        }

        lookupJobs.joinAll()
        lookupPool.close()
    }

    protected fun rewriteAddress(
        bean: AbstractBean, addresses: List<InetAddress>, ipv6First: Boolean
    ) {
        val address = addresses.sortedBy { if (ipv6First) (it !is Inet6Address) else (it !is Inet4Address) }[0].hostAddress

        with(bean) {
            when (this) {
                is HttpBean -> {
                    if (isTLS() && sni.isBlank()) sni = bean.serverAddress
                }
                is TrojanBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is StandardV2RayBean -> {
                    if (security == "tls" || security == "reality" || realityPubKey.isNotBlank()) {
                        if (sni.isBlank()) sni = bean.serverAddress
                    }
                }
                is TrojanGoBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is HysteriaBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is io.nekohasekai.sagernet.fmt.tuic.TuicBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
                is moe.matsuri.nb4a.proxy.anytls.AnyTLSBean -> {
                    if (sni.isNullOrBlank()) sni = bean.serverAddress
                }
                is io.nekohasekai.sagernet.fmt.juicity.JuicityBean -> {
                    if (sni.isBlank()) sni = bean.serverAddress
                }
            }

            bean.serverAddress = address
        }
    }

    companion object {

        val updating = Collections.synchronizedSet<Long>(mutableSetOf())
        val progress = Collections.synchronizedMap<Long, Progress>(mutableMapOf())

        // Manual refresh must survive navigation. The card only awaits its own request.
        private val manualUpdates = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun startUpdate(proxyGroup: ProxyGroup, byUser: Boolean): Deferred<Boolean> =
            manualUpdates.async {
                try {
                    executeUpdate(proxyGroup, byUser)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A listener can also fail outside the download step. Never crash the awaiting UI.
                    Logs.w(e)
                    false
                }
            }

        suspend fun executeUpdate(proxyGroup: ProxyGroup, byUser: Boolean): Boolean {
            return supervisorScope {
                if (!updating.add(proxyGroup.id)) return@supervisorScope false
                GroupManager.postReload(proxyGroup.id)

                val subscription = proxyGroup.subscription
                if (subscription == null) {
                    finishUpdate(proxyGroup)
                    return@supervisorScope false
                }
                val connected = io.nekohasekai.sagernet.bg.SubscriptionUpdater.isServiceConnectedAcrossProcesses()
                val mode = subscription.updateMode(DataStore.subscriptionUpdateConnectionMode)
                val loopback = isLoopbackSubscriptionUrl(subscription.link)
                val userInterface = if (byUser) GroupManager.userInterface else null

                if (!loopback && mode == SubscriptionMode.PROXY && !connected) {
                    if (byUser) {
                        userInterface?.onUpdateFailure(
                            proxyGroup,
                            app.getString(R.string.subscription_proxy_only_not_connected)
                        )
                    }
                    finishUpdate(proxyGroup)
                    return@supervisorScope false
                }

                if (!loopback && byUser && !connected && mode != SubscriptionMode.DIRECT &&
                    subscription.link?.startsWith("http://") == true
                ) {
                    if (userInterface == null || !userInterface.confirm(app.getString(R.string.update_subscription_warning))) {
                        finishUpdate(proxyGroup)
                        return@supervisorScope false
                    }
                }

                try {
                    // Work on a detached Room object. Failed downloads must not mutate the UI model.
                    val candidate = checkNotNull(SagerDatabase.groupDao.getById(proxyGroup.id))
                    val source = checkNotNull(candidate.subscription)
                    check(source.link == subscription.link && source.updateModeOverride == subscription.updateModeOverride) {
                        "Subscription changed, retry"
                    }
                    RawUpdater.doUpdate(candidate, source, userInterface, byUser)
                    true
                } catch (e: CancellationException) {
                    withContext(NonCancellable) { finishUpdate(proxyGroup) }
                    throw e
                } catch (e: Throwable) {
                    Logs.w("Subscription update failed (${e.javaClass.simpleName})")
                    if (byUser) {
                        userInterface?.onUpdateFailure(proxyGroup, e.readableMessage)
                    }
                    finishUpdate(proxyGroup)
                    false
                }
            }
        }


        suspend fun finishUpdate(proxyGroup: ProxyGroup) {
            updating.remove(proxyGroup.id)
            progress.remove(proxyGroup.id)
            GroupManager.postUpdate(proxyGroup)
        }

    }

}
