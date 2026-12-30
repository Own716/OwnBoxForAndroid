package io.nekohasekai.sagernet.utils

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

data class LocalPingReplyModel(
    val seq: Int,
    val status: String,
    val rtt: Double,
    val ttl: Int,
    val bytes: Int,
)

data class LocalPingStateModel(
    val session: Int,
    val phase: String,
    val target: String,
    val address: String,
    val protocol: String,
    val port: Int,
    val size: Int,
    val count: Int,
    val interval: Int,
    val sent: Int,
    val elapsed: Double,
    val reply: LocalPingReplyModel?,
    val replies: List<LocalPingReplyModel>,
    val error: String,
)

data class LocalPingStatsModel(
    val sent: Int,
    val received: Int,
    val lost: Int,
    val lossPercent: Double,
    val minRtt: Double?,
    val avgRtt: Double?,
    val maxRtt: Double?,
    val jitter: Double?,
)

data class TracerouteHopModel(
    val ttl: Int,
    val addrs: List<String>,
    val sent: Int,
    val received: Int,
    val last: Double,
    val best: Double,
    val worst: Double,
    val avg: Double,
    val stdev: Double,
    val unreachable: Boolean,
) {
    val lossPercent: Double
        get() = if (sent <= 0) 0.0 else ((sent - received).coerceAtLeast(0) * 100.0) / sent
}

data class TracerouteStateModel(
    val session: Int,
    val phase: String,
    val target: String,
    val address: String,
    val maxHops: Int,
    val count: Int,
    val interval: Int,
    val round: Int,
    val reached: Int,
    val elapsed: Double,
    val hops: List<TracerouteHopModel>,
    val error: String,
)

data class DnsQueryRecordModel(
    val name: String,
    val type: String,
    val ttl: Long,
    val data: String,
)

data class DnsQueryResultModel(
    val domain: String,
    val type: String,
    val mode: String,
    val server: String,
    val direct: Boolean,
    val rcode: String,
    val answers: List<DnsQueryRecordModel>,
    val elapsed: Double,
    val route: String,
    val outbound: String,
    val error: String,
)

data class NatTestStateModel(
    val phase: String,
    val progress: Double,
    val server: String,
    val address: String,
    val direct: Boolean,
    val outbound: String,
    val natType: String,
    val mapping: String,
    val filtering: String,
    val isPublic: Boolean,
    val rfc5780: Boolean,
    val externalIp: String,
    val externalPort: Int,
    val localIp: String,
    val localPort: Int,
    val portPreserved: Int,
    val otherAddress: String,
    val software: String,
    val latency: Double,
    val jitter: Double,
    val packetLoss: Double,
    val error: String,
)

data class SpeedTestStateModel(
    val phase: String,
    val progress: Double,
    val provider: String,
    val direct: Boolean,
    val outbound: String,
    val exitIp: String,
    val serverHost: String,
    val serverCity: String,
    val serverCountry: String,
    val serverSponsor: String,
    val speed: Double,
    val latency: Double,
    val jitter: Double,
    val download: Double,
    val upload: Double,
    val downloadLatency: Double,
    val uploadLatency: Double,
    val bytes: Long,
    val samples: List<Double>,
    val error: String,
    val protocol: String = "h1",
    val fallback: Boolean = false,
    val rpm: Int = 0,
    val streams: Int = 8,
    val duration: Int = 10,
    val serverColo: String = "",
    val downloadSamples: List<Double> = emptyList(),
    val uploadSamples: List<Double> = emptyList(),
    val serial: Long = 0L,
    val serverDistanceKm: Double? = null,
    val requestId: String = "",
    val downloadPeak: Double = 0.0,
    val uploadPeak: Double = 0.0,
)

data class SpeedTestServerModel(
    val host: String,
    val name: String,
    val cc: String,
    val sponsor: String,
    val latency: Double,
    val distanceKm: Double? = null,
    val ready: Boolean? = null,
)

data class SpeedTestHistoryItem(
    val timestamp: Long,
    val provider: String,
    val direct: Boolean,
    val outbound: String,
    val serverLabel: String,
    val exitIp: String,
    val protocol: String,
    val download: Double,
    val upload: Double,
    val latency: Double,
    val jitter: Double,
    val bytes: Long,
)

data class IperfIntervalModel(
    val sec: Int,
    val speed: Double,
    val bytes: Long,
)

data class IperfStateModel(
    val role: String,
    val phase: String,
    val peer: String,
    val protocol: String,
    val direction: String,
    val parallel: Int,
    val duration: Double,
    val elapsed: Double,
    val speed: Double,
    val avgSpeed: Double,
    val bytes: Long,
    val jitterMs: Double,
    val lostPackets: Long,
    val packets: Long,
    val samples: List<Double>,
    val intervals: List<IperfIntervalModel>,
    val error: String,
    val uploadSpeed: Double = 0.0,
    val downloadSpeed: Double = 0.0,
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
)

data class IperfServerInfoModel(
    val port: Int,
    val running: Boolean,
    val udp: Boolean,
    val error: String,
)

data class AgeKeyPairModel(
    val publicKey: String,
    val secretKey: String,
    val error: String,
    val keyType: String = "x25519",
)

data class AgeCryptResultModel(
    val data: String,
    val error: String,
)

data class AgeFileCryptResultModel(
    val bytes: Long,
    val error: String,
)

object ToolboxModels {

    private fun parsePingReply(obj: JSONObject?): LocalPingReplyModel? {
        obj ?: return null
        return LocalPingReplyModel(
            seq = obj.optInt("seq", 0),
            status = obj.optString("status", ""),
            rtt = obj.optDouble("rtt", 0.0),
            ttl = obj.optInt("ttl", 0),
            bytes = obj.optInt("bytes", 0),
        )
    }

