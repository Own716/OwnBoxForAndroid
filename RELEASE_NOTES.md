# OwnBox for Android v26.12.12.40-preview

## 修复纯 IP 远程规则集误写入 DNS 规则的问题

感谢 @Jamfly 在 [#139](https://github.com/Own716/OwnBoxForAndroid/issues/139) 中提供详细的配置对照与日志定位。

- 识别已下载或本地导入的 `.srs` / `.json` 规则集内容：纯 IP 规则集仅用于路由分流，不再写入 `dns.rules`，修复缓存后二次连接报错以及首次热重载不生效的问题；同时包含域名与 IP 的混合规则集仍保留 DNS 匹配。
- 完善未下载前的远程规则集路径与文件名识别，支持 `/ip/`、`/ipcidr/`、`*-ip.srs` 等常见命名规范，并避免误判 `non_ip`、`domainset`、`noip` 以及文件名含 `ip` 子串（如 `wikipedia`、`vip`、`stripe`）的域名规则集。
- 内核启动前自动检查并清理 `dns.rules` 中误引用的纯 IP 规则集（若某条 DNS 规则仅引用纯 IP 规则集则整条移除），兼容旧配置与自定义配置。

