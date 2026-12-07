# 部署、验收与回滚 / Deployment, Verification & Rollback

[中文](#中文) | [English](#english)

## 中文

本文档适用于已安装 [**ScriptAgent4MindustryExt（SA4）**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt)（开发验证版本 `3.2.1-allInOne`）的标准 [**MindustryX**](https://github.com/TinyLake/MindustryX) 无头服务端。插件仅读写 `config/scripts/` 下的两个文件与运行时临时目录，**不会触碰 `config/maps|saves|mods|settings.bin`**。

### 一、前置依赖与下载

| 组件 | 是否必需 | 说明 | 
| ----- | ----- | ----- | 
| [**MindustryX**](https://github.com/TinyLake/MindustryX) | 必需 | 标准 MindustryX 无头服务端（Mindustry v160.8 基线及之后版本） | 
| [**ScriptAgent4MindustryExt（SA4）**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt) | 必需 | 用于加载 `netopt.kts` 与插件 JAR（开发验证版本 `3.2.1-allInOne`） | 
| [**mdtx-narrowband-client**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) | 可选 | 客户端轻量 Mod；安装后自动启用 V2 协同协议，未安装仍可正常进服 | 

前往 [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases%2Flatest) 下载：

| 附件 | 说明 | 
| ----- | ----- | 
| `mdtx-netopt-1.1.0.jar` | 插件 JAR，内置 Linux x86_64 / Linux ARM64 / Windows x86_64 原生库 | 
| `netopt.kts` | ScriptAgent4MindustryExt（SA4）加载脚本 | 
| `mdtx-netopt-source-1.1.0.tar.gz` | 完整对应源码（Java + C++20 + 构建脚本），GPL-3.0 合规 | 
| `SHA256SUMS` | 附件 SHA-256 校验和 | 

> 二进制产物与源码包仅通过 [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases) 分发，不提交至 Git 仓库。

### 二、首次部署

目录结构：

```
服务端根目录/
└── config/
    └── scripts/
        ├── netopt.kts
        └── libs/
            └── mdtx-netopt-<VERSION>.jar

```

1. 将插件 JAR 上传至 `config/scripts/libs/`，将 `netopt.kts` 上传至 `config/scripts/`。

2. 校验文件完整性（推荐）：

   ```
   cd config/scripts/libs
   sha256sum -c mdtx-netopt-<VERSION>.jar.sha256
   
   ```

3. 在服务端控制台加载插件：

   ```
   sa load netopt      # 首次加载
   sa reload netopt    # 后续热重载
   netopt status
   
   ```

> **远程导入**：可将 `netopt.kts` 中的 `@file:Import` 修改为 HTTPS URL 并附带 `#sha256=...` 校验（详见脚本头部示例）。

### 三、验收标志

加载成功后，控制台将输出以下日志（顺序可能略有差异）：

```
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v<version> (mode=full, native=true, serializerHooked=true)

```

`netopt status` 输出应满足：

* `enabled=true`

* `serializerHooked=true`

* `native=true`（若为 `false`，请参考下方排查表）

* 玩家在线期间，`v2Clients` 随 V2 客户端进图增加，`v2Frames` 持续增长

* `saved(...)` 各项计数持续增长

### 四、热重载与运行时模式切换

`netopt` 命令需要 `mdtx.netopt.admin` 权限（服务端控制台默认拥有）：

```
sa reload netopt                      # 重新加载脚本与 JAR（完整执行 disable → enable）
netopt status                         # 查看运行状态与节省统计
netopt mode <full|lossless|v2only|off>

```

| 模式 | 行为 | 
| ----- | ----- | 
| `full`（默认） | 原生 LZ4-HC6 序列化器 + Plan / State / Block 去重 + V2 协同协议 | 
| `lossless` | 原生 LZ4-HC6 序列化器 + 无损 Plan / Block 去重（不启用 V2，不做 State 去重） | 
| `v2only` | 原生 LZ4-HC6 序列化器 + 仅启用 V2 协同协议 | 
| `off` | 旁路全部优化逻辑（序列化器仍保持挂载，但改为直通） | 

`sa reload` 为安全闭环流程：先执行 `disable()`（恢复原序列化器、反注册全部监听器、通知客户端回退），再执行 `enable()`。反复重载不会导致监听器累积或原生库文件残留。

### 五、升级

1. 上传新版本 `config/scripts/libs/mdtx-netopt-<新版本>.jar`（建议保留旧版本 JAR 以便回滚）。

2. 同步更新 `netopt.kts` 中 `@file:Import` 引用的文件名。

3. 执行 `sa reload netopt`，并通过 `netopt status` 核对版本号。

### 六、回滚

| 场景 | 操作 | 
| ----- | ----- | 
| 临时关闭优化 | 执行 `netopt mode off` | 
| 完全卸载插件 | 移除 `netopt.kts`（或使用 ScriptAgent 卸载 / 禁用）后执行 `sa reload netopt`；也可先将 `netopt.kts` 置为空脚本再执行 `sa reload` 以触发 `onDisable` | 
| 回退至旧版本 JAR | 恢复旧版本 JAR 及 `netopt.kts` 中对应的 `@file:Import` 行，再执行 `sa reload netopt` | 
| 疑似由插件引发异常 | 通过 `sa reload` 卸载插件后继续观察；若异常依旧，则与本插件无关 | 

`disable()` 会向所有活跃 V2 客户端发送 `v2:off` 及 1 帧空实体快照，**不会导致 20 秒超时断连**。

### 七、故障排查

| 现象 | 原因与处理 | 
| ----- | ----- | 
| `netopt` 命令不存在 | ScriptAgent 未扫描到 `netopt.kts`：确认文件位于 `config/scripts/`，执行 `sa reload netopt`（或先执行 `sa scan`） | 
| 日志出现 `Native acceleration unavailable (...)` | 运行平台不在内嵌矩阵中（macOS / 非 x86_64 或 ARM64）、系统禁止临时目录执行，或设置了 `mdtx.native.enabled=false`；已自动回退至纯 Java，功能正常 | 
| `serializerHooked=false` | 序列化器反射替换失败（通常因 MindustryX 版本更新导致字段名变化）；请附完整日志提交 Issue | 
| `javaFallback` 持续增长 | 原生库加载后不可用（如 ABI 不匹配），请检查日志中是否出现 `Native C++20 ... active` | 
| V2 客户端带宽无改善 | 确认服务端处于 `mode=full` 或 `v2only`，且客户端日志出现 `[V2] Server acknowledged V2 protocol` | 

### 八、生产建议

* 首次上线建议先以 `netopt mode lossless` 运行一段时间，确认稳定后再切换至 `full`。

* 变更前后各执行一次 `netopt status` 并留存日志，便于量化对比带宽节省效果。

* 插件不破坏原版协议兼容性，可在任意时刻通过 `sa reload` 回退，无需重启服务端。

<a id="english"></a>

## English

This guide applies to standard [**MindustryX**](https://github.com/TinyLake/MindustryX) headless servers running [**ScriptAgent4MindustryExt (SA4)**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt) (verified on `3.2.1-allInOne`). The plugin only reads/writes its two files under `config/scripts/` and a runtime temp directory—it **never touches `config/maps|saves|mods|settings.bin`**.

### 1. Prerequisites & Downloads

| Component | Required | Notes | 
| ----- | ----- | ----- | 
| [**MindustryX**](https://github.com/TinyLake/MindustryX) | Yes | Standard MindustryX headless server (Mindustry v160.8 baseline or newer) | 
| [**ScriptAgent4MindustryExt (SA4)**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt) | Yes | Script loader for `netopt.kts` and the plugin JAR (verified on `3.2.1-allInOne`) | 
| [**mdtx-narrowband-client**](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) | Optional | Lightweight client mod enabling the V2 protocol; vanilla clients connect normally without it | 

Download from [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases%2Flatest):

| Asset | Description | 
| ----- | ----- | 
| `mdtx-netopt-1.1.0.jar` | Plugin JAR bundling Linux x86_64, Linux ARM64, and Windows x86_64 native libraries | 
| `netopt.kts` | ScriptAgent4MindustryExt (SA4) loader script | 
| `mdtx-netopt-source-1.1.0.tar.gz` | Complete corresponding source bundle (Java + C++20 + build scripts), GPL-3.0 compliant | 
| `SHA256SUMS` | SHA-256 checksums for the release assets | 

> Binaries and source bundles are distributed exclusively via [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases) and are not committed to Git.

### 2. Initial Deployment

Directory layout:

```
<server-root>/
└── config/
    └── scripts/
        ├── netopt.kts
        └── libs/
            └── mdtx-netopt-<VERSION>.jar

```

1. Upload the plugin JAR to `config/scripts/libs/` and `netopt.kts` to `config/scripts/`.

2. Verify checksum (recommended):

   ```
   cd config/scripts/libs
   sha256sum -c mdtx-netopt-<VERSION>.jar.sha256
   
   ```

3. Load the plugin in the server console:

   ```
   sa load netopt      # First-time load
   sa reload netopt    # Subsequent hot-reloads
   netopt status
   
   ```

> **Remote Import**: You may change `@file:Import` in `netopt.kts` to an HTTPS URL with `#sha256=...` verification (see the example in the script header).

### 3. Verification

On a successful load, the console logs (order may vary slightly):

```
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v<version> (mode=full, native=true, serializerHooked=true)

```

Verify `netopt status` shows:

* `enabled=true`

* `serializerHooked=true`

* `native=true` (if `false`, see Troubleshooting below)

* With players online, `v2Clients` increments as V2 clients join and `v2Frames` increases steadily

* `saved(...)` counters increase steadily

### 4. Hot-Reload & Live Mode Switching

The `netopt` command requires the `mdtx.netopt.admin` permission (granted to the server console by default):

```
sa reload netopt                      # Reload script & JAR (clean disable -> enable cycle)
netopt status                         # Inspect status and savings counters
netopt mode <full|lossless|v2only|off>

```

| Mode | Behavior | 
| ----- | ----- | 
| `full` (default) | Native LZ4-HC6 serializer + Plan / State / Block deduplication + V2 protocol | 
| `lossless` | Native LZ4-HC6 serializer + lossless Plan / Block deduplication (no V2, no State deduplication) | 
| `v2only` | Native LZ4-HC6 serializer + V2 protocol only | 
| `off` | Bypasses all optimizations (serializer stays hooked in passthrough mode) | 

`sa reload` performs a clean lifecycle cycle: `disable()` restores the original serializer, unregisters all listeners, and notifies V2 clients to fall back, followed by `enable()`. Repeated reloads do not leak listeners or temp native libraries.

### 5. Upgrading

1. Upload the new `config/scripts/libs/mdtx-netopt-<NEW_VERSION>.jar` (keep the previous JAR for rollback if desired).

2. Update the filename in `@file:Import` inside `netopt.kts`.

3. Run `sa reload netopt` and verify the version via `netopt status`.

### 6. Rollback

| Scenario | Action | 
| ----- | ----- | 
| Temporarily disable optimizations | Run `netopt mode off` | 
| Fully uninstall the plugin | Remove `netopt.kts` (or disable/unload via ScriptAgent) and run `sa reload netopt`; alternatively, replace `netopt.kts` with an empty script before `sa reload` to trigger `onDisable` | 
| Revert to a previous JAR | Restore the previous JAR and its `@file:Import` line in `netopt.kts`, then run `sa reload netopt` | 
| Suspected plugin-related issue | Unload via `sa reload` and observe; if the issue persists, it is unrelated to the plugin | 

`disable()` sends `v2:off` plus one empty entity snapshot frame to all active V2 clients, **preventing 20-second snapshot timeout disconnects**.

### 7. Troubleshooting

| Symptom | Cause & Resolution | 
| ----- | ----- | 
| `netopt` command not found | ScriptAgent has not scanned `netopt.kts`: confirm it is in `config/scripts/` and run `sa reload netopt` (or `sa scan` first) | 
| Log shows `Native acceleration unavailable (...)` | Unsupported platform (e.g., macOS / non-x86_64/ARM64), no-exec temp directory, or `-Dmdtx.native.enabled=false`; automatically falls back to pure Java with full functionality | 
| `serializerHooked=false` | Reflection hook failed (typically due to field changes in a newer MindustryX build); please open an Issue with full logs | 
| `javaFallback` keeps increasing | Native library became unusable after loading (e.g., ABI mismatch); check whether `Native C++20 ... active` appeared in logs | 
| No bandwidth improvement for V2 clients | Verify the server is in `mode=full` or `v2only`, and check client logs for `[V2] Server acknowledged V2 protocol` | 

### 8. Production Recommendations

* On first rollout, run `netopt mode lossless` for a short observation period before switching to `full`.

* Capture `netopt status` before and after changes to compare bandwidth savings.

* Because vanilla protocol compatibility is preserved, you can roll back via `sa reload` at any time without restarting the server.