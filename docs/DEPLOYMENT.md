# 生产服务器部署、升级验收与回滚手册

本手册适用于将 `mindustryx-unified-server-160.8.jar`（从 [Releases](https://github.com/DeterMination-Wind/mdtx-narrowband/releases) 下载）部署或平滑升级至生产无头 Mindustry 服务器。

---

## 一、前置要求与安全红线

1. **Java 版本**：必须为 **Java 17 及以上**（`java -version` 显示 `17.x` 或 `21.x`）。
2. **只替换服务端程序 JAR**：绝不删除或改动 `config/maps/`、`config/saves/`、`config/mods/`、`config/settings.bin`。
3. **强制保留回滚备份**：替换前必须保留带时间戳的原 JAR 备份（`scripts/deploy_mdtx_unified.sh` 已自动完成）。

---

## 二、使用自动化脚本安全升级（推荐）

将 `mindustryx-unified-server-160.8.jar` 与 `scripts/deploy_mdtx_unified.sh` 上传至目标服务器同一目录后：

### 1. systemd 托管服务
```bash
chmod +x deploy_mdtx_unified.sh
bash deploy_mdtx_unified.sh /path/to/server-release.jar mindustry.service
```
脚本将自动执行：停止服务 → 备份原 JAR（`<TARGET_JAR>.bak.<timestamp>`）→ 原子替换 → 启动服务并打印状态。

### 2. MCSManager / Docker / screen / tmux 托管
1. 先在面板或控制台向原实例发送 `stop` 等待存档写盘并完全退出。
2. 仅执行备份与原子替换（不传服务名）：
   ```bash
   bash deploy_mdtx_unified.sh /path/to/server-release.jar
   ```
3. 通过原面板、Docker 容器或启动脚本重新拉起实例。

---

## 三、上线验收清单（必须全部通过）

1. **原生 C++20 加速激活**：查看启动日志，确认出现：
   ```text
   [MDTX-Native] Native acceleration active (ABI=1, codec=true, physics=true, pathfinder=true).
   ```
   > 若日志提示 `Native acceleration unavailable (...), falling back to pure Java.`，服务端仍可 100% 正常工作（仅回退纯 Java 实现），可检查 CPU 指令集或运行用户的临时目录写权限。
2. **配置项加载核验**：在控制台执行 `config`，确认以下核心键存在且无 `[E]` 报错日志：
   - `bwOptEnabled` = `true`
   - `lz4CompressionLevel` = `6`
   - `snapshotMaxUdpPayload` = `1280`
   - `streamChunkSize` = `8192`
   - `v2ProtocolEnabled` = `true`
3. **联机实测**：使用原版 v160.8 客户端与 MindustryX 客户端分别直连测试进图、单位移动、建筑同步、蓝图预览与 `/sync` 重载。

---

## 四、一键回滚步骤

若升级后出现启动失败、第三方插件不兼容或异常堆栈，立即回滚：

```bash
# systemd 示例
systemctl stop mindustry.service
cp -a /path/to/server-release.jar.bak.<TIMESTAMP> /path/to/server-release.jar
systemctl start mindustry.service
```
如仅需临时关闭网络优化而无需重启服务，可直接在控制台执行：
```text
config bwOptEnabled false
config v2ProtocolEnabled false
```
