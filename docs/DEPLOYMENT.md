# 部署、验收与回滚

适用于已安装 **ScriptAgent4MindustryExt**（开发验证版本 `3.2.1-allInOne`）的标准 MindustryX 无头服务端。插件只读写 `config/scripts/` 下的两个文件与运行时临时目录，**不触碰 `config/maps|saves|mods|settings.bin`**。

## 一、首次部署

```text
服务端根目录/
└── config/
    └── scripts/
        ├── netopt.kts
        └── libs/
            └── mdtx-netopt-<VERSION>.jar
```

1. 上传 JAR 到 `config/scripts/libs/`，`netopt.kts` 到 `config/scripts/`。
2. 校验完整性：

   ```bash
   cd config/scripts/libs
   sha256sum -c mdtx-netopt-<VERSION>.jar.sha256
   ```

3. 控制台加载：

   ```text
   sa load netopt      # 首次
   sa reload netopt    # 热重载
   netopt status
   ```

## 二、验收标志

加载成功的日志（顺序可能略有差异）：

```text
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v<version> (mode=full, native=true, serializerHooked=true)
```

`netopt status` 应满足：

- `enabled=true`
- `serializerHooked=true`
- `native=true`（若为 `false`，见下方排查）
- 有玩家在线时 `v2Clients` 随 V2 客户端进图增加，`v2Frames` 持续增长
- `saved(...)` 计数持续增长

## 三、热重载与热切换

```text
sa reload netopt          # 重新加载脚本与 JAR（完整 disable → enable）
netopt mode lossless      # 在线切换模式
netopt mode full
```

`sa reload` 是安全闭环：先 `disable()`（恢复原序列化器、反注册监听器、通知客户端回退），再 `enable()`。反复执行不会累积监听器或残留原生库。

## 四、升级

1. 覆盖 `config/scripts/libs/mdtx-netopt-<新版本>.jar`（旧文件可保留用于回滚）。
2. 同步更新 `netopt.kts` 里的 `@file:Import` 文件名。
3. `sa reload netopt`，再次核对 `netopt status` 的版本号。

## 五、回滚

| 场景 | 操作 |
| :--- | :--- |
| 仅想临时关闭优化 | `netopt mode off` |
| 想完全卸载插件 | 移除 `netopt.kts`（或执行 ScriptAgent 的卸载/禁用），再 `sa reload netopt`；也可 `sa reload` 前把 `netopt.kts` 改为空脚本来触发 `onDisable` |
| 想回到旧版本 JAR | 换回旧 JAR 与对应 `@file:Import` 行，`sa reload netopt` |
| 插件疑似导致异常 | `sa reload` 卸载插件后观察；仍异常则与插件无关 |

`disable()` 会给所有活跃 V2 客户端发送 `v2:off` + 1 帧空实体快照，**不会造成 20 秒超时断连**。

## 六、排查

| 现象 | 原因与处理 |
| :--- | :--- |
| `netopt` 命令不存在 | `netopt.kts` 未被 ScriptAgent 扫描到：确认在 `config/scripts/`，执行 `sa reload netopt`（或先 `sa scan`） |
| 日志 `Native acceleration unavailable (...)` | 平台不在内嵌矩阵（macOS / 非 x86_64/ARM64）、系统禁止临时目录执行、或 `mdtx.native.enabled=false`；自动回退纯 Java，功能正常 |
| `serializerHooked=false` | 序列化器反射替换失败（MindustryX 版本变更导致字段名变化）；请附日志提 issue |
| `javaFallback` 持续增长 | 原生库加载后不可用（ABI 不匹配等），检查日志中的 `Native C++20 ... active` 是否存在 |
| V2 客户端带宽无改善 | 确认服务端 `mode=full` 或 `v2only`，客户端日志出现 `[V2] Server acknowledged V2 protocol` |

## 七、生产建议

- 首次上线先以 `netopt mode lossless` 跑一段时间，确认无异常后再切 `full`。
- 变更前后各执行一次 `netopt status` 并留存日志，便于对比节省量。
- 插件不影响原版协议，可在任意时刻 `sa reload` 回退，无需重启服务端。
