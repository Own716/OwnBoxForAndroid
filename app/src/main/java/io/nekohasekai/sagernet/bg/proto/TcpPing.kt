package io.nekohasekai.sagernet.bg.proto

import android.os.Build
import android.os.SystemClock
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.hysteria.HysteriaBean
import io.nekohasekai.sagernet.fmt.tuic.TuicBean
import io.nekohasekai.sagernet.fmt.wireguard.WireGuardBean
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class TcpPing(service: ISagerNetService? = null) {

    private val timeout = DataStore.connectionTestTimeout
    private val urlTest = UrlTest(service = service)

    private fun usesUrlTest(profile: ProxyEntity): Boolean = when (profile.requireBean()) {
        is HysteriaBean, is TuicBean, is WireGuardBean -> true
        else -> false
    }

    fun totalTimeoutMillis(profile: ProxyEntity): Long = if (usesUrlTest(profile)) {
        urlTest.totalTimeoutMillis(profile)
    } else {
        timeout + 1500L
    }

    suspend fun doTest(profile: ProxyEntity): Int = withContext(Dispatchers.IO) {
        if (usesUrlTest(profile)) {
            Logs.d("TcpPing ${profile.displayName()}: UDP/QUIC protocol, using URLTest directly")
            return@withContext urlTest.doTest(profile)
        }
        val bean = profile.requireBean()
        val host = if (!bean.finalAddress.isNullOrBlank()) bean.finalAddress else bean.serverAddress
        val port = if (bean.finalPort != 0) {
            bean.finalPort
        } else {
            bean.serverPort ?: 443
        }

        if (host.isNullOrBlank() || port <= 0 || port > 65535) {
            error("Invalid host or port: $host:$port")
        }

        Logs.d("TcpPing ${profile.displayName()}: start, host=$host, port=$port, timeout=${timeout}ms")

        val socket = Socket()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { SagerNet.underlyingNetwork?.bindSocket(socket) }
            }
            runCatching { DataStore.vpnService?.protect(socket) }

            // 预先解析地址，避免将本地 Android DNS 解析耗时计入 TCP Ping 握手延迟中导致延迟虚高
            val address = InetSocketAddress(host, port)
            val startTime = SystemClock.elapsedRealtime()
            socket.connect(address, timeout)
            val latency = (SystemClock.elapsedRealtime() - startTime).toInt().coerceAtLeast(1)
            Logs.d("TcpPing ${profile.displayName()}: done, latency=${latency}ms")
            latency
        } finally {
            runCatching { socket.close() }
        }
    }

}
