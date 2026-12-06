# OwnBox for Android v26.12.1.27-preview

### 【升级内置 sing-box 内核至 v1.15.0-alpha.17】

- **同步官方 sing-box v1.15.0-alpha.17 内核及底层依赖**：
  - 修复 AnyTLS 会话控制帧写超时竞态问题，提升高并发与弱网场景下的连接稳定性；
  - 优化 `sing-quic` 错误包装逻辑，避免非正常关闭类 QUIC 错误被误判为普通关闭，提升异常识别准确度；
  - 同步 HTTP/2 客户端初始化修复、`LazyConn` 握手完善、TLS `HelloRetryRequest` 后分片修复、UDP 批处理与入站 Socket 缓冲区优化，以及 Tailscale v1.106.3 更新。
