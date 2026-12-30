# OwnBox for Android v26.12.12.88-preview

## 修复自定义路由 FakeDNS 下 GeoIP/IP 规则不生效与追踪偏差 (#153)

- **自定义路由按需自动解析公网 IP/GeoIP 规则**：在开启 FakeDNS 且未开启全局「解析目标地址」时，若自定义路由包含 `geoip:*`、公网 `ip_cidr` 或 IP 类型规则集且前方没有手动 `resolve` 规则，将在第一条公网 IP 规则前自动插入 `resolve`（`route_only = true`）。像 `geosite:cn` 命中的域名仍直接直连不额外解析，未收录进 `geosite:cn` 的国内站点也能正确解析真实 IP 并命中 `geoip:cn` 走直连；若前方已手写 `resolve` 规则或仅含 `ip_is_private` / `geoip:private`，则保持原样不重复插入。
- **修复「规则匹配追踪」在 FakeDNS 下的误导结果**：此前追踪工具会在匹配前无条件提前解析域名，导致实际因 FakeDNS 缺少 `resolve` 而跳过的 `geoip` 规则被误显示为已命中。现已改为仅在关闭 FakeIP 或真正匹配到 `resolve` 规则时才解析域名，未解析时明确标注 `no-ip`，与内核真实行为保持一致。