    fun parseLocalPingState(jsonStr: String): LocalPingStateModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            val repliesArr = obj.optJSONArray("replies") ?: JSONArray()
            val replies = ArrayList<LocalPingReplyModel>(repliesArr.length())
            for (i in 0 until repliesArr.length()) {
                parsePingReply(repliesArr.optJSONObject(i))?.let { replies.add(it) }
            }
            LocalPingStateModel(
                session = obj.optInt("session", 0),
                phase = obj.optString("phase", ""),
                target = obj.optString("target", ""),
                address = obj.optString("address", ""),
                protocol = obj.optString("protocol", "icmp"),
                port = obj.optInt("port", 0),
                size = obj.optInt("size", 0),
                count = obj.optInt("count", 0),
                interval = obj.optInt("interval", 1000),
                sent = obj.optInt("sent", 0),
                elapsed = obj.optDouble("elapsed", 0.0),
                reply = parsePingReply(obj.optJSONObject("reply")),
                replies = replies,
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun computeLocalPingStats(replies: List<LocalPingReplyModel>): LocalPingStatsModel {
        val sent = replies.size
        val okReplies = replies.filter { it.status == "ok" || it.status == "closed" }
        val rtts = okReplies.map { it.rtt }
        val received = replies.count { it.status == "ok" }
        val lost = (sent - received).coerceAtLeast(0)
        val lossPercent = if (sent > 0) lost * 100.0 / sent else 0.0
        val minRtt = rtts.minOrNull()
        val maxRtt = rtts.maxOrNull()
        val avgRtt = if (rtts.isNotEmpty()) rtts.sum() / rtts.size else null
        val jitter = if (rtts.size > 1) {
            var diffSum = 0.0
            for (i in 1 until rtts.size) {
                diffSum += abs(rtts[i] - rtts[i - 1])
            }
            diffSum / (rtts.size - 1)
        } else {
            null
        }
        return LocalPingStatsModel(
            sent = sent,
            received = received,
            lost = lost,
            lossPercent = lossPercent,
            minRtt = minRtt,
            avgRtt = avgRtt,
            maxRtt = maxRtt,
            jitter = jitter,
        )
    }

    fun parseTracerouteState(jsonStr: String): TracerouteStateModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            val hopsArr = obj.optJSONArray("hops") ?: JSONArray()
            val hops = ArrayList<TracerouteHopModel>(hopsArr.length())
            for (i in 0 until hopsArr.length()) {
                val h = hopsArr.optJSONObject(i) ?: continue
                val addrsArr = h.optJSONArray("addrs") ?: JSONArray()
                val addrs = ArrayList<String>(addrsArr.length())
                for (j in 0 until addrsArr.length()) {
                    val addr = addrsArr.optString(j, "")
                    if (addr.isNotBlank()) addrs.add(addr)
                }
                hops.add(
                    TracerouteHopModel(
                        ttl = h.optInt("ttl", i + 1),
                        addrs = addrs,
                        sent = h.optInt("sent", 0),
                        received = h.optInt("received", 0),
                        last = h.optDouble("last", 0.0),
                        best = h.optDouble("best", 0.0),
                        worst = h.optDouble("worst", 0.0),
                        avg = h.optDouble("avg", 0.0),
                        stdev = h.optDouble("stdev", 0.0),
                        unreachable = h.optBoolean("unreachable", false),
                    ),
                )
            }
            TracerouteStateModel(
                session = obj.optInt("session", 0),
                phase = obj.optString("phase", ""),
                target = obj.optString("target", ""),
                address = obj.optString("address", ""),
                maxHops = obj.optInt("max-hops", 30),
                count = obj.optInt("count", 5),
                interval = obj.optInt("interval", 1000),
                round = obj.optInt("round", 0),
                reached = obj.optInt("reached", 0),
                elapsed = obj.optDouble("elapsed", 0.0),
                hops = hops,
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun parseDnsQueryResult(jsonStr: String): DnsQueryResultModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            val ansArr = obj.optJSONArray("answers") ?: JSONArray()
            val answers = ArrayList<DnsQueryRecordModel>(ansArr.length())
            for (i in 0 until ansArr.length()) {
                val a = ansArr.optJSONObject(i) ?: continue
                answers.add(
                    DnsQueryRecordModel(
                        name = a.optString("name", ""),
                        type = a.optString("type", ""),
                        ttl = a.optLong("ttl", 0L),
                        data = a.optString("data", ""),
                    ),
                )
            }
            DnsQueryResultModel(
                domain = obj.optString("domain", ""),
                type = obj.optString("type", "A"),
                mode = obj.optString("mode", "follow"),
                server = obj.optString("server", ""),
                direct = obj.optBoolean("direct", true),
                rcode = obj.optString("rcode", ""),
                answers = answers,
                elapsed = obj.optDouble("elapsed", 0.0),
                route = obj.optString("route", ""),
                outbound = obj.optString("outbound", ""),
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun parseNatTestState(jsonStr: String): NatTestStateModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            NatTestStateModel(
                phase = obj.optString("phase", ""),
                progress = obj.optDouble("progress", 0.0),
                server = obj.optString("server", ""),
                address = obj.optString("address", ""),
                direct = obj.optBoolean("direct", true),
                outbound = obj.optString("outbound", ""),
                natType = obj.optString("nat-type", "unknown"),
                mapping = obj.optString("mapping", ""),
                filtering = obj.optString("filtering", ""),
                isPublic = obj.optBoolean("public", false),
                rfc5780 = obj.optBoolean("rfc5780", false),
                externalIp = obj.optString("external-ip", ""),
                externalPort = obj.optInt("external-port", 0),
                localIp = obj.optString("local-ip", ""),
                localPort = obj.optInt("local-port", 0),
                portPreserved = obj.optInt("port-preserved", -1),
                otherAddress = obj.optString("other-address", ""),
                software = obj.optString("software", ""),
                latency = obj.optDouble("latency", -1.0),
                jitter = obj.optDouble("jitter", 0.0),
                packetLoss = obj.optDouble("packet-loss", -1.0),
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun natTypeLabel(code: String): String = when (code) {
        "open" -> "开放网络 (Open Internet)"
        "full-cone" -> "完全锥型 NAT (Full Cone / NAT 1)"
        "restricted" -> "受限锥型 NAT (Restricted Cone / NAT 2)"
        "port-restricted" -> "端口受限锥型 NAT (Port Restricted / NAT 3)"
        "symmetric" -> "对称型 NAT (Symmetric / NAT 4)"
        "cone" -> "锥型 NAT (Cone NAT)"
        "blocked" -> "UDP 被阻断 (Blocked)"
        else -> "未知 (Unknown)"
    }

    fun natTypeDescription(code: String): String = when (code) {
        "open" -> "公网直连无 NAT 转换，所有入站与 P2P 连接均可直通。"
        "full-cone" -> "所有外部主机均可向同一映射端口回包，P2P 与联机体验最佳。"
        "restricted" -> "仅曾通信过的外部 IP 可回包，大多数 P2P 打洞可正常工作。"
        "port-restricted" -> "仅曾通信过的外部 IP 与端口可回包，常规家庭宽带常见类型，多数直连正常。"
        "symmetric" -> "每次访问不同目标均分配新端口，P2P 直连打洞通常需要中继转发。"
        "cone" -> "映射与目标无关（锥型 NAT），但服务器不支持完整 RFC 5780 过滤行为探测。"
        "blocked" -> "未收到 STUN 服务器 UDP 响应，请检查 UDP 通道、节点 UDP 转发或更换服务器。"
        else -> "暂无法确定 NAT 类型。"
    }

    fun natBehaviorLabel(code: String): String = when (code) {
        "independent" -> "端点无关 (Endpoint-Independent)"
        "address" -> "地址相关 (Address-Dependent)"
        "address-port" -> "地址和端口相关 (Address & Port-Dependent)"
        "dependent" -> "端点相关 (Endpoint-Dependent)"
        else -> "未测出"
    }

    fun formatLocalPingReport(state: LocalPingStateModel?, replies: List<LocalPingReplyModel>): String {
        val stats = computeLocalPingStats(replies)
        val sb = StringBuilder()
        if (state != null) {
            val proto = state.protocol.uppercase()
            val portPart = if (state.port > 0) ":${state.port}" else ""
            val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
            sb.appendLine("本地 Ping: ${state.target}$addrPart [$proto$portPart]")
        }
        sb.appendLine(
            "已发送 ${stats.sent} · 成功 ${stats.received} · 丢包 ${stats.lost} (${"%.1f".format(stats.lossPercent)}%)",
        )
        if (stats.minRtt != null && stats.avgRtt != null && stats.maxRtt != null) {
            val jitterStr = stats.jitter?.let { " · 抖动 ${"%.2f".format(it)} ms" } ?: ""
            sb.appendLine(
                "延迟: 最小 ${"%.2f".format(stats.minRtt)} ms · 平均 ${"%.2f".format(stats.avgRtt)} ms · 最大 ${"%.2f".format(stats.maxRtt)} ms$jitterStr",
            )
        }
        sb.appendLine()
        for (r in replies) {
            val line = when (r.status) {
                "ok" -> {
                    val ttlStr = if (r.ttl > 0) " TTL=${r.ttl}" else ""
                    val bytesStr = if (r.bytes > 0) " ${r.bytes}B" else ""
                    "#${r.seq}  ${"%.2f".format(r.rtt)} ms$ttlStr$bytesStr"
                }
                "closed" -> "#${r.seq}  端口关闭 (${"%.2f".format(r.rtt)} ms)"
                "timeout" -> "#${r.seq}  请求超时"
                "unreachable" -> "#${r.seq}  目标不可达"
                else -> "#${r.seq}  错误"
            }
            sb.appendLine(line)
        }
        return sb.toString().trim()
    }

    fun formatTracerouteReport(state: TracerouteStateModel): String {
        val sb = StringBuilder()
        val addrPart = if (state.address.isNotBlank()) " (${state.address})" else ""
        sb.appendLine("路由追踪: ${state.target}$addrPart · 轮次 ${state.round}/${state.count}")
        sb.appendLine()
        for (hop in state.hops) {
            val addrText = if (hop.addrs.isEmpty()) "*" else hop.addrs.joinToString(", ")
            val rttText = if (hop.received > 0) {
                "avg ${"%.1f".format(hop.avg)} ms (min ${"%.1f".format(hop.best)} / max ${"%.1f".format(hop.worst)})"
            } else {
                "超时"
            }
            val lossText = "${"%.0f".format(hop.lossPercent)}% 丢包"
            sb.appendLine(String.format("%2d  %-24s  %s  %s", hop.ttl, addrText, lossText, rttText))
        }
        return sb.toString().trim()
    }

    fun formatDnsQueryReport(res: DnsQueryResultModel): String {
        val sb = StringBuilder()
        sb.appendLine("域名: ${res.domain} (${res.type})")
        sb.appendLine("模式: ${res.mode} · 服务器: ${res.server.ifBlank { "-" }} · 出站: ${if (res.direct) "直连" else res.outbound.ifBlank { "代理" }}")
        if (res.error.isNotBlank()) {
            sb.appendLine("错误: ${res.error}")
            return sb.toString().trim()
        }
        sb.appendLine("状态: ${res.rcode} · 耗时: ${"%.1f".format(res.elapsed)} ms")
        if (res.route.isNotBlank()) {
            sb.appendLine("解析路径: ${res.route}")
        }
        sb.appendLine()
        if (res.answers.isEmpty()) {
            sb.appendLine("(无应答记录)")
        } else {
            for (ans in res.answers) {
                sb.appendLine("${ans.name}  [${ans.type}]  TTL=${ans.ttl}s  ->  ${ans.data}")
            }
        }
        return sb.toString().trim()
    }

    fun formatNatTestReport(state: NatTestStateModel): String {
        val sb = StringBuilder()
        sb.appendLine("NAT 类型: ${natTypeLabel(state.natType)}")
        sb.appendLine("映射行为: ${natBehaviorLabel(state.mapping)}")
        sb.appendLine("过滤行为: ${natBehaviorLabel(state.filtering)}")
        val ext = if (state.externalIp.isNotBlank()) "${state.externalIp}:${state.externalPort}" else "-"
        val loc = if (state.localIp.isNotBlank()) "${state.localIp}:${state.localPort}" else "-"
        sb.appendLine("公网映射: $ext")
        sb.appendLine("本地地址: $loc")
        val preserved = when (state.portPreserved) {
            1 -> "是"
            0 -> "否"
            else -> "未知"
        }
        sb.appendLine("端口保留: $preserved · RFC 5780: ${if (state.rfc5780) "支持" else "不支持"}")
        sb.appendLine("连接方式: ${if (state.direct) "直连 (绕过代理)" else "跟随当前连接 (${state.outbound.ifBlank { "PROXY" }})"}")
        if (state.latency >= 0) {
            val lossStr = if (state.packetLoss >= 0) "${"%.1f".format(state.packetLoss * 100)}%" else "-"
            sb.appendLine("UDP 质量: 延迟 ${"%.1f".format(state.latency)} ms · 抖动 ${"%.1f".format(state.jitter)} ms · 丢包 $lossStr")
        }
        sb.appendLine("STUN 服务器: ${state.server} (${state.address.ifBlank { "-" }})")
        if (state.software.isNotBlank()) {
            sb.appendLine("服务端标识: ${state.software}")
        }
        return sb.toString().trim()
    }

    fun countryCodeToFlag(cc: String): String {
        val code = cc.trim().uppercase()
        if (code.length != 2 || code[0] !in 'A'..'Z' || code[1] !in 'A'..'Z') return ""
        val first = Character.toChars(0x1F1E6 + (code[0].code - 'A'.code))
        val second = Character.toChars(0x1F1E6 + (code[1].code - 'A'.code))
        return String(first) + String(second)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "${"%.1f".format(kb)} KB"
        val mb = kb / 1024.0
        if (mb < 1024.0) return "${"%.1f".format(mb)} MB"
        return "${"%.2f".format(mb / 1024.0)} GB"
    }

    fun parseSpeedTestState(jsonStr: String): SpeedTestStateModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            if (obj.length() == 0) return null
            val srv = obj.optJSONObject("server")
            val samplesArr = obj.optJSONArray("samples") ?: JSONArray()
            val samples = ArrayList<Double>(samplesArr.length())
            for (i in 0 until samplesArr.length()) {
                samples.add(samplesArr.optDouble(i, 0.0))
            }
            val dlSamplesArr = obj.optJSONArray("download-samples") ?: JSONArray()
            val dlSamples = ArrayList<Double>(dlSamplesArr.length())
            for (i in 0 until dlSamplesArr.length()) {
                dlSamples.add(dlSamplesArr.optDouble(i, 0.0))
            }
            val ulSamplesArr = obj.optJSONArray("upload-samples") ?: JSONArray()
            val ulSamples = ArrayList<Double>(ulSamplesArr.length())
            for (i in 0 until ulSamplesArr.length()) {
                ulSamples.add(ulSamplesArr.optDouble(i, 0.0))
            }
            SpeedTestStateModel(
                phase = obj.optString("phase", ""),
                progress = obj.optDouble("progress", 0.0),
                provider = obj.optString("provider", "cloudflare"),
                direct = obj.optBoolean("direct", true),
                outbound = obj.optString("outbound", ""),
                exitIp = obj.optString("exit-ip", ""),
                serverHost = srv?.optString("host", "") ?: "",
                serverCity = srv?.optString("city", "") ?: "",
                serverCountry = srv?.optString("country", "") ?: "",
                serverSponsor = srv?.optString("sponsor", "") ?: "",
                speed = obj.optDouble("speed", 0.0),
                latency = obj.optDouble("latency", -1.0),
                jitter = obj.optDouble("jitter", -1.0),
                download = obj.optDouble("download", 0.0),
                upload = obj.optDouble("upload", 0.0),
                downloadLatency = obj.optDouble("download-latency", -1.0),
                uploadLatency = obj.optDouble("upload-latency", -1.0),
                downloadPeak = obj.optDouble("download-peak", 0.0),
                uploadPeak = obj.optDouble("upload-peak", 0.0),
                bytes = obj.optLong("bytes", 0L),
                samples = samples,
                error = obj.optString("error", ""),
                protocol = obj.optString("protocol", "h1"),
                fallback = obj.optBoolean("fallback", false),
                rpm = obj.optInt("rpm", 0),
                streams = obj.optInt("streams", 8),
                duration = obj.optInt("duration", 10),
                serverColo = srv?.optString("colo", "") ?: "",
                downloadSamples = dlSamples,
                uploadSamples = ulSamples,
                serial = obj.optLong("serial", 0L),
                requestId = obj.optString("request-id"),
                serverDistanceKm = srv?.optDouble("distance", Double.NaN)?.takeIf { it.isFinite() && it >= 0 },
            )
        }.getOrNull()
    }

    fun parseSpeedTestServers(jsonStr: String): List<SpeedTestServerModel> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            val list = ArrayList<SpeedTestServerModel>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val host = o.optString("host", "").trim()
                if (host.isEmpty()) continue
                list.add(
                    SpeedTestServerModel(
                        host = host,
                        name = o.optString("name", ""),
                        cc = o.optString("cc", ""),
                        sponsor = o.optString("sponsor", ""),
                        latency = o.optDouble("latency", 0.0),
                        distanceKm = o.optDouble("distance", Double.NaN).takeIf { it.isFinite() && it >= 0.0 },
                        ready = if (o.has("ready")) o.optBoolean("ready") else null,
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    fun parseSpeedTestHistory(rawJson: String): List<SpeedTestHistoryItem> {
        if (rawJson.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(rawJson)
            val list = ArrayList<SpeedTestHistoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(
                    SpeedTestHistoryItem(
                        timestamp = o.optLong("ts", 0L),
                        provider = o.optString("provider", ""),
                        direct = o.optBoolean("direct", true),
                        outbound = o.optString("outbound", ""),
                        serverLabel = o.optString("server", ""),
                        exitIp = o.optString("exitIp", ""),
                        protocol = o.optString("protocol", "h2"),
                        download = o.optDouble("download", 0.0),
                        upload = o.optDouble("upload", 0.0),
                        latency = o.optDouble("latency", -1.0),
                        jitter = o.optDouble("jitter", 0.0),
                        bytes = o.optLong("bytes", 0L),
                    ),
                )
            }
            list
        }.getOrDefault(emptyList())
    }

    fun serializeSpeedTestHistory(items: List<SpeedTestHistoryItem>): String {
        val arr = JSONArray()
        items.take(30).forEach { it ->
            arr.put(
                JSONObject().apply {
                    put("ts", it.timestamp)
                    put("provider", it.provider)
                    put("direct", it.direct)
                    put("outbound", it.outbound)
                    put("server", it.serverLabel)
                    put("exitIp", it.exitIp)
                    put("protocol", it.protocol)
                    put("download", it.download)
                    put("upload", it.upload)
                    put("latency", it.latency)
                    put("jitter", it.jitter)
                    put("bytes", it.bytes)
                },
            )
        }
        return arr.toString()
    }

    fun formatDnsCompareReport(results: List<DnsQueryResultModel>): String {
        if (results.isEmpty()) return ""
        val sb = StringBuilder()
        sb.appendLine("DNS 对比解析: ${results.first().domain} (${results.first().type})")
        results.forEach { r ->
            sb.appendLine()
            sb.appendLine("── [${r.mode}] ${r.server.ifBlank { "-" }} (${"%.1f".format(r.elapsed)} ms · ${r.rcode.ifBlank { r.error }})")
            if (r.error.isNotBlank()) {
                sb.appendLine("  错误: ${r.error}")
            } else if (r.answers.isEmpty()) {
                sb.appendLine("  (无应答记录)")
            } else {
                r.answers.forEach { ans ->
                    sb.appendLine("  ${ans.type}  TTL=${ans.ttl}s  ->  ${ans.data}")
                }
            }
        }
        return sb.toString().trim()
    }

    fun parseIperfScanTarget(raw: String): Pair<String, Int?>? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text.startsWith("iperf3://", ignoreCase = true) || text.startsWith("iperf://", ignoreCase = true)) {
            val rest = text.substringAfter("://").substringBefore('/')
            return splitHostAndPort(rest)
        }
        if (text.contains("iperf3") && text.contains("-c")) {
            val tokens = text.split(Regex("\\s+"))
            var host: String? = null
            var port: Int? = null
            var i = 0
            while (i < tokens.size) {
                when (tokens[i]) {
                    "-c" -> if (i + 1 < tokens.size) { host = tokens[i + 1]; i++ }
                    "-p" -> if (i + 1 < tokens.size) { port = tokens[i + 1].toIntOrNull()?.takeIf { it in 1..65535 }; i++ }
                }
                i++
            }
            if (!host.isNullOrBlank()) return host to port
        }
        return splitHostAndPort(text)
    }

    private fun splitHostAndPort(raw: String): Pair<String, Int?>? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("[") && t.contains("]")) {
            val end = t.indexOf(']')
            val h = t.substring(1, end).trim()
            val after = t.substring(end + 1)
            val p = if (after.startsWith(":")) after.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } else null
            return if (h.isNotEmpty()) h to p else null
        }
        val colonIdx = t.lastIndexOf(':')
        if (colonIdx > 0 && t.indexOf(':') == colonIdx) {
            val h = t.substring(0, colonIdx).trim()
            val p = t.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65535 }
            if (h.isNotEmpty()) return h to p
        }
        return t to null
    }

    fun formatSpeedTestReport(state: SpeedTestStateModel): String {
        val sb = StringBuilder()
        sb.appendLine("网速测试 (${state.provider.uppercase()})")
        sb.appendLine("路径: ${if (state.direct) "直连 (绕过代理)" else "代理 (${state.outbound.ifBlank { "PROXY" }})"}")
        if (state.serverSponsor.isNotBlank() || state.serverCity.isNotBlank() || state.serverHost.isNotBlank()) {
            val srvDesc = listOf(state.serverSponsor, state.serverCity, state.serverCountry, state.serverHost)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            sb.appendLine("测试节点: $srvDesc")
        }
        if (state.exitIp.isNotBlank()) sb.appendLine("出口 IP: ${state.exitIp}")
        sb.appendLine("下载速度: ${"%.2f".format(state.download)} Mbps")
        val upload = if (state.upload > 0) "${"%.2f".format(state.upload)} Mbps" else "—"
        sb.appendLine("上传速度: $upload")
        if (state.downloadPeak > 0) sb.appendLine("下载峰值 (1 s): ${"%.2f".format(state.downloadPeak)} Mbps")
        if (state.uploadPeak > 0) sb.appendLine("上传峰值 (1 s): ${"%.2f".format(state.uploadPeak)} Mbps")
        if (state.latency >= 0) {
            sb.append("空载延迟: ${"%.1f".format(state.latency)} ms")
            if (state.jitter >= 0) sb.append(" · 抖动: ${"%.1f".format(state.jitter)} ms")
            sb.appendLine()
        }
        if (state.downloadLatency >= 0 || state.uploadLatency >= 0) {
            val dl = if (state.downloadLatency >= 0) "${"%.1f".format(state.downloadLatency)} ms" else "-"
            val ul = if (state.uploadLatency >= 0) "${"%.1f".format(state.uploadLatency)} ms" else "-"
            sb.appendLine("负载延迟: 下载 $dl / 上传 $ul")
        }
        sb.appendLine("消耗流量: ${formatBytes(state.bytes)}")
        return sb.toString().trim()
    }

    fun parseIperfState(jsonStr: String): IperfStateModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            if (obj.length() == 0) return null
            val samplesArr = obj.optJSONArray("samples") ?: JSONArray()
            val samples = ArrayList<Double>(samplesArr.length())
            for (i in 0 until samplesArr.length()) {
                samples.add(samplesArr.optDouble(i, 0.0))
            }
            val ivArr = obj.optJSONArray("intervals") ?: JSONArray()
            val intervals = ArrayList<IperfIntervalModel>(ivArr.length())
            for (i in 0 until ivArr.length()) {
                val it = ivArr.optJSONObject(i) ?: continue
                intervals.add(
                    IperfIntervalModel(
                        sec = it.optInt("sec", i + 1),
                        speed = it.optDouble("speed", 0.0),
                        bytes = it.optLong("bytes", 0L),
                    ),
                )
            }
            IperfStateModel(
                role = obj.optString("role", "client"),
                phase = obj.optString("phase", ""),
                peer = obj.optString("peer", ""),
                protocol = obj.optString("protocol", "tcp"),
                direction = obj.optString("direction", "upload"),
                parallel = obj.optInt("parallel", 1),
                duration = obj.optDouble("duration", 10.0),
                elapsed = obj.optDouble("elapsed", 0.0),
                speed = obj.optDouble("speed", 0.0),
                avgSpeed = obj.optDouble("avgSpeed", 0.0),
                bytes = obj.optLong("bytes", 0L),
                jitterMs = obj.optDouble("jitter", 0.0),
                lostPackets = obj.optLong("lost-packets", 0L),
                packets = obj.optLong("packets", 0L),
                samples = samples,
                intervals = intervals,
                error = obj.optString("error", ""),
                uploadSpeed = obj.optDouble("uploadSpeed", 0.0),
                downloadSpeed = obj.optDouble("downloadSpeed", 0.0),
                uploadBytes = obj.optLong("uploadBytes", 0L),
                downloadBytes = obj.optLong("downloadBytes", 0L),
            )
        }.getOrNull()
    }

    fun parseIperfServerInfo(jsonStr: String): IperfServerInfoModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            IperfServerInfoModel(
                port = obj.optInt("port", 5201),
                running = obj.optBoolean("running", false),
                udp = obj.optBoolean("udp", false),
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun formatIperfReport(state: IperfStateModel): String {
        val sb = StringBuilder()
        sb.appendLine("iPerf3 带宽测试 (${state.role.uppercase()} · ${state.protocol.uppercase()} · ${state.direction})")
        sb.appendLine("对端地址: ${state.peer} · 并发流: ${state.parallel}")
        sb.appendLine("平均带宽: ${"%.2f".format(state.avgSpeed)} Mbps · 传输总量: ${formatBytes(state.bytes)}")
        if (state.protocol == "udp" && state.packets > 0) {
            val lossPct = state.lostPackets * 100.0 / state.packets
            sb.appendLine("UDP 抖动: ${"%.2f".format(state.jitterMs)} ms · 丢包: ${state.lostPackets}/${state.packets} (${"%.1f".format(lossPct)}%)")
        }
        return sb.toString().trim()
    }

    fun parseAgeKeyPair(jsonStr: String): AgeKeyPairModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            AgeKeyPairModel(
                publicKey = obj.optString("public", ""),
                secretKey = obj.optString("secret", ""),
                error = obj.optString("error", ""),
                keyType = obj.optString("keyType", "x25519"),
            )
        }.getOrNull()
    }

    fun parseAgeCryptResult(jsonStr: String): AgeCryptResultModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            AgeCryptResultModel(
                data = obj.optString("data", ""),
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    fun parseAgeFileCryptResult(jsonStr: String): AgeFileCryptResultModel? {
        if (jsonStr.isBlank()) return null
        return runCatching {
            val obj = JSONObject(jsonStr)
            AgeFileCryptResultModel(
                bytes = obj.optLong("bytes", 0L),
                error = obj.optString("error", ""),
            )
        }.getOrNull()
    }

    enum class IpAddressClass {
        PUBLIC,
        PRIVATE,
        LOOPBACK,
        LINK_LOCAL,
        CGNAT,
        BENCHMARK,
        RESERVED,
    }

    fun normalizeIpLookupTarget(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        val scheme = text.indexOf("://")
        if (scheme >= 0) {
            text = text.substring(scheme + 3)
        }
        val slash = text.indexOfAny(charArrayOf('/', '?', '#'))
        if (slash >= 0) {
            text = text.substring(0, slash)
        }
        if (text.startsWith("[") && text.contains("]")) {
            text = text.substring(1, text.indexOf(']'))
        } else if (text.count { it == ':' } == 1) {
            text = text.substring(0, text.indexOf(':'))
        }
        text = text.trim().trimEnd('.').lowercase()
        if (text.isEmpty() || text.length > 253) return null
        if (isValidIpLiteral(text)) return text
        val domainRegex = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")
        return if (domainRegex.matches(text)) text else null
    }

    fun isValidIpLiteral(text: String): Boolean {
        if (text.isBlank()) return false
        val ipv4 = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")
        if (ipv4.matches(text)) return true
        return text.contains(":") && !text.contains(" ") && text.all {
            it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
        }
    }

    fun classifyIpAddress(ip: String): IpAddressClass {
        val clean = ip.trim().lowercase().removePrefix("[").removeSuffix("]")
        if (clean == "::1" || clean == "127.0.0.1" || clean.startsWith("127.")) return IpAddressClass.LOOPBACK
        if (clean == "::" || clean == "0.0.0.0") return IpAddressClass.RESERVED
        if (clean.startsWith("fe80:") || clean.startsWith("169.254.")) return IpAddressClass.LINK_LOCAL
        if (clean.startsWith("fc") || clean.startsWith("fd") || clean.startsWith("10.") || clean.startsWith("192.168.")) {
            return IpAddressClass.PRIVATE
        }
        val parts = clean.split('.')
        if (parts.size == 4) {
            val b0 = parts[0].toIntOrNull() ?: return IpAddressClass.RESERVED
            val b1 = parts[1].toIntOrNull() ?: return IpAddressClass.RESERVED
            if (b0 == 172 && b1 in 16..31) return IpAddressClass.PRIVATE
            if (b0 == 100 && b1 in 64..127) return IpAddressClass.CGNAT
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return IpAddressClass.BENCHMARK
            if (b0 >= 224) return IpAddressClass.RESERVED
        }
        return IpAddressClass.PUBLIC
    }

    fun parsePendingToolboxTraffic(rawJson: String): PendingToolboxTrafficModel {
        if (rawJson.isBlank()) return PendingToolboxTrafficModel()
        return runCatching {
            val root = JSONObject(rawJson)
            val day = root.optString("day", "")
            val hosts = mutableListOf<PendingHostTrafficModel>()
            root.optJSONArray("hosts")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val host = o.optString("host", "").trim()
                    if (host.isEmpty()) continue
                    hosts.add(
                        PendingHostTrafficModel(
                            host = host,
                            proxyRx = o.optLong("proxyRx", 0L),
                            proxyTx = o.optLong("proxyTx", 0L),
                            directRx = o.optLong("directRx", 0L),
                            directTx = o.optLong("directTx", 0L),
                            hits = o.optLong("hits", 0L),
                        )
                    )
                }
            }
            val rules = mutableListOf<PendingRuleTrafficModel>()
            root.optJSONArray("rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val rule = o.optString("rule", "").trim()
                    if (rule.isEmpty()) continue
                    rules.add(
                        PendingRuleTrafficModel(
                            rule = rule,
                            proxyRx = o.optLong("proxyRx", 0L),
                            proxyTx = o.optLong("proxyTx", 0L),
                            directRx = o.optLong("directRx", 0L),
                            directTx = o.optLong("directTx", 0L),
                            hits = o.optLong("hits", 0L),
                        )
                    )
                }
            }
            val hours = mutableListOf<PendingHourTrafficModel>()
            root.optJSONArray("hourly")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val hr = o.optInt("hour", -1)
                    if (hr !in 0..23) continue
                    hours.add(
                        PendingHourTrafficModel(
                            hour = hr,
                            proxyRx = o.optLong("proxyRx", 0L),
                            proxyTx = o.optLong("proxyTx", 0L),
                            directRx = o.optLong("directRx", 0L),
                            directTx = o.optLong("directTx", 0L),
                        )
                    )
                }
            }
            PendingToolboxTrafficModel(day = day, hosts = hosts, rules = rules, hours = hours)
        }.getOrElse { PendingToolboxTrafficModel() }
    }

    fun parseRouteTraceResult(rawJson: String): RouteTraceResultModel? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val o = JSONObject(rawJson)
            val resolvedIps = mutableListOf<String>()
            o.optJSONArray("resolvedIps")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { resolvedIps.add(it) }
                }
            }
            val steps = mutableListOf<RouteTraceStepModel>()
            o.optJSONArray("steps")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    steps.add(
                        RouteTraceStepModel(
                            index = s.optInt("index", i),
                            type = s.optString("type", ""),
                            payload = s.optString("payload", ""),
                            action = s.optString("action", ""),
                            outbound = s.optString("outbound", ""),
                            matched = s.optBoolean("matched", false),
                            skipped = s.optString("skipped", ""),
                            durationUs = s.optLong("durationUs", 0L),
                        )
                    )
                }
            }
            val chains = mutableListOf<RouteTraceChainModel>()
            o.optJSONArray("chains")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    chains.add(
                        RouteTraceChainModel(
                            tag = c.optString("tag", ""),
                            type = c.optString("type", ""),
                        )
                    )
                }
            }
            val matchedObj = o.optJSONObject("matched")?.let { s ->
                RouteTraceStepModel(
                    index = s.optInt("index", -1),
                    type = s.optString("type", ""),
                    payload = s.optString("payload", ""),
                    action = s.optString("action", ""),
                    outbound = s.optString("outbound", ""),
                    matched = s.optBoolean("matched", false),
                    skipped = s.optString("skipped", ""),
                    durationUs = s.optLong("durationUs", 0L),
                )
            }
            RouteTraceResultModel(
                target = o.optString("target", ""),
                host = o.optString("host", ""),
                network = o.optString("network", "tcp"),
                port = o.optInt("port", 443),
                dstIp = o.optString("dstIp", ""),
                resolvedIps = resolvedIps,
                isFakeIp = o.optBoolean("isFakeIp", false),
                resolveTimeMs = o.optDouble("resolveTimeMs", 0.0),
                resolveError = o.optString("resolveError", ""),
                totalRules = o.optInt("totalRules", 0),
                checkedRules = o.optInt("checkedRules", 0),
                truncated = o.optBoolean("truncated", false),
                steps = steps,
                matched = matchedObj,
                finalFallback = o.optBoolean("finalFallback", false),
                finalOutbound = o.optString("finalOutbound", ""),
                chains = chains,
                matchTimeMs = o.optDouble("matchTimeMs", 0.0),
                error = o.optString("error", ""),
            )
        }.getOrNull()
    }

    fun formatRouteTraceReport(res: RouteTraceResultModel): String {
        val sb = StringBuilder()
        sb.appendLine("路由规则追踪 (${res.network.uppercase()}:${res.port})")
        sb.appendLine("目标: ${res.target}")
        if (res.error == "resolve_failed" || res.resolveError.isNotBlank()) {
            return sb.append("域名解析失败，无法确定分流结果。").toString()
        }
        if (res.steps.any { it.skipped == "no-ip" }) {
            sb.appendLine("匹配时没有真实 IP，已跳过需要 IP 的规则。")
        }
        if (res.resolvedIps.isNotEmpty()) {
            sb.appendLine("解析 IP: ${res.resolvedIps.joinToString(", ")}${if (res.isFakeIp) " (Fake-IP)" else ""}")
        }
        val matchLine = if (res.matched != null) {
            "#${res.matched.index + 1} [${res.matched.type}] ${res.matched.payload} -> ${res.finalOutbound}"
        } else {
            "默认兜底 (final) -> ${res.finalOutbound}"
        }
        sb.appendLine("命中结果: $matchLine")
        if (res.chains.isNotEmpty()) {
            sb.appendLine("出站链路: ${res.chains.joinToString(" -> ") { "${it.tag}(${it.type})" }}")
        }
        sb.appendLine("检查规则: ${res.checkedRules}/${res.totalRules} · 耗时 ${"%.2f".format(res.matchTimeMs)} ms")
        return sb.toString().trim()
    }

    fun parseDnsTraceResult(rawJson: String): DnsTraceResultModel? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val o = JSONObject(rawJson)
            val resolvedIps = mutableListOf<String>()
            o.optJSONArray("resolvedIps")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { resolvedIps.add(it) }
                }
            }
            val steps = mutableListOf<DnsTraceStepModel>()
            o.optJSONArray("steps")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    steps.add(
                        DnsTraceStepModel(
                            index = s.optInt("index", i),
                            payload = s.optString("payload", ""),
                            action = s.optString("action", ""),
                            server = s.optString("server", ""),
                            matched = s.optBoolean("matched", false),
                            skipped = s.optString("skipped", ""),
                            durationUs = s.optLong("durationUs", 0L),
                        )
                    )
                }
            }
            val matchedObj = o.optJSONObject("matched")?.let { s ->
                DnsTraceStepModel(
                    index = s.optInt("index", -1),
                    payload = s.optString("payload", ""),
                    action = s.optString("action", ""),
                    server = s.optString("server", ""),
                    matched = s.optBoolean("matched", false),
                    skipped = s.optString("skipped", ""),
                    durationUs = s.optLong("durationUs", 0L),
                )
            }
            DnsTraceResultModel(
                target = o.optString("target", ""),
                domain = o.optString("domain", ""),
                fakeIpEnabled = o.optBoolean("fakeIpEnabled", false),
                finalServer = o.optString("finalServer", ""),
                totalRules = o.optInt("totalRules", 0),
                steps = steps,
                matched = matchedObj,
                matchedServer = o.optString("matchedServer", ""),
                finalFallback = o.optBoolean("finalFallback", false),
                resolvedIps = resolvedIps,
                isFakeIp = o.optBoolean("isFakeIp", false),
                elapsedMs = o.optDouble("elapsedMs", 0.0),
                resolveError = o.optString("resolveError", ""),
                error = o.optString("error", ""),
            )
        }.getOrNull()
    }

    fun formatDnsTraceReport(res: DnsTraceResultModel): String {
        val sb = StringBuilder()
        sb.appendLine("DNS 规则追踪: ${res.domain.ifBlank { res.target }}")
        val ruleLine = if (res.matched != null) {
            "#${res.matched.index + 1} ${res.matched.payload} -> ${res.matchedServer}"
        } else {
            "默认上游 (final) -> ${res.matchedServer}"
        }
        sb.appendLine("命中服务器: $ruleLine")
        if (res.resolvedIps.isNotEmpty()) {
            sb.appendLine("解析结果: ${res.resolvedIps.joinToString(", ")}${if (res.isFakeIp) " (Fake-IP)" else ""}")
        }
        sb.appendLine("耗时: ${"%.2f".format(res.elapsedMs)} ms")
        return sb.toString().trim()
    }

    fun parseLocalRuleSetSummary(rawJson: String): LocalRuleSetSummaryModel? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val o = JSONObject(rawJson)
            val names = mutableListOf<String>()
            o.optJSONArray("srsNames")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { names.add(it) }
                }
            }
            LocalRuleSetSummaryModel(
                srsCount = o.optInt("srsCount", 0),
                geositeCount = o.optInt("geositeCount", 0),
                geoipReady = o.optBoolean("geoipReady", false),
                srsNames = names,
                error = o.optString("error", ""),
            )
        }.getOrNull()
    }

    fun parseRuleSetLookupResult(rawJson: String): RuleSetLookupResultModel? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val o = JSONObject(rawJson)
            val ips = mutableListOf<String>()
            o.optJSONArray("ips")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { ips.add(it) }
                }
            }
            val matches = mutableListOf<RuleSetMatchModel>()
            o.optJSONArray("matches")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    matches.add(
                        RuleSetMatchModel(
                            kind = m.optString("kind", ""),
                            name = m.optString("name", ""),
                            file = m.optString("file", ""),
                            count = m.optInt("count", 0),
                            via = m.optString("via", ""),
                            referenced = m.optBoolean("referenced", false),
                        )
                    )
                }
            }
            RuleSetLookupResultModel(
                target = o.optString("target", ""),
                host = o.optString("host", ""),
                ips = ips,
                matches = matches,
                elapsedMs = o.optDouble("elapsedMs", 0.0),
                error = o.optString("error", ""),
            )
        }.getOrNull()
    }

    fun parseRuleSetSampleResult(rawJson: String): RuleSetSampleModel? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val o = JSONObject(rawJson)
            val samples = mutableListOf<String>()
            o.optJSONArray("samples")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { samples.add(it) }
                }
            }
            RuleSetSampleModel(
                kind = o.optString("kind", ""),
                name = o.optString("name", ""),
                total = o.optInt("total", 0),
                samples = samples,
                error = o.optString("error", ""),
            )
        }.getOrNull()
    }
}

