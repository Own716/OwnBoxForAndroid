// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.R
import java.text.Normalizer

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
    data class Entry(val entry: DocEntry, val excerpt: String? = null) : DocListItem()
}

class DocsCatalog(text: (Int) -> String) {
    companion object {
        const val CATEGORY_ALL = "all"
        private val separators = Regex("""[\s\p{Z}\p{Pd}，,、/：:；;?!。…“”「」]+""")
        private val questionWords = Regex("^(?:为什么|為什麼|请问|請問) *| *(?:怎么办|怎麼辦|怎么回事|怎么解决)$")
        private val instructions = Regex("怎么把|怎么|怎麼|如何|设置为|設定為|设置成|怎样|怎樣|在哪")
        private fun normalize(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
            .lowercase().replace(separators, " ").trim()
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
        // quick_start
        DocEntry("quick_start_workflow", "quick_start",
            text(R.string.guide_quick_start_workflow_title), text(R.string.guide_quick_start_workflow_badge),
            text(R.string.guide_quick_start_workflow_summary), text(R.string.guide_quick_start_workflow_desc),
            text(R.string.guide_quick_start_workflow_notes), text(R.string.guide_quick_start_workflow_recommendation),
            "怎么开始 新手入门 小白 新手教程 不会设置 第一次怎么用 新手指南 如何使用 怎么使用 快速上手 新手 入门 导入 订阅 测速 连接 落地 IP quick start 第一次用 怎么用 怎么连接 首次使用 开始使用 快速开始 机场"),
        DocEntry("quick_import", "quick_start",
            text(R.string.guide_quick_import_title), text(R.string.guide_quick_import_badge),
            text(R.string.guide_quick_import_summary), text(R.string.guide_quick_import_desc),
            text(R.string.guide_quick_import_notes), text(R.string.guide_quick_import_recommendation),
            "怎么导入订阅 订阅怎么导入 添加订阅 导入订阅 订阅链接 节点链接 扫码 扫描二维码 剪贴板 从文件中导入 复制 粘贴 没有节点 新建分组 怎么添加节点 匯入 訂閱 連結 QR import clipboard subscription url"),
        DocEntry("quick_start_proxy_mode", "quick_start",
            text(R.string.guide_quick_start_proxy_mode_title), text(R.string.guide_quick_start_proxy_mode_badge),
            text(R.string.guide_quick_start_proxy_mode_summary), text(R.string.guide_quick_start_proxy_mode_desc),
            text(R.string.guide_quick_start_proxy_mode_notes), text(R.string.guide_quick_start_proxy_mode_recommendation),
            "国内外分流 国内直连国外代理 国内网站直连 国内外怎么分流 国内外分流怎么设置 国内直连 国外代理 国内直连国外走代理 分流模式 代理模式怎么选 智能分流 全局模式 分应用代理 侧边栏 代理模式 route global 自定义路由 取消全局 选哪个模式"),
        DocEntry("quick_switch", "quick_start",
            text(R.string.guide_quick_switch_title), text(R.string.guide_quick_switch_badge),
            text(R.string.guide_quick_switch_summary), text(R.string.guide_quick_switch_desc),
            text(R.string.guide_quick_switch_notes), text(R.string.guide_quick_switch_recommendation),
            "切换节点 怎么换节点 换线路 节点怎么换 选择节点 选节点 定位当前节点 找到当前节点 正在使用的节点 定位按钮 切換節點 switch node locate current profile"),
        // home_subscription
        DocEntry("home_search", "home_subscription",
            text(R.string.guide_home_search_title), text(R.string.guide_home_search_badge),
            text(R.string.guide_home_search_summary), text(R.string.guide_home_search_desc),
            text(R.string.guide_home_search_notes), text(R.string.guide_home_search_recommendation),
            "搜不到 搜索节点 节点搜索 搜索全部 全部分组 查找 查节点 全局搜索 定位 多个关键词 名称 搜尋 篩選 search nodes find"),
        DocEntry("home_card_view_and_speed", "home_subscription",
            text(R.string.guide_home_card_view_and_speed_title), text(R.string.guide_home_card_view_and_speed_badge),
            text(R.string.guide_home_card_view_and_speed_summary), text(R.string.guide_home_card_view_and_speed_desc),
            text(R.string.guide_home_card_view_and_speed_notes), text(R.string.guide_home_card_view_and_speed_recommendation),
            "卡片视图 紧凑 简洁 双列 普通视图 测速显示 延迟 速率 互斥替换 VLESS XHTTP Reality Mieru profileCardStyle profileViewMode compactProfileRows 显示模式 详细 累计流量 始终显示地址"),
        DocEntry("home_layout", "home_subscription",
            text(R.string.guide_home_layout_title), text(R.string.guide_home_layout_badge),
            text(R.string.guide_home_layout_summary), text(R.string.guide_home_layout_desc),
            text(R.string.guide_home_layout_notes), text(R.string.guide_home_layout_recommendation),
            "排序与外观 恢复跟随全局外观 分组外观 浏览位置 记住位置 单列 双列 排序與外觀 layout reorder sort"),
        DocEntry("home_reorder", "home_subscription",
            text(R.string.guide_home_reorder_title), text(R.string.guide_home_reorder_badge),
            text(R.string.guide_home_reorder_summary), text(R.string.guide_home_reorder_desc),
            text(R.string.guide_home_reorder_notes), text(R.string.guide_home_reorder_recommendation),
            "手动排序 怎么排序 节点排序 排序与外观 调整节点顺序 保存顺序 恢复默认顺序 节点顺序乱了 撤销排序 拖动节点 拖拽排序 reorder manual sort 調整節點順序"),
        DocEntry("home_batch_multiselect", "home_subscription",
            text(R.string.guide_home_batch_multiselect_title), text(R.string.guide_home_batch_multiselect_badge),
            text(R.string.guide_home_batch_multiselect_summary), text(R.string.guide_home_batch_multiselect_desc),
            text(R.string.guide_home_batch_multiselect_notes), text(R.string.guide_home_batch_multiselect_recommendation),
            "多选 批量 反选 全选 批量删除 多选测速 速度测试本组 url测试 action_multi_select 批量管理 批量添加 导出配置 批量导出 剪贴板 文件 二维码 TCP Ping 清理测试结果 清空流量统计 删除所选节点"),
        DocEntry("home_export", "home_subscription",
            text(R.string.guide_home_export_title), text(R.string.guide_home_export_badge),
            text(R.string.guide_home_export_summary), text(R.string.guide_home_export_desc),
            text(R.string.guide_home_export_notes), text(R.string.guide_home_export_recommendation),
            "分享节点 节点分享 生成二维码 二维码导出 导出二维码 分享二维码 导出节点 怎么导出节点 导出到剪贴板 导出到文件 备份节点 分享節點 匯出 QR export share"),
        DocEntry("home_single_speed_test", "home_subscription",
            text(R.string.guide_home_single_speed_test_title), text(R.string.guide_home_single_speed_test_badge),
            text(R.string.guide_home_single_speed_test_summary), text(R.string.guide_home_single_speed_test_desc),
            text(R.string.guide_home_single_speed_test_notes), text(R.string.guide_home_single_speed_test_recommendation),
            "单节点测速 速度测试 下载测速 自定义下载源 simpleDownloadURL speed test"),
        DocEntry("home_test_panel", "home_subscription",
            text(R.string.guide_home_test_panel_title), text(R.string.guide_home_test_panel_badge),
            text(R.string.guide_home_test_panel_summary), text(R.string.guide_home_test_panel_desc),
            text(R.string.guide_home_test_panel_notes), text(R.string.guide_home_test_panel_recommendation),
            "怎么测速 如何测速 批量测速 测速面板 测试本组 测速进度 浮窗 速度排序 闪电 选择最快的 重试失败 后台测试 边测边排 URLTest TCPing TCP Ping"),
        DocEntry("home_cleanup", "home_subscription",
            text(R.string.guide_home_cleanup_title), text(R.string.guide_home_cleanup_badge),
            text(R.string.guide_home_cleanup_summary), text(R.string.guide_home_cleanup_desc),
            text(R.string.guide_home_cleanup_notes), text(R.string.guide_home_cleanup_recommendation),
            "节点不见了 节点消失 取消隐藏 找回 隐藏不可用节点 自动隐藏失效配置 清理不可用配置 预览隐藏 还原 仅隐藏这批节点 从本地删除 hidden cleanup restore"),
        DocEntry("home_subscription_card_and_update", "home_subscription",
            text(R.string.guide_home_subscription_card_and_update_title), text(R.string.guide_home_subscription_card_and_update_badge),
            text(R.string.guide_home_subscription_card_and_update_summary), text(R.string.guide_home_subscription_card_and_update_desc),
            text(R.string.guide_home_subscription_card_and_update_notes), text(R.string.guide_home_subscription_card_and_update_recommendation),
            "订阅怎么更新 如何更新订阅 订阅刷新 更新订阅 机场卡片 资产 流量 剩余 到期 全部更新 静默 详情弹窗 show_subscription_info_card"),
        DocEntry("home_launch", "home_subscription",
            text(R.string.guide_home_launch_title), text(R.string.guide_home_launch_badge),
            text(R.string.guide_home_launch_summary), text(R.string.guide_home_launch_desc),
            text(R.string.guide_home_launch_notes), text(R.string.guide_home_launch_recommendation),
            "启动时更新所有订阅 打开自动更新 启动更新 自动更新订阅 仅通过代理 订阅更新方式 订阅更新连接方式 不更新 updateSubscriptionsOnLaunch subscriptionUpdateConnectionMode 优先代理 仅直连 单订阅 403"),
        DocEntry("group_subscription_advanced", "home_subscription",
            text(R.string.guide_group_subscription_advanced_title), text(R.string.guide_group_subscription_advanced_badge),
            text(R.string.guide_group_subscription_advanced_summary), text(R.string.guide_group_subscription_advanced_desc),
            text(R.string.guide_group_subscription_advanced_notes), text(R.string.guide_group_subscription_advanced_recommendation),
            "分组 设置 保留有效节点 去重 正则过滤 白名单 黑名单 User-Agent 仅连接时更新 自动更新 预设 强制解析 HWID 设备绑定 Remnawave Marzban 3X-UI 地区筛选 按地区过滤 国家 地区排除 重复节点 订阅更新方式 仅直连 仅通过代理 锁定 User-Agent OwnBox/Android/27.1"),
        // strategy_group
        DocEntry("strategy_selection_modes", "strategy_group",
            text(R.string.guide_strategy_selection_modes_title), text(R.string.guide_strategy_selection_modes_badge),
            text(R.string.guide_strategy_selection_modes_summary), text(R.string.guide_strategy_selection_modes_desc),
            text(R.string.guide_strategy_selection_modes_notes), text(R.string.guide_strategy_selection_modes_recommendation),
            "策略组 自动选择 最快最稳 按优先级顺序 故障转移 Fallback 自动切回 容错次数 层级 节点优先级 排序 balancerSelectionMode"),
        DocEntry("strategy_member_source_filter", "strategy_group",
            text(R.string.guide_strategy_member_source_filter_title), text(R.string.guide_strategy_member_source_filter_badge),
            text(R.string.guide_strategy_member_source_filter_summary), text(R.string.guide_strategy_member_source_filter_desc),
            text(R.string.guide_strategy_member_source_filter_notes), text(R.string.guide_strategy_member_source_filter_recommendation),
            "策略组 来源 分组 指定节点 已选节点 全部 标签 搜索 批量全选 混搭 过滤 正则 前置代理 落地代理 链式代理 空组 按地区筛选 按国家筛选 包含节点 排除节点 过滤地区 批量添加"),
        DocEntry("strategy_cold_start_and_probe", "strategy_group",
            text(R.string.guide_strategy_cold_start_and_probe_title), text(R.string.guide_strategy_cold_start_and_probe_badge),
            text(R.string.guide_strategy_cold_start_and_probe_summary), text(R.string.guide_strategy_cold_start_and_probe_desc),
            text(R.string.guide_strategy_cold_start_and_probe_notes), text(R.string.guide_strategy_cold_start_and_probe_recommendation),
            "冷启动 秒连 预热 流式 测速 300秒 检查间隔 故障转移 黑洞 看门狗 8秒 抗乒乓 大流量 上传 下载 隐私地址 轮换 检测超时 检测并发 检测慢 并发数 balancerProbeTimeoutSec balancerProbeConcurrency"),
        DocEntry("strategy_tolerance_and_interrupt", "strategy_group",
            text(R.string.guide_strategy_tolerance_and_interrupt_title), text(R.string.guide_strategy_tolerance_and_interrupt_badge),
            text(R.string.guide_strategy_tolerance_and_interrupt_summary), text(R.string.guide_strategy_tolerance_and_interrupt_desc),
            text(R.string.guide_strategy_tolerance_and_interrupt_notes), text(R.string.guide_strategy_tolerance_and_interrupt_recommendation),
            "容差 tolerance 30ms 50ms 0ms 切换时断开连接 断流 平滑 策略组 balancerTolerance"),
        DocEntry("strategy_traffic_balance", "strategy_group",
            text(R.string.guide_strategy_traffic_balance_title), text(R.string.guide_strategy_traffic_balance_badge),
            text(R.string.guide_strategy_traffic_balance_summary), text(R.string.guide_strategy_traffic_balance_desc),
            text(R.string.guide_strategy_traffic_balance_notes), text(R.string.guide_strategy_traffic_balance_recommendation),
            "分配流量 负载均衡 按时间轮换 按连接分散 per_connection timed_rotation balancerBalanceEnabled"),
        DocEntry("strategy_learn_from_connections", "strategy_group",
            text(R.string.guide_strategy_learn_from_connections_title), text(R.string.guide_strategy_learn_from_connections_badge),
            text(R.string.guide_strategy_learn_from_connections_summary), text(R.string.guide_strategy_learn_from_connections_desc),
            text(R.string.guide_strategy_learn_from_connections_notes), text(R.string.guide_strategy_learn_from_connections_recommendation),
            "从真实连接中学习 站点记忆 单站避让 被动学习 连续失败 清空记忆 clear_learned learn_from_connections"),
        DocEntry("strategy_monitor_console", "strategy_group",
            text(R.string.guide_strategy_monitor_console_title), text(R.string.guide_strategy_monitor_console_badge),
            text(R.string.guide_strategy_monitor_console_summary), text(R.string.guide_strategy_monitor_console_desc),
            text(R.string.guide_strategy_monitor_console_notes), text(R.string.guide_strategy_monitor_console_recommendation),
            "策略监控 自动选择统计 横幅 控制台 严格锁定 恢复自动 立即全部检查 延迟升序 策略顺位 来源订阅 分组 倒计时 中文错误"),
        // ui_notification
        DocEntry("ui_live_update_island", "ui_notification",
            text(R.string.guide_ui_live_update_island_title), text(R.string.guide_ui_live_update_island_badge),
            text(R.string.guide_ui_live_update_island_summary), text(R.string.guide_ui_live_update_island_desc),
            text(R.string.guide_ui_live_update_island_notes), text(R.string.guide_ui_live_update_island_recommendation),
            "实况通知 灵动岛 灵动胶囊 流体云 焦点通知 预设 模板 占位符 liveUpdateEnabled liveUpdatePreset 超级岛 小米 Redmi POCO HyperOS 通知不显示 country_en"),
        DocEntry("ui_notification_speed_and_group", "ui_notification",
            text(R.string.guide_ui_notification_speed_and_group_title), text(R.string.guide_ui_notification_speed_and_group_badge),
            text(R.string.guide_ui_notification_speed_and_group_summary), text(R.string.guide_ui_notification_speed_and_group_desc),
            text(R.string.guide_ui_notification_speed_and_group_notes), text(R.string.guide_ui_notification_speed_and_group_recommendation),
            "直连速度 速率更新间隔 流量统计 显示分组 通知栏 showDirectSpeed speedInterval showGroupInNotification 网速不刷新 速度通知更新间隔"),
        DocEntry("ui_notification_actions_and_lockscreen", "ui_notification",
            text(R.string.guide_ui_notification_actions_and_lockscreen_title), text(R.string.guide_ui_notification_actions_and_lockscreen_badge),
            text(R.string.guide_ui_notification_actions_and_lockscreen_summary), text(R.string.guide_ui_notification_actions_and_lockscreen_desc),
            text(R.string.guide_ui_notification_actions_and_lockscreen_notes), text(R.string.guide_ui_notification_actions_and_lockscreen_recommendation),
            "通知按钮 锁屏 通知权限 渠道 上一个 下一个 停止 重置 notificationActions notificationPermission 快捷磁贴 磁贴 收起控制中心 快速设置 collapseTilePanel"),
        DocEntry("ui_home_display_preferences", "ui_notification",
            text(R.string.guide_ui_home_display_preferences_title), text(R.string.guide_ui_home_display_preferences_badge),
            text(R.string.guide_ui_home_display_preferences_summary), text(R.string.guide_ui_home_display_preferences_desc),
            text(R.string.guide_ui_home_display_preferences_notes), text(R.string.guide_ui_home_display_preferences_recommendation),
            "落地 IP 极速 延迟 1-RTT 底部控制栏 悬浮一体 居中 右侧 经典凹槽 全部组 快捷切换 策略组摘要 链式代理摘要 节点地址 确认删除 showLandingIp showBalancerSummary showChainSummary showAllGroupsTab 显示节点流量统计 卡片流量 showProfileTraffic 底栏 停顿 侧栏手势 侧边栏 右滑 落地 IP 显示方式 仅显示国旗和归属地 不显示关闭自动查询 landingIpMode"),
        DocEntry("ui_theme_icon_scale_widget", "ui_notification",
            text(R.string.guide_ui_theme_icon_scale_widget_title), text(R.string.guide_ui_theme_icon_scale_widget_badge),
            text(R.string.guide_ui_theme_icon_scale_widget_summary), text(R.string.guide_ui_theme_icon_scale_widget_desc),
            text(R.string.guide_ui_theme_icon_scale_widget_notes), text(R.string.guide_ui_theme_icon_scale_widget_recommendation),
            "语言 改语言 切换语言 改成中文 中文 英文 换语言 語言 language 主题 夜间模式 跟随系统 字体大小 界面缩放 动效 桌面图标 快捷方式 uiScaleSettings 字体太大 界面太小 放大 自定义图标"),
        DocEntry("ui_home_wallpaper_and_search", "ui_notification",
            text(R.string.guide_ui_home_wallpaper_and_search_title), text(R.string.guide_ui_home_wallpaper_and_search_badge),
            text(R.string.guide_ui_home_wallpaper_and_search_summary), text(R.string.guide_ui_home_wallpaper_and_search_desc),
            text(R.string.guide_ui_home_wallpaper_and_search_notes), text(R.string.guide_ui_home_wallpaper_and_search_recommendation),
            "首页壁纸 壁纸 背景 图片 透明 透明度 不透明度 0% 磨砂 玻璃 裁剪 模糊 设置搜索 搜索设置 找不到开关 homeWallpaper wallpaper opacity search settings"),
        DocEntry("ui_widget", "ui_notification",
            text(R.string.guide_ui_widget_title), text(R.string.guide_ui_widget_badge),
            text(R.string.guide_ui_widget_summary), text(R.string.guide_ui_widget_desc),
            text(R.string.guide_ui_widget_notes), text(R.string.guide_ui_widget_recommendation),
            "桌面小组件 小部件 桌面组件 桌面开关 小组件不显示IP 桌面插件 2×2 4×1 4×2 桌面小工具 widget"),
        // vpn_perapp
        DocEntry("vpn_autoconnect_metered_lan", "vpn_perapp",
            text(R.string.guide_vpn_autoconnect_metered_lan_title), text(R.string.guide_vpn_autoconnect_metered_lan_badge),
            text(R.string.guide_vpn_autoconnect_metered_lan_summary), text(R.string.guide_vpn_autoconnect_metered_lan_desc),
            text(R.string.guide_vpn_autoconnect_metered_lan_notes), text(R.string.guide_vpn_autoconnect_metered_lan_recommendation),
            "自动连接 计费网络 绕过局域网 内核绕过局域网 NAS 路由器 isAutoConnect meteredNetwork bypassLan"),
        DocEntry("vpn_strict_singtun_mtu", "vpn_perapp",
            text(R.string.guide_vpn_strict_singtun_mtu_title), text(R.string.guide_vpn_strict_singtun_mtu_badge),
            text(R.string.guide_vpn_strict_singtun_mtu_summary), text(R.string.guide_vpn_strict_singtun_mtu_desc),
            text(R.string.guide_vpn_strict_singtun_mtu_notes), text(R.string.guide_vpn_strict_singtun_mtu_recommendation),
            "严格路由 sing-tun mtu 1360 1400 1420 1500 9000 分片黑洞 协议栈 strictRoute tunImplementation"),
        DocEntry("vpn_mode_inbound_auth_sharing", "vpn_perapp",
            text(R.string.guide_vpn_mode_inbound_auth_sharing_title), text(R.string.guide_vpn_mode_inbound_auth_sharing_badge),
            text(R.string.guide_vpn_mode_inbound_auth_sharing_summary), text(R.string.guide_vpn_mode_inbound_auth_sharing_desc),
            text(R.string.guide_vpn_mode_inbound_auth_sharing_notes), text(R.string.guide_vpn_mode_inbound_auth_sharing_recommendation),
            "服务模式 混合入站 2080 禁用混合入站 认证 密码 绕过名单 局域网共享 热点 客户端 实时速度 空闲 断开 刷新 switch ps5 lanSharing mixedPort"),
        DocEntry("perapp_principle_and_list", "vpn_perapp",
            text(R.string.guide_perapp_principle_and_list_title), text(R.string.guide_perapp_principle_and_list_badge),
            text(R.string.guide_perapp_principle_and_list_summary), text(R.string.guide_perapp_principle_and_list_desc),
            text(R.string.guide_perapp_principle_and_list_notes), text(R.string.guide_perapp_principle_and_list_recommendation),
            "分应用代理 白名单 黑名单 绕过 自动选择 四层 离线 Edge Telegram AI 追加 覆盖 proxyApps"),
        DocEntry("perapp_google_play_solution", "vpn_perapp",
            text(R.string.guide_perapp_google_play_solution_title), text(R.string.guide_perapp_google_play_solution_badge),
            text(R.string.guide_perapp_google_play_solution_summary), text(R.string.guide_perapp_google_play_solution_desc),
            text(R.string.guide_perapp_google_play_solution_notes), text(R.string.guide_perapp_google_play_solution_recommendation),
            "google play 商店 0% 下载 卡住 下载管理器 gms gsf vending gvt1 分应用 联动 谷歌商店 下不了 更新应用 Google Play 下载修复 Google FCM 消息推送 谷歌推送"),
        // core_routing
        DocEntry("routing_presets", "core_routing",
            text(R.string.guide_routing_presets_title), text(R.string.guide_routing_presets_badge),
            text(R.string.guide_routing_presets_summary), text(R.string.guide_routing_presets_desc),
            text(R.string.guide_routing_presets_notes), text(R.string.guide_routing_presets_recommendation),
            "自定义路由怎么设置 怎么设置自定义路由 如何设置自定义路由 自定义路由怎么用 自定义分流 微信直连 微信不走代理 路由怎么设置 分流规则一键预设 五个预设 国内应用直连 海外应用代理 中国域名规则 中国IP规则 自訂路由怎麼設定 路由预设 路由怎麼設 custom route routing presets"),
        DocEntry("core_smart_route_and_sniff", "core_routing",
            text(R.string.guide_core_smart_route_and_sniff_title), text(R.string.guide_core_smart_route_and_sniff_badge),
            text(R.string.guide_core_smart_route_and_sniff_summary), text(R.string.guide_core_smart_route_and_sniff_desc),
            text(R.string.guide_core_smart_route_and_sniff_notes), text(R.string.guide_core_smart_route_and_sniff_recommendation),
            "智能分流 国家 地区 CN 流量嗅探 SNI Host QUIC smartRouteCountry trafficSniffing"),
        DocEntry("core_quic_and_resolve", "core_routing",
            text(R.string.guide_core_quic_and_resolve_title), text(R.string.guide_core_quic_and_resolve_badge),
            text(R.string.guide_core_quic_and_resolve_summary), text(R.string.guide_core_quic_and_resolve_desc),
            text(R.string.guide_core_quic_and_resolve_notes), text(R.string.guide_core_quic_and_resolve_recommendation),
            "阻断 QUIC UDP 443 降级 TCP 解析目标地址 FakeDNS 冲突 GeoIP blockQuic resolveDestination 拦截QUIC 屏蔽QUIC UDP443"),
        DocEntry("core_ipv6_mode", "core_routing",
            text(R.string.guide_core_ipv6_mode_title), text(R.string.guide_core_ipv6_mode_badge),
            text(R.string.guide_core_ipv6_mode_summary), text(R.string.guide_core_ipv6_mode_desc),
            text(R.string.guide_core_ipv6_mode_notes), text(R.string.guide_core_ipv6_mode_recommendation),
            "IPv6 IPv4 禁用 启用 优先 仅 双栈 回退 泄露 AAAA 微信 转圈 节点 IPv6 ipv6Mode"),
        DocEntry("core_dual_net_and_concurrent", "core_routing",
            text(R.string.guide_core_dual_net_and_concurrent_title), text(R.string.guide_core_dual_net_and_concurrent_badge),
            text(R.string.guide_core_dual_net_and_concurrent_summary), text(R.string.guide_core_dual_net_and_concurrent_desc),
            text(R.string.guide_core_dual_net_and_concurrent_notes), text(R.string.guide_core_dual_net_and_concurrent_recommendation),
            "双网络加速 多路径 并发连接建立 蜂窝 Wi-Fi 风控 限流 dualNetworkAcceleration concurrentDial"),
        DocEntry("core_ruleset_srs", "core_routing",
            text(R.string.guide_core_ruleset_srs_title), text(R.string.guide_core_ruleset_srs_badge),
            text(R.string.guide_core_ruleset_srs_summary), text(R.string.guide_core_ruleset_srs_desc),
            text(R.string.guide_core_ruleset_srs_notes), text(R.string.guide_core_ruleset_srs_recommendation),
            "规则集 srs json geosite geoip GitHub Raw 原始链接 镜像 规则更新 远程规则 自动更新 间隔 下载源 rulesProvider rulesGeositeUrl rulesGeoipUrl 完整网址 编辑规则集 复制链接 共享缓存"),
        DocEntry("routing_match_order_and_logic", "core_routing",
            text(R.string.guide_routing_match_order_and_logic_title), text(R.string.guide_routing_match_order_and_logic_badge),
            text(R.string.guide_routing_match_order_and_logic_summary), text(R.string.guide_routing_match_order_and_logic_desc),
            text(R.string.guide_routing_match_order_and_logic_notes), text(R.string.guide_routing_match_order_and_logic_recommendation),
            "路由 规则 匹配 顺序 优先级 任意一条 多条件 合并 域名后缀 规则集 端口 协议 横幅 无效出站 标红 OR AND route 规则不生效 路由不生效 自定义路由 规则顺序 命中 广告拦截 未启用规则 修复规则 失效出口 直连"),
        DocEntry("protocol_mtls_and_hy2", "core_routing",
            text(R.string.guide_protocol_mtls_and_hy2_title), text(R.string.guide_protocol_mtls_and_hy2_badge),
            text(R.string.guide_protocol_mtls_and_hy2_summary), text(R.string.guide_protocol_mtls_and_hy2_desc),
            text(R.string.guide_protocol_mtls_and_hy2_notes), text(R.string.guide_protocol_mtls_and_hy2_recommendation),
            "Mieru VLESS Reality XHTTP EOF 后量子 指纹 AnyTLS mTLS 双向认证 客户端证书 私钥 Hysteria2 SHA-256 证书指纹 TUIC disableMtuDiscovery VMess Encryption 自动加密 不支持参数"),
        DocEntry("protocol_wireguard", "core_routing",
            text(R.string.guide_protocol_wireguard_title), text(R.string.guide_protocol_wireguard_badge),
            text(R.string.guide_protocol_wireguard_summary), text(R.string.guide_protocol_wireguard_desc),
            text(R.string.guide_protocol_wireguard_notes), text(R.string.guide_protocol_wireguard_recommendation),
            "WireGuard AmneziaWG AWG WG 混淆 握手 Reserved ShadowsocksR SSR MASQUE masque"),
        DocEntry("routing_actions_and_re2_editor", "core_routing",
            text(R.string.guide_routing_actions_and_re2_editor_title), text(R.string.guide_routing_actions_and_re2_editor_badge),
            text(R.string.guide_routing_actions_and_re2_editor_summary), text(R.string.guide_routing_actions_and_re2_editor_desc),
            text(R.string.guide_routing_actions_and_re2_editor_notes), text(R.string.guide_routing_actions_and_re2_editor_recommendation),
            "高级编辑器 action reject drop reply hijack-dns 正则 RE2 domain_regex 报错 panic 仅用于路由匹配 route_only 解析 PacketAddr wireguard tailscale-disco DNS 解析器 系统 DNS 远程 DNS rr_dns_server"),
        // dns_speedtest
        DocEntry("dns_remote_and_direct", "dns_speedtest",
            text(R.string.guide_dns_remote_and_direct_title), text(R.string.guide_dns_remote_and_direct_badge),
            text(R.string.guide_dns_remote_and_direct_summary), text(R.string.guide_dns_remote_and_direct_desc),
            text(R.string.guide_dns_remote_and_direct_notes), text(R.string.guide_dns_remote_and_direct_recommendation),
            "远程DNS 直连DNS 快速预设 DoH DoQ DoH3 ECH remoteDns directDns 223.5.5.5 dns.google 污染"),
        DocEntry("dns_domain_strategy", "dns_speedtest",
            text(R.string.guide_dns_domain_strategy_title), text(R.string.guide_dns_domain_strategy_badge),
            text(R.string.guide_dns_domain_strategy_summary), text(R.string.guide_dns_domain_strategy_desc),
            text(R.string.guide_dns_domain_strategy_notes), text(R.string.guide_dns_domain_strategy_recommendation),
            "域名解析策略 domain_strategy_for_remote domain_strategy_for_direct domain_strategy_for_server auto"),
        DocEntry("dns_routing_fakedns_hosts", "dns_speedtest",
            text(R.string.guide_dns_routing_fakedns_hosts_title), text(R.string.guide_dns_routing_fakedns_hosts_badge),
            text(R.string.guide_dns_routing_fakedns_hosts_summary), text(R.string.guide_dns_routing_fakedns_hosts_desc),
            text(R.string.guide_dns_routing_fakedns_hosts_notes), text(R.string.guide_dns_routing_fakedns_hosts_recommendation),
            "DNS分流 FakeDNS 假IP 0-RTT Hosts 198.18 enableDnsRouting enableFakeDns dnsHosts"),
        DocEntry("tls_fragment_antiblock", "dns_speedtest",
            text(R.string.guide_tls_fragment_antiblock_title), text(R.string.guide_tls_fragment_antiblock_badge),
            text(R.string.guide_tls_fragment_antiblock_summary), text(R.string.guide_tls_fragment_antiblock_desc),
            text(R.string.guide_tls_fragment_antiblock_notes), text(R.string.guide_tls_fragment_antiblock_recommendation),
            "TLS分片 fragment SNI 阻断 超时 reset enableTLSFragment fragmentInterval 1000ms"),
        DocEntry("observatory_speedtest_params", "dns_speedtest",
            text(R.string.guide_observatory_speedtest_params_title), text(R.string.guide_observatory_speedtest_params_badge),
            text(R.string.guide_observatory_speedtest_params_summary), text(R.string.guide_observatory_speedtest_params_desc),
            text(R.string.guide_observatory_speedtest_params_notes), text(R.string.guide_observatory_speedtest_params_recommendation),
            "测速URL 204 简单下载 超时 8000ms 3000ms 隐藏不可用节点 connectionTestURL speedTestMode speedTestTimeoutMs hideUnavailableProfiles 延迟测试超时 4秒 4000ms 单测速地址 connectionTestTimeout"),
        // advanced_tools
        DocEntry("adv_smart_auto_stop", "advanced_tools",
            text(R.string.guide_adv_smart_auto_stop_title), text(R.string.guide_adv_smart_auto_stop_badge),
            text(R.string.guide_adv_smart_auto_stop_summary), text(R.string.guide_adv_smart_auto_stop_desc),
            text(R.string.guide_adv_smart_auto_stop_notes), text(R.string.guide_adv_smart_auto_stop_recommendation),
            "智能启停 内网 自动挂起 自动恢复 软路由 CIDR gateway ip 无需位置权限 smartAutoStop smartAutoStopNetworks 自动断开 自动停止 自动暂停"),
        DocEntry("adv_network_change_wake_lock", "advanced_tools",
            text(R.string.guide_adv_network_change_wake_lock_title), text(R.string.guide_adv_network_change_wake_lock_badge),
            text(R.string.guide_adv_network_change_wake_lock_summary), text(R.string.guide_adv_network_change_wake_lock_desc),
            text(R.string.guide_adv_network_change_wake_lock_notes), text(R.string.guide_adv_network_change_wake_lock_recommendation),
            "网络变化重置连接 唤醒重置 唤醒锁 保活 息屏 切网 假死 networkChangeResetConnections wakeResetConnections acquireWakeLock"),
        DocEntry("adv_security_perf_debug", "advanced_tools",
            text(R.string.guide_adv_security_perf_debug_title), text(R.string.guide_adv_security_perf_debug_badge),
            text(R.string.guide_adv_security_perf_debug_summary), text(R.string.guide_adv_security_perf_debug_desc),
            text(R.string.guide_adv_security_perf_debug_notes), text(R.string.guide_adv_security_perf_debug_recommendation),
            "安全 不安全证书 TLS 1.2 1.3 性能优先 最近任务 日志级别 none warn debug 自定义配置 清理缓存 远程规则集缓存 重新下载 cache.db 重置设置 日志在哪 导出日志 重置"),
        DocEntry("tool_connections_monitor", "advanced_tools",
            text(R.string.guide_tool_connections_monitor_title), text(R.string.guide_tool_connections_monitor_badge),
            text(R.string.guide_tool_connections_monitor_summary), text(R.string.guide_tool_connections_monitor_desc),
            text(R.string.guide_tool_connections_monitor_notes), text(R.string.guide_tool_connections_monitor_recommendation),
            "分流连接 活跃 历史连接 300条 网速 暂停 筛选 正则 连接详情 归属 ASN 一键建规 创建规则 查看命中规则 怎么看走直连还是代理 enableConnectionsMonitor"),
        DocEntry("tool_traffic_chart", "advanced_tools",
            text(R.string.guide_tool_traffic_chart_title), text(R.string.guide_tool_traffic_chart_badge),
            text(R.string.guide_tool_traffic_chart_summary), text(R.string.guide_tool_traffic_chart_desc),
            text(R.string.guide_tool_traffic_chart_notes), text(R.string.guide_tool_traffic_chart_recommendation),
            "流量图表 波形 实时网速 曲线 切换标记 内核内存 CPU 按日期 按节点 按应用 柱状图 流量统计 traffic chart 启用流量图表 关闭流量图表 trafficHistoryEnabled"),
        DocEntry("tool_network_diagnostics", "advanced_tools",
            text(R.string.guide_tool_network_diagnostics_title), text(R.string.guide_tool_network_diagnostics_badge),
            text(R.string.guide_tool_network_diagnostics_summary), text(R.string.guide_tool_network_diagnostics_desc),
            text(R.string.guide_tool_network_diagnostics_notes), text(R.string.guide_tool_network_diagnostics_recommendation),
            "网络诊断 落地 IP AI 解锁 流媒体 ChatGPT Gemini Netflix CloudFlare"),
        DocEntry("tool_topology", "advanced_tools",
            text(R.string.guide_tool_topology_title), text(R.string.guide_tool_topology_badge),
            text(R.string.guide_tool_topology_summary), text(R.string.guide_tool_topology_desc),
            text(R.string.guide_tool_topology_notes), text(R.string.guide_tool_topology_recommendation),
            "入口落地查询 节点拓扑 更多 IP 信息 入口IP 出口IP 落地IP 地址不一样 ASN"),
        DocEntry("tool_ip_risk", "advanced_tools",
            text(R.string.guide_tool_ip_risk_title), text(R.string.guide_tool_ip_risk_badge),
            text(R.string.guide_tool_ip_risk_summary), text(R.string.guide_tool_ip_risk_desc),
            text(R.string.guide_tool_ip_risk_notes), text(R.string.guide_tool_ip_risk_recommendation),
            "IP全能查 IP 纯净度 IP风险 风险评估 黑名单 风险评分 欺诈值 IP纯净度 住宅 机房 代理标记 来源有分歧 IPPure Scamalytics ProxyCheck ip risk blacklist"),
        DocEntry("tool_speedtest", "advanced_tools",
            text(R.string.guide_tool_speedtest_title), text(R.string.guide_tool_speedtest_badge),
            text(R.string.guide_tool_speedtest_summary), text(R.string.guide_tool_speedtest_desc),
            text(R.string.guide_tool_speedtest_notes), text(R.string.guide_tool_speedtest_recommendation),
            "测试网速 网速测试 测速曲线 网速慢 上传 下载 多线程 抖动 峰值 测速历史 Speedtest Ookla Cloudflare Apple CDN"),
        DocEntry("tool_trace", "advanced_tools",
            text(R.string.guide_tool_trace_title), text(R.string.guide_tool_trace_badge),
            text(R.string.guide_tool_trace_summary), text(R.string.guide_tool_trace_desc),
            text(R.string.guide_tool_trace_notes), text(R.string.guide_tool_trace_recommendation),
            "规则匹配追踪 规则集速查 命中分流 走了什么规则 DNS查询 本地Ping 路由追踪 GeoSite GeoIP traceroute lookup"),
        DocEntry("tool_more", "advanced_tools",
            text(R.string.guide_tool_more_title), text(R.string.guide_tool_more_badge),
            text(R.string.guide_tool_more_summary), text(R.string.guide_tool_more_desc),
            text(R.string.guide_tool_more_notes), text(R.string.guide_tool_more_recommendation),
            "工具箱 更多工具 NAT STUN DNS泄漏 DNS泄露 检测 iPerf3 局域网测速 Age 加解密 文件加密"),
        DocEntry("tool_singbox_dashboard", "advanced_tools",
            text(R.string.guide_tool_singbox_dashboard_title), text(R.string.guide_tool_singbox_dashboard_badge),
            text(R.string.guide_tool_singbox_dashboard_summary), text(R.string.guide_tool_singbox_dashboard_desc),
            text(R.string.guide_tool_singbox_dashboard_notes), text(R.string.guide_tool_singbox_dashboard_recommendation),
            "仪表盘 仪表板 Clash API 9090 Zashboard Yacd MetaCubeXD 连接 规则 内存 排查 connection refused"),
        DocEntry("tool_backup_chart_stun_leak", "advanced_tools",
            text(R.string.guide_tool_backup_chart_stun_leak_title), text(R.string.guide_tool_backup_chart_stun_leak_badge),
            text(R.string.guide_tool_backup_chart_stun_leak_summary), text(R.string.guide_tool_backup_chart_stun_leak_desc),
            text(R.string.guide_tool_backup_chart_stun_leak_notes), text(R.string.guide_tool_backup_chart_stun_leak_recommendation),
            "怎么备份 如何备份 备份怎么恢复 恢复备份 工具 备份 恢复 WebDAV 坚果云 Nextcloud 换手机 迁移 导入备份 导出备份 本地备份 ZIP JSON"),
        DocEntry("tool_update", "advanced_tools",
            text(R.string.guide_tool_update_title), text(R.string.guide_tool_update_badge),
            text(R.string.guide_tool_update_summary), text(R.string.guide_tool_update_desc),
            text(R.string.guide_tool_update_notes), text(R.string.guide_tool_update_recommendation),
            "应用内更新 检查更新 软件更新 预览版 正式版 更新软件 升级 新版本 下载安装 更新失败 GitHub APK arm64 签名 校验 贡献者 关于 upgrade app update"),
        // faq
        DocEntry("faq_vpn_start", "faq",
            text(R.string.guide_faq_vpn_start_title), text(R.string.guide_faq_vpn_start_badge),
            text(R.string.guide_faq_vpn_start_summary), text(R.string.guide_faq_vpn_start_desc),
            text(R.string.guide_faq_vpn_start_notes), text(R.string.guide_faq_vpn_start_recommendation),
            "无法连接 VPN 连不上 连接失败 VPN授权 打不开VPN 没反应 授权失败 无法启动 无法开启 没有弹窗 VPN权限 连接按钮 启动失败 permission always on"),
        DocEntry("faq_wifi_failed_cellular_ok", "faq",
            text(R.string.guide_faq_wifi_failed_cellular_ok_title), text(R.string.guide_faq_wifi_failed_cellular_ok_badge),
            text(R.string.guide_faq_wifi_failed_cellular_ok_summary), text(R.string.guide_faq_wifi_failed_cellular_ok_desc),
            text(R.string.guide_faq_wifi_failed_cellular_ok_notes), text(R.string.guide_faq_wifi_failed_cellular_ok_recommendation),
            "wifi 流量 机场 更新订阅 失败 测速失败 连接失败 dns 污染 宽带 拦截 旁路由 udp faq 无线网 无线网络 订阅更新失败 订阅失败 无法更新订阅"),
        DocEntry("faq_connected_no_internet", "faq",
            text(R.string.guide_faq_connected_no_internet_title), text(R.string.guide_faq_connected_no_internet_badge),
            text(R.string.guide_faq_connected_no_internet_summary), text(R.string.guide_faq_connected_no_internet_desc),
            text(R.string.guide_faq_connected_no_internet_notes), text(R.string.guide_faq_connected_no_internet_recommendation),
            "连上 上不去网 打不开 网页打不开 网站打不开 无法上网 已连接但无法上网 打不开网页 能连接不能上网 时间差 60秒 落地ip 订阅过期 分应用 校准时间 TLS 证书校验失败 握手失败 卡死 faq 没网 不能上网 连上没网 已連線卻無法上網 连上了没网 能连不能用 无法上网 网页打不开 打不开网页 只有部分应用 連上沒網 no internet"),
        DocEntry("faq_push_delay_background", "faq",
            text(R.string.guide_faq_push_delay_background_title), text(R.string.guide_faq_push_delay_background_badge),
            text(R.string.guide_faq_push_delay_background_summary), text(R.string.guide_faq_push_delay_background_desc),
            text(R.string.guide_faq_push_delay_background_notes), text(R.string.guide_faq_push_delay_background_recommendation),
            "微信 qq 推送 延迟 消息 收不到 息屏 断网 杀后台 电池优化 唤醒锁 wakelock faq 熄屏断开 锁屏断网 后台掉线 消息延迟 断开连接 耗电"),
        DocEntry("faq_balancer_interval_tolerance", "faq",
            text(R.string.guide_faq_balancer_interval_tolerance_title), text(R.string.guide_faq_balancer_interval_tolerance_badge),
            text(R.string.guide_faq_balancer_interval_tolerance_summary), text(R.string.guide_faq_balancer_interval_tolerance_desc),
            text(R.string.guide_faq_balancer_interval_tolerance_notes), text(R.string.guide_faq_balancer_interval_tolerance_recommendation),
            "策略组 检查间隔 300秒 切换容差 30ms 50ms 怎么设 调优 推荐值 balancerInterval balancerTolerance"),
        DocEntry("faq_port_conflict", "faq",
            text(R.string.guide_faq_port_conflict_title), text(R.string.guide_faq_port_conflict_badge),
            text(R.string.guide_faq_port_conflict_summary), text(R.string.guide_faq_port_conflict_desc),
            text(R.string.guide_faq_port_conflict_notes), text(R.string.guide_faq_port_conflict_recommendation),
            "端口冲突 端口占用 address already in use 绑定失败 2080 9090 无法启动 mixedPort faq"),
        DocEntry("faq_webdav_sync_failed", "faq",
            text(R.string.guide_faq_webdav_sync_failed_title), text(R.string.guide_faq_webdav_sync_failed_badge),
            text(R.string.guide_faq_webdav_sync_failed_summary), text(R.string.guide_faq_webdav_sync_failed_desc),
            text(R.string.guide_faq_webdav_sync_failed_notes), text(R.string.guide_faq_webdav_sync_failed_recommendation),
            "WebDAV 备份 同步 失败 坚果云 Nextcloud 授权密码 401 403 url 斜杠 faq"),
    )

    private val byCategory = entries.groupBy { it.categoryId }

    // Normalize each field once. Category names are useful for narrowing a query,
    // but should never outrank a matching article title.
    private class SearchEntry(val entry: DocEntry, category: DocCategory) {
        private val title = normalize(entry.title)
        private val aliases = normalize(entry.keywords)
        private val summary = normalize(entry.summary + " " + entry.badge)
        private val section = normalize(category.chipLabel + " " + category.headerTitle)
        private val passages = listOf(entry.desc, entry.notes, entry.recommendation)
            .flatMap { it.replace("\\n", "\n").lines() }.map { it to normalize(it) }

        fun match(tokens: List<String>, phrase: String): Pair<Int, DocListItem.Entry>? {
            var score = when {
                title == phrase -> 100
                phrase in title -> 30
                phrase in aliases -> 12
                ' ' in phrase && passages.any { phrase in it.second } -> 9
                else -> 0
            }
            var excerpt: String? = null
            for (word in tokens) {
                score += when {
                    word in title -> 9
                    word in summary -> 6
                    else -> {
                        val passage = passages.firstOrNull { word in it.second }
                        if (excerpt == null && passage != null) {
                            val start = (passage.first.indexOf(word, ignoreCase = true) - 12).coerceAtLeast(0)
                            excerpt = if (start == 0) passage.first else "…" + passage.first.substring(start)
                        }
                        when {
                            word in aliases -> 5
                            passage != null -> 3
                            word in section -> 1
                            else -> return null
                        }
                    }
                }
            }
            return score to DocListItem.Entry(entry, excerpt)
        }
    }

    private val index by lazy {
        categories.flatMap { category ->
            byCategory.getValue(category.id).map { SearchEntry(it, category) }
        }
    }

    fun filter(categoryId: String, query: String): List<DocListItem> {
        val normalized = normalize(query)
        val phrase = normalized.replace(questionWords, "").trim().ifBlank { normalized }
        if (phrase.isEmpty()) return buildList {
            for (category in categories) {
                if (categoryId != CATEGORY_ALL && categoryId != category.id) continue
                add(DocListItem.Header(category))
                byCategory.getValue(category.id).forEach { add(DocListItem.Entry(it)) }
            }
        }
        fun search(input: String): List<DocListItem.Entry> {
            val words = input.split(' ').distinct()
            return index.mapNotNull {
                if (categoryId == CATEGORY_ALL || it.entry.categoryId == categoryId) it.match(words, input) else null
            }.sortedByDescending { it.first }.map { it.second }
        }
        return search(phrase).ifEmpty {
            val terms = normalize(phrase.replace(instructions, " "))
            if (terms.isBlank() || terms == phrase) emptyList() else search(terms)
        }
    }
}
