# OwnBox for Android v26.12.12.41-preview

## 升级官方 sing-box 内核至 v1.15.0-beta.5

- 升级官方 `sing-box` 内核至 `v1.15.0-beta.5`（同步带入 `sing-wireguard` 迁移、WireGuard Android TUN 防回环与 UDP 性能改进，以及 TUN、VLESS Vision、QUIC/HTTP3、FakeIP 和 DNS 缓存等多项修复）。
- 适配 `v1.15.0-beta.5` 参数化出站引用（Tag Options / `OutboundReference`）：`selector`、`urltest`、`loadbalance`、`autoselect`（含 `tiers`）、VLESS XHTTP、配置清洗（含 WireGuard peer-0 别名规范化）、`uTLS` 指纹隔离、路由追踪、远程规则集与拓扑日志均已兼容对象形式引用（支持多 Peer WireGuard 出口按标签选择）；并补齐 `sniff_override` 对 `References()`、`IPOnly()` 与 `ParameterizedOutbound`/`FlowOutbound` 的透传处理。
- 适配 WireGuard `peers[].allowed_ips` 废弃：默认生成的单 Peer WireGuard 端点不再输出已废弃的 `allowed_ips` 字段，避免触发 sing-box 1.15 废弃警告（仍兼容解析旧配置）。

