# 架构设计

MDTX NetOpt 是运行在**标准 MindustryX 服务端**上的热加载网络优化插件（由 ScriptAgent4MindustryExt 加载），不修改任何核心源码，也无需重新编译服务端。

## 组件

| 组件 | 位置 | 职责 |
| :--- | :--- | :--- |
| `NetOptPlugin` | `plugin/src/mindustryX/netopt/` | 生命周期管理（`enable` / `disable`）、事件注册与反注册、去重规则、V2 连接状态与同步循环 |
| `NetOptSerializer` | 同上 | 反射包装 `arc.net.Server` 的 `NetSerializer`，实现 LZ4-HC6 压缩、不可压缩回退与原样恢复 |
| `V2EntityCodec` | 同上 | V2 列式增量编解码（位掩码字段、1/64 格量化、FoW 与 Fallback 处理） |
| `V2DeadReckoning` | 同上 | 单位运动外推、视野内单位预测与客户端状态镜像 |
| `NativeAccel` / `NativeCodec` | `plugin/src/mindustryX/nativeaccel/` | JNI 加载与 `lz4` / `zlib` 原生调用，失败时自动回退至纯 Java 实现 |

## 生命周期（可反复 `sa reload`）

```text
onEnable  → NativeAccel.init() → serializer.install() → 注册监听器 → addPacketHandler("v2:hello")
onDisable → 通知 V2 客户端 v2:off + 空 EntitySnapshotCallPacket
          → 反注册全部监听器（按保存的精确引用）
          → serializer.restore()
          → 清空连接状态与 ThreadLocal，删除临时原生库文件
```

核心设计要点：

- 每个 `NetConnection` 的状态独立维护在插件的 `ObjectMap<NetConnection, ConnState>` 中，**不依赖向 `NetConnection` 注入新字段**。
- `NativeAccel` 每次加载均将 `.so` / `.dll` 解压至 `File.createTempFile("libmdtx_netopt_", suffix)` 生成的唯一路径，避免 ScriptAgent 每次重载新建 `URLClassLoader` 时触发 `already loaded in another classloader`。
- `disable()` 会先向活跃 V2 客户端补发 1 帧空 `EntitySnapshotCallPacket`，防止客户端因超过 20 秒未收到快照而超时断连。

## 数据流

### 发送侧去重（`SendPacketEvent`）

- **V2 连接**：取消原版 `EntitySnapshotCallPacket`，改由 `"v"` 二进制通道下发 V2 帧。
- **原版 / 普通 MindustryX 连接**：
  - `ClientPlanSnapshotReceivedCallPacket`：对同一玩家的相同计划包去重；连续出现 3 次空计划后抑制后续空包。
  - `StateSnapshotCallPacket` / `BlockSnapshotCallPacket`：按全局时间窗与内容哈希去重。

### 传输层压缩（`NetOptSerializer`）

`install()` 时通过反射获取 `ArcNetProvider` 内部的 `arc.net.Server` 并替换其 `serializer`：`write()` 对完整数据帧执行 LZ4-HC6 压缩（原生库优先，失败时回退至纯 Java），遇到不可压缩或压缩无收益的数据时以 `compression=0` 原样发送；`read()` 在完成边界校验后解压。`restore()` 负责原子恢复原始 `PacketSerializer`。

### V2 协同协议

1. 客户端（`mdtx-narrowband-client`）进入地图后发送 `"v2:hello"`（`ver=1`）。
2. 服务端校验当前模式为 `full` 或 `v2only` 后，回复 `"v2:ack"`（`ver=1,mode=d1,caps=delta,soa,quant,dr,batch`）。
3. 每个 tick 以 `baseSyncIntervalMs=400` 为周期编码增量帧，经 `Call.clientBinaryPacketUnreliable(con, "v", frame)` 发送；无状态变化时每 3000 ms 发送 1 帧 keepalive。
4. 帧格式：`MAGIC='V'(0x56)` + 标志位（`FLAG_COMPRESSED` / `FLAG_KEEPALIVE`）+ 单位位掩码（`FULL_SPAWN` / `POS` / `VEL` / `ROT` / `FLAGS` / `AIM` / `HEALTH` / `MOUNTS` / `ABS_POS`），单帧严格 ≤ 1280 B。
5. 死区阈值 `drThresholdPx=1.2`：位移低于该阈值的非开火单位跳过同步；每 5 秒滚动发送 `ABS_POS` 绝对坐标以实现误差自愈。
6. 战争迷雾（FoW）：Visible → Hidden 时分片清除，Hidden → Visible 时重新进入视野补发，队伍切换时触发整体刷新。
7. 切换模式或卸载插件时下发 `"v2:off"`，客户端立即回退至原版同步。

### 原生层

`libmdtx_native`（C++20，`-fno-exceptions -fno-rtti`）静态编入 `lz4` v1.9.4 与 `zlib` v1.3.1，导出 ABI 版本号及 `lz4CompressDirect` / `lz4DecompressDirect` / zlib 流式接口。原生调用连续失败 3 次后会触发熔断，在当前生命周期内回退至纯 Java 实现，直至下次 `enable()` 重置。
