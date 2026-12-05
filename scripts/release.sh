#!/usr/bin/env bash
# 发布一个版本：二进制 JAR + 完整源码包 + 补丁清单 + SHA256SUMS。
#
# 用法：
#   bash scripts/release.sh [--version 160.8] [--jar PATH] [--source PATH] [--draft]
#
# 默认约定：
#   --jar    dist/mindustryx-unified-server-<version>.jar
#   --source dist-source/mdtx-narrowband-source-<version>.tar.gz
#
# 依赖：gh（已 gh auth login）+ git（读取远程仓库地址）。
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

VERSION="160.8"
JAR=""
SOURCE=""
DRAFT=()

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --jar) JAR="$2"; shift 2 ;;
    --source) SOURCE="$2"; shift 2 ;;
    --draft) DRAFT=(--draft); shift ;;
    -h|--help) sed -n '2,14p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 1 ;;
  esac
done

[ -n "$JAR" ] || JAR="dist/mindustryx-unified-server-$VERSION.jar"
[ -n "$SOURCE" ] || SOURCE="dist-source/mdtx-narrowband-source-$VERSION.tar.gz"
TAG="v$VERSION"

[ -f "$JAR" ]    || { echo "缺少发布 JAR: $JAR" >&2; exit 1; }
[ -f "$SOURCE" ] || { echo "缺少源码包: $SOURCE（先运行 scripts/build_source_bundle.sh）" >&2; exit 1; }

# 三件套之外的清单文件（与源码包同目录，避免污染仓库根目录）
OUT_DIR="$(dirname "$SOURCE")"
SUMS="$OUT_DIR/SHA256SUMS"
MANIFEST="$OUT_DIR/PATCHES.txt"

sha256sum "$JAR"    | sed "s#  .*#  $(basename "$JAR")#"    >  "$SUMS"
sha256sum "$SOURCE" | sed "s#  .*#  $(basename "$SOURCE")#" >> "$SUMS"

{
  echo "MDTX Narrowband $VERSION 补丁清单"
  echo "生成时间: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo
  echo "上游锁定："
  echo "  MindustryX 892b21914c18 (prerelease-2026.11.28.B513)"
  echo "  Anuken/Mindustry 19a0f40d44514f4802a8b79770456e7e32e34da0 (work 子模块)"
  echo "  Anuken/Arc 2f367c89060e89f743982012fba27c932736b050"
  echo "  JDK 21"
  echo
  echo "MindustryX 上游补丁: patches/picked/* + patches/client/0001..0080"
  echo "MDTX Narrowband 补丁:"
  for p in patches/0*.patch; do
    echo "  $(basename "$p")  sha256=$(sha256sum "$p" | cut -d' ' -f1)"
  done
} > "$MANIFEST"

NOTES="$(mktemp)"
trap 'rm -f "$NOTES"' EXIT
cat > "$NOTES" <<EOF
## MDTX Narrowband（MDTX 带宽优化）$VERSION

### 下载
- \`$(basename "$JAR")\` — 开箱即用三合一无头服务端（内嵌 Linux x86_64 / Linux ARM64 / Windows x86_64 原生库）
- \`$(basename "$SOURCE")\` — 完整对应源码（GPL-3.0 合规，含构建脚本，见包内 \`SOURCE.md\`）
- \`PATCHES.txt\` / \`SHA256SUMS\` — 补丁清单与校验和

### 校验
\`\`\`bash
sha256sum -c SHA256SUMS
\`\`\`

### 升级说明
- 仅替换服务端 JAR，不要改动 \`config/maps|saves|mods|settings.bin\`。
- 部署与回滚流程见 \`docs/DEPLOYMENT.md\`。
EOF

echo ">> 创建 Release $TAG"
gh release create "$TAG" \
  "$JAR" "$SOURCE" "$SUMS" "$MANIFEST" \
  --title "MDTX Narrowband $VERSION" \
  --notes-file "$NOTES" \
  --latest \
  "${DRAFT[@]}"

echo
gh release view "$TAG" --json url,assets --jq '.url, (.assets[] | "  " + .name + "  " + (.size|tostring) + " bytes")'
