#!/usr/bin/env bash
# 一键部署三合一终极版 MindustryX 服务端脚本（在目标服务器本机执行，root@<TARGET_HOST>）
# 用法: bash deploy_mdtx_unified.sh <现有服务端JAR绝对路径> [systemd服务名(可选)]
# 示例: bash deploy_mdtx_unified.sh /opt/mindustry/server-release.jar mindustry

set -euo pipefail

NEW_JAR="${NEW_JAR:-./mindustryx-unified-server-160.8.jar}"
TARGET_JAR="${1:-}"
SERVICE_NAME="${2:-}"

if [ -z "$TARGET_JAR" ]; then
  echo "用法: bash $0 <现有服务端JAR路径> [systemd服务名(可选)]"
  echo "提示: 可先运行以下命令定位现有 Mindustry 实例:"
  echo "  ps aux | grep -iE 'mindustry|java' | grep -v grep"
  echo "  find / -maxdepth 4 -iname '*mindustry*' -o -iname '*server*.jar' 2>/dev/null"
  exit 1
fi

if [ ! -f "$NEW_JAR" ]; then
  echo "[错误] 找不到新服务端包: $NEW_JAR"
  exit 1
fi

# 1. 检查 Java 17+
if ! command -v java >/dev/null 2>&1; then
  echo "[错误] 未检测到 java，请先安装 OpenJDK 17+"
  exit 1
fi
echo "=== 当前 Java 版本 ==="
java -version 2>&1 | head -n 3

# 2. 若指定了 systemd 服务，先平滑停止
if [ -n "$SERVICE_NAME" ]; then
  echo "=== 停止 systemd 服务: $SERVICE_NAME ==="
  systemctl stop "$SERVICE_NAME"
fi

# 3. 备份原 JAR
if [ -f "$TARGET_JAR" ]; then
  BACKUP="${TARGET_JAR}.bak.$(date +%Y%m%d_%H%M%S)"
  cp -a "$TARGET_JAR" "$BACKUP"
  echo "=== 已备份原服务端至: $BACKUP ==="
fi

# 4. 原子替换新 JAR
TMP_TARGET="${TARGET_JAR}.new.$$"
cp -f "$NEW_JAR" "$TMP_TARGET"
mv -f "$TMP_TARGET" "$TARGET_JAR"
echo "=== 已替换为三合一终极版: $TARGET_JAR ==="
sha256sum "$TARGET_JAR"

# 5. 重启服务（若指定了 systemd 服务）
if [ -n "$SERVICE_NAME" ]; then
  echo "=== 启动 systemd 服务: $SERVICE_NAME ==="
  systemctl start "$SERVICE_NAME"
  sleep 3
  systemctl status "$SERVICE_NAME" --no-pager -l | tail -n 20
else
  echo "=== 替换完成 ==="
  echo "若使用 MCSManager / screen / tmux / Docker，请在对应面板或会话中重启该 Mindustry 实例。"
fi

echo ""
echo "=== 部署后核验要点 ==="
echo "1. 观察启动日志应出现: [MDTX-Native] Native acceleration active (ABI=1, codec=true, physics=true, pathfinder=true)."
echo "2. 控制台输入 config 确认 bwOptEnabled=true、lz4CompressionLevel=6、v2ProtocolEnabled=true。"
echo "3. 如需纯无损模式（最省 CPU/内存、零视野降频），在控制台执行:"
echo "   config entityAoiEnabled false"
echo "   config entityDeadbandEnabled false"
echo "   config blockProductionSlowTier false"