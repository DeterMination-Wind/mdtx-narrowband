# 架构设计详解（`mindustryx-opt-server`）

本服务端在 MindustryX v160.8 架构上以**最小侵入式钩子**叠加了三层协同引擎：**服务端带宽优化层（Line A）**、**C++20 JNI 原生加速层（Line B）** 与 **V2 客户端协同协议服务端分流层**。

---

## 一、服务端带宽优化架构（6 大核心模块）

全部逻辑封装在 `src/mindustryX/features/net/` 下，通过 `NetServer`、`ArcNetProvider`、`NetConnection` 三个极简接入点挂接。

### 1. `BandwidthConfig` — 集中配置与热重载
- 将全部 24 项服务端优化参数注册到 `Administration.Config`，提供带安全边界钳位（Clamp）的类型安全读取接口。
- 对 `bwOptEnabled`、`lz4CompressionLevel`、`lz4FallbackUncompressed`、`entityDirtySyncEnabled`、`entityAoiEnabled` 绑定热更新回调：通过 `ArcNetProvider.reloadServerCompressor()` 刷新 `volatile` 压缩器状态，并通过 `Core.app.post(...)` 在主线程安全重置优化器缓存。

### 2. `SnapshotPacker` — 前置检查 + 双阈值动态 MTU 装包器
- 解决原版 `maxSnapshotSize = 800` 后置判断在高熵数据下触发 IPv4 分片或过小切包的问题。
- **双阈值策略**：压缩后 UDP 荷载硬顶 `snapshotMaxUdpPayload = 1280 B`（留足 4B `PacketSerializer` 头 + 4B 内层头 + 28B IP/UDP 头），未压缩软上限 `snapshotMaxUncompressedSize = 2048 B`。
- **快速路径**：候选长度 `+ 8 <= 1280 B` 时免试压直接追加；超过时调用 `fastCompressor` 估算压缩体积，超限时先刷出旧包再装入新实体。单实体自身超限（`count == 0`）时允许独占一包发出。

### 3. `EntitySyncOptimizer` — 实体同步全链路优化
- **L2 单帧共享字节池**：每周期将 `Groups.sync` 中每个实体最多序列化一次写入复用 `slab`（`ReusableByteOutStream`），所有玩家从同一块内存切片组装快照。
- **L3 脏检测 + 尾随定帧 + 唤醒状态机**：
  - 64-bit FNV-1a 内容哈希比对；`Fire` / `Puddle` 100% 豁免（防客户端本地生命周期误删拉黑）。
  - 每 40 周期（~8s）按 `(id + cycle) % divisor == 0` 轮转兜底修复偶发 UDP 丢包。
  - 无任何实体包发出超过 3 秒时，批量下发空心跳 `EntitySnapshotCallPacket((short)0, Streams.emptyBytes)`，防止触发客户端 20 秒 `entitySnapshotTimeout` 断连。
- **S1 单位微抖动死区过滤**：对非开火、非玩家控制单位按位移（默认 0.25px）、旋转（1.5°）、血量/护盾、速度、高度设死区；离散字段变更（含 `CommandAI` 指令/队列/姿态、`LogicAI.controller`、`Payloadc` 载荷、状态效果、建造队列）、首次受伤、满血恢复、低血量（`<10%`）或死亡立即绕过死区放行。
- **S2 三级 AOI 视野降频**：Tier 0（视野 + 20 格，1×）、Tier 1（2× 视野，1/2×）、Tier 2（更远，1/5×）；`viewWidth <= 0`、本人与本控单位恒 Tier 0；**绝不在非 FoW 下使用 `hiddenSnapshot` 删除单位**。
  - 独立拆分 `pendingSettleIds`（仅在 `!posOrRotChanged` 停下瞬间绕过 AOI 发 1 帧定帧，彻底消除 2× 插值超调）与 `pendingWakeupIds`（长静默单次唤醒第 2 帧收敛客户端 `updateSpacing`），无自反馈循环。
- **冷启动 / `/sync` / FoW 完整状态机**：
  - `NetServer.connectConfirm` 在 `if(player.con == null || player.con.hasConnected) return;` 之前标记 `needsFullEntitySync = true`，保证新进服与 `/sync` 都能完整收到静止单位、`Player` 与 `WorldLabel`。
  - FoW 下同时追踪 **Visible→Hidden**（3 周期冗余重发 + 每包 ≤ 280 ID 分片 `HiddenSnapshotCallPacket`）、**Hidden→Visible**（`newlyVisibleRetries` 连续 2 周期强制绕过脏检测与 AOI 即时露头）以及 **FoW 换队**（3 周期单连接分片清除旧队视野遗留单位 + 新队全量同步）。

