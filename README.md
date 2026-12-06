# MDTX NetOpt（MDTX 带宽优化）—— MindustryX 热加载网络优化插件

面向 **Mindustry v160.8 / MindustryX** 服务端的**零核心补丁**网络优化插件：通过 ScriptAgent4MindustryExt（`.kts` + `@file:Import`）即可热加载、热切换模式、热卸载，并支持反复 `sa reload`，无需修改或重新编译服务端。

1. **传输层原生压缩（Line A）**：反射包装 `ArcNetProvider` 的序列化器，把 UDP 包体换成自包含 C++20 `liblz4` HC6 / zlib 压缩，同时保持原版协议与客户端零改动。
2. **重复包去重**：原版 / 普通 MindustryX 客户端下自动抑制重复的 `ClientPlanSnapshotReceivedCallPacket`、`StateSnapshotCallPacket`、`BlockSnapshotCallPacket`。
3. **V2 协同协议**：装了 [`mdtx-narrowband-client`](https://github.com/DeterMination-Wind/mdtx-narrowband-client) 的玩家通过 `"v2:hello"` / `"v2:ack"` 无感升级到 1-MTU 列式增量同步，实体同步带宽降幅可达 **85% ~ 88%**；未装 Mod 的玩家继续走优化后的原版协议，**同服共存、互不干扰**。

---

## 下载

| 附件 | 说明 |
| :--- | :--- |
| [`mdtx-netopt-1.1.0.jar`](https://github.com/DeterMination-Wind/mdtx-narrowband/releases/latest) | 插件 JAR，内置 Linux x86_64 / Linux ARM64 / Windows x86_64 原生库 |
| `netopt.kts` | ScriptAgent4MindustryExt 加载脚本 |
| `mdtx-netopt-source-1.1.0.tar.gz` | **完整对应源码**（插件 Java + C++20 + 构建脚本），GPL-3.0 合规 |
| `SHA256SUMS` | 附件校验和 |

> 二进制与源码包只走 [Releases](https://github.com/DeterMination-Wind/mdtx-narrowband/releases)，不提交进 Git。发版流程见 [`docs/RELEASE.md`](docs/RELEASE.md)。

---

## 安装（三步）

前置：标准 MindustryX 无头服务端 + ScriptAgent4MindustryExt（开发验证版本 `3.2.1-allInOne`）。

1. 把 `mdtx-netopt-1.1.0.jar` 放进服务端 `config/scripts/libs/`
2. 把 `netopt.kts` 放进服务端 `config/scripts/`
3. 服务端控制台执行：

```text
sa load netopt      # 首次加载
sa reload netopt    # 之后热重载
netopt status
```

加载成功时日志出现：

```text
[MDTX-NetOpt] Native C++20 liblz4 acceleration active (ABI=1, lib=...)
[MDTX-NetOpt] Enabled v1.1.0 (mode=full, native=true, serializerHooked=true)
```

- 原生库不可用（未知平台 / 加载失败）时自动回退纯 Java `lz4-java`，功能不受影响。
- `sa reload netopt` 可反复执行；禁用/卸载脚本时会走完整清理（恢复原序列化器、反注册全部监听器、通知 V2 客户端回退原版同步、删除临时 `.so`/`.dll`）。
- 远程导入：可把 `netopt.kts` 里的 `@file:Import` 改成 HTTPS URL + `#sha256=...` 校验（脚本头部有示例）。

---

## 运行时模式

```text
netopt status
netopt mode <full|lossless|v2only|off>
```

| 模式 | 行为 |
| :--- | :--- |
| `full`（默认） | 原生 LZ4-HC6 序列化器 + Plan/State/Block 去重 + V2 协同协议 |
| `lossless` | 原生 LZ4-HC6 序列化器 + 无损 Plan/Block 去重（不启用 V2） |
| `v2only` | 原生 LZ4-HC6 序列化器 + 仅启用 V2 协同协议 |
| `off` | 旁路全部优化逻辑 |

`netopt` 命令需要权限 `mdtx.netopt.admin`。模式切换即时生效；从 `full`/`v2only` 切走时，会向活跃 V2 客户端发送 `v2:off` 让其平滑回到原版同步。

---

## 实测收益（高负载 13.11 Mbps 原版基线场景）

| 服务端配置 | 客户端要求 | 出站带宽降幅 | UDP 包频（PPS）降幅 |
| :--- | :--- | :---: | :---: |
| 原版 MindustryX v160.8 | 零要求 | 基准（13.11 Mbps） | 基准 |
| **本插件默认 `full`** | 零要求 | **-47% 左右** | **-73% 左右** |
| **本插件 `full` + V2 客户端 Mod** | 可选安装轻量 Mod | **-85% ~ -88%** | **-88% 左右** |

V2 帧严格 ≤ 1280 B（1-MTU 零 IP 分片），并带 `BIT_ABS_POS` 绝对坐标每 5 秒自愈与 FoW 迷雾闭环。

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
# 1. 原生库（三平台交叉编译 + ASan/UBSan 自测）
bash native/build.sh

# 2. 插件 JAR（需要一个 MindustryX 服务端 JAR 作为编译期 classpath）
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
# 产物：dist/mdtx-netopt-<VERSION>.jar + .sha256

# 3. 源码包与发布（可选）
bash scripts/build_source_bundle.sh
bash scripts/release.sh --skip-build
```

`VERSION` 文件是唯一版本来源；构建脚本会把它写入产物文件名。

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

- **1.1.0**：仓库转为「热加载插件」形态，取代此前的「补丁版可执行服务端 JAR + 24 MB 源码包」流程；`v160.8` 及更早的 Release 仍可下载，但不再维护。
