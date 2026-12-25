# OwnBox for Android v26.12.12.53-preview

## 跟进官方 sing-box 内核至 v1.15.0-beta.6

- **升级官方内核**：将内置官方 `sing-box` 内核从 `v1.15.0-beta.5` 升级至 `v1.15.0-beta.6`（同步更新 `sing-tailscale` / `sing-ffi` 依赖）。
- **上游安全与稳定性修复**：包含 Clash API 与 Web Bridge 的 WebSocket Origin 安全校验（OwnBox 默认未限制 `access_control_allow_origin`，默认按 `*` 放行，兼容现有外部面板与 WebView）、Tailscale 控制通道 `TLSConfig.Clone()` 并发安全修复，以及 SSM API 用户列表稳定排序修复。
- **兼容性说明**：与 `v1.15.0-beta.5` 相比无配置或接口破坏性变更，0 官方内核源码修改，0 UI 改动。

本次沿用官方 sing-box v1.15.0-beta.6，未修改官方内核源码。
