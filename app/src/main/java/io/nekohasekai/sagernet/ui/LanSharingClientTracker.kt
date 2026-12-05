package io.nekohasekai.sagernet.ui

import org.json.JSONArray
import org.json.JSONObject

data class LanClientSnapshot(
    val ip: String,
    val activeConnections: Int,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val uploadSpeedBps: Long = 0L,
    val downloadSpeedBps: Long = 0L,
    val lastHost: String,
    val lastSeenTime: Long,
    val isHotspot: Boolean,
)

data class ParsedLanConnection(
    val id: String,
    val sourceIp: String,
    val inbound: String,
    val inboundType: String,
    val host: String,
    val upload: Long,
    val download: Long,
    val active: Boolean,
    val timestampMs: Long,
)

object LanSharingClientTracker {

    fun normalizeIp(raw: String): String {
        var ip = raw.trim()
        if (ip.isEmpty()) return ""
        if (ip.startsWith("[") && ip.endsWith("]") && ip.length >= 2) {
            ip = ip.substring(1, ip.length - 1).trim()
        }
        val zoneIdx = ip.indexOf('%')
        if (zoneIdx > 0) {
            ip = ip.substring(0, zoneIdx).trim()
        }
        if (ip.startsWith("::ffff:", ignoreCase = true)) {
            val mapped = ip.substring(7)
            if (mapped.contains('.')) {
                return mapped
            }
        }
        return if (ip.contains(':')) ip.lowercase() else ip
    }

    fun isSharedProxyInbound(inbound: String, inboundType: String): Boolean {
        val a = inbound.trim().lowercase()
        val b = inboundType.trim().lowercase()
        if (a.isEmpty() && b.isEmpty()) return false
        if (a.startsWith("tun") || b.startsWith("tun")) return false
        return a.startsWith("mixed") || b.startsWith("mixed") ||
            a.startsWith("http") || b.startsWith("http") ||
            a.startsWith("socks") || b.startsWith("socks")
    }

    fun isLocalAddress(
        rawIp: String,
        localIps: Set<String> = emptySet(),
        detectedWifiIp: String? = null,
        detectedHotspotIp: String? = null,
    ): Boolean {
        val ip = normalizeIp(rawIp)
        if (ip.isEmpty()) return true
        if (ip == "127.0.0.1" || ip == "::1" || ip == "0.0.0.0" || ip == "::" || ip.equals("localhost", ignoreCase = true)) {
            return true
        }
        if (ip.startsWith("127.")) return true
        if (ip.startsWith("172.19.0.")) return true
        if (ip.startsWith("fdfe:dcba:9876:")) return true
        val normalizedWifi = detectedWifiIp?.let(::normalizeIp).orEmpty()
        if (normalizedWifi.isNotEmpty() && ip == normalizedWifi) return true
        val normalizedHotspot = detectedHotspotIp?.let(::normalizeIp).orEmpty()
        if (normalizedHotspot.isNotEmpty() && ip == normalizedHotspot) return true
        for (local in localIps) {
            val normLocal = normalizeIp(local)
            if (normLocal.isNotEmpty() && ip == normLocal) return true
        }
        return false
    }

    fun isHotspotClientIp(
        rawIp: String,
        hotspotActive: Boolean,
        detectedHotspotIp: String?,
        detectedWifiIp: String?,
    ): Boolean {
        if (!hotspotActive) return false
        val ip = normalizeIp(rawIp)
        if (ip.isEmpty()) return false

        val normalizedHotspot = detectedHotspotIp?.let(::normalizeIp).orEmpty()
        if (normalizedHotspot.contains('.')) {
            val hotspotPrefix = normalizedHotspot.substringBeforeLast('.') + "."
            if (ip.startsWith(hotspotPrefix)) return true
        }

        val normalizedWifi = detectedWifiIp?.let(::normalizeIp).orEmpty()
        if (normalizedWifi.contains('.')) {
            val wifiPrefix = normalizedWifi.substringBeforeLast('.') + "."
            if (ip.startsWith(wifiPrefix)) return false
        }

        return ip.startsWith("192.168.43.") ||
            ip.startsWith("192.168.44.") ||
            ip.startsWith("192.168.49.") ||
            ip.startsWith("192.168.50.") ||
            ip.startsWith("172.20.10.")
    }

    fun formatHostPort(host: String, port: String): String {
        val cleanHost = host.trim()
        val cleanPort = port.trim()
        if (cleanHost.isEmpty()) return ""
        if (cleanPort.isEmpty() || cleanPort == "0") return cleanHost
        return if (cleanHost.contains(':') && !cleanHost.startsWith("[")) {
            "[$cleanHost]:$cleanPort"
        } else {
            "$cleanHost:$cleanPort"
        }
    }

