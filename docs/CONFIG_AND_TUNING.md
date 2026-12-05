# 配置参数与调优手册（`CONFIG_AND_TUNING`）

所有参数均注册在 Mindustry `Administration.Config` 中，可在服务端控制台通过 `config <参数名> <值>` **实时热修改**（自动持久化至 `settings.bin`）。

---

## 一、服务端带宽优化参数总表（`BandwidthConfig`）

| 配置键（Config Key） | 类型 | 默认值 | 合法钳位范围 | 说明 |
| :--- | :---: | :---: | :---: | :--- |
| `bwOptEnabled` | `boolean` | `true` | `true / false` | 带宽优化总开关（热切换自动重置优化器缓存与压缩器） |
| `lz4CompressionLevel` | `int` | `6` | `0..17` | 服务端 LZ4 压缩级别（`0` = Fast，`1..17` = HC；原生加速启用时走 C++20 `liblz4` HC） |
| `lz4FallbackUncompressed` | `boolean` | `true` | `true / false` | 压缩后体积未缩小（`written >= length`）时自动回退 `compression = 0` |
| `snapshotMaxUdpPayload` | `int` | `1280` | `900..1400` | 单个 UDP 快照包压缩后荷载硬上限（字节，保证 1-MTU 零分片） |
| `snapshotMaxUncompressedSize` | `int` | `2048` | `800..4096` | 单个快照包未压缩软上限（关闭动态 MTU 检查时自动钳位至 `1200`） |
| `snapshotDynamicMtuCheck` | `boolean` | `true` | `true / false` | 启用 `fastCompressor` 动态压缩预算试压防高熵超 MTU |
| `streamChunkSize` | `int` | `8192` | `1024..12288` | `WorldStream` / `AssetStream` TCP 分块大小（字节，显著缩短大图进服耗时） |
| `worldStreamDeflateLevel` | `int` | `6` | `1..9` | `WorldStream` Deflate 压缩级别（默认 `6` 走 `FastDeflaterOutputStream`） |
| `entityDirtySyncEnabled` | `boolean` | `true` | `true / false` | 启用 L2 共享字节池 + L3 脏检测 + 尾随确认帧 + 3s 空心跳（热切换自动重置缓存） |
| `entityRoundRobinDivisor` | `int` | `40` | `5..300` | 静默实体 UDP 丢包轮转兜底周期数（40 × 200ms = 8 秒全图过一遍） |
| `entityDeadbandEnabled` | `boolean` | `true` | `true / false` | 启用单位坐标/旋转/血量微抖动死区过滤（开火与玩家实体自动豁免） |
| `entityDeadbandPos` | `int` | `25` | `0..200` | 位置死区阈值（单位：0.01 px，默认 `25` = 0.25 px = 1/32 格） |
| `entityDeadbandRot` | `int` | `15` | `0..180` | 旋转死区阈值（单位：0.1°，默认 `15` = 1.5°） |
| `entityAoiEnabled` | `boolean` | `true` | `true / false` | 启用三级 AOI 视野降频（热切换自动重置缓存，非 FoW 绝不删除单位） |
| `entityAoiMarginTiles` | `int` | `20` | `0..120` | Tier 0 视野外扩安全边距（格） |
| `entityAoiMidDivisor` | `int` | `2` | `1..20` | Tier 1（2× 视野内）降频除数（默认 2 → 1/2×） |
| `entityAoiFarDivisor` | `int` | `5` | `1..30` | Tier 2（远距）降频除数（默认 5 → 1/5×） |
| `hiddenSnapshotMaxIds` | `int` | `280` | `32..280` | FoW `HiddenSnapshotCallPacket` 单包最大实体 ID 数（1124 B < MTU） |
| `blockTimeSlicedSync` | `boolean` | `true` | `true / false` | 启用 `blockSnapshot` 30 时间片（200ms/片）平滑轮询 + 64-bit 哈希脏检测 |
| `blockFullRefreshCycles` | `int` | `10` | `1..60` | 建筑快照全量兜底刷新间隔（完整 6s 周期数，默认 10 = 60s） |
| `blockProductionSlowTier` | `boolean` | `true` | `true / false` | 纯生产建筑（`GenericCrafter`/`PowerGenerator`/`Separator`）12s 降频分级 |
| `planPreviewDirtyMulticast` | `boolean` | `true` | `true / false` | 启用蓝图预览同队多播 + 内容哈希脏检测 + 3 周期递增 `groupId` 可靠清除 |
| `stateSnapshotActiveMs` | `int` | `500` | `200..1000` | 运行期核心状态未变时 `stateSnapshot` 最小发送间隔（ms） |
| `stateSnapshotPausedMs` | `int` | `2000` | `500..5000` | 暂停期状态未变时 `stateSnapshot` 最小发送间隔（ms） |

