# MindustryX 标准补丁说明

本目录包含面向 **MindustryX `work/` 子仓库**（基于 Mindustry v160.8 + Patch 0080 基线）生成的两份标准 Git 补丁：

> 基线锁定：MindustryX 骨架 `892b21914c18`（tag `prerelease-2026.11.28.B513`），`work/` 子模块 `19a0f40d44514f4802a8b79770456e7e32e34da0`；应用本目录补丁前，必须先应用上游 `patches/picked/*` 与 `patches/client/0001..0080`。完整来源与可复现步骤见 [`../docs/UPSTREAM.md`](../docs/UPSTREAM.md)。

1. `0081-feat-unified-integrate-Line-A-bandwidth-optimization.patch`
   - 合入实现线 A（`NetServer.java`、`NetConnection.java`、`ArcNetProvider.java`）与实现线 B（`PhysicsProcess.java`、`Pathfinder.java`、`ArcNetProvider.java` 1+1>2 协同压缩与原生加速库）的全部最小侵入接入点。
2. `0082-feat-unified-merge-hardened-V2-collaborative-protoco.patch`
   - 接入公网加固 V2 客户端 Mod 协同协议分流（`NetServer.java`、`NetClient.java`、`NetConnection.java`、`EntitySyncOptimizer` 协同与多平台原生库打包）。

## 应用方式

1. 将本仓库的 `src/mindustryX/` 拷贝至 MindustryX 根目录 `src/mindustryX/`，将 `native/` 拷贝至根目录 `native/`。
2. 将预编译原生库拷贝至 `work/server/src/main/resources/META-INF/native/<os>-<arch>/`。
3. 在 MindustryX `work/` 目录下按顺序应用补丁：
   ```bash
   cd work
   git am /path/to/patches/0081-feat-unified-integrate-Line-A-bandwidth-optimization.patch
   git am /path/to/patches/0082-feat-unified-merge-hardened-V2-collaborative-protoco.patch
   ```
4. 编译无头服务端 JAR：
   ```bash
   ./gradlew :server:dist -Pbuildversion=160.8 -x :tools:pack
   ```
