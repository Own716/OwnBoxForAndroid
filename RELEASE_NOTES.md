# OwnBox for Android v26.12.12.52-preview

## 解耦底栏即时测速与策略组内部延迟统计

- **移除底栏单次测速回写策略组延迟**：点击主页底栏握手延迟（`StatsBar` -> `Libcore.urlTest()`）不再把单次瞬时延迟回写进 `AutoSelect`、`URLTest` 和 `LoadBalance` 的成员延迟、检测时间戳、历史缓存与本地持久化状态，避免偶发抖动打乱策略组同轮排名或干扰选路与容差切换决策。
- **保留切换后缓存失效保护**：保留 `urlTest()` 按真实叶子节点 `leafTag` 绑定长连接缓存及策略组切换/锁定后立即淘汰旧连接的机制，确保底栏测速仍始终指向当前实际出口；顶部策略横幅、策略组卡片与「自动选择统计」统一只展示策略组本轮测评结果。
- **清理冗余刷新触发**：底栏测速完成后不再触发 `refreshActiveStrategyStatus()`，并移除无用的 `RecordExternalLatency`、`ExternalLatencyRecorder`、`SameProbeHost` 等接口。

本次沿用官方 sing-box v1.15.0-beta.5，未修改官方内核源码。
