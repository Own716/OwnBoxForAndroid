package io.nekohasekai.sagernet.bg.proto

import android.os.SystemClock
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.GuardedProcessPool
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.utils.NetworkIPv6Detector
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.runOnIoDispatcher
import io.nekohasekai.sagernet.ktx.tryResume as resumeOnce
import io.nekohasekai.sagernet.ktx.tryResumeWithException as failOnce
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class TestInstance(
    profile: ProxyEntity,
    val link: String,
    private val timeout: Int,
    private val networkCapabilitiesSnapshot: NetworkIPv6Detector.NetworkIpCapabilities? = null,
) :
    BoxInstance(profile) {

    private val traceId = traceSequence.incrementAndGet()
    private val traceName = if (profile.wgBean?.isAwg == true) "AmneziaWG" else profile.displayName()

    private fun trace(stage: String, message: String) {
        Logs.d("URLTestTrace ktId=$traceId profileId=${profile.id} profile=$traceName stage=$stage $message")
    }

    suspend fun doTest(): Int {
        return suspendCancellableCoroutine { c ->
            val probing = AtomicReference<libcore.BoxInstance?>()
            val totalStarted = SystemClock.elapsedRealtime()
            processes = GuardedProcessPool {
                Logs.w("URLTestTrace ktId=$traceId profileId=${profile.id} profile=$traceName stage=plugin-exit elapsed=${SystemClock.elapsedRealtime() - totalStarted}ms error=${it.readableMessage}")
                c.failOnce(it)
            }
            val worker = runOnIoDispatcher {
                var stage = "init"
                var resultLatency: Int? = null
                var resultError: Exception? = null
                var canceled: CancellationException? = null
                try {
                    if (!c.isActive) return@runOnIoDispatcher
                    trace(
                        "begin",
                        "mode=isolated-box currentProfile=${DataStore.currentProfile} " +
                                "isCurrent=${profile.id == DataStore.currentProfile} " +
                                "serviceState=${DataStore.serviceState} network=${SagerNet.underlyingNetwork} " +
                                "link=$link timeout=${timeout}ms thread=${Thread.currentThread().name}"
                    )
                    var started = SystemClock.elapsedRealtime()
                    init()
                    ensureActive()
                    trace("init", "ok elapsed=${SystemClock.elapsedRealtime() - started}ms")

                    stage = "launch"
                    started = SystemClock.elapsedRealtime()
                    launch()
                    ensureActive()
                    trace(
                        "launch",
                        "ok elapsed=${SystemClock.elapsedRealtime() - started}ms plugins=${processes.processCount}"
                    )

                    if (config.externalIndex.any { entry -> entry.amneziaWG.values.any { it.prepare } }) {
                        stage = "amneziawg-handshake"
                        started = SystemClock.elapsedRealtime()
                        awaitAmneziaWGHandshake(amneziaWGHandshakeTimeoutMillis(timeout))
                        trace(stage, "ok elapsed=${SystemClock.elapsedRealtime() - started}ms")
                    }

                    if (processes.processCount > 0) {
                        stage = "plugin-wait"
                        started = SystemClock.elapsedRealtime()
                        delay(500)
                        trace(
                            "plugin-wait",
                            "ok elapsed=${SystemClock.elapsedRealtime() - started}ms plugins=${processes.processCount}"
                        )
                    }

                    stage = "core-urltest"
                    started = SystemClock.elapsedRealtime()
                    trace("core-urltest", "begin")
                    probing.set(box)
                    ensureActive()
                    val latency = Libcore.urlTest(box, link, timeout)
                    trace(
                        "core-urltest",
                        "ok elapsed=${SystemClock.elapsedRealtime() - started}ms latency=${latency}ms"
                    )
                    resultLatency = latency
                } catch (e: CancellationException) {
                    canceled = e
                } catch (e: Exception) {
                    if (c.isActive) {
                        Logs.w(
                            "URLTestTrace ktId=$traceId profileId=${profile.id} profile=$traceName " +
                                    "stage=$stage failed totalElapsed=${SystemClock.elapsedRealtime() - totalStarted}ms " +
                                    "error=${e.readableMessage}"
                        )
                        resultError = e
                    }
                } finally {
                    probing.set(null)
                    val closeStarted = SystemClock.elapsedRealtime()
                    runCatching { close() }
                        .onFailure {
                            Logs.w(
                                "URLTestTrace ktId=$traceId profileId=${profile.id} profile=$traceName " +
                                        "stage=close failed error=${it.readableMessage}"
                            )
                        }
                    trace(
                        "close",
                        "done elapsed=${SystemClock.elapsedRealtime() - closeStarted}ms " +
                                "totalElapsed=${SystemClock.elapsedRealtime() - totalStarted}ms"
                    )
                }
                when {
                    canceled != null -> c.cancel(canceled)
                    resultError != null -> c.failOnce(resultError)
                    resultLatency != null -> c.resumeOnce(resultLatency)
                }
            }
            c.invokeOnCancellation {
                worker.cancel()
                // Signal the request only. The worker owns close(), including partial starts.
                probing.get()?.cancelUrlTest()
            }
        }
    }

    protected override fun buildConfig() {
        val started = SystemClock.elapsedRealtime()
        config = buildConfig(profile, true)
        trace(
            "build-config",
            "ok elapsed=${SystemClock.elapsedRealtime() - started}ms " +
                    "externalChains=${config.externalIndex.size}"
        )
    }

    override suspend fun loadConfig() {
        // don't call destroyAllJsi here
        if (BuildConfig.DEBUG && !hasAmneziaWG) Logs.d(config.config)
        // 测速实例用 NewTestSingBoxInstance：不注册 PlatformLogWriter，
        // 官方内核不再强制创建 CacheFile/ClashServer（见 libcore/box.go 批注）。
        val started = SystemClock.elapsedRealtime()
        // Generated configs use the same policy that selected the DNS rules. Full
        // custom JSON has its own resolvers and keeps the original loading path.
        val policy = config.testDnsPolicy
        box = if (policy == null) {
            Libcore.newTestSingBoxInstance(config.config, LocalResolverImpl)
        } else {
            val network = networkCapabilitiesSnapshot ?: NetworkIPv6Detector.inspectDefaultPhysicalNetwork()
            Libcore.newTestSingBoxInstanceWithPolicy(
                config.config, LocalResolverImpl, policy.mode, policy.strategy, network.hasPublicIPv6,
            )
        }
        trace("create-box", "ok elapsed=${SystemClock.elapsedRealtime() - started}ms")
    }

    private companion object {
        private val traceSequence = AtomicLong()
    }

}
