# OwnBox for Android v26.12.12.51-preview

## 修复未连接 VPN 时部分机型测速误报 protect_path 不可用与测速监听泄漏

- **修复断开 VPN 时误判 `protect_path` 失败**：在部分 Android 17 / ColorOS 多网卡或存在其他 VPN 通道的设备上，`ConnectivityManager.allNetworks` 会返回权限受限（`caps == null`）的底层网络或非 OwnBox 的 VPN，导致 `maySkipProtect()` 误判为 OwnBox 自身 VPN 正在运行，进而使未连接状态下的节点延迟测试、工具箱直连检测与 Hysteria 2 证书指纹获取全部秒报 `protect fd via protect_path: failed to connect: no such file or directory`。现改用由 `:bg` 进程 `VpnService` 在 TUN 活跃期间持有的跨进程内核文件锁（`OwnBoxVpnLease`）结合 OwnBox 自身服务状态进行精准判断，保留运行期防回环保护并在 `:bg` 异常退出后由内核自动释放锁以实现自愈。
- **修复测速结束后默认网络监听器泄漏**：`interfaceMonitor` 跨 JNI 传入 Kotlin 时每次生成不同的 gomobile 代理对象，导致 `DefaultNetworkListener.stop()` 无法移除已关闭的测速监听并在后台持续残留回调。现为 `InterfaceUpdateListener` 增加稳定 `MonitorId()` 与关闭拦截标志，改为按稳定 ID 注册/注销监听并在关闭后屏蔽延迟回调。

本次沿用官方 sing-box v1.15.0-beta.5，未修改官方内核源码。
