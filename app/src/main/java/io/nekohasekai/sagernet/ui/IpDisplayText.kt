package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.utils.IpRiskReport
import io.nekohasekai.sagernet.utils.IpRiskSeverity

import android.content.Context
import io.nekohasekai.sagernet.R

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

internal fun Context.ipBreakdown(report: IpRiskReport): String = with(report) {
    val level = when (severity) {
        IpRiskSeverity.LOW -> R.string.landing_ip_risk_low
        IpRiskSeverity.MEDIUM -> R.string.landing_ip_risk_medium
        IpRiskSeverity.HIGH -> R.string.landing_ip_risk_high
        IpRiskSeverity.VERY_HIGH -> R.string.landing_ip_risk_very_high
    }
    buildString {
        append(getString(R.string.msg_ip_breakdown))
        if (scamalyticsScore != null || ippureScore != null || proxyCheckScore != null) {
            append("\n").append(getString(R.string.msg_overall_score))
            append(" · $score / 100 · ").append(getString(level))
        }
        val fraud = getString(R.string.landing_ip_fraud_score)
        val risk = getString(R.string.toolbox_ip_lookup_risk_score)
        val unknown = getString(R.string.unknown)
        if (ippureScore != null || "IPPure" in source) {
            append("\n• IPPure · $fraud · ").append(ippureScore?.toString() ?: unknown)
            isResidentialIp?.let {
                append(" · ").append(getString(if (it) R.string.panel_ip_residential else R.string.panel_ip_non_residential))
            }
            isBroadcastIp?.let {
                append(" · ").append(getString(if (it) R.string.landing_ip_broadcast_ip else R.string.landing_ip_native_ip))
            }
        }
        if (proxyCheckScore != null || "ProxyCheck" in source) {
            append("\n• ProxyCheck · $risk · ").append(proxyCheckScore?.toString() ?: unknown)
            if (proxyCheckType.isNotBlank()) append(" · $proxyCheckType")
        }
        if (scamalyticsScore != null || "Scamalytics" in source) {
            append("\n• Scamalytics · $fraud · ").append(scamalyticsScore?.toString() ?: unknown)
            residentialProxyScore?.let {
                append("\n  ").append(getString(R.string.msg_ip_subscore)).append(" · $it")
                if (residentialProxyProvider.isNotBlank()) append(" · $residentialProxyProvider")
            }
        }
        if (analysisNote.isNotBlank()) append("\n\nScamalytics\n").append(analysisNote)
    }
}
