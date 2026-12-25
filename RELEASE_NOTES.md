# OwnBox for Android v26.12.12.55-preview

## 优化域名型直连与订阅 DNS 的静态引导解析（#143）

- **直连与订阅 DNS 优先复用 `DNS Hosts`**：此前 `dns-direct` 固定使用系统 DNS（`dns-local`）解析域名型直连加密 DNS（如 `quic://dns.alidns.com`、`https://doh.pub/dns-query` 或自定义域名），未复用已有的内置静态引导表与用户「DNS Hosts」。现统一由 `resolveDnsServerDomainResolver` 按当前 IPv6 模式自动匹配 `dns-hosts`（`dns-direct`、`dns-remote` 与订阅自定义 DNS `dns-sub-*` 均走同一逻辑），仅在未命中或无兼容地址族（如纯 IPv6 网络下仅有 IPv4 映射）时安全回退至 `dns-local` / `dns-direct`。
- **统一 DNS Hosts 域名大小写归一化**：自定义 `DNS Hosts` 与远程 DNS 域名查表统一按小写归一化，避免大小写混合域名无法命中静态引导。
- **兼容性说明**：0 新增 UI 设置项，默认纯 IP 直连 DNS（`https://223.5.5.5/dns-query`）行为保持不变。

本次沿用官方 sing-box v1.15.0-beta.6，未修改官方内核源码。
