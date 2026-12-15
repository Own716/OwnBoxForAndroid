package io.nekohasekai.sagernet.bg.proto

import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.nio.channels.UnsupportedAddressTypeException
import java.util.concurrent.TimeUnit

/** The address policy applies to literals too. Preserve DNS order within each family. */
internal fun orderedCandidates(addresses: List<InetAddress>, strategy: String): List<InetAddress> {
    val unique = addresses.distinct()
    val v4 = unique.filterIsInstance<Inet4Address>()
    val v6 = unique.filterIsInstance<Inet6Address>()
    if (strategy == "ipv4_only") return v4
    if (strategy == "ipv6_only") return v6
    val first = if (strategy == "prefer_ipv6") v6 else v4
    val other = if (strategy == "prefer_ipv6") v4 else v6
    return buildList {
        for (i in 0 until maxOf(first.size, other.size)) {
            first.getOrNull(i)?.let { add(it) }
            other.getOrNull(i)?.let { add(it) }
        }
    }
}

internal data class TcpHandshake(val ms: Int, val family: String)

/**
 * Start another candidate after 100 ms (as in ConfigBuilder), or immediately on refusal.
 * Pending sockets share one deadline. Only the winning socket contributes to the RTT.
 */
internal fun tcpHandshake(
    candidates: List<InetAddress>,
    port: Int,
    timeoutMs: Int,
    prepare: (Socket) -> Unit,
    checkActive: () -> Unit,
    rejected: (String, IOException) -> Unit,
): TcpHandshake {
    if (candidates.isEmpty()) throw UnknownHostException("No address matching IP policy")
    require(port in 1..65535 && timeoutMs > 0)
    val start = System.nanoTime()
    val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs.toLong())
    val stagger = minOf(TimeUnit.MILLISECONDS.toNanos(100), budget / candidates.size)
    var next = 0
    var nextAt = 0L
    var lastFailure: IOException? = null
    data class Attempt(val family: String, val started: Long) {
        fun result() = TcpHandshake(
            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started).toInt().coerceAtLeast(1), family,
        )
    }
    val pending = mutableSetOf<SocketChannel>()
    Selector.open().use { selector ->
        try {
            while (true) {
                checkActive()
                val elapsed = System.nanoTime() - start
                if (elapsed >= budget) throw SocketTimeoutException("TCP timeout")
                if (next < candidates.size && (pending.isEmpty() || elapsed >= nextAt)) {
                    val address = candidates[next++]
                    val family = if (address is Inet6Address) "IPv6" else "IPv4"
                    val channel = SocketChannel.open()
                    pending += channel
                    try {
                        channel.configureBlocking(false)
                        prepare(channel.socket())
                        val attempt = Attempt(family, System.nanoTime())
                        try {
                            if (channel.connect(InetSocketAddress(address, port))) return attempt.result()
                        } catch (e: UnsupportedAddressTypeException) {
                            throw IOException("Unsupported $family", e)
                        }
                        channel.register(selector, SelectionKey.OP_CONNECT, attempt)
                        nextAt = attempt.started - start + stagger
                    } catch (e: IOException) {
                        channel.close()
                        pending -= channel
                        rejected(family, e)
                        lastFailure = e
                        nextAt = 0L
                    }
                    continue
                }
                if (pending.isEmpty()) throw lastFailure ?: IOException("TCP connect failed")
                val wakeAt = if (next < candidates.size) minOf(nextAt, budget) else budget
                // select(0) waits forever. Poll cancellation during a blackholed connection.
                selector.select(TimeUnit.NANOSECONDS.toMillis(wakeAt - elapsed).coerceIn(1L, 100L))
                checkActive()
                val ready = selector.selectedKeys().iterator()
                while (ready.hasNext()) {
                    val key = ready.next()
                    ready.remove()
                    val channel = key.channel() as SocketChannel
                    val attempt = key.attachment() as Attempt
                    try {
                        if (channel.finishConnect()) return attempt.result()
                    } catch (e: IOException) {
                        channel.close()
                        pending -= channel
                        rejected(attempt.family, e)
                        lastFailure = e
                        nextAt = 0L
                    }
                }
            }
        } finally {
            pending.forEach { runCatching { it.close() } }
        }
    }
}
