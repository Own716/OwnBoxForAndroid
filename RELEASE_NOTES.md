# OwnBox for Android v26.12.12.54-preview

## 修复 Reality/AnyTLS 兼容解析与测速面板旋转消失

- **增强 VLESS Reality 握手自适应回退与指纹别名兼容**：在保留首包优先路径的前提下，支持对握手子预算超时（如部分移动网络丢弃大包 `X25519MLKEM768` ClientHello）自动回退至紧凑模式并记忆节点策略；对无 MLKEM 的 uTLS 指纹（如 `ios`/`edge`/`android`/`qq`/`360`/`randomized`）或旧 `ClientVer` 在遭遇 `reality verification failed` 时自动切换至携带 `X25519MLKEM768` 与新版 `ClientVer (26.10.0)` 的 Chrome 握手；同时兼容归一化 `chrome120`/`firefox120`/`safari16`/`*_auto` 等常见指纹别名，并补充 `MlkemEcdhe` 密钥兜底。
- **修复 Clash YAML 纯数字字段被类型转换问题**：解析 Clash 订阅时强制保护 `short-id`、`password`、`uuid`、`public-key`、`sni` 等字符串字段为原始文本（保留空值 `null` 与 `port`/`skip-cert-verify`/`support-x25519mlkem768` 等非字符串字段语义），避免未加引号的纯数字或科学计数法 `short-id`（如 `01234567`、`1234e5`）丢失前导零或变形。
- **补全 AnyTLS 链接与 Clash YAML 解析**：修复 `anytls://` 链接密码包含冒号 `:` 时被截断的问题，兼容 `peer`/`servername`、`allowInsecure`/`skip-cert-verify`、`alpn`、`fingerprint` 别名及导出回环；Clash YAML `anytls` 补充 `servername`、`reality-opts` 嵌套块解析与 `global-client-fingerprint` 回填。
- **修复屏幕旋转时测速悬浮窗消失（#142）**：将 `LatencyTest` 从 `ConfigurationFragment` 内部类解耦为宿主无关会话控制器，横竖屏翻转重建主页后自动无缝恢复进行中或已完成（含已冻结用时与展开状态）的测速悬浮面板；后台测速再次点击同分组直接召回面板不再误杀重测；横屏/宽屏下限制面板最大宽度为 `560dp` 并水平居中。

本次沿用官方 sing-box v1.15.0-beta.6，未修改官方内核源码。
