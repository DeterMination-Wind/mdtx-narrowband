# MDTX Narrowband（MDTX 带宽优化）—— MindustryX 终极优化版服务端

面向 **Mindustry v160.8 / MindustryX** 的生产级高性能无头服务端优化仓库，集成三大核心优化引擎：

1. **服务端深度带宽优化（Line A）**：在不破坏原版协议、不要求玩家装任何 Mod 的前提下，显著削减出站流量与 UDP 发包频率（PPS），严格 1-MTU 零分片。
2. **C++20 全平台零依赖 JNI 原生加速（Line B）**：内置自包含 `liblz4`（v1.9.4）与 `zlib`（v1.3.1）源码静态编入原生动态库，加速网络 LZ4-HC 压缩/解压、单位物理碰撞步进与流场寻路，同时保留纯 Java 无缝自动回退与熔断保护。
3. **公网加固 V2 协同协议（服务端分流引擎）**：在同服混合场景下，原版 v160.8 / 普通 MindustryX 客户端继续走优化后的标准协议；安装了配套客户端 Mod（[`mdtx-narrowband-client`](https://github.com/DeterMination-Wind/mdtx-narrowband-client)）的玩家通过 `"v2:hello"` / `"v2:ack"` 无感握手自动升级至 V2 紧凑列式增量协议，带宽降幅可达 **85% ~ 88%**。

---

## 下载

| 附件 | 说明 |
| :--- | :--- |
| [`mindustryx-unified-server-160.8.jar`](https://github.com/DeterMination-Wind/mdtx-narrowband/releases/latest) | 可直接运行的无头服务端（内嵌三平台原生库） |
| `mdtx-narrowband-source-160.8.tar.gz` | **完整对应源码**（上游快照 + 全部补丁 + `build.sh`），GPL-3.0 合规 |
| `SHA256SUMS` / `PATCHES.txt` | 校验和与补丁清单 |

发布 JAR 的 SHA-256：`39c5f8edb599307f59bbce564de4b90f0317a6f5517ac92f2cf764c53d3b2fad`

> 仓库不再把 24 MB 的 JAR 提交进 Git，二进制与源码包统一走 [Releases](https://github.com/DeterMination-Wind/mdtx-narrowband/releases)。上游版本锁定、补丁顺序与可复现构建见 [`docs/UPSTREAM.md`](docs/UPSTREAM.md)，发版流程见 [`docs/RELEASE.md`](docs/RELEASE.md)。

---

## 核心特性总览

- **100% 协议向后兼容**：绝不调用 `Net.registerPacket`，原版 v160.8 与 MindustryX 客户端零改动直连。
- **开箱即用三合一服务端 JAR**：`mindustryx-unified-server-160.8.jar`（约 24 MB，见 [Releases](https://github.com/DeterMination-Wind/mdtx-narrowband/releases)）已内嵌 **Linux x86_64**、**Linux ARM64** 与 **Windows x86_64** 原生库，无需宿主机安装 `liblz4` 或 `zlib`。
- **1-MTU 零 IP 分片**：`SnapshotPacker` 采用前置检查 + 双阈值动态 LZ4 预算装包（硬顶 `1280 B`、软顶 `2048 B`），彻底杜绝公网高熵大数据包触发 IPv4 分片丢包。
- **全参数控制台热调优**：全部 24 项带宽参数与 3 项 V2 参数均通过 `Administration.Config` 注册，支持控制台 `config <key> <value>` 免重启热生效与一键回退原版。

---

## 压测实测对比（高负载 13.11 Mbps 原版基线场景）

| 方案配置 | 客户端要求 | 实测出站带宽降幅 | UDP 包频（PPS）降幅 | MTU 分片风险 | 适用场景 |
| :--- | :--- | :---: | :---: | :---: | :--- |
| 原版 MindustryX v160.8 基线 | 零要求 | 基准（13.11 Mbps） | 基准 | 存在（大包 > 1472 B） | 对照基线 |
| **本仓库默认模式（原版/普通客户端）** | **零要求（100% 原版兼容）** | **-47% 左右** | **-73% 左右** | **零分片（≤ 1280 B）** | 绝大多数公网服 |
| **本仓库 + V2 客户端 Mod 混合同服** | 仅需玩家按需安装轻量 `"hidden": true` Mod | **-85% ~ -88%** | **-88% 左右** | **零分片（≤ 1280 B）** | 大规模多人/低带宽公网服 |

---

## 快速启动与热配置

### 1. 运行要求
- **Java 17 或以上**（推荐 JDK 17 / JDK 21）。
- 推荐启动命令：
  ```bash
  java -Xms512m -Xmx2g -XX:+UseG1GC -jar mindustryx-unified-server-160.8.jar
  ```

### 2. 启动验收标志
服务端正常启动后，日志应同时出现：
```text
[MDTX-Native] Native acceleration active (ABI=1, codec=true, physics=true, pathfinder=true).
```
在控制台执行 `config`，可看到 `bwOptEnabled`、`lz4CompressionLevel`、`snapshotMaxUdpPayload`、`streamChunkSize`、`v2ProtocolEnabled` 等全部配置项（默认均已开启）。

### 3. 三套常用控制台热预设（免重启）
- **全能默认模式（出厂默认）**：全部优化启用，原版与 V2 玩家混合同服最佳平衡。
- **严格纯无损模式**（关闭视野降频、微抖动死区与生产建筑慢速分级，零视觉权衡）：
  ```text
  config entityAoiEnabled false
  config entityDeadbandEnabled false
  config blockProductionSlowTier false
  ```
- **一键回退原版网络行为**（排障二分定位）：
  ```text
  config bwOptEnabled false
  config v2ProtocolEnabled false
  ```
  如需同时关闭 C++20 原生加速，在 JVM 参数追加 `-Dmdtx.native.enabled=false` 重启即可。

更多参数细节见 [`docs/CONFIG_AND_TUNING.md`](docs/CONFIG_AND_TUNING.md)。

---

## 全平台原生加速支持矩阵

| 目标平台 | 内嵌于发布 JAR | 外部动态库依赖 | 构建方式 |
| :--- | :---: | :---: | :--- |
| **Linux x86_64** | 是（`META-INF/native/linux-x86_64/libmdtx_native.so`） | **零外部依赖**（静态编入 `lz4` + `zlib`） | `native/build.sh` / CI |
| **Linux ARM64 (aarch64)** | 是（`META-INF/native/linux-aarch64/libmdtx_native.so`） | **零外部依赖**（静态编入 `lz4` + `zlib`） | `native/build.sh --target linux-aarch64` / CI |
| **Windows x86_64** | 是（`META-INF/native/windows-x86_64/mdtx_native.dll`） | **零外部依赖**（静态编入 `lz4` + `zlib` + MinGW 静态运行时） | `native/build.sh --target windows-x86_64` / CI |
| **Android (arm64-v8a / armeabi-v7a)** | 按需通过 NDK 编译 | **零外部依赖** | `native/build-android.sh` + `native/CMakeLists.txt` |
| 其他未知平台 | 自动无感回退纯 Java | 无 | 无需操作 |

详见 [`docs/CROSS_PLATFORM_NATIVE.md`](docs/CROSS_PLATFORM_NATIVE.md)。

---

## 混合同服机制（与 `mdtx-narrowband-client` 协同）

1. 新玩家连接完成世界加载后，若客户端安装了 V2 Mod，会通过 Mindustry 原生 `Call.serverPacketReliable("v2:hello", ...)` 发起能力协商；原版客户端不发送此包，服务端零感知。
2. 服务端校验 `v2ProtocolEnabled == true` 且版本匹配后，标记该连接的 `NetConnection.v2State` 为激活并回复 `"v2:ack"`。
3. 每个同步周期中，`EntitySyncOptimizer` 自动跳过已激活 V2 的连接，由 `V2Protocol.syncV2Connections()` 独立向其发送 1-MTU 分片列式增量帧（`"v"`）与事件批处理包（`"e"`）；未装 Mod 的玩家继续享受全部 Line A 带宽优化，互不干扰。

---

## 源码编译与补丁应用指南

- 将本仓库 `src/mindustryX/` 拷贝到 MindustryX 根目录 `src/mindustryX/`，将 `native/` 拷贝到根目录 `native/`。
- 在 MindustryX `work/` 子仓库应用 `patches/` 中的两个标准补丁（详见 [`patches/README.md`](patches/README.md)）。
- 在 `work/` 目录执行：
  ```bash
  ./gradlew :server:dist -Pbuildversion=160.8 -x :tools:pack
  ```

完整的 commit 锁定、上游补丁栈顺序与可复现步骤见 [`docs/UPSTREAM.md`](docs/UPSTREAM.md)；不想自己编译可直接下载 Release 里的源码包，包内 `build.sh` 一键重建。

---

## 已知代价与权衡简表

| 模块 | 默认状态 | 潜在权衡 | 关闭/调优方式 |
| :--- | :---: | :--- | :--- |
| S1 单位微抖动死区（`entityDeadbandEnabled`） | 开启 | 非开火状态下机甲腿部/炮管极微幅预瞄转动在死区内跳过（开火瞬间立即关闭死区全量同步） | `config entityDeadbandEnabled false` |
| S2 三级 AOI 降频（`entityAoiEnabled`） | 开启 | 屏幕视野 + 20 格外单位降为 1/2× 或 1/5× 频率更新（绝不删除单位，停下自动补发定帧） | `config entityAoiEnabled false` |
| S3 生产建筑慢速分级（`blockProductionSlowTier`） | 开启 | 工厂/发电机/分离机同步周期放宽至 12s（炮台/核心/建造块保持 6s 变化即发） | `config blockProductionSlowTier false` |
| V2 协议量化（`v2ProtocolEnabled`） | 开启 | 仅对装了 V2 Mod 的客户端生效，坐标量化精度为 1/64 格（0.125 px），每 5 秒绝对坐标自愈 | `config v2ProtocolEnabled false` |

---

## 文档索引

- [架构设计详解（带宽优化 + C++20 JNI + V2 分流）](docs/ARCHITECTURE.md)
- [配置参数与调优预设手册](docs/CONFIG_AND_TUNING.md)
- [全平台 C++20 原生库编译与零依赖说明](docs/CROSS_PLATFORM_NATIVE.md)
- [生产服务器部署、验收与回滚手册](docs/DEPLOYMENT.md)
- [上游来源与可复现构建](docs/UPSTREAM.md)
- [发布流程（Release 三件套）](docs/RELEASE.md)
- [MindustryX 补丁应用说明](patches/README.md)