---

## 二、V2 协同协议参数表（`V2Protocol`）

| 配置键（Config Key） | 类型 | 默认值 | 说明 |
| :--- | :---: | :---: | :--- |
| `v2ProtocolEnabled` | `boolean` | `true` | 允许支持 V2 的客户端 Mod 自动协商升级至 V2 紧凑协议（不影响原版玩家） |
| `v2DeadReckoningThreshold` | `String`（float） | `"1.2"` | 航位推算位置误差阈值（像素），超阈值即发送 V2 增量更新 |
| `v2BaseSyncIntervalMs` | `int` | `400` | V2 实体快照基础发送间隔（ms，钳位 `50..2000`，默认 400ms = 2.5 Hz） |

---

## 三、C++20 原生加速 JVM 属性开关（启动参数 `-D...`）

| JVM 属性 | 默认值 | 说明 |
| :--- | :---: | :--- |
| `-Dmdtx.native.enabled=true` | `true` | 原生加速总开关（也可设环境变量 `MDTX_NATIVE_ENABLED=0` 关闭） |
| `-Dmdtx.native.codec=true` | `true` | 原生 `liblz4` / `zlib` 编解码加速开关 |
| `-Dmdtx.native.physics=true` | `true` | 原生单位物理碰撞加速开关 |
| `-Dmdtx.native.pathfinder=true` | `true` | 原生流场寻路加速开关 |
| `-Dmdtx.native.path=/path/to/lib.so` | 自动提取 | 可选：显式指定外部 `.so`/`.dll` 路径，跳过 JAR 内嵌提取 |

---

## 四、三套推荐运行预设

### 预设 1：全能默认模式（推荐绝大多数公网服，出厂默认）
无需任何额外配置，开箱即得原版玩家 **-47% 带宽 / -73% PPS**、V2 Mod 玩家 **-85% ~ -88% 带宽** 与 C++20 原生零 GC 压缩/物理/寻路加速。

### 预设 2：严格纯无损模式（追求 100% 全图全频零视觉权衡）
```text
config entityAoiEnabled false
config entityDeadbandEnabled false
config blockProductionSlowTier false
```
适用于竞技/录屏服：保留 L2 共享字节池、精确哈希脏检测、30 时间片建筑平滑、蓝图多播与 C++20 原生 LZ4-HC，同时关闭所有视野降频与死区过滤，且在非 FoW 下走单次广播压缩路径 CPU 更低。

### 预设 3：紧急一键回退原版网络行为（排障对比）
```text
config bwOptEnabled false
config v2ProtocolEnabled false
```
如需进一步排除原生库因素，在 JVM 启动参数增加 `-Dmdtx.native.enabled=false` 重启。

---

## 五、JVM 调优建议

- **推荐 JDK**：Temurin / OpenJDK 17 或 21 LTS。
- **中小服（≤ 30 人）**：
  ```bash
  java -Xms512m -Xmx2g -XX:+UseG1GC -XX:MaxGCPauseMillis=30 -jar mindustryx-unified-server-160.8.jar
  ```
- **大型高并发服（50+ 人 / 大量单位）**：
  ```bash
  java -Xms2g -Xmx4g -XX:+UseG1GC -XX:MaxGCPauseMillis=25 -XX:+AlwaysPreTouch -jar mindustryx-unified-server-160.8.jar
  ```
