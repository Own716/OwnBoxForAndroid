# OwnBox for Android v26.12.12.56-preview

## 修复唤醒锁 Wi-Fi 保活并补充电池优化引导

- **升级 Android 10+ Wi-Fi 保活锁并统一释放生命周期**：将 `VpnService` 原先使用的已废弃 `WIFI_MODE_FULL_HIGH_PERF` 在 Android 10（API 29）及以上升级为 `WIFI_MODE_FULL_LOW_LATENCY`（异常时自动回退旧模式）；抽取 `WakeLockHelper` 统一管理 CPU 与 Wi-Fi 唤醒锁的防重入获取及安全释放，补全 `ProxyService` 的 Wi-Fi 锁与 `BaseService.lateInit()`、`killProcesses()`、`onDestroy()` 释放链路，避免重复申请泄漏或异常退出报错。
- **优化「获取唤醒锁」说明并补充电池优化引导**：保留原开关标题不变，更新多语言说明为清晰的息屏持续保活与耗电提示；开启开关时若尚未加入系统「忽略电池优化」，自动弹窗引导一键跳转设置（含多层 Intent 回退兼容不同 ROM）。
- **兼容性说明**：0 新增开关，默认保持关闭；本次沿用官方 sing-box v1.15.0-beta.6，未修改官方内核源码。
