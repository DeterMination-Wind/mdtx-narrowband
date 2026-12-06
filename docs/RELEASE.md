# 发布流程

每次发布二进制产物均需同步提供**完整对应源码**（GPL-3.0 协议要求）。Git 仓库不提交 JAR 文件，所有构建产物统一通过 GitHub Releases 分发。

## 附件约定

| 附件 | 内容 | 生成方式 |
| :--- | :--- | :--- |
| `mdtx-netopt-<ver>.jar` | 插件包（classes + 三平台原生库） | `scripts/build_plugin.sh` |
| `netopt.kts` | ScriptAgent 加载脚本（与 JAR 版本匹配） | 仓库内 `plugin/netopt.kts` |
| `mdtx-netopt-source-<ver>.tar.gz` | 插件 Java + C++ 源码 + 构建脚本 + 文档 | `scripts/build_source_bundle.sh` |
| `SHA256SUMS` | 上述三个附件的 SHA-256 校验和 | `scripts/release.sh` |

## 一、更新版本号

版本号的唯一来源为仓库根目录的 `VERSION` 文件，变更时需同步更新以下位置：

1. `VERSION`（例如 `1.1.0`）
2. `plugin/src/mindustryX/netopt/NetOptPlugin.java` 中的 `VERSION` 常量
3. `plugin/netopt.kts` 中 `@file:Import("libs/mdtx-netopt-<ver>.jar")` 的文件名（若使用远程 URL，需同步更新 `#sha256=`）

## 二、构建

```bash
# 1. 构建原生库（若 native/ 无变更可跳过，直接复用 native/build 现有产物）
bash native/build.sh

# 2. 构建插件 JAR（MINDUSTRY_JAR 需指向 MindustryX 服务端 JAR）
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
# 产物：dist/mdtx-netopt-<ver>.jar 与 .sha256

# 3. 构建源码包
bash scripts/build_source_bundle.sh
# 产物：dist-source/mdtx-netopt-source-<ver>.tar.gz
```

发布前检查 JAR 目录结构：

```bash
unzip -l dist/mdtx-netopt-<ver>.jar
# 应包含 mindustryX/netopt/*.class、mindustryX/nativeaccel/*.class
# 以及 META-INF/native/{linux-x86_64,linux-aarch64,windows-x86_64}/
```

## 三、创建 Release

```bash
bash scripts/release.sh --skip-build          # 使用已构建产物直接发布
bash scripts/release.sh --skip-build --draft  # 创建草稿用于预览
```

脚本会自动生成 `SHA256SUMS` 与 Release 说明，并调用 `gh release create --latest` 上传全部四个附件。

发布后核对附件列表：

```bash
gh release view v<ver> --json assets --jq '.assets[] | .name + " " + (.size|tostring)'
```

## 四、冒烟验证（建议每次发版前执行）

在测试服务端控制台依次执行：

```text
sa reload netopt
netopt status
netopt mode lossless
netopt mode full
sa reload netopt
```

验收要点：加载日志包含 `Native ... active` 与 `Enabled v<ver>`；`netopt status` 显示 `serializerHooked=true`；反复执行 `sa reload` 不出现 `already loaded in another classloader` 异常。

## 五、兼容性说明

插件依赖 MindustryX 的 `mindustryX.events.SendPacketEvent`、`mindustryX.gen.ClientPlanSnapshotReceivedCallPacket` 与 `Net.fakeServer`，并要求 ScriptAgent4MindustryExt 支持 `@file:Import` 与包内脚本类加载。详细基线版本见 [`UPSTREAM.md`](UPSTREAM.md)。
