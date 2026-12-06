# MDTX NetOpt（MDTX 带宽优化）—— MindustryX 热加载网络优化插件

面向 **Mindustry v160.8 / MindustryX** 服务端的**零核心补丁**网络优化插件：通过 ScriptAgent4MindustryExt（`.kts` + `@file:Import`）即可实现热加载、在线切换模式、热卸载以及反复 `sa reload`，无需修改或重新编译服务端。

## 核心特性

1. **传输层原生压缩**：通过反射包装 `ArcNetProvider` 的序列化器，使用自包含的 C++20 `liblz4` HC6 / zlib 压缩 UDP 包体，保持原版协议兼容且客户端零改动。
2. **重复包去重**：针对原版与普通 MindustryX 客户端，自动抑制重复的 `ClientPlanSnapshotReceivedCallPacket`、`StateSnapshotCallPacket` 与 `BlockSnapshotCallPacket`。
3. **V2 协同协议**：安装 [`mdtx-narrowband-client`](https://github.com/DeterMination-Wind/mdtx-narrowband-client) 的客户端通过 `"v2:hello"` / `"v2:ack"` 无感升级至 1-MTU 列式增量同步，实体同步带宽降幅可达 **85% ~ 88%**；未安装 Mod 的客户端继续使用优化后的原版协议，**同服共存、互不干扰**。

---

## 下载

| 附件 | 说明 |
| :--- | :--- |
| [`mdtx-netopt-1.1.0.jar`](https://github.com/DeterMination-Wind/mdtx-narrowband/releases/latest) | 插件 JAR，内置 Linux x86_64 / Linux ARM64 / Windows x86_64 原生库 |
| `netopt.kts` | ScriptAgent4MindustryExt 加载脚本 |
| `mdtx-netopt-source-1.1.0.tar.gz` | **完整对应源码**（插件 Java + C++20 + 构建脚本），符合 GPL-3.0 协议要求 |
| `SHA256SUMS` | 附件 SHA-256 校验和 |

> 二进制产物与源码包仅通过 [Releases](https://github.com/DeterMination-Wind/mdtx-narrowband/releases) 分发，不提交至 Git 仓库。发版流程见 [`docs/RELEASE.md`](docs/RELEASE.md)。

---

## 安装（三步）

前置条件：标准 MindustryX 无头服务端 + ScriptAgent4MindustryExt（开发验证版本 `3.2.1-allInOne`）。

1. 将 `mdtx-netopt-1.1.0.jar` 放入服务端 `config/scripts/libs/` 目录。
2. 将 `netopt.kts` 放入服务端 `config/scripts/` 目录。
3. 在服务端控制台执行：

```text
sa load netopt      # 首次加载
sa reload netopt    # 后续热重载
netopt status
```

加载成功后，控制台日志将输出：

```text
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v1.1.0 (mode=full, native=true, serializerHooked=true)
```

- 原生库不可用（未知平台或加载失败）时会自动回退至纯 Java `lz4-java`，核心功能不受影响。
- `sa reload netopt` 支持反复执行；禁用或卸载脚本时会自动执行完整清理（恢复原序列化器、反注册全部监听器、通知 V2 客户端回退至原版同步、删除临时 `.so` / `.dll` 文件）。
- 支持远程导入：可将 `netopt.kts` 中的 `@file:Import` 修改为 HTTPS URL 并附带 `#sha256=...` 校验（详见脚本头部示例）。

---

## 运行时模式

```text
netopt status
netopt mode <full|lossless|v2only|off>
```

| 模式 | 行为 |
| :--- | :--- |
| `full`（默认） | 原生 LZ4-HC6 序列化器 + Plan / State / Block 去重 + V2 协同协议 |
| `lossless` | 原生 LZ4-HC6 序列化器 + 无损 Plan / Block 去重（不启用 V2） |
| `v2only` | 原生 LZ4-HC6 序列化器 + 仅启用 V2 协同协议 |
| `off` | 旁路全部优化逻辑 |

`netopt` 命令需要 `mdtx.netopt.admin` 权限。模式切换即时生效；从 `full` 或 `v2only` 切换至其他模式时，服务端会向活跃 V2 客户端发送 `v2:off`，使其平滑回退至原版同步。

---

## 实测收益（高负载 13.11 Mbps 原版基线场景）

| 服务端配置 | 客户端要求 | 出站带宽降幅 | UDP 包频（PPS）降幅 |
| :--- | :--- | :---: | :---: |
| 原版 MindustryX v160.8 | 零要求 | 基准（13.11 Mbps） | 基准 |
| **本插件默认 `full`** | 零要求 | **约 -47%** | **约 -73%** |
| **本插件 `full` + V2 客户端 Mod** | 可选安装轻量 Mod | **-85% ~ -88%** | **约 -88%** |

V2 数据帧严格 ≤ 1280 B（1-MTU，零 IP 分片），并支持每 5 秒通过 `BIT_ABS_POS` 发送绝对坐标自愈以及战争迷雾（FoW）闭环。

---

## 原生加速支持矩阵

| 平台 | 内嵌于插件 JAR | 外部依赖 | 构建方式 |
| :--- | :---: | :--- | :--- |
| Linux x86_64 | 是（`META-INF/native/linux-x86_64/libmdtx_native.so`，`-march=x86-64-v2`） | 零（静态编入 `lz4` v1.9.4 + `zlib` v1.3.1） | `native/build.sh` / CI |
| Linux ARM64 | 是（`META-INF/native/linux-aarch64/libmdtx_native.so`） | 零 | `native/build.sh` / CI |
| Windows x86_64 | 是（`META-INF/native/windows-x86_64/mdtx_native.dll`，静态 MinGW 运行时） | 零 | `native/build.sh` / CI |
| 其他平台 | 否 | 无 | 自动回退纯 Java |

详见 [`docs/CROSS_PLATFORM_NATIVE.md`](docs/CROSS_PLATFORM_NATIVE.md)。

---

## 从源码构建

```bash
# 1. 构建原生库（三平台交叉编译 + ASan/UBSan 自测）
bash native/build.sh

# 2. 构建插件 JAR（需提供 MindustryX 服务端 JAR 作为编译期 classpath）
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
# 产物：dist/mdtx-netopt-<VERSION>.jar 及 .sha256

# 3. 打包源码与发布（可选）
bash scripts/build_source_bundle.sh
bash scripts/release.sh --skip-build
```

仓库根目录的 `VERSION` 文件为唯一版本号来源，构建脚本会自动将其写入产物文件名。

---

## 文档索引

- [架构设计（序列化器包装 + 去重 + V2 协议 + 原生层）](docs/ARCHITECTURE.md)
- [运行时模式与调优](docs/CONFIG_AND_TUNING.md)
- [部署、热重载、验收与回滚](docs/DEPLOYMENT.md)
- [三平台原生库与零依赖说明](docs/CROSS_PLATFORM_NATIVE.md)
- [发布流程（JAR + kts + 源码包 + 校验和）](docs/RELEASE.md)
- [兼容性与上游基线](docs/UPSTREAM.md)

---

## 版本说明

- **1.1.0**：仓库转型为「热加载插件」形态，取代此前的「补丁版可执行服务端 JAR + 24 MB 源码包」发布模式；`v160.8` 及更早的 Release 仍可下载，但不再维护。
