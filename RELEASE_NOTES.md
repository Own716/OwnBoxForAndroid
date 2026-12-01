# OwnBox for Android v26.12.1.1-preview

### 【升级 sing-box v1.15.0-alpha.16 核心】

- **同步升级至最新官方内核（v1.15.0-alpha.16）及配套协议库**：
  - 修复 TCP / TLS 加密 DNS 复用失效连接导致的卡死问题，新增多路复用 DNS 保活协商，改用更稳妥的 FakeIP 同步批量持久化机制并在切网重置时保留有效本地 DNS；
  - 修复无关默认网卡变化误触发网络重置的问题，减少切网与待机时的无故断流；
  - 修复 uTLS 指纹 ALPS 扩展不匹配、AnyTLS 控制帧写入超时并发竞争、Hysteria 2 Brutal 发包节拍及多路复用会话拨号泄漏，并优化 VMess、ShadowTLS、Snell、Shadowsocks 与 SOCKS 传输细节。
- **完整保留全部扩展协议与定制功能**：保留内置 Mieru、Juicity、VLESS + XHTTP、AnyTLS、智能自动选择策略组、持久化记忆与零拷贝吞吐加速等全部功能。
