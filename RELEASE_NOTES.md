# OwnBox for Android v26.12.12.85-preview

## 订阅报错提示与空分组按钮排版修复

- **明确 V2Ray/Xray JSON 订阅报错提示**：当订阅返回暂不支持的 V2Ray/Xray JSON 配置（`outbounds` 中含 `protocol` 字段但缺少 sing-box 所需的 `type` 字段）时，不再只显示晦涩的 `(outbounds, item 1)`，而是直接提示需改用 Clash、sing-box 或通用订阅链接（或切换对应的 User-Agent）。继续保留原有分组保护与严格校验，也不改动原有 User-Agent 请求逻辑。
- **修复空分组页英文按钮拦腰断词**：关闭空分组页「导入订阅」「添加节点」按钮的全大写回退并禁用自动连字符，同时优化 `AdaptiveActionRow` 的宽度测量与断词检测，避免英文/俄文/韩文等按钮在窄屏或大字号下出现 `IMPORT / SUBSCRIPTIO / N` 这类单词中途断行，空间不足时自动改为上下堆叠。

