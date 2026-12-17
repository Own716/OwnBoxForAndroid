package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.R

data class DocCategory(
    val id: String,
    val chipLabel: String,
    val headerTitle: String,
    val headerDesc: String,
)

data class DocEntry(
    val id: String,
    val categoryId: String,
    val title: String,
    val badge: String,
    val summary: String,
    val desc: String,
    val notes: String,
    val recommendation: String,
    val keywords: String,
)

sealed class DocListItem {
    data class Header(val category: DocCategory) : DocListItem()
    data class Entry(val entry: DocEntry) : DocListItem()
}

class DocsCatalog(text: (Int) -> String) {
    companion object {
        const val CATEGORY_ALL = "all"
    }

    val categories: List<DocCategory> = listOf(
        DocCategory(
            id = "quick_start",
            chipLabel = text(R.string.guide_quick_start_chiplabel),
            headerTitle = text(R.string.guide_quick_start_headertitle),
            headerDesc = text(R.string.guide_quick_start_headerdesc),
        ),
        DocCategory(
            id = "home_subscription",
            chipLabel = text(R.string.guide_home_subscription_chiplabel),
            headerTitle = text(R.string.guide_home_subscription_headertitle),
            headerDesc = text(R.string.guide_home_subscription_headerdesc),
        ),
        DocCategory(
            id = "strategy_group",
            chipLabel = text(R.string.guide_strategy_group_chiplabel),
            headerTitle = text(R.string.guide_strategy_group_headertitle),
            headerDesc = text(R.string.guide_strategy_group_headerdesc),
        ),
        DocCategory(
            id = "ui_notification",
            chipLabel = text(R.string.guide_ui_notification_chiplabel),
            headerTitle = text(R.string.guide_ui_notification_headertitle),
            headerDesc = text(R.string.guide_ui_notification_headerdesc),
        ),
        DocCategory(
            id = "vpn_perapp",
            chipLabel = text(R.string.guide_vpn_perapp_chiplabel),
            headerTitle = text(R.string.guide_vpn_perapp_headertitle),
            headerDesc = text(R.string.guide_vpn_perapp_headerdesc),
        ),
        DocCategory(
            id = "core_routing",
            chipLabel = text(R.string.guide_core_routing_chiplabel),
            headerTitle = text(R.string.guide_core_routing_headertitle),
            headerDesc = text(R.string.guide_core_routing_headerdesc),
        ),
        DocCategory(
            id = "dns_speedtest",
            chipLabel = text(R.string.guide_dns_speedtest_chiplabel),
            headerTitle = text(R.string.guide_dns_speedtest_headertitle),
            headerDesc = text(R.string.guide_dns_speedtest_headerdesc),
        ),
        DocCategory(
            id = "advanced_tools",
            chipLabel = text(R.string.guide_advanced_tools_chiplabel),
            headerTitle = text(R.string.guide_advanced_tools_headertitle),
            headerDesc = text(R.string.guide_advanced_tools_headerdesc),
        ),
        DocCategory(
            id = "faq",
            chipLabel = text(R.string.guide_faq_chiplabel),
            headerTitle = text(R.string.guide_faq_headertitle),
            headerDesc = text(R.string.guide_faq_headerdesc),
        ),
    )

