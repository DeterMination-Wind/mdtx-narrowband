#!/usr/bin/env bash
# 发布一个插件版本：JAR + netopt.kts + 完整源码包 + SHA256SUMS。
#
# 用法：
#   bash scripts/release.sh [--version 1.1.0] [--draft] [--skip-build]
#
# 约定：
#   dist/mdtx-netopt-<version>.jar                 （scripts/build_plugin.sh 产物）
#   dist-source/mdtx-netopt-source-<version>.tar.gz（scripts/build_source_bundle.sh 产物）
#
# 依赖：gh（已 gh auth login）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

VERSION="$(tr -d '[:space:]' < VERSION)"
DRAFT=()
SKIP_BUILD=0

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --draft) DRAFT=(--draft); shift ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    -h|--help) sed -n '2,12p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 1 ;;
  esac
done

JAR="dist/mdtx-netopt-$VERSION.jar"
KTS="plugin/netopt.kts"
SOURCE="dist-source/mdtx-netopt-source-$VERSION.tar.gz"
TAG="v$VERSION"

if [[ "$SKIP_BUILD" == "0" ]]; then
  bash scripts/build_plugin.sh
  bash scripts/build_source_bundle.sh
fi

[ -f "$JAR" ]    || { echo "缺少插件 JAR: $JAR" >&2; exit 1; }
[ -f "$KTS" ]    || { echo "缺少加载脚本: $KTS" >&2; exit 1; }
[ -f "$SOURCE" ] || { echo "缺少源码包: $SOURCE" >&2; exit 1; }

OUT_DIR="$(dirname "$SOURCE")"
SUMS="$OUT_DIR/SHA256SUMS"

(
  cd "$ROOT"
  sha256sum "$JAR" "$SOURCE" "$KTS" | sed 's#  .*/#  #' > "$SUMS"
)

NOTES="$(mktemp)"
trap 'rm -f "$NOTES"' EXIT
cat > "$NOTES" <<EOF
## MDTX NetOpt $VERSION（SA4M 热加载网络优化插件）

零核心补丁、可热加载 / 热卸载 / \`sa reload\` 的网络优化插件，面向标准 MindustryX 服务端。

### 下载

| 附件 | 说明 |
| :--- | :--- |
| \`$(basename "$JAR")\` | 插件 JAR，内置 Linux x86_64 / Linux ARM64 / Windows x86_64 原生 LZ4-HC 库 |
| \`netopt.kts\` | ScriptAgent4MindustryExt 加载脚本 |
| \`$(basename "$SOURCE")\` | 完整对应源码（GPL-3.0，见包内 \`SOURCE.md\`） |
| \`SHA256SUMS\` | 校验和 |

### 安装

1. \`$(basename "$JAR")\` → 服务端 \`config/scripts/libs/\`
2. \`netopt.kts\` → 服务端 \`config/scripts/\`
3. 控制台执行 \`sa load netopt\`（首次）或 \`sa reload netopt\`（热重载），然后 \`netopt status\` 验证

### 模式

| 模式 | 行为 |
| :--- | :--- |
| \`full\`（默认） | 原生 LZ4-HC6 + Plan/State/Block 去重 + V2 协同协议 |
| \`lossless\` | 原生 LZ4-HC6 + 无损 Plan/Block 去重（不启用 V2） |
| \`v2only\` | 原生 LZ4-HC6 + 仅 V2 协同协议 |
| \`off\` | 旁路全部优化 |

运行时切换：\`netopt mode <full|lossless|v2only|off>\`（权限 \`mdtx.netopt.admin\`）。

### 校验

\`\`\`bash
sha256sum -c SHA256SUMS
\`\`\`

部署、回滚与调优见 \`docs/DEPLOYMENT.md\`、\`docs/CONFIG_AND_TUNING.md\`。
EOF

echo ">> 创建 Release $TAG"
gh release create "$TAG" \
  "$JAR" "$KTS" "$SOURCE" "$SUMS" \
  --title "MDTX NetOpt $VERSION" \
  --notes-file "$NOTES" \
  --latest \
  "${DRAFT[@]}"

echo
gh release view "$TAG" --json url,assets --jq '.url, (.assets[] | "  " + .name + "  " + (.size|tostring) + " bytes")'
