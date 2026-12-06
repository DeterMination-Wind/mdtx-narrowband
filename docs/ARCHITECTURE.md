# 架构设计

MDTX NetOpt 是运行在**标准 MindustryX 服务端**上的热加载插件（ScriptAgent4MindustryExt 加载），不修改任何核心源码，也不需要重新编译服务端。

## 组件

| 组件 | 位置 | 职责 |
| :--- | :--- | :--- |
| `NetOptPlugin` | `plugin/src/mindustryX/netopt/` | 生命周期（`enable`/`disable`）、事件注册与反注册、去重规则、V2 连接状态与同步循环 |
| `NetOptSerializer` | 同上 | 反射包装 `arc.net.Server` 的 `NetSerializer`，实现 LZ4-HC6 / 不可压缩回退 / 原样恢复 |
| `V2EntityCodec` | 同上 | V2 列式增量编解码（位掩码字段、1/64 格量化、FoW、Fallback） |
| `V2DeadReckoning` | 同上 | 单位运动外推、视野内单位预测、客户端状态镜像 |
| `NativeAccel` / `NativeCodec` | `plugin/src/mindustryX/nativeaccel/` | JNI 加载与 lz4 / zlib 原生调用，失败自动回退纯 Java |

## 生命周期（可反复 `sa reload`）

```text
onEnable  → NativeAccel.init() → serializer.install() → 注册监听器 → addPacketHandler("v2:hello")
onDisable → 通知 V2 客户端 v2:off + 空 EntitySnapshotCallPacket
          → 反注册全部监听器（保存精确引用）
          → serializer.restore()
          → 清空连接状态 / ThreadLocal / 删除临时原生库文件
```

关键点：

- 每个 `NetConnection` 的状态存在插件自己的 `ObjectMap<NetConnection, ConnState>` 中，**不依赖 `NetConnection` 新字段**。
- `NativeAccel` 每次加载都把 `.so`/`.dll` 解压到 `File.createTempFile("libmdtx_netopt_", suffix)` 的唯一路径，避免 ScriptAgent 新建 `URLClassLoader` 时出现 `already loaded in another classloader`。
- `disable()` 先给活跃 V2 客户端补 1 帧空 `EntitySnapshotCallPacket`，避免客户端因 20 秒无快照而超时断连。

## 数据流

### 发送侧去重（`SendPacketEvent`）

- **V2 连接**：取消其 `EntitySnapshotCallPacket`，改由 `"v"` 二进制通道发送 V2 帧。
- **原版 / 普通 MindustryX 连接**：
  - `ClientPlanSnapshotReceivedCallPacket`：同一玩家的相同计划包去重；连续 3 次空计划后抑制空包。
  - `StateSnapshotCallPacket` / `BlockSnapshotCallPacket`：按全局时间窗与内容哈希去重。

### 传输层压缩（`NetOptSerializer`）

`install()` 时通过反射取得 `ArcNetProvider` 内部的 `arc.net.Server`，替换其 `serializer`；`write()` 对完整帧做 LZ4-HC6（原生优先，纯 Java 回退），不可压缩或压缩无收益时以 `compression=0` 原样发送；`read()` 做边界校验后解压。`restore()` 原子恢复原 `PacketSerializer`。

### V2 协同协议

1. 客户端（`mdtx-narrowband-client`）进图后发送 `"v2:hello"`（`ver=1`）。
2. 服务端校验模式为 `full`/`v2only` 后回复 `"v2:ack"`（`ver=1,mode=d1,caps=delta,soa,quant,dr,batch`）。
3. 每个 tick 以 `baseSyncIntervalMs=400` 为周期编码增量帧，经 `Call.clientBinaryPacketUnreliable(con, "v", frame)` 发送；无变化时每 `3000ms` 发 1 帧 keepalive。
4. 帧格式：`MAGIC='V'(0x56)` + 标志位（`FLAG_COMPRESSED`/`FLAG_KEEPALIVE`）+ 单位位掩码（`FULL_SPAWN`/`POS`/`VEL`/`ROT`/`FLAGS`/`AIM`/`HEALTH`/`MOUNTS`/`ABS_POS`），单帧 ≤ 1280 B。
5. 死区 `drThresholdPx=1.2`：位移小于该阈值的非开火单位跳过；`ABS_POS` 每 5 秒滚动发送绝对坐标自愈。
6. FoW：Visible→Hidden 分片清除、Hidden→Visible 露头重发，队伍切换时整体刷新。
7. 切换模式或卸载时发送 `"v2:off"`，客户端立即回到原版同步。

### 原生层

`libmdtx_native`（C++20，`-fno-exceptions -fno-rtti`）静态编入 `lz4` v1.9.4 与 `zlib` v1.3.1，导出 ABI 版本与 `lz4CompressDirect` / `lz4DecompressDirect` / zlib 流式接口。连续 3 次原生调用失败会触发熔断，永久回退纯 Java，直到下次 `enable()`。
