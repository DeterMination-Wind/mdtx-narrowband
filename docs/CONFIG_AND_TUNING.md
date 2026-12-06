# 运行时模式与调优

插件本身不注册 `Administration.Config` 项，运行时控制集中在 **`/netopt` 命令**、**JVM 系统属性** 与少量源码常量；热调优无需重启服务端。

## 一、`/netopt` 命令

权限：`mdtx.netopt.admin`（控制台默认拥有）。

| 命令 | 说明 |
| :--- | :--- |
| `netopt status` | 打印版本、模式、原生状态、序列化器挂载状态、V2 连接数、压缩/回退/节省统计 |
| `netopt mode full` | 原生 LZ4-HC6 + 去重 + V2 协议（默认） |
| `netopt mode lossless` | 原生 LZ4-HC6 + 无损 Plan/Block 去重，不启用 V2，不做 State 去重 |
| `netopt mode v2only` | 原生 LZ4-HC6 + 仅 V2 协议 |
| `netopt mode off` | 旁路全部优化（序列化器仍保持挂载但直通） |

模式切换即时生效；从 `full`/`v2only` 切走时会向活跃 V2 客户端发送 `v2:off`，客户端立刻回到原版同步。

## 二、`netopt status` 字段

```text
MDTX-NetOpt v1.1.0 | enabled=true | mode=full | native=true | serializerHooked=true | v2Clients=3
| v2Frames=18422 | lz4HC=90233 | rawFallback=12 | javaFallback=0
| saved(entity=55102, plan=8301, state=21044, block=13220)
```

| 字段 | 含义 |
| :--- | :--- |
| `native` | 原生库是否可用（false 表示已回退纯 Java） |
| `serializerHooked` | 传输层序列化器是否已替换成功 |
| `v2Clients` / `v2Frames` | 当前 V2 连接数与累计 V2 帧数 |
| `lz4HC` | 原生 HC6 压缩包数 |
| `rawFallback` | 不可压缩而原样发出的包数（正常现象） |
| `javaFallback` | 退化为纯 Java 压缩的包数（应为 0 或极少） |
| `saved(...)` | 分别被抑制的实体快照 / 计划包 / 状态包 / 方块包数量 |

## 三、JVM 系统属性

| 属性 | 默认 | 说明 |
| :--- | :--- | :--- |
| `-Dmdtx.native.enabled=false` | `true` | 完全禁用原生库，只走纯 Java |
| `-Dmdtx.native.path=/abs/path/libmdtx_native.so` | 空 | 直接加载外部原生库（跳过 JAR 内嵌解压，适合自行编译调优） |

示例：

```bash
java -Dmdtx.native.enabled=false -Xms512m -Xmx2g -jar server.jar
```

## 四、编译期常量（需要重新构建生效）

| 常量 | 位置 | 默认 | 说明 |
| :--- | :--- | :---: | :--- |
| `DEFAULT_HC_LEVEL` | `NetOptSerializer` | `6` | LZ4 HC 等级（1–12，可通过 `setHcLevel()` 调整） |
| `drThresholdPx` | `NetOptPlugin` | `1.2` | 死区阈值（像素），低于该位移的非开火单位跳过同步 |
| `baseSyncIntervalMs` | `NetOptPlugin` | `400` | V2 基础同步周期（毫秒） |
| `KEEPALIVE_INTERVAL_MS` | `NetOptPlugin` | `3000` | V2 无变化时的保活帧间隔 |
| `MAX_V2_UDP_WIRE_BYTES` | `NetOptPlugin` | `1280` | 单帧线上硬上限（1-MTU 零分片） |
| `CIRCUIT_BREAKER_THRESHOLD` | `NativeAccel` | `3` | 原生压缩连续失败熔断次数 |

## 五、常见调优组合

| 目标 | 配置 |
| :--- | :--- |
| 最大带宽收益（默认） | `netopt mode full` + 客户端安装 V2 Mod |
| 零视觉权衡、不装 Mod | `netopt mode lossless` |
| 只给 V2 玩家优化 | `netopt mode v2only` |
| 排障二分（先排除插件） | `netopt mode off`，必要时 `sa reload netopt` 后观察 |
| 怀疑原生库异常 | 重启加 `-Dmdtx.native.enabled=false`，确认问题是否来自 JNI |