    fun parseNativeConnectionsJson(rawJson: String, nowMs: Long): List<ParsedLanConnection> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val root = JSONObject(rawJson)
            val result = ArrayList<ParsedLanConnection>()
            appendNativeArray(root.optJSONArray("connections"), defaultActive = true, nowMs = nowMs, out = result)
            appendNativeArray(root.optJSONArray("closedConnections"), defaultActive = false, nowMs = nowMs, out = result)
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun appendNativeArray(
        arr: JSONArray?,
        defaultActive: Boolean,
        nowMs: Long,
        out: MutableList<ParsedLanConnection>,
    ) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawHost = obj.optString("host").takeIf { it.isNotBlank() }
                ?: obj.optString("destinationIP")
            val portInt = obj.optInt("port", 0)
            val portStr = if (portInt > 0) portInt.toString() else ""
            val active = obj.optBoolean("active", defaultActive)
            val startMs = obj.optLong("startMs", 0L)
            val closedMs = obj.optLong("closedMs", 0L)
            val ts = if (!active && closedMs > 0L) {
                closedMs
            } else if (startMs > 0L) {
                startMs
            } else {
                nowMs
            }
            out.add(
                ParsedLanConnection(
                    id = obj.optString("id"),
                    sourceIp = obj.optString("sourceIP"),
                    inbound = obj.optString("inbound"),
                    inboundType = obj.optString("inboundType"),
                    host = formatHostPort(rawHost, portStr),
                    upload = obj.optLong("upload", 0L).coerceAtLeast(0L),
                    download = obj.optLong("download", 0L).coerceAtLeast(0L),
                    active = active,
                    timestampMs = ts,
                )
            )
        }
    }

    fun parseClashConnectionsJson(rawJson: String, nowMs: Long): List<ParsedLanConnection> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val root = JSONObject(rawJson)
            val connArray = root.optJSONArray("connections") ?: return emptyList()
            val result = ArrayList<ParsedLanConnection>(connArray.length())
            for (i in 0 until connArray.length()) {
                val c = connArray.optJSONObject(i) ?: continue
                val meta = c.optJSONObject("metadata") ?: continue
                val inboundType = meta.optString("type").trim()
                val inbound = inboundType.substringAfter("/", inboundType)
                val rawHost = meta.optString("host").takeIf { it.isNotBlank() }
                    ?: meta.optString("destinationHost").takeIf { it.isNotBlank() }
                    ?: meta.optString("destinationIP")
                val port = meta.optString("destinationPort")
                result.add(
                    ParsedLanConnection(
                        id = c.optString("id"),
                        sourceIp = meta.optString("sourceIP"),
                        inbound = inbound,
                        inboundType = inboundType,
                        host = formatHostPort(rawHost, port),
                        upload = c.optLong("upload", 0L).coerceAtLeast(0L),
                        download = c.optLong("download", 0L).coerceAtLeast(0L),
                        active = true,
                        timestampMs = nowMs,
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }
}

class LanClientAggregator(
    private val idleTimeoutMs: Long = 15_000L,
    private val maxTrackedConnectionsPerDevice: Int = 500,
) {
    private class DeviceState(
        val ip: String,
        var activeConnections: Int = 0,
        val connTraffic: LinkedHashMap<String, Pair<Long, Long>> = LinkedHashMap(),
        var archivedUpload: Long = 0L,
        var archivedDownload: Long = 0L,
        var prevSampleUpload: Long = -1L,
        var prevSampleDownload: Long = -1L,
        var prevSampleTimeMs: Long = 0L,
        var uploadSpeedBps: Long = 0L,
        var downloadSpeedBps: Long = 0L,
        var lastHost: String = "",
        var lastHostTimeMs: Long = 0L,
        var lastSeenTimeMs: Long = 0L,
        var isHotspot: Boolean = false,
    ) {
        fun totalUpload(): Long = archivedUpload + connTraffic.values.sumOf { it.first }
        fun totalDownload(): Long = archivedDownload + connTraffic.values.sumOf { it.second }
    }

    private val devices = LinkedHashMap<String, DeviceState>()
    private var manualRefreshCutoffMs: Long = 0L

    fun clear() {
        devices.clear()
        manualRefreshCutoffMs = 0L
    }

    fun update(
        connections: List<ParsedLanConnection>,
        arpClients: Set<String> = emptySet(),
        hotspotActive: Boolean,
        detectedHotspotIp: String?,
        detectedWifiIp: String?,
        localIps: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis(),
        forceRefresh: Boolean = false,
    ): List<LanClientSnapshot> {
        if (forceRefresh) {
            manualRefreshCutoffMs = nowMs
        }
        for (state in devices.values) {
            state.activeConnections = 0
        }

        for (conn in connections) {
            if (!LanSharingClientTracker.isSharedProxyInbound(conn.inbound, conn.inboundType)) continue
            val ip = LanSharingClientTracker.normalizeIp(conn.sourceIp)
            if (LanSharingClientTracker.isLocalAddress(ip, localIps, detectedWifiIp, detectedHotspotIp)) continue
            if (!conn.active) {
                if (forceRefresh) continue
                if (conn.timestampMs > 0L && (nowMs - conn.timestampMs) > idleTimeoutMs) continue
                if (manualRefreshCutoffMs > 0L && (conn.timestampMs <= 0L || conn.timestampMs <= manualRefreshCutoffMs)) {
                    continue
                }
            }

            val state = devices.getOrPut(ip) { DeviceState(ip = ip) }
            state.isHotspot = LanSharingClientTracker.isHotspotClientIp(ip, hotspotActive, detectedHotspotIp, detectedWifiIp)

            if (conn.active) {
                state.activeConnections += 1
                state.lastSeenTimeMs = maxOf(state.lastSeenTimeMs, nowMs)
            } else {
                val seenAt = if (conn.timestampMs > 0L) minOf(conn.timestampMs, nowMs) else nowMs
                state.lastSeenTimeMs = maxOf(state.lastSeenTimeMs, seenAt)
            }

            if (conn.id.isNotBlank()) {
                val prev = state.connTraffic[conn.id]
                val nextUp = if (prev != null) maxOf(prev.first, conn.upload) else conn.upload
                val nextDown = if (prev != null) maxOf(prev.second, conn.download) else conn.download
                state.connTraffic[conn.id] = nextUp to nextDown
                while (state.connTraffic.size > maxTrackedConnectionsPerDevice) {
                    val it = state.connTraffic.entries.iterator()
                    if (!it.hasNext()) break
                    val eldest = it.next()
                    state.archivedUpload += eldest.value.first
                    state.archivedDownload += eldest.value.second
                    it.remove()
                }
            } else {
                state.archivedUpload = maxOf(state.archivedUpload, conn.upload)
                state.archivedDownload = maxOf(state.archivedDownload, conn.download)
            }

            if (conn.host.isNotBlank()) {
                val hostTs = if (conn.active) nowMs else conn.timestampMs
                if (state.lastHost.isBlank() || hostTs >= state.lastHostTimeMs) {
                    state.lastHost = conn.host
                    state.lastHostTimeMs = hostTs
                }
            }
        }

        if (hotspotActive && !forceRefresh) {
            for (rawIp in arpClients) {
                val ip = LanSharingClientTracker.normalizeIp(rawIp)
                if (LanSharingClientTracker.isLocalAddress(ip, localIps, detectedWifiIp, detectedHotspotIp)) continue
                if (!LanSharingClientTracker.isHotspotClientIp(ip, true, detectedHotspotIp, detectedWifiIp)) continue
                if (!devices.containsKey(ip)) {
                    devices[ip] = DeviceState(
                        ip = ip,
                        lastSeenTimeMs = nowMs,
                        isHotspot = true,
                    )
                }
            }
        }

        for (state in devices.values) {
            state.isHotspot = LanSharingClientTracker.isHotspotClientIp(state.ip, hotspotActive, detectedHotspotIp, detectedWifiIp)
            val totalUp = state.totalUpload()
            val totalDown = state.totalDownload()
            if (state.prevSampleTimeMs > 0L && nowMs > state.prevSampleTimeMs) {
                val dtMs = nowMs - state.prevSampleTimeMs
                val deltaUp = (totalUp - state.prevSampleUpload).coerceAtLeast(0L)
                val deltaDown = (totalDown - state.prevSampleDownload).coerceAtLeast(0L)
                state.uploadSpeedBps = (deltaUp * 1000L) / dtMs
                state.downloadSpeedBps = (deltaDown * 1000L) / dtMs
            } else {
                state.uploadSpeedBps = 0L
                state.downloadSpeedBps = 0L
            }
            state.prevSampleUpload = totalUp
            state.prevSampleDownload = totalDown
            state.prevSampleTimeMs = nowMs
        }

        val iterator = devices.entries.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next().value
            if (state.activeConnections == 0 && (forceRefresh || (nowMs - state.lastSeenTimeMs > idleTimeoutMs))) {
                iterator.remove()
            }
        }

        return devices.values
            .sortedWith(
                compareByDescending<DeviceState> { it.activeConnections > 0 }
                    .thenByDescending { it.lastSeenTimeMs }
                    .thenBy { it.ip }
            )
            .map { state ->
                LanClientSnapshot(
                    ip = state.ip,
                    activeConnections = state.activeConnections,
                    uploadBytes = state.totalUpload(),
                    downloadBytes = state.totalDownload(),
                    uploadSpeedBps = state.uploadSpeedBps,
                    downloadSpeedBps = state.downloadSpeedBps,
                    lastHost = state.lastHost,
                    lastSeenTime = state.lastSeenTimeMs,
                    isHotspot = state.isHotspot,
                )
            }
    }
}
