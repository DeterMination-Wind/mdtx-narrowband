# 发布流程（Release 三件套）

本项目遵循 GPL-3.0 的分发要求：**每次发布二进制，必须同时提供对应源码**。因此仓库不再把 JAR 提交进 Git（避免仓库膨胀、也避免二进制散落），而是每次发版产出固定三件套：

| 附件 | 内容 | 生成方式 |
| :--- | :--- | :--- |
| `mindustryx-unified-server-<ver>.jar` | 可执行无头服务端 | 见 [`UPSTREAM.md`](UPSTREAM.md) 的构建命令 |
| `mdtx-narrowband-source-<ver>.tar.gz` | 完整对应源码（上游快照 + 全部补丁 + 覆盖层 + `build.sh`） | `scripts/build_source_bundle.sh` |
| `PATCHES.txt` + `SHA256SUMS` | 补丁清单（含 sha256）、附件校验和 | `scripts/release.sh` 自动生成 |

## 一、准备二进制

```bash
# 在 MindustryX 源码树中按 docs/UPSTREAM.md 应用补丁后
cd work
./gradlew :server:dist -Pbuildversion=160.8 -x :tools:pack
# 产物：work/server/build/libs/server-release.jar

# 放到本仓库约定位置
cp work/server/build/libs/server-release.jar /path/to/mdtx-narrowband/dist/mindustryx-unified-server-160.8.jar
```

`dist/` 已被 `.gitignore` 忽略，只作为本地发布暂存目录。

## 二、生成源码包

```bash
bash scripts/build_source_bundle.sh
# 产物：dist-source/mdtx-narrowband-source-160.8.tar.gz
```

脚本会：

1. 按 `docs/UPSTREAM.md` 锁定的 commit 下载三个上游源码快照（`codeload.github.com`）；
2. 依次应用 MindustryX `picked` → `client/0001..0080` → 本仓库 `0081`/`0082`；
3. 铺入 `src/mindustryX/`、`native/` 覆盖层，附带 `MDTX-docs/`、`MDTX-patches/`；
4. 生成包内 `SOURCE.md`（来源表 + 校验说明）与 `build.sh`；
5. 输出 tar.gz 并打印 SHA-256。

可选参数：

```bash
bash scripts/build_source_bundle.sh \
  --version 160.8 \
  --out /data/release \
  --mindustryx-ref 892b21914c18 \
  --work-ref 19a0f40d44514f4802a8b79770456e7e32e34da0 \
  --arc-ref 2f367c89060e89f743982012fba27c932736b050

# 网络受限时
GITHUB_MIRROR=https://gh-proxy.net/ bash scripts/build_source_bundle.sh
# 或
CURL_PROXY=http://127.0.0.1:7877 bash scripts/build_source_bundle.sh
```

## 三、创建 Release

```bash
bash scripts/release.sh --version 160.8
# 先预览可加 --draft
```

脚本会校验两件产物存在，生成 `SHA256SUMS`（jar + source）和 `PATCHES.txt`（上游锁定 commit + 本仓库补丁及其 sha256），然后 `gh release create` 一并上传。

发布后核对：

```bash
gh release view v160.8 --json assets --jq '.assets[] | .name + " " + (.size|tostring)'
```

确认 `.jar` 附件**只有一个**（Mindustry 游戏内安装器只认第一个 `.jar`，见工作区 `AGENTS.md` 的发布安全条款）。

## 四、版本号约定

- `160.8` 表示 Mindustry 上游版本；本项目自身的迭代以补丁序号（0081/0082…）体现，不单独造语义化版本号。
- 若升级上游基线（新的 MindustryX 快照），同步更新 `docs/UPSTREAM.md` 的三个 commit 与 `scripts/build_source_bundle.sh` 的默认值，再发新 Release。
