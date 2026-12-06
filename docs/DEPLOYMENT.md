# 部署、验收与回滚

本文档适用于已安装 **ScriptAgent4MindustryExt**（开发验证版本 `3.2.1-allInOne`）的标准 MindustryX 无头服务端。插件仅读写 `config/scripts/` 下的两个文件与运行时临时目录，**不会触碰 `config/maps|saves|mods|settings.bin`**。

## 一、首次部署

目录结构：

```text
服务端根目录/
└── config/
    └── scripts/
        ├── netopt.kts
        └── libs/
            └── mdtx-netopt-<VERSION>.jar
```

1. 将插件 JAR 上传至 `config/scripts/libs/`，将 `netopt.kts` 上传至 `config/scripts/`。
2. 校验文件完整性：

   ```bash
   cd config/scripts/libs
   sha256sum -c mdtx-netopt-<VERSION>.jar.sha256
   ```

3. 在服务端控制台加载插件：

   ```text
   sa load netopt      # 首次加载
   sa reload netopt    # 后续热重载
   netopt status
   ```

## 二、验收标志

加载成功后，控制台将输出以下日志（顺序可能略有差异）：

```text
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v<version> (mode=full, native=true, serializerHooked=true)
```

`netopt status` 输出应满足：

- `enabled=true`
- `serializerHooked=true`
- `native=true`（若为 `false`，请参考下方排查表）
- 玩家在线期间，`v2Clients` 随 V2 客户端进图增加，`v2Frames` 持续增长
- `saved(...)` 各项计数持续增长

## 三、热重载与热切换

```text
sa reload netopt          # 重新加载脚本与 JAR（完整执行 disable → enable）
netopt mode lossless      # 在线切换模式
netopt mode full
```

`sa reload` 为安全闭环流程：先执行 `disable()`（恢复原序列化器、反注册全部监听器、通知客户端回退），再执行 `enable()`。反复重载不会导致监听器累积或原生库文件残留。

## 四、升级

1. 上传新版本 `config/scripts/libs/mdtx-netopt-<新版本>.jar`（建议保留旧版本 JAR 以便回滚）。
2. 同步更新 `netopt.kts` 中 `@file:Import` 引用的文件名。
3. 执行 `sa reload netopt`，并通过 `netopt status` 核对版本号。

## 五、回滚

| 场景 | 操作 |
| :--- | :--- |
| 临时关闭优化 | 执行 `netopt mode off` |
| 完全卸载插件 | 移除 `netopt.kts`（或使用 ScriptAgent 卸载 / 禁用）后执行 `sa reload netopt`；也可先将 `netopt.kts` 置为空脚本再执行 `sa reload` 以触发 `onDisable` |
| 回退至旧版本 JAR | 恢复旧版本 JAR 及 `netopt.kts` 中对应的 `@file:Import` 行，再执行 `sa reload netopt` |
| 疑似由插件引发异常 | 通过 `sa reload` 卸载插件后继续观察；若异常依旧，则与本插件无关 |

`disable()` 会向所有活跃 V2 客户端发送 `v2:off` 及 1 帧空实体快照，**不会导致 20 秒超时断连**。

## 六、排查

| 现象 | 原因与处理 |
| :--- | :--- |
| `netopt` 命令不存在 | ScriptAgent 未扫描到 `netopt.kts`：确认文件位于 `config/scripts/`，执行 `sa reload netopt`（或先执行 `sa scan`） |
| 日志出现 `Native acceleration unavailable (...)` | 运行平台不在内嵌矩阵中（macOS / 非 x86_64 或 ARM64）、系统禁止临时目录执行，或设置了 `mdtx.native.enabled=false`；已自动回退至纯 Java，功能正常 |
| `serializerHooked=false` | 序列化器反射替换失败（通常因 MindustryX 版本更新导致字段名变化）；请附完整日志提交 Issue |
| `javaFallback` 持续增长 | 原生库加载后不可用（如 ABI 不匹配），请检查日志中是否出现 `Native C++20 ... active` |
| V2 客户端带宽无改善 | 确认服务端处于 `mode=full` 或 `v2only`，且客户端日志出现 `[V2] Server acknowledged V2 protocol` |

## 七、生产建议

- 首次上线建议先以 `netopt mode lossless` 运行一段时间，确认稳定后再切换至 `full`。
- 变更前后各执行一次 `netopt status` 并留存日志，便于量化对比带宽节省效果。
- 插件不破坏原版协议兼容性，可在任意时刻通过 `sa reload` 回退，无需重启服务端。