    val entries: List<DocEntry> = listOf(
        // 1. 快速上手
        DocEntry(
            id = "quick_start_workflow",
            categoryId = "quick_start",
            title = text(R.string.guide_quick_start_workflow_title),
            badge = text(R.string.guide_quick_start_workflow_badge),
            summary = text(R.string.guide_quick_start_workflow_summary),
            desc = text(R.string.guide_quick_start_workflow_desc),
            notes = text(R.string.guide_quick_start_workflow_notes),
            recommendation = text(R.string.guide_quick_start_workflow_recommendation),
            keywords = "快速上手 新手 入门 导入 订阅 测速 连接 落地 IP quick start",
        ),
        DocEntry(
            id = "quick_start_proxy_mode",
            categoryId = "quick_start",
            title = text(R.string.guide_quick_start_proxy_mode_title),
            badge = text(R.string.guide_quick_start_proxy_mode_badge),
            summary = text(R.string.guide_quick_start_proxy_mode_summary),
            desc = text(R.string.guide_quick_start_proxy_mode_desc),
            notes = text(R.string.guide_quick_start_proxy_mode_notes),
            recommendation = text(R.string.guide_quick_start_proxy_mode_recommendation),
            keywords = "智能分流 全局模式 分应用代理 侧边栏 代理模式 route global",
        ),

        // 2. 主页与订阅
        DocEntry(
            id = "home_card_view_and_speed",
            categoryId = "home_subscription",
            title = text(R.string.guide_home_card_view_and_speed_title),
            badge = text(R.string.guide_home_card_view_and_speed_badge),
            summary = text(R.string.guide_home_card_view_and_speed_summary),
            desc = text(R.string.guide_home_card_view_and_speed_desc),
            notes = text(R.string.guide_home_card_view_and_speed_notes),
            recommendation = text(R.string.guide_home_card_view_and_speed_recommendation),
            keywords = "卡片视图 紧凑 简洁 双列 普通视图 测速显示 延迟 速率 互斥替换 VLESS XHTTP Reality Mieru profileCardStyle profileViewMode compactProfileRows",
        ),
        DocEntry(
            id = "home_batch_multiselect",
            categoryId = "home_subscription",
            title = text(R.string.guide_home_batch_multiselect_title),
            badge = text(R.string.guide_home_batch_multiselect_badge),
            summary = text(R.string.guide_home_batch_multiselect_summary),
            desc = text(R.string.guide_home_batch_multiselect_desc),
            notes = text(R.string.guide_home_batch_multiselect_notes),
            recommendation = text(R.string.guide_home_batch_multiselect_recommendation),
            keywords = "多选 批量 反选 全选 批量删除 多选测速 速度测试本组 url测试 action_multi_select",
        ),
        DocEntry(
            id = "home_single_speed_test",
            categoryId = "home_subscription",
            title = text(R.string.guide_home_single_speed_test_title),
            badge = text(R.string.guide_home_single_speed_test_badge),
            summary = text(R.string.guide_home_single_speed_test_summary),
            desc = text(R.string.guide_home_single_speed_test_desc),
            notes = text(R.string.guide_home_single_speed_test_notes),
            recommendation = text(R.string.guide_home_single_speed_test_recommendation),
            keywords = "单节点测速 速度测试 下载测速 自定义下载源 simpleDownloadURL speed test",
        ),
        DocEntry(
            id = "home_subscription_card_and_update",
            categoryId = "home_subscription",
            title = text(R.string.guide_home_subscription_card_and_update_title),
            badge = text(R.string.guide_home_subscription_card_and_update_badge),
            summary = text(R.string.guide_home_subscription_card_and_update_summary),
            desc = text(R.string.guide_home_subscription_card_and_update_desc),
            notes = text(R.string.guide_home_subscription_card_and_update_notes),
            recommendation = text(R.string.guide_home_subscription_card_and_update_recommendation),
            keywords = "机场卡片 资产 流量 剩余 到期 更新订阅 全部更新 静默 详情弹窗 show_subscription_info_card",
        ),
        DocEntry(
            id = "group_subscription_advanced",
            categoryId = "home_subscription",
            title = text(R.string.guide_group_subscription_advanced_title),
            badge = text(R.string.guide_group_subscription_advanced_badge),
            summary = text(R.string.guide_group_subscription_advanced_summary),
            desc = text(R.string.guide_group_subscription_advanced_desc),
            notes = text(R.string.guide_group_subscription_advanced_notes),
            recommendation = text(R.string.guide_group_subscription_advanced_recommendation),
            keywords = "分组 设置 保留有效节点 去重 正则过滤 白名单 黑名单 User-Agent 仅连接时更新 自动更新 预设 强制解析 HWID 设备绑定 Remnawave Marzban 3X-UI",
        ),

        // 3. 策略组
        DocEntry(
            id = "strategy_selection_modes",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_selection_modes_title),
            badge = text(R.string.guide_strategy_selection_modes_badge),
            summary = text(R.string.guide_strategy_selection_modes_summary),
            desc = text(R.string.guide_strategy_selection_modes_desc),
            notes = text(R.string.guide_strategy_selection_modes_notes),
            recommendation = text(R.string.guide_strategy_selection_modes_recommendation),
            keywords = "策略组 自动选择 最快最稳 按优先级顺序 故障转移 Fallback 自动切回 容错次数 层级 节点优先级 排序 balancerSelectionMode",
        ),
        DocEntry(
            id = "strategy_member_source_filter",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_member_source_filter_title),
            badge = text(R.string.guide_strategy_member_source_filter_badge),
            summary = text(R.string.guide_strategy_member_source_filter_summary),
            desc = text(R.string.guide_strategy_member_source_filter_desc),
            notes = text(R.string.guide_strategy_member_source_filter_notes),
            recommendation = text(R.string.guide_strategy_member_source_filter_recommendation),
            keywords = "策略组 来源 分组 指定节点 已选节点 全部 标签 搜索 批量全选 混搭 过滤 正则 前置代理 落地代理 链式代理 空组",
        ),
        DocEntry(
            id = "strategy_cold_start_and_probe",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_cold_start_and_probe_title),
            badge = text(R.string.guide_strategy_cold_start_and_probe_badge),
            summary = text(R.string.guide_strategy_cold_start_and_probe_summary),
            desc = text(R.string.guide_strategy_cold_start_and_probe_desc),
            notes = text(R.string.guide_strategy_cold_start_and_probe_notes),
            recommendation = text(R.string.guide_strategy_cold_start_and_probe_recommendation),
            keywords = "冷启动 秒连 预热 流式 测速 300秒 检查间隔 故障转移 黑洞 看门狗 8秒 抗乒乓 大流量 上传 下载 隐私地址 轮换",
        ),
        DocEntry(
            id = "strategy_tolerance_and_interrupt",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_tolerance_and_interrupt_title),
            badge = text(R.string.guide_strategy_tolerance_and_interrupt_badge),
            summary = text(R.string.guide_strategy_tolerance_and_interrupt_summary),
            desc = text(R.string.guide_strategy_tolerance_and_interrupt_desc),
            notes = text(R.string.guide_strategy_tolerance_and_interrupt_notes),
            recommendation = text(R.string.guide_strategy_tolerance_and_interrupt_recommendation),
            keywords = "容差 tolerance 30ms 50ms 0ms 切换时断开连接 断流 平滑 策略组 balancerTolerance",
        ),
        DocEntry(
            id = "strategy_traffic_balance",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_traffic_balance_title),
            badge = text(R.string.guide_strategy_traffic_balance_badge),
            summary = text(R.string.guide_strategy_traffic_balance_summary),
            desc = text(R.string.guide_strategy_traffic_balance_desc),
            notes = text(R.string.guide_strategy_traffic_balance_notes),
            recommendation = text(R.string.guide_strategy_traffic_balance_recommendation),
            keywords = "分配流量 负载均衡 按时间轮换 按连接分散 per_connection timed_rotation balancerBalanceEnabled",
        ),
        DocEntry(
            id = "strategy_learn_from_connections",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_learn_from_connections_title),
            badge = text(R.string.guide_strategy_learn_from_connections_badge),
            summary = text(R.string.guide_strategy_learn_from_connections_summary),
            desc = text(R.string.guide_strategy_learn_from_connections_desc),
            notes = text(R.string.guide_strategy_learn_from_connections_notes),
            recommendation = text(R.string.guide_strategy_learn_from_connections_recommendation),
            keywords = "从真实连接中学习 站点记忆 单站避让 被动学习 连续失败 清空记忆 clear_learned learn_from_connections",
        ),
        DocEntry(
            id = "strategy_monitor_console",
            categoryId = "strategy_group",
            title = text(R.string.guide_strategy_monitor_console_title),
            badge = text(R.string.guide_strategy_monitor_console_badge),
            summary = text(R.string.guide_strategy_monitor_console_summary),
            desc = text(R.string.guide_strategy_monitor_console_desc),
            notes = text(R.string.guide_strategy_monitor_console_notes),
            recommendation = text(R.string.guide_strategy_monitor_console_recommendation),
            keywords = "策略监控 自动选择统计 横幅 控制台 严格锁定 恢复自动 立即全部检查 延迟升序 策略顺位 来源订阅 分组 倒计时 中文错误",
        ),

        // 4. 界面与通知
        DocEntry(
            id = "ui_live_update_island",
            categoryId = "ui_notification",
            title = text(R.string.guide_ui_live_update_island_title),
            badge = text(R.string.guide_ui_live_update_island_badge),
            summary = text(R.string.guide_ui_live_update_island_summary),
            desc = text(R.string.guide_ui_live_update_island_desc),
            notes = text(R.string.guide_ui_live_update_island_notes),
            recommendation = text(R.string.guide_ui_live_update_island_recommendation),
            keywords = "实况通知 灵动岛 灵动胶囊 流体云 焦点通知 预设 模板 占位符 liveUpdateEnabled liveUpdatePreset",
        ),
        DocEntry(
            id = "ui_notification_speed_and_group",
            categoryId = "ui_notification",
            title = text(R.string.guide_ui_notification_speed_and_group_title),
            badge = text(R.string.guide_ui_notification_speed_and_group_badge),
            summary = text(R.string.guide_ui_notification_speed_and_group_summary),
            desc = text(R.string.guide_ui_notification_speed_and_group_desc),
            notes = text(R.string.guide_ui_notification_speed_and_group_notes),
            recommendation = text(R.string.guide_ui_notification_speed_and_group_recommendation),
            keywords = "直连速度 速率更新间隔 流量统计 显示分组 通知栏 showDirectSpeed speedInterval profileTrafficStatistics showGroupInNotification",
        ),
        DocEntry(
            id = "ui_notification_actions_and_lockscreen",
            categoryId = "ui_notification",
            title = text(R.string.guide_ui_notification_actions_and_lockscreen_title),
            badge = text(R.string.guide_ui_notification_actions_and_lockscreen_badge),
            summary = text(R.string.guide_ui_notification_actions_and_lockscreen_summary),
            desc = text(R.string.guide_ui_notification_actions_and_lockscreen_desc),
            notes = text(R.string.guide_ui_notification_actions_and_lockscreen_notes),
            recommendation = text(R.string.guide_ui_notification_actions_and_lockscreen_recommendation),
            keywords = "通知按钮 锁屏 通知权限 渠道 上一个 下一个 停止 重置 notificationActions notificationPermission",
        ),
        DocEntry(
            id = "ui_home_display_preferences",
            categoryId = "ui_notification",
            title = text(R.string.guide_ui_home_display_preferences_title),
            badge = text(R.string.guide_ui_home_display_preferences_badge),
            summary = text(R.string.guide_ui_home_display_preferences_summary),
            desc = text(R.string.guide_ui_home_display_preferences_desc),
            notes = text(R.string.guide_ui_home_display_preferences_notes),
            recommendation = text(R.string.guide_ui_home_display_preferences_recommendation),
            keywords = "落地 IP 极速 延迟 1-RTT 底部控制栏 悬浮一体 居中 右侧 经典凹槽 全部组 快捷切换 策略组摘要 链式代理摘要 节点地址 确认删除 showLandingIp showBalancerSummary showChainSummary showAllGroupsTab",
        ),
        DocEntry(
            id = "ui_theme_icon_scale_widget",
            categoryId = "ui_notification",
            title = text(R.string.guide_ui_theme_icon_scale_widget_title),
            badge = text(R.string.guide_ui_theme_icon_scale_widget_badge),
            summary = text(R.string.guide_ui_theme_icon_scale_widget_summary),
            desc = text(R.string.guide_ui_theme_icon_scale_widget_desc),
            notes = text(R.string.guide_ui_theme_icon_scale_widget_notes),
            recommendation = text(R.string.guide_ui_theme_icon_scale_widget_recommendation),
            keywords = "主题 夜间模式 跟随系统 字体大小 界面缩放 动效 桌面图标 7款 磁贴 小组件 快捷方式 贡献者 关于 widget uiScaleSettings",
        ),

        // 5. VPN 与分应用
        DocEntry(
            id = "vpn_autoconnect_metered_lan",
            categoryId = "vpn_perapp",
            title = text(R.string.guide_vpn_autoconnect_metered_lan_title),
            badge = text(R.string.guide_vpn_autoconnect_metered_lan_badge),
            summary = text(R.string.guide_vpn_autoconnect_metered_lan_summary),
            desc = text(R.string.guide_vpn_autoconnect_metered_lan_desc),
            notes = text(R.string.guide_vpn_autoconnect_metered_lan_notes),
            recommendation = text(R.string.guide_vpn_autoconnect_metered_lan_recommendation),
            keywords = "自动连接 计费网络 绕过局域网 内核绕过局域网 NAS 路由器 isAutoConnect meteredNetwork bypassLan",
        ),
        DocEntry(
            id = "vpn_strict_singtun_mtu",
            categoryId = "vpn_perapp",
            title = text(R.string.guide_vpn_strict_singtun_mtu_title),
            badge = text(R.string.guide_vpn_strict_singtun_mtu_badge),
            summary = text(R.string.guide_vpn_strict_singtun_mtu_summary),
            desc = text(R.string.guide_vpn_strict_singtun_mtu_desc),
            notes = text(R.string.guide_vpn_strict_singtun_mtu_notes),
            recommendation = text(R.string.guide_vpn_strict_singtun_mtu_recommendation),
            keywords = "严格路由 sing-tun mtu 1360 1400 1420 1500 9000 分片黑洞 协议栈 strictRoute tunImplementation",
        ),
        DocEntry(
            id = "vpn_mode_inbound_auth_sharing",
            categoryId = "vpn_perapp",
            title = text(R.string.guide_vpn_mode_inbound_auth_sharing_title),
            badge = text(R.string.guide_vpn_mode_inbound_auth_sharing_badge),
            summary = text(R.string.guide_vpn_mode_inbound_auth_sharing_summary),
            desc = text(R.string.guide_vpn_mode_inbound_auth_sharing_desc),
            notes = text(R.string.guide_vpn_mode_inbound_auth_sharing_notes),
            recommendation = text(R.string.guide_vpn_mode_inbound_auth_sharing_recommendation),
            keywords = "服务模式 混合入站 2080 禁用混合入站 认证 密码 绕过名单 局域网共享 热点 客户端 实时速度 空闲 断开 刷新 switch ps5 lanSharing mixedPort",
        ),
        DocEntry(
            id = "perapp_principle_and_list",
            categoryId = "vpn_perapp",
            title = text(R.string.guide_perapp_principle_and_list_title),
            badge = text(R.string.guide_perapp_principle_and_list_badge),
            summary = text(R.string.guide_perapp_principle_and_list_summary),
            desc = text(R.string.guide_perapp_principle_and_list_desc),
            notes = text(R.string.guide_perapp_principle_and_list_notes),
            recommendation = text(R.string.guide_perapp_principle_and_list_recommendation),
            keywords = "分应用代理 白名单 黑名单 绕过 自动选择 四层 离线 Edge Telegram AI 追加 覆盖 proxyApps",
        ),
        DocEntry(
            id = "perapp_google_play_solution",
            categoryId = "vpn_perapp",
            title = text(R.string.guide_perapp_google_play_solution_title),
            badge = text(R.string.guide_perapp_google_play_solution_badge),
            summary = text(R.string.guide_perapp_google_play_solution_summary),
            desc = text(R.string.guide_perapp_google_play_solution_desc),
            notes = text(R.string.guide_perapp_google_play_solution_notes),
            recommendation = text(R.string.guide_perapp_google_play_solution_recommendation),
            keywords = "google play 商店 0% 下载 卡住 下载管理器 gms gsf vending gvt1 分应用 联动",
        ),

        // 6. 核心与路由
        DocEntry(
            id = "core_smart_route_and_sniff",
            categoryId = "core_routing",
            title = text(R.string.guide_core_smart_route_and_sniff_title),
            badge = text(R.string.guide_core_smart_route_and_sniff_badge),
            summary = text(R.string.guide_core_smart_route_and_sniff_summary),
            desc = text(R.string.guide_core_smart_route_and_sniff_desc),
            notes = text(R.string.guide_core_smart_route_and_sniff_notes),
            recommendation = text(R.string.guide_core_smart_route_and_sniff_recommendation),
            keywords = "智能分流 国家 地区 CN 流量嗅探 SNI Host QUIC smartRouteCountry trafficSniffing",
        ),
        DocEntry(
            id = "core_quic_and_resolve",
            categoryId = "core_routing",
            title = text(R.string.guide_core_quic_and_resolve_title),
            badge = text(R.string.guide_core_quic_and_resolve_badge),
            summary = text(R.string.guide_core_quic_and_resolve_summary),
            desc = text(R.string.guide_core_quic_and_resolve_desc),
            notes = text(R.string.guide_core_quic_and_resolve_notes),
            recommendation = text(R.string.guide_core_quic_and_resolve_recommendation),
            keywords = "阻断 QUIC UDP 443 降级 TCP 解析目标地址 FakeDNS 冲突 GeoIP blockQuic resolveDestination",
        ),
        DocEntry(
            id = "core_ipv6_mode",
            categoryId = "core_routing",
            title = text(R.string.guide_core_ipv6_mode_title),
            badge = text(R.string.guide_core_ipv6_mode_badge),
            summary = text(R.string.guide_core_ipv6_mode_summary),
            desc = text(R.string.guide_core_ipv6_mode_desc),
            notes = text(R.string.guide_core_ipv6_mode_notes),
            recommendation = text(R.string.guide_core_ipv6_mode_recommendation),
            keywords = "IPv6 IPv4 禁用 启用 优先 仅 双栈 回退 泄露 AAAA 微信 转圈 节点 IPv6 ipv6Mode",
        ),
        DocEntry(
            id = "core_dual_net_and_concurrent",
            categoryId = "core_routing",
            title = text(R.string.guide_core_dual_net_and_concurrent_title),
            badge = text(R.string.guide_core_dual_net_and_concurrent_badge),
            summary = text(R.string.guide_core_dual_net_and_concurrent_summary),
            desc = text(R.string.guide_core_dual_net_and_concurrent_desc),
            notes = text(R.string.guide_core_dual_net_and_concurrent_notes),
            recommendation = text(R.string.guide_core_dual_net_and_concurrent_recommendation),
            keywords = "双网络加速 多路径 并发连接建立 蜂窝 Wi-Fi 风控 限流 dualNetworkAcceleration concurrentDial",
        ),
        DocEntry(
            id = "core_ruleset_srs",
            categoryId = "core_routing",
            title = text(R.string.guide_core_ruleset_srs_title),
            badge = text(R.string.guide_core_ruleset_srs_badge),
            summary = text(R.string.guide_core_ruleset_srs_summary),
            desc = text(R.string.guide_core_ruleset_srs_desc),
            notes = text(R.string.guide_core_ruleset_srs_notes),
            recommendation = text(R.string.guide_core_ruleset_srs_recommendation),
            keywords = "规则集 srs geosite geoip 规则更新 间隔 下载源 rulesProvider rulesGeositeUrl rulesGeoipUrl",
        ),
        DocEntry(
            id = "routing_match_order_and_logic",
            categoryId = "core_routing",
            title = text(R.string.guide_routing_match_order_and_logic_title),
            badge = text(R.string.guide_routing_match_order_and_logic_badge),
            summary = text(R.string.guide_routing_match_order_and_logic_summary),
            desc = text(R.string.guide_routing_match_order_and_logic_desc),
            notes = text(R.string.guide_routing_match_order_and_logic_notes),
            recommendation = text(R.string.guide_routing_match_order_and_logic_recommendation),
            keywords = "路由 规则 匹配 顺序 优先级 任意一条 多条件 合并 域名后缀 规则集 端口 协议 横幅 无效出站 标红 OR AND route",
        ),
        DocEntry(
            id = "protocol_mtls_and_hy2",
            categoryId = "core_routing",
            title = text(R.string.guide_protocol_mtls_and_hy2_title),
            badge = text(R.string.guide_protocol_mtls_and_hy2_badge),
            summary = text(R.string.guide_protocol_mtls_and_hy2_summary),
            desc = text(R.string.guide_protocol_mtls_and_hy2_desc),
            notes = text(R.string.guide_protocol_mtls_and_hy2_notes),
            recommendation = text(R.string.guide_protocol_mtls_and_hy2_recommendation),
            keywords = "Mieru VLESS Reality XHTTP EOF 后量子 指纹 AnyTLS mTLS 双向认证 客户端证书 私钥 Hysteria2 SHA-256 证书指纹 TUIC disableMtuDiscovery",
        ),
        DocEntry(
            id = "routing_actions_and_re2_editor",
            categoryId = "core_routing",
            title = text(R.string.guide_routing_actions_and_re2_editor_title),
            badge = text(R.string.guide_routing_actions_and_re2_editor_badge),
            summary = text(R.string.guide_routing_actions_and_re2_editor_summary),
            desc = text(R.string.guide_routing_actions_and_re2_editor_desc),
            notes = text(R.string.guide_routing_actions_and_re2_editor_notes),
            recommendation = text(R.string.guide_routing_actions_and_re2_editor_recommendation),
            keywords = "高级编辑器 action reject drop reply hijack-dns 正则 RE2 domain_regex 报错 panic",
        ),

        // 7. DNS 与测速
        DocEntry(
            id = "dns_remote_and_direct",
            categoryId = "dns_speedtest",
            title = text(R.string.guide_dns_remote_and_direct_title),
            badge = text(R.string.guide_dns_remote_and_direct_badge),
            summary = text(R.string.guide_dns_remote_and_direct_summary),
            desc = text(R.string.guide_dns_remote_and_direct_desc),
            notes = text(R.string.guide_dns_remote_and_direct_notes),
            recommendation = text(R.string.guide_dns_remote_and_direct_recommendation),
            keywords = "远程DNS 直连DNS 快速预设 DoH DoQ DoH3 ECH remoteDns directDns 223.5.5.5 dns.google 污染",
        ),
        DocEntry(
            id = "dns_domain_strategy",
            categoryId = "dns_speedtest",
            title = text(R.string.guide_dns_domain_strategy_title),
            badge = text(R.string.guide_dns_domain_strategy_badge),
            summary = text(R.string.guide_dns_domain_strategy_summary),
            desc = text(R.string.guide_dns_domain_strategy_desc),
            notes = text(R.string.guide_dns_domain_strategy_notes),
            recommendation = text(R.string.guide_dns_domain_strategy_recommendation),
            keywords = "域名解析策略 domain_strategy_for_remote domain_strategy_for_direct domain_strategy_for_server auto",
        ),
        DocEntry(
            id = "dns_routing_fakedns_hosts",
            categoryId = "dns_speedtest",
            title = text(R.string.guide_dns_routing_fakedns_hosts_title),
            badge = text(R.string.guide_dns_routing_fakedns_hosts_badge),
            summary = text(R.string.guide_dns_routing_fakedns_hosts_summary),
            desc = text(R.string.guide_dns_routing_fakedns_hosts_desc),
            notes = text(R.string.guide_dns_routing_fakedns_hosts_notes),
            recommendation = text(R.string.guide_dns_routing_fakedns_hosts_recommendation),
            keywords = "DNS分流 FakeDNS 假IP 0-RTT Hosts 198.18 enableDnsRouting enableFakeDns dnsHosts",
        ),
        DocEntry(
            id = "tls_fragment_antiblock",
            categoryId = "dns_speedtest",
            title = text(R.string.guide_tls_fragment_antiblock_title),
            badge = text(R.string.guide_tls_fragment_antiblock_badge),
            summary = text(R.string.guide_tls_fragment_antiblock_summary),
            desc = text(R.string.guide_tls_fragment_antiblock_desc),
            notes = text(R.string.guide_tls_fragment_antiblock_notes),
            recommendation = text(R.string.guide_tls_fragment_antiblock_recommendation),
            keywords = "TLS分片 fragment SNI 阻断 超时 reset enableTLSFragment fragmentInterval 1000ms",
        ),
        DocEntry(
            id = "observatory_speedtest_params",
            categoryId = "dns_speedtest",
            title = text(R.string.guide_observatory_speedtest_params_title),
            badge = text(R.string.guide_observatory_speedtest_params_badge),
            summary = text(R.string.guide_observatory_speedtest_params_summary),
            desc = text(R.string.guide_observatory_speedtest_params_desc),
            notes = text(R.string.guide_observatory_speedtest_params_notes),
            recommendation = text(R.string.guide_observatory_speedtest_params_recommendation),
            keywords = "测速URL 204 简单下载 超时 8000ms 3000ms 隐藏不可用节点 connectionTestURL speedTestMode speedTestTimeoutMs hideUnavailableProfiles",
        ),

        // 8. 进阶与工具
        DocEntry(
            id = "adv_smart_auto_stop",
            categoryId = "advanced_tools",
            title = text(R.string.guide_adv_smart_auto_stop_title),
            badge = text(R.string.guide_adv_smart_auto_stop_badge),
            summary = text(R.string.guide_adv_smart_auto_stop_summary),
            desc = text(R.string.guide_adv_smart_auto_stop_desc),
            notes = text(R.string.guide_adv_smart_auto_stop_notes),
            recommendation = text(R.string.guide_adv_smart_auto_stop_recommendation),
            keywords = "智能启停 内网 自动挂起 自动恢复 软路由 CIDR gateway ip 无需位置权限 smartAutoStop smartAutoStopNetworks",
        ),
        DocEntry(
            id = "adv_network_change_wake_lock",
            categoryId = "advanced_tools",
            title = text(R.string.guide_adv_network_change_wake_lock_title),
            badge = text(R.string.guide_adv_network_change_wake_lock_badge),
            summary = text(R.string.guide_adv_network_change_wake_lock_summary),
            desc = text(R.string.guide_adv_network_change_wake_lock_desc),
            notes = text(R.string.guide_adv_network_change_wake_lock_notes),
            recommendation = text(R.string.guide_adv_network_change_wake_lock_recommendation),
            keywords = "网络变化重置连接 唤醒重置 唤醒锁 保活 息屏 切网 假死 networkChangeResetConnections wakeResetConnections acquireWakeLock",
        ),
        DocEntry(
            id = "adv_security_perf_debug",
            categoryId = "advanced_tools",
            title = text(R.string.guide_adv_security_perf_debug_title),
            badge = text(R.string.guide_adv_security_perf_debug_badge),
            summary = text(R.string.guide_adv_security_perf_debug_summary),
            desc = text(R.string.guide_adv_security_perf_debug_desc),
            notes = text(R.string.guide_adv_security_perf_debug_notes),
            recommendation = text(R.string.guide_adv_security_perf_debug_recommendation),
            keywords = "安全 不安全证书 TLS 1.2 1.3 性能优先 最近任务 日志级别 none warn debug 自定义配置 清理缓存 重置设置",
        ),
        DocEntry(
            id = "tool_connections_monitor",
            categoryId = "advanced_tools",
            title = text(R.string.guide_tool_connections_monitor_title),
            badge = text(R.string.guide_tool_connections_monitor_badge),
            summary = text(R.string.guide_tool_connections_monitor_summary),
            desc = text(R.string.guide_tool_connections_monitor_desc),
            notes = text(R.string.guide_tool_connections_monitor_notes),
            recommendation = text(R.string.guide_tool_connections_monitor_recommendation),
            keywords = "分流连接 活跃 历史连接 300条 网速 暂停 筛选 正则 连接详情 归属 ASN 一键建规 创建规则 enableConnectionsMonitor",
        ),
        DocEntry(
            id = "tool_traffic_chart",
            categoryId = "advanced_tools",
            title = text(R.string.guide_tool_traffic_chart_title),
            badge = text(R.string.guide_tool_traffic_chart_badge),
            summary = text(R.string.guide_tool_traffic_chart_summary),
            desc = text(R.string.guide_tool_traffic_chart_desc),
            notes = text(R.string.guide_tool_traffic_chart_notes),
            recommendation = text(R.string.guide_tool_traffic_chart_recommendation),
            keywords = "流量图表 波形 实时网速 曲线 切换标记 内核内存 CPU 按日期 按节点 按应用 柱状图 流量统计 traffic chart",
        ),
        DocEntry(
            id = "tool_network_diagnostics",
            categoryId = "advanced_tools",
            title = text(R.string.guide_tool_network_diagnostics_title),
            badge = text(R.string.guide_tool_network_diagnostics_badge),
            summary = text(R.string.guide_tool_network_diagnostics_summary),
            desc = text(R.string.guide_tool_network_diagnostics_desc),
            notes = text(R.string.guide_tool_network_diagnostics_notes),
            recommendation = text(R.string.guide_tool_network_diagnostics_recommendation),
            keywords = "网络诊断 落地 IP 风险 住宅 机房 AI 解锁 流媒体 ChatGPT Gemini Netflix CloudFlare",
        ),
        DocEntry(
            id = "tool_singbox_dashboard",
            categoryId = "advanced_tools",
            title = text(R.string.guide_tool_singbox_dashboard_title),
            badge = text(R.string.guide_tool_singbox_dashboard_badge),
            summary = text(R.string.guide_tool_singbox_dashboard_summary),
            desc = text(R.string.guide_tool_singbox_dashboard_desc),
            notes = text(R.string.guide_tool_singbox_dashboard_notes),
            recommendation = text(R.string.guide_tool_singbox_dashboard_recommendation),
            keywords = "仪表盘 仪表板 Clash API 9090 Zashboard Yacd MetaCubeXD 连接 规则 内存 排查 connection refused",
        ),
        DocEntry(
            id = "tool_backup_chart_stun_leak",
            categoryId = "advanced_tools",
            title = text(R.string.guide_tool_backup_chart_stun_leak_title),
            badge = text(R.string.guide_tool_backup_chart_stun_leak_badge),
            summary = text(R.string.guide_tool_backup_chart_stun_leak_summary),
            desc = text(R.string.guide_tool_backup_chart_stun_leak_desc),
            notes = text(R.string.guide_tool_backup_chart_stun_leak_notes),
            recommendation = text(R.string.guide_tool_backup_chart_stun_leak_recommendation),
            keywords = "工具 备份 恢复 WebDAV 坚果云 Nextcloud 流量图表 NAT STUN Full Cone DNS泄漏 Fake-IP 检测 JSON 分应用 HWID",
        ),

        // 9. 疑难 FAQ
        DocEntry(
            id = "faq_wifi_failed_cellular_ok",
            categoryId = "faq",
            title = text(R.string.guide_faq_wifi_failed_cellular_ok_title),
            badge = text(R.string.guide_faq_wifi_failed_cellular_ok_badge),
            summary = text(R.string.guide_faq_wifi_failed_cellular_ok_summary),
            desc = text(R.string.guide_faq_wifi_failed_cellular_ok_desc),
            notes = text(R.string.guide_faq_wifi_failed_cellular_ok_notes),
            recommendation = text(R.string.guide_faq_wifi_failed_cellular_ok_recommendation),
            keywords = "wifi 流量 机场 更新订阅 失败 测速失败 连接失败 dns 污染 宽带 拦截 旁路由 udp faq",
        ),
        DocEntry(
            id = "faq_connected_no_internet",
            categoryId = "faq",
            title = text(R.string.guide_faq_connected_no_internet_title),
            badge = text(R.string.guide_faq_connected_no_internet_badge),
            summary = text(R.string.guide_faq_connected_no_internet_summary),
            desc = text(R.string.guide_faq_connected_no_internet_desc),
            notes = text(R.string.guide_faq_connected_no_internet_notes),
            recommendation = text(R.string.guide_faq_connected_no_internet_recommendation),
            keywords = "连上 上不去网 打不开 时间差 60秒 落地ip 订阅过期 分应用 校准时间 TLS 证书校验失败 握手失败 卡死 faq",
        ),
        DocEntry(
            id = "faq_push_delay_background",
            categoryId = "faq",
            title = text(R.string.guide_faq_push_delay_background_title),
            badge = text(R.string.guide_faq_push_delay_background_badge),
            summary = text(R.string.guide_faq_push_delay_background_summary),
            desc = text(R.string.guide_faq_push_delay_background_desc),
            notes = text(R.string.guide_faq_push_delay_background_notes),
            recommendation = text(R.string.guide_faq_push_delay_background_recommendation),
            keywords = "微信 qq 推送 延迟 消息 收不到 息屏 断网 杀后台 电池优化 唤醒锁 wakelock faq",
        ),
        DocEntry(
            id = "faq_balancer_interval_tolerance",
            categoryId = "faq",
            title = text(R.string.guide_faq_balancer_interval_tolerance_title),
            badge = text(R.string.guide_faq_balancer_interval_tolerance_badge),
            summary = text(R.string.guide_faq_balancer_interval_tolerance_summary),
            desc = text(R.string.guide_faq_balancer_interval_tolerance_desc),
            notes = text(R.string.guide_faq_balancer_interval_tolerance_notes),
            recommendation = text(R.string.guide_faq_balancer_interval_tolerance_recommendation),
            keywords = "策略组 检查间隔 300秒 切换容差 30ms 50ms 怎么设 调优 推荐值 balancerInterval balancerTolerance",
        ),
        DocEntry(
            id = "faq_port_conflict",
            categoryId = "faq",
            title = text(R.string.guide_faq_port_conflict_title),
            badge = text(R.string.guide_faq_port_conflict_badge),
            summary = text(R.string.guide_faq_port_conflict_summary),
            desc = text(R.string.guide_faq_port_conflict_desc),
            notes = text(R.string.guide_faq_port_conflict_notes),
            recommendation = text(R.string.guide_faq_port_conflict_recommendation),
            keywords = "端口冲突 address already in use 绑定失败 2080 9090 无法启动 mixedPort faq",
        ),
        DocEntry(
            id = "faq_webdav_sync_failed",
            categoryId = "faq",
            title = text(R.string.guide_faq_webdav_sync_failed_title),
            badge = text(R.string.guide_faq_webdav_sync_failed_badge),
            summary = text(R.string.guide_faq_webdav_sync_failed_summary),
            desc = text(R.string.guide_faq_webdav_sync_failed_desc),
            notes = text(R.string.guide_faq_webdav_sync_failed_notes),
            recommendation = text(R.string.guide_faq_webdav_sync_failed_recommendation),
            keywords = "WebDAV 备份 同步 失败 坚果云 Nextcloud 授权密码 401 403 url 斜杠 faq",
        ),
    )

    private val categoryById: Map<String, DocCategory> = categories.associateBy { it.id }

    fun filter(categoryId: String, query: String): List<DocListItem> {
        val tokens = query.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .map { it.lowercase() }

        val matchedByCategory = LinkedHashMap<String, MutableList<DocEntry>>()
        for (cat in categories) {
            matchedByCategory[cat.id] = ArrayList()
        }

        for (entry in entries) {
            if (categoryId != CATEGORY_ALL && entry.categoryId != categoryId) {
                continue
            }
            val category = categoryById[entry.categoryId] ?: continue
            if (tokens.isNotEmpty() && !matchesAllTokens(entry, category, tokens)) {
                continue
            }
            matchedByCategory[entry.categoryId]?.add(entry)
        }

        val result = ArrayList<DocListItem>()
        for (cat in categories) {
            val catEntries = matchedByCategory[cat.id].orEmpty()
            if (catEntries.isEmpty()) continue
            result.add(DocListItem.Header(cat))
            for (entry in catEntries) {
                result.add(DocListItem.Entry(entry))
            }
        }
        return result
    }

    private fun matchesAllTokens(
        entry: DocEntry,
        category: DocCategory,
        tokens: List<String>,
    ): Boolean {
        val searchableFields = listOf(
            entry.title,
            entry.badge,
            entry.summary,
            entry.desc,
            entry.notes,
            entry.recommendation,
            entry.keywords,
            category.chipLabel,
            category.headerTitle,
        )
        return tokens.all { token ->
            searchableFields.any { field -> field.contains(token, ignoreCase = true) }
        }
    }
}
