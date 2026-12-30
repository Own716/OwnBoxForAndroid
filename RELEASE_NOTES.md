# OwnBox for Android v26.12.12.87-preview

## 默认订阅 User-Agent 更新与预设列表统一

- **默认订阅 User-Agent 更新为 `OwnBox/Android/27.1 (Prefer ClashMeta Format)`**：保留 `ClashMeta` 格式兼容标识，方便机场识别客户端同时维持主流面板兼容性。已手动修改或锁定 User-Agent 的用户配置保持不变，不会被覆盖。
- **自动兜底回退链优化**：移除兜底重试列表中的旧版 `NekoBox/Android/1.4.2 (Prefer ClashMeta Format)`，请求失败或解析不到节点时直接回退至 `ClashMetaForAndroid/2.11.5.Meta` 及后续常见客户端标识。
- **统一并清理全局与单订阅 User-Agent 预设列表**：两处下拉预设共用同一份列表（依次为 `OwnBox/Android/27.1 (Prefer ClashMeta Format)`、`ClashMetaForAndroid/2.11.5.Meta`、`clash-meta`、`v2rayNG/1.9.39`、`v2rayN/7.8.2`、`sing-box/1.15.0`、`Throne/1.0.0`、`Surge`），移除旧版 `NekoBox` 与重复的 `sing-box/1.14` 预设，单订阅弹窗现在也能直接切换 `ClashMetaForAndroid` 和 `v2rayNG`。