data class PendingHostTrafficModel(
    val host: String,
    val proxyRx: Long,
    val proxyTx: Long,
    val directRx: Long,
    val directTx: Long,
    val hits: Long,
)

data class PendingRuleTrafficModel(
    val rule: String,
    val proxyRx: Long,
    val proxyTx: Long,
    val directRx: Long,
    val directTx: Long,
    val hits: Long,
)

data class PendingHourTrafficModel(
    val hour: Int,
    val proxyRx: Long,
    val proxyTx: Long,
    val directRx: Long,
    val directTx: Long,
)

data class PendingToolboxTrafficModel(
    val day: String = "",
    val hosts: List<PendingHostTrafficModel> = emptyList(),
    val rules: List<PendingRuleTrafficModel> = emptyList(),
    val hours: List<PendingHourTrafficModel> = emptyList(),
)

data class RouteTraceStepModel(
    val index: Int,
    val type: String,
    val payload: String,
    val action: String,
    val outbound: String,
    val matched: Boolean,
    val skipped: String,
    val durationUs: Long,
)

data class RouteTraceChainModel(
    val tag: String,
    val type: String,
)

data class RouteTraceResultModel(
    val target: String,
    val host: String,
    val network: String,
    val port: Int,
    val dstIp: String,
    val resolvedIps: List<String>,
    val isFakeIp: Boolean,
    val resolveTimeMs: Double,
    val resolveError: String,
    val totalRules: Int,
    val checkedRules: Int,
    val truncated: Boolean,
    val steps: List<RouteTraceStepModel>,
    val matched: RouteTraceStepModel?,
    val finalFallback: Boolean,
    val finalOutbound: String,
    val chains: List<RouteTraceChainModel>,
    val matchTimeMs: Double,
    val error: String,
)

