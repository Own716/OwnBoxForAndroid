package io.nekohasekai.sagernet.ui

import android.content.Context
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.IpRiskCheckItem
import io.nekohasekai.sagernet.utils.IpRiskGroup
import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.RiskSource
import java.text.DateFormat
import java.util.Date

// Translate display labels only. Cached values are also used to classify IPs.
internal fun Context.ipLabel(value: String): String {
    if (value != "局域网 / 内网地址" && " / " in value) return value.split(" / ").joinToString(" / ") { ipLabel(it) }
    val id = when (value) {
        "优" -> R.string.landing_ip_level_good
        "普通" -> R.string.landing_ip_level_normal
        "风险" -> R.string.landing_ip_level_risk
        "数据中心", "机房" -> R.string.landing_ip_type_datacenter
        "移动网络" -> R.string.landing_ip_type_cellular
        "商业" -> R.string.landing_ip_type_business
        "住宅" -> R.string.landing_ip_type_residential
        "住宅 IP" -> R.string.panel_ip_residential
        "非住宅", "非住宅 IP" -> R.string.panel_ip_non_residential
        "住宅代理" -> R.string.toolbox_ip_risk_res_proxy
        "匿名 VPN" -> R.string.msg_anonymous
        "Tor 出口节点" -> R.string.msg_tor
        "服务器" -> R.string.msg_server
        "公共代理" -> R.string.msg_public_proxy
        "Web 代理" -> R.string.msg_web_proxy
        "搜索引擎爬虫" -> R.string.msg_crawler
        "代理" -> R.string.proxy
        "原生 IP" -> R.string.landing_ip_native_ip
        "广播 IP" -> R.string.landing_ip_broadcast_ip
        "异常行为" -> R.string.msg_abuse
        "局域网 / 内网地址" -> R.string.msg_ip_location
        "未知地区" -> R.string.msg_type_unknown
        "未知" -> R.string.unknown
        "无" -> R.string.landing_ip_tag_none
        else -> return value
    }
    return getString(id)
}

internal fun Context.ipCheckText(item: IpRiskCheckItem, compact: Boolean = false): String {
    val label = ipLabel(item.label)
    val blacklist = item.group == IpRiskGroup.BLACKLIST
    val state = when {
        item.conflict -> R.string.ip_report_conflict
        item.failed -> R.string.ip_report_failed
        item.hit == null -> R.string.unknown
        !blacklist -> if (item.hit) R.string.yes else R.string.no
        item.hit -> R.string.ip_report_hit
        compact -> return label
        else -> R.string.ip_report_clear
    }
    return label + " · " + getString(state)
}

internal fun Context.ipBlacklistSummary(checks: List<IpRiskCheckItem>): String {
    val checked = checks.count { it.hit != null }
    val hits = checks.count { it.hit == true }
    val failed = checks.count { it.failed }
    val unknown = checks.size - checked - failed
    return buildList {
        if (checked > 0) add(getString(R.string.ip_report_blacklist_count, checked, hits))
        if (failed > 0) add(getString(R.string.ip_report_failed) + " " + failed)
        if (unknown > 0) add(getString(R.string.unknown) + " " + unknown)
    }.joinToString(" · ")
}

internal fun Context.ipBreakdown(report: IpRiskReport): String = with(report) {
    val unknown = getString(R.string.unknown)
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(queryTimestamp))
    buildString {
        append(getString(R.string.ip_report_sources)).append("  ${sources.size} / ${sources.size + failedSources.size}")
        append("\n").append(getString(R.string.ip_report_time)).append("  ").append(time)
        if (hasConflictingResults) append("\n").append(getString(R.string.ip_report_disagreement))
        append("\n")
        for (feed in RiskSource.entries) {
            if (feed !in sources && feed !in failedSources) continue
            append("\n• ").append(feed.label).append(" · ")
            if (feed in failedSources) {
                append(getString(R.string.ip_report_failed))
                continue
            }
            val value = when (feed) {
                RiskSource.SCAMALYTICS -> scamalyticsScore
                RiskSource.IPPURE -> ippureScore
                RiskSource.PROXYCHECK -> proxyCheckScore
            }
            append(getString(if (feed == RiskSource.SCAMALYTICS) R.string.landing_ip_fraud_score else R.string.toolbox_ip_lookup_risk_score))
            append("  ").append(value?.let { "$it / 100" } ?: unknown)
            when (feed) {
                RiskSource.SCAMALYTICS -> residentialProxyScore?.let {
                    append("\n  ").append(getString(R.string.msg_ip_subscore)).append("  $it")
                    if (residentialProxyProvider.isNotBlank()) append(" · ").append(residentialProxyProvider)
                }
                RiskSource.IPPURE -> {
                    isResidentialIp?.takeIf { residentialSource == "IPPure" }?.let { append(" · ").append(getString(if (it) R.string.panel_ip_residential else R.string.panel_ip_non_residential)) }
                    isBroadcastIp?.let { append(" · ").append(getString(if (it) R.string.landing_ip_broadcast_ip else R.string.landing_ip_native_ip)) }
                }
                RiskSource.PROXYCHECK -> {
                    if (proxyCheckType.isNotBlank()) append(" · ").append(proxyCheckType)
                    proxyCheckConfidence?.let { append("\n  ").append(getString(R.string.ip_report_confidence)).append("  $it / 100") }
                }
            }
        }
        append("\n\n").append(getString(R.string.landing_ip_section_blacklists)).append(" · Scamalytics\n")
        append(ipBlacklistSummary(blacklistChecks))
        for (item in blacklistChecks.filter { it.hit == true }) append("\n").append(ipCheckText(item))
        append("\n")
        for (check in checks.filter { it.observations.isNotEmpty() && it.group != IpRiskGroup.BLACKLIST }) {
            append("\n").append(ipLabel(check.label)).append(" · ")
            append(check.observations.entries.joinToString("  ") { (name, hit) ->
                name + " " + getString(if (hit) R.string.yes else R.string.no)
            })
        }
        append("\n\n").append(getString(R.string.ip_report_explanation))
        if (analysisNote.isNotBlank()) append("\n\nScamalytics\n").append(analysisNote)
    }
}