### 4. `BlockSyncOptimizer` — 建筑同步分帧平滑与血量过滤
- 将原版每 6 秒一次的单帧全图建筑快照脉冲拆分为严格锚定的 **30 × 200ms 时间片**（`sliceInCycle` 0..29）。
- 64-bit 哈希脏检测 + `buildId` 原位重建识别 + 每 10 轮（60s）强制全量轮转兜底 + 单包最多 24 座建筑与 1-MTU 限制 + 可选纯生产建筑（`GenericCrafter`/`PowerGenerator`/`Separator`）12s 降频分级。
- `buildHealthUpdate` 维护 `(pos, buildId, health)` 缓存，过滤微小血量抖动（归零/满血/重建必发），并在 `pruneStaleCache()` 中独立清理失效键防止内存泄漏。

### 5. `PlanPreviewOptimizer` — 蓝图预览同队多播与可靠清除
- 将原版 $O(P^2)$ 逐连接单播改为 `net.send(packet, tempConnections, false)` 同队多播（严格过滤 `other != player && !other.isLocal() && other.con != null && other.con.hasConnected && other.con.isConnected()`）。
- 64-bit 内容哈希（含 `plan.config`）；非空→空切换时连续 3 周期递增 `groupId` 发送 `null` 对抗 UDP 突发丢包；非空未变每 3 秒兜底刷新；换队时自动向原队伍发送清空包并立即同步至新队伍。

### 6. `StateSnapshotOptimizer` — 状态快照自适应降频
- 追踪 `(wave, enemies, paused, gameOver, coreItemsHash)`：暂停期无变化降至 2000ms，运行期核心状态未变降至 500ms，任一关键状态变化即时放行。

---

## 二、C++20 JNI 原生加速架构（Line B）

封装在 `native/`（C++20）与 `src/mindustryX/nativeaccel/`（Java JNI 桥接）：

1. **生命周期与安全熔断（`NativeAccel`）**：
   - 启动时按 OS/Arch 自动从 `META-INF/native/<os>-<arch>/` 提取并加载 `libmdtx_native.so` / `mdtx_native.dll`（支持 Linux `/tmp` `noexec` 多目录回退）。
   - 执行 ABI 版本握手（`ABI=1`）与内置自检（LZ4 往返 + zlib 往返 + 物理 2 单位碰撞步进），任何子模块连续失败 3 次自动触发熔断回退纯 Java。
2. **原生编解码（`NativeCodec` + `ArcNetProvider` 1+1 > 2 协同）**：
   - `ArcNetProvider.PacketSerializer` 全面改用 `DirectByteBuffer`（`decompressBuffer` + `compressBuffer`，零 `.array()` 调用）并补齐 `compression == 0` 严格越界校验与 `int length` 32768 溢出修复。
   - 服务端发送热路径在 `NativeAccel.isCodecEnabled()` 时直接调用 `NativeCodec.lz4CompressDirect(..., mode, level)`，由 **C++20 原生 `liblz4` HC** 执行零 GC 压缩（默认 level 6），再由 `lz4FallbackUncompressed` 判断 `written >= length` 回退 `compression = 0`，彻底消除纯 Java LZ4-HC 的 CPU 开销。
3. **原生单位物理碰撞（`NativePhysics` + `PhysicsProcess`）**：
   - 扁平化 `DirectByteBuffer` 传输单位坐标/半径/质量/速度，C++20 空间网格加速碰撞检测与推力解算，保持与原版 Java 物理引擎数值等价。
4. **原生流场寻路（`NativePathfinder` + `Pathfinder`）**：
   - C++20 原生执行地图流场代价传播与增量重算，大幅降低高波次大地图寻路线程 CPU 占用。

---

## 三、V2 协议服务端分流架构（`src/mindustryX/features/net/v2/`）

- **握手与分流**：`NetServer` 构造期调用 `V2Protocol.initServer(this)` 注册 `"v2:hello"` 处理器；当客户端完成握手后，`NetConnection.v2State` 置为激活。
- **双轨并行**：`EntitySyncOptimizer` 自动跳过 `V2Protocol.isV2Active(con)` 的连接，`NetServer.sync()` 同步调用 `V2Protocol.syncV2Connections()`：
  - `V2EntityCodec`：SoA 列式编码 + 16-bit 脏掩码 + 1/64 格量化 + 1-MTU（≤ 1280 B）分片 + `compressInner=false`（交由 `ArcNetProvider` 原生 `liblz4` HC 一次性压缩，避免双重 LZ4）。
  - `V2DeadReckoning`：服务端影子预测器，仅当预测误差超阈值（默认 1.2px）或关键状态跳变时下发增量，每 5 秒滚动发送 `BIT_ABS_POS` 绝对坐标自愈。
  - `V2EventBatcher`：将高频不可靠视觉/音效事件批处理合并至 `"e"` 频道下发。