data class DnsTraceStepModel(
    val index: Int,
    val payload: String,
    val action: String,
    val server: String,
    val matched: Boolean,
    val skipped: String,
    val durationUs: Long,
)

data class DnsTraceResultModel(
    val target: String,
    val domain: String,
    val fakeIpEnabled: Boolean,
    val finalServer: String,
    val totalRules: Int,
    val steps: List<DnsTraceStepModel>,
    val matched: DnsTraceStepModel?,
    val matchedServer: String,
    val finalFallback: Boolean,
    val resolvedIps: List<String>,
    val isFakeIp: Boolean,
    val elapsedMs: Double,
    val resolveError: String,
    val error: String,
)

data class LocalRuleSetSummaryModel(
    val srsCount: Int,
    val geositeCount: Int,
    val geoipReady: Boolean,
    val srsNames: List<String>,
    val error: String,
)

data class RuleSetMatchModel(
    val kind: String,
    val name: String,
    val file: String,
    val count: Int,
    val via: String,
    val referenced: Boolean,
)

data class RuleSetLookupResultModel(
    val target: String,
    val host: String,
    val ips: List<String>,
    val matches: List<RuleSetMatchModel>,
    val elapsedMs: Double,
    val error: String,
)

data class RuleSetSampleModel(
    val kind: String,
    val name: String,
    val total: Int,
    val samples: List<String>,
    val error: String,
)
