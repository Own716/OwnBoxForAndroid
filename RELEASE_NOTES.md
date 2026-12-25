# OwnBox for Android v26.12.12.58-preview

## 修复代理路由 DNS 解析器默认项文案显示（#143）

- **默认项文案随实际 FakeDNS 状态如实显示**：自定义路由编辑页复用 `shouldUseFakeDns` 判断当前是否真正启用 FakeDNS（同时覆盖全局关闭 FakeDNS 与仅代理模式），代理/指定节点规则的默认项在 FakeDNS 生效时显示 `跟随默认（FakeDNS）`，未生效时显示 `跟随默认（远程 DNS）`。
- **保持界面结构一致与配置不丢失**：不隐藏、不置灰下拉项，也不清空用户已保存的 `dns-remote` 选项，重新开启 FakeDNS 后配置依然生效。
- **兼容性说明**：0 底层路由/DNS 逻辑改动，0 数据库改动；本次沿用官方 sing-box v1.15.0-beta.6，未修改官方内核源码。
