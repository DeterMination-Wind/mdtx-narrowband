# 兼容性与上游基线

本插件运行在**标准 MindustryX 服务端**上，不随附服务端本体。发布物仅包含插件 JAR、`netopt.kts` 与源码包。

## 一、开发与验证基线

| 组件 | 版本 / Commit | 说明 |
| :--- | :--- | :--- |
| MindustryX | `892b21914c18`（`prerelease-2026.11.28.B513`） | 插件编译与联调所用的服务端源码基线 |
| Mindustry | `19a0f40d44514f4802a8b79770456e7e32e34da0` | MindustryX 的 `work/` 子模块 |
| Arc | `2f367c89060e89f743982012fba27c932736b050` | MindustryX 的 `Arc/` 子模块 |
| ScriptAgent4MindustryExt | `3.2.1-allInOne` | `@file:Import`、脚本类加载与 `sa reload` 的验证版本 |
| JDK | 17+ | 插件以 `--release 17` 编译 |

## 二、插件依赖的 API

| API | 用途 | 缺失时的表现 |
| :--- | :--- | :--- |
| `mindustryX.events.SendPacketEvent` | 发送侧拦截与去重 | 脚本加载即抛出 `NoClassDefFoundError` |
| `mindustryX.gen.ClientPlanSnapshotReceivedCallPacket` | 计划包去重 | 同上 |
| `mindustry.Net.fakeServer` | 序列化器替换判定 | 同上 |
| `Vars.netServer.addPacketHandler/remove` | `"v2:hello"` 协议协商 | 同上 |
| `arc.net.Server.serializer` 字段 | 传输层包装 | `serializerHooked=false`，其余功能仍可用 |

因此，本插件适用于**该基线及之后**的 MindustryX 服务端；更旧的构建版本（例如 2026-05 的构建）因缺少 `ClientPlanSnapshotReceivedCallPacket`，需先升级服务端。升级 MindustryX 后若出现 `serializerHooked=false`，通常由 `arc.net.Server` 字段名变化引起，请附日志提交 Issue。

## 三、构建依赖

`scripts/build_plugin.sh` 仅需提供一个 MindustryX 服务端 JAR 作为编译期 classpath：

```bash
MINDUSTRY_JAR=/path/to/work/server/build/libs/server-release.jar \
  bash scripts/build_plugin.sh
```

该 JAR 可以是上游自行构建的产物，也可以是包含其他插件的整合服务端 JAR——本插件不链接其中的业务代码，仅依赖上述公开 API。

## 四、与客户端 Mod 的版本配对

| 服务端插件 | 客户端 Mod | 协议 |
| :--- | :--- | :--- |
| `1.1.x` | `mdtx-narrowband-client` `1.0.x` | V2 protocol `ver=1`（`caps=delta,soa,quant,dr,batch`） |

插件在 `v2only` / `full` 模式下接收 `"v2:hello"`（`ver=1`）并回复 `"v2:ack"`；客户端未安装 Mod 或协议版本不匹配时会自动保持原版同步，无需任何额外配置。
