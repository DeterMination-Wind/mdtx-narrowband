# 上游来源与可复现构建

本仓库是**覆盖层（overlay）仓库**：它不包含 Mindustry / MindustryX / Arc 的全部源码，只包含本项目的补丁、新增源码与原生库。发布二进制时必须能对应到确定的上游版本，本文件把所有来源**钉死到具体 commit**。

## 一、版本锁定（当前发布：160.8）

| 组件 | 仓库 | 固定 Commit | 说明 |
| :--- | :--- | :--- | :--- |
| MindustryX 骨架 | [TinyLake/MindustryX](https://github.com/TinyLake/MindustryX) | `892b21914c18` | tag `prerelease-2026.11.28.B513`，2026-11-28 |
| 游戏核心 | [Anuken/Mindustry](https://github.com/Anuken/Mindustry) | `19a0f40d44514f4802a8b79770456e7e32e34da0` | MindustryX 的 `work/` 子模块指针 |
| Arc 渲染/IO 库 | [Anuken/Arc](https://github.com/Anuken/Arc) | `2f367c89060e89f743982012fba27c932736b050` | MindustryX 的 `Arc/` 子模块指针 |
| 构建工具 | JDK | 21（最低 17） | `:server:dist` 使用 Gradle Wrapper |

## 二、补丁栈（严格按序）

`work/` 上的完整补丁顺序：

1. MindustryX `patches/picked/*` — 1 个补丁
2. MindustryX `patches/client/0001` ~ `0080` — 80 个补丁
3. 本仓库 `patches/0081-feat-unified-integrate-Line-A-bandwidth-optimization.patch`
4. 本仓库 `patches/0082-feat-unified-merge-hardened-V2-collaborative-protoco.patch`

`Arc/` 上的补丁：MindustryX `patches/arc/*`（由上游 `scripts/applyPatches.sh` 负责）。

> `0081`/`0082` 的基线正是「`19a0f40` + 上游 0080 补丁栈」，因此**必须先应用上游补丁**，再应用本仓库补丁，顺序颠倒会补丁失败。

## 三、构建命令

```bash
# 1. 按上面的 commit 检出 MindustryX 骨架（含 work / Arc 子模块）
git clone https://github.com/TinyLake/MindustryX
cd MindustryX
git checkout 892b21914c18
git submodule update --init --recursive

# 2. 应用上游补丁栈
bash scripts/applyPatches.sh

# 3. 铺入本仓库覆盖层
cp -r /path/to/mdtx-narrowband/src/mindustryX src/
cp -r /path/to/mdtx-narrowband/native native/

# 4. 应用本仓库补丁（在 work/ 内）
cd work
git apply /path/to/mdtx-narrowband/patches/0081-feat-unified-integrate-Line-A-bandwidth-optimization.patch
git apply /path/to/mdtx-narrowband/patches/0082-feat-unified-merge-hardened-V2-collaborative-protoco.patch

# 5. 构建无头服务端
./gradlew :server:dist -Pbuildversion=160.8 -x :tools:pack
# 产物：work/server/build/libs/server-release.jar
```

## 四、GPL-3.0 合规

上游 Mindustry / MindustryX / Arc 均为 **GPL-3.0**，本项目覆盖层同样以 GPL-3.0 发布（见 `LICENSE`）。

每次发布二进制时，Release 附带 **完整对应源码包** `mdtx-narrowband-source-<version>.tar.gz`，其内容为：

- 上述三个上游仓库在锁定 commit 的源码快照（不含 `.git`）
- 已按顺序应用全部补丁后的 `work/` 与根 `src/mindustryX/`
- 本仓库覆盖层（`src/`、`native/`、`patches/`、文档）
- `SOURCE.md`（来源表 + 构建/校验说明）与 `build.sh`（一键重建）

源码包可通过 `scripts/build_source_bundle.sh` 重新生成（见 [`RELEASE.md`](RELEASE.md)）。

## 五、校验

发布 JAR 与源码包的 SHA-256 记录在 Release 的 `SHA256SUMS` 附件中，同时写入 README 与 `SOURCE.md`。功能一致性以 commit + 补丁栈为准；Gradle 构建存在时间戳/压缩差异，不保证逐字节可复现。
