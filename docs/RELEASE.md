# 发布流程

每次发布二进制都同时提供**完整对应源码**（GPL-3.0 要求）。仓库不提交 JAR，产物统一走 GitHub Releases。

## 附件约定

| 附件 | 内容 | 生成方式 |
| :--- | :--- | :--- |
| `mdtx-netopt-<ver>.jar` | 插件（classes + 三平台原生库） | `scripts/build_plugin.sh` |
| `netopt.kts` | ScriptAgent 加载脚本（与 JAR 版本匹配） | 仓库内 `plugin/netopt.kts` |
| `mdtx-netopt-source-<ver>.tar.gz` | 插件 Java + C++ + 构建脚本 + 文档 | `scripts/build_source_bundle.sh` |
| `SHA256SUMS` | 三个附件的校验和 | `scripts/release.sh` |

## 一、改版本号

版本唯一来源是仓库根目录的 `VERSION` 文件，同时需要同步：

1. `VERSION`（如 `1.1.0`）
2. `plugin/src/mindustryX/netopt/NetOptPlugin.java` 的 `VERSION` 常量
3. `plugin/netopt.kts` 中 `@file:Import("libs/mdtx-netopt-<ver>.jar")` 的文件名（若使用远程 URL，同时更新 `#sha256=`）

## 二、构建

```bash
# 原生库（若 native/ 未变更可跳过，直接使用 native/build 现有产物）
bash native/build.sh

# 插件 JAR（MINDUSTRY_JAR 指向一个 MindustryX 服务端 JAR）
MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
# 产物：dist/mdtx-netopt-<ver>.jar 与 .sha256

# 源码包
bash scripts/build_source_bundle.sh
# 产物：dist-source/mdtx-netopt-source-<ver>.tar.gz
```

发布前检查 JAR 内容：

```bash
unzip -l dist/mdtx-netopt-<ver>.jar
# 应包含 mindustryX/netopt/*.class、mindustryX/nativeaccel/*.class
# 以及 META-INF/native/{linux-x86_64,linux-aarch64,windows-x86_64}/
```

## 三、创建 Release

```bash
bash scripts/release.sh --skip-build          # 使用已构建产物
bash scripts/release.sh --skip-build --draft  # 草稿预览
```

脚本会生成 `SHA256SUMS`、撰写 Release 说明并 `gh release create --latest` 上传四个附件。

发布后核对：

```bash
gh release view v<ver> --json assets --jq '.assets[] | .name + " " + (.size|tostring)'
```

## 四、冒烟验证（建议每次发版前）

在一个测试服务端上：

```text
sa reload netopt
netopt status
netopt mode lossless
netopt mode full
sa reload netopt
```

确认：加载日志含 `Native ... active` 与 `Enabled v<ver>`；`status` 中 `serializerHooked=true`；反复 `sa reload` 不报 `already loaded in another classloader`。

## 五、兼容性说明

插件依赖 MindustryX 的 `mindustryX.events.SendPacketEvent`、`mindustryX.gen.ClientPlanSnapshotReceivedCallPacket` 与 `Net.fakeServer`，并要求 ScriptAgent4MindustryExt 支持 `@file:Import` 与包内脚本类加载。基线版本见 [`UPSTREAM.md`](UPSTREAM.md)。
