# MDTX NetOpt (MindustryX Narrowband)

[中文](#中文) | [English](#english)

---

&lt;a id=&quot;中文&quot;&gt;&lt;/a&gt;
## 中文

面向 **[MindustryX](https://github.com/TinyLake/MindustryX)** 服务端的**零核心补丁**热加载网络优化插件，基于 **[ScriptAgent4MindustryExt（SA4）](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt)** 运行，无需修改或重新编译服务端，支持热加载、在线切换模式、热卸载及反复 `sa reload`。

> **生产验证**：本插件已在**虚空岛（Lost Land）**服务器实际部署使用。

### 前置依赖与快速部署

| 组件 | 是否必需 | 说明 |
| :--- | :---: | :--- |
| **[MindustryX](https://github.com/TinyLake/MindustryX)** | 必需 | 标准 MindustryX 无头服务端（Mindustry v160.8 基线及之后版本） |
| **[ScriptAgent4MindustryExt（SA4）](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt)** | 必需 | 脚本加载框架（开发验证版本 `3.2.1-allInOne`） |
| **[mdtx-narrowband-client](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client)** | 可选 | 客户端轻量 Mod；安装后自动启用 V2 协同协议，未安装仍可正常进服并享受服务端侧优化 |

1. 前往 [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases%2Flatest) 下载 `mdtx-netopt-1.1.0.jar` 与 `netopt.kts`。
2. 分别放入 `config/scripts/libs/` 与 `config/scripts/`（不触碰地图、存档、Mod 与 `settings.bin`）。
3. 控制台执行 `sa load netopt` 与 `netopt status` 验收；运行时可通过 `netopt mode <full|lossless|v2only|off>` 在线切换模式（需权限 `mdtx.netopt.admin`）。

完整部署步骤、目录结构、远程导入、验收标志、升级回滚与故障排查请见 **[部署指南（docs/DEPLOYMENT.md）](https://www.google.com/search?q=docs%2FDEPLOYMENT.md)**。

### 优化原理简介

- **总体与 V2 省流量**：传输层小包 / 不可压缩包原样直发、可压缩大包先经 LZ4-HC6 压缩再发；对原版与普通客户端自动过滤重复的建造计划包与连续空计划，并按时间窗与内容哈希对状态快照和方块快照去重降频；安装 [V2 客户端 Mod](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) 后自动协商走 `"v"` 专用二进制通道，通过列式编码打包同类数据、字段级位掩码增量只发变化项、1/64 格坐标量化缩短位置、运动预测与死区过滤做到「猜准不发、猜不准补」，单帧严控在 1-MTU（≤ 1280 B）内避免 IP 分片，并配合每 5 秒 `BIT_ABS_POS` 绝对坐标自愈与战争迷雾（FoW）闭环；未装 Mod 的玩家同服共存、互不干扰。
- **C++20 JNI 原生加速层**：插件内嵌零外部依赖的 `libmdtx_native`（静态编入 `lz4` v1.9.4 与 `zlib` v1.3.1），通过 JNI 直接对 `DirectByteBuffer` 执行原生 LZ4-HC6 压缩与解压，开箱支持 Linux x86_64、Linux ARM64 与 Windows x86_64；原生调用连续失败 3 次自动熔断回退至纯 Java 实现，保证服务不挂。

### 实测数据（高负载 13.11 Mbps 原版基线）

| 服务端配置 | 客户端要求 | 出站带宽降幅 | UDP 包频（PPS）降幅 |
| :--- | :--- | :---: | :---: |
| 原版 MindustryX v160.8 | 零要求 | 基准（13.11 Mbps） | 基准 |
| **本插件默认 `full`** | 零要求 | **约 -47%** | **约 -73%** |
| **本插件 `full` + V2 客户端 Mod** | 可选安装 [轻量 Mod](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) | **-85% ~ -88%** | **约 -88%** |

### 从源码构建

```bash
bash native/build.sh
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
```

`VERSION` 为唯一版本号来源；完整发版与 GPL-3.0 源码包流程见 [docs/RELEASE.md](https://www.google.com/search?q=docs%2FRELEASE.md)。

### 文档索引

- [部署、热重载、验收与回滚](https://www.google.com/search?q=docs%2FDEPLOYMENT.md)
- [架构设计（序列化器包装 + 去重 + V2 协议 + 原生层）](https://www.google.com/search?q=docs%2FARCHITECTURE.md)
- [运行时模式与调优](https://www.google.com/search?q=docs%2FCONFIG_AND_TUNING.md)
- [三平台原生库与零依赖说明](https://www.google.com/search?q=docs%2FCROSS_PLATFORM_NATIVE.md)
- [发布流程（JAR + kts + 源码包 + 校验和）](https://www.google.com/search?q=docs%2FRELEASE.md)
- [兼容性与上游基线](https://www.google.com/search?q=docs%2FUPSTREAM.md)

### 版本说明

- **1.1.0**：转型为热加载插件形态，取代此前的补丁版可执行服务端 JAR 流程；`v160.8` 及更早 Release 仍可下载，但不再维护。

---

&lt;a id=&quot;english&quot;&gt;&lt;/a&gt;
## English

A **zero-core-patch**, hot-reloadable network optimization plugin for **[MindustryX](https://github.com/TinyLake/MindustryX)** headless servers, loaded via **[ScriptAgent4MindustryExt (SA4)](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt)**. No server source edits or recompilation required—supports live mode switching, clean unloading, and repeated `sa reload`.

> **Production Use**: Currently deployed and running on the **Lost Land** community server.

### Prerequisites & Quick Start

| Component | Required | Notes |
| :--- | :---: | :--- |
| **[MindustryX](https://github.com/TinyLake/MindustryX)** | Yes | Standard MindustryX headless server (v160.8 baseline or newer) |
| **[ScriptAgent4MindustryExt (SA4)](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2Fway-zer%2FScriptAgent4MindustryExt)** | Yes | Kotlin script loader for `netopt.kts` and the plugin JAR (verified on `3.2.1-allInOne`) |
| **[mdtx-narrowband-client](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client)** | Optional | Lightweight client mod enabling the V2 protocol; vanilla clients connect normally and still benefit from server-side optimizations |

1. Download `mdtx-netopt-1.1.0.jar` and `netopt.kts` from [Releases](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband%2Freleases%2Flatest).
2. Place them in `config/scripts/libs/` and `config/scripts/` respectively (never touches maps, saves, mods, or `settings.bin`).
3. Run `sa load netopt` and `netopt status` in the server console. Switch modes live with `netopt mode <full|lossless|v2only|off>` (requires `mdtx.netopt.admin`).

For full setup instructions, verification logs, remote `@file:Import`, upgrades, rollback, and troubleshooting, see **[Deployment Guide (docs/DEPLOYMENT.md)](https://www.google.com/search?q=docs%2FDEPLOYMENT.md)**.

### How It Works

- **Transport & V2 Bandwidth Reduction**: At the transport layer, incompressible/small packets pass through untouched while compressible frames are compressed with native LZ4-HC6. For vanilla and standard MindustryX clients, duplicate build-plan packets, consecutive empty plans, and redundant state/block snapshots are deduplicated. Clients with the optional [V2 client mod](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) automatically negotiate a dedicated `"v"` binary channel featuring columnar (SoA) packing, field-level bitmask deltas, 1/64-tile coordinate quantization, dead-reckoning motion prediction with a 1.2 px dead zone, strict 1-MTU frames (≤ 1280 B, zero IP fragmentation), 5 s `BIT_ABS_POS` absolute-position self-healing, and full Fog-of-War (FoW) synchronization. Vanilla and V2 clients coexist seamlessly on the same server.
- **C++20 JNI Native Acceleration**: Bundles a zero-dependency `libmdtx_native` library (statically linking `lz4` v1.9.4 and `zlib` v1.3.1) for Linux x86_64, Linux ARM64, and Windows x86_64, compressing `DirectByteBuffer` payloads directly via JNI. A 3-strike circuit breaker automatically falls back to pure-Java `lz4-java` on consecutive failures so the server stays up.

### Benchmarks (13.11 Mbps Heavy-Load Vanilla Baseline)

| Server Setup | Client Requirement | Outbound Bandwidth | UDP Packet Rate (PPS) |
| :--- | :--- | :---: | :---: |
| Stock MindustryX v160.8 | None | Baseline (13.11 Mbps) | Baseline |
| **Plugin default (`full`)** | None | **~-47%** | **~-73%** |
| **Plugin `full` + V2 Client Mod** | Optional [lightweight mod](https://www.google.com/search?q=https%3A%2F%2Fgithub.com%2FDeterMination-Wind%2Fmdtx-narrowband-client) | **-85% to -88%** | **~-88%** |

### Build from Source

```bash
bash native/build.sh
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
```

### Documentation

- [Deployment, Hot-Reload, Verification \& Rollback](https://www.google.com/search?q=docs%2FDEPLOYMENT.md)
- [Architecture](https://www.google.com/search?q=docs%2FARCHITECTURE.md)
- [Runtime Modes \& Tuning](https://www.google.com/search?q=docs%2FCONFIG_AND_TUNING.md)
- [Cross-Platform Native Library](https://www.google.com/search?q=docs%2FCROSS_PLATFORM_NATIVE.md)
- [Release Process](https://www.google.com/search?q=docs%2FRELEASE.md)
- [Compatibility \& Upstream Baseline](https://www.google.com/search?q=docs%2FUPSTREAM.md)
