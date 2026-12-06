#!/usr/bin/env bash
# 生成与发布二进制对应的完整源码包（GPL-3.0 合规）。
#
# 用法：
#   bash scripts/build_source_bundle.sh [--version 1.1.0] [--out dist-source]
#
# 产物：dist-source/mdtx-netopt-source-<VERSION>.tar.gz
#
# 包内包含：plugin/（Java 源码 + netopt.kts）、native/（C++ 源码 + lz4/zlib
# 静态依赖 + 构建脚本）、docs/、scripts/、README.md、LICENSE、VERSION 与 SOURCE.md。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

VERSION="$(tr -d '[:space:]' < VERSION)"
OUT_DIR="$ROOT/dist-source"

while [ $# -gt 0 ]; do
  case "$1" in
    --version) VERSION="$2"; shift 2 ;;
    --out) OUT_DIR="$2"; shift 2 ;;
    -h|--help) sed -n '2,10p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 1 ;;
  esac
done

STAGE_ROOT="$ROOT/build/source-bundle"
NAME="mdtx-netopt-source-$VERSION"
STAGE="$STAGE_ROOT/$NAME"

rm -rf "$STAGE_ROOT"
mkdir -p "$STAGE" "$OUT_DIR"

cp -R plugin "$STAGE/plugin"
cp -R docs "$STAGE/docs"
cp -R scripts "$STAGE/scripts"
cp README.md LICENSE VERSION "$STAGE/"

# native/：排除本机构建产物（obj-*、已编译的动态库），保留源码与静态依赖
mkdir -p "$STAGE/native"
(
  cd native
  tar -cf - \
    --exclude='./build' \
    --exclude='./build/**' \
    . | (cd "$STAGE/native" && tar -xf -)
)

cat > "$STAGE/SOURCE.md" <<EOF
# MDTX NetOpt 源码包（$VERSION）

本包对应 Release 中的 \`mdtx-netopt-$VERSION.jar\`，内容即插件的完整对应源码。

## 构建

1. 准备一个 MindustryX 服务端 JAR 作为编译期 classpath（插件不修改服务端，编译仅需其 API），
   例如上游构建产物 \`work/server/build/libs/server-release.jar\`。
2. 构建三平台原生库（需要 \`g++\`、\`aarch64-linux-gnu-g++\`、\`x86_64-w64-mingw32-g++\`）：

   \`\`\`bash
   bash native/build.sh
   \`\`\`

3. 编译并打包插件：

   \`\`\`bash
   MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
   # 产物：dist/mdtx-netopt-$VERSION.jar
   \`\`\`

4. 校验：

   \`\`\`bash
   sha256sum -c dist/mdtx-netopt-$VERSION.jar.sha256
   \`\`\`

## 目录

| 路径 | 说明 |
| :--- | :--- |
| \`plugin/src/\` | 插件 Java 源码（\`mindustryX.netopt\` + \`mindustryX.nativeaccel\`） |
| \`plugin/netopt.kts\` | ScriptAgent4MindustryExt 加载脚本 |
| \`native/\` | C++20 JNI 源码、静态编入的 lz4 v1.9.4 / zlib v1.3.1、构建脚本 |
| \`scripts/\` | 构建、源码包、发布脚本 |
| \`docs/\` | 架构、部署、调优、原生库与发布文档 |

## 许可

GPL-3.0，见 \`LICENSE\`。
EOF

TARBALL="$OUT_DIR/$NAME.tar.gz"
rm -f "$TARBALL"
(
  cd "$STAGE_ROOT"
  tar -czf "$TARBALL" "$NAME"
)

echo "[build_source_bundle] 产物: $TARBALL ($(stat -c%s "$TARBALL") bytes)"
sha256sum "$TARBALL"
