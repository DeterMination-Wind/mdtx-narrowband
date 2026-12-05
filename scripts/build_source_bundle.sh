#!/usr/bin/env bash
# 生成 GPL-3.0 合规的完整源码包：上游源码快照 + 全部补丁 + 本项目覆盖层。
#
# 用法：
#   bash scripts/build_source_bundle.sh [--out DIR] [--version 160.8]
#        [--mindustryx-ref SHA] [--work-ref SHA] [--arc-ref SHA]
#
# 网络：默认直连 codeload.github.com；如需镜像/代理，设置
#   GITHUB_MIRROR=https://gh-proxy.net/    # 前缀式镜像
#   CURL_PROXY=http://127.0.0.1:7877       # curl -x 代理
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

VERSION="160.8"
OUT_DIR="$REPO_ROOT/dist-source"
MX_REF="892b21914c18"
WORK_REF="19a0f40d44514f4802a8b79770456e7e32e34da0"
ARC_REF="2f367c89060e89f743982012fba27c932736b050"
MIRROR="${GITHUB_MIRROR:-}"
CURL_PROXY="${CURL_PROXY:-}"

while [ $# -gt 0 ]; do
  case "$1" in
    --out) OUT_DIR="$2"; shift 2 ;;
    --version) VERSION="$2"; shift 2 ;;
    --mindustryx-ref) MX_REF="$2"; shift 2 ;;
    --work-ref) WORK_REF="$2"; shift 2 ;;
    --arc-ref) ARC_REF="$2"; shift 2 ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "未知参数: $1" >&2; exit 1 ;;
  esac
done

NAME="mdtx-narrowband-source-$VERSION"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

CURL=(curl -sSL --connect-timeout 15 --retry 3)
if [ -n "$CURL_PROXY" ]; then CURL+=(-x "$CURL_PROXY"); fi

fetch() { # fetch <url> <dest>
  echo ">> 下载 $1"
  "${CURL[@]}" -o "$2" "$1"
}

fetch "${MIRROR}https://codeload.github.com/TinyLake/MindustryX/tar.gz/$MX_REF" "$TMP/mindustryx.tar.gz"
fetch "${MIRROR}https://codeload.github.com/Anuken/Mindustry/tar.gz/$WORK_REF" "$TMP/work.tar.gz"
fetch "${MIRROR}https://codeload.github.com/Anuken/Arc/tar.gz/$ARC_REF" "$TMP/arc.tar.gz"

TREE="$TMP/tree/$NAME"
mkdir -p "$TREE/work" "$TREE/Arc"
tar -xzf "$TMP/mindustryx.tar.gz" -C "$TREE" --strip-components=1
tar -xzf "$TMP/work.tar.gz"      -C "$TREE/work" --strip-components=1
tar -xzf "$TMP/arc.tar.gz"       -C "$TREE/Arc"  --strip-components=1

echo ">> 应用上游补丁栈（picked → client）"
git -C "$TREE/work" init -q
apply_one() { # apply_one <repo> <patch>
  git -C "$1" apply --whitespace=nowarn "$2"
}
for p in "$TREE"/patches/picked/*.patch; do
  [ -e "$p" ] || continue
  apply_one "$TREE/work" "$p"
done
for p in "$TREE"/patches/client/*.patch; do
  [ -e "$p" ] || continue
  apply_one "$TREE/work" "$p"
done

echo ">> 应用 MDTX Narrowband 补丁"
for p in "$REPO_ROOT"/patches/0*.patch; do
  echo "   - $(basename "$p")"
  apply_one "$TREE/work" "$p"
done

echo ">> 铺入覆盖层"
cp -r "$REPO_ROOT/src/mindustryX" "$TREE/src/"
cp -r "$REPO_ROOT/native" "$TREE/native"
cp -r "$REPO_ROOT/patches" "$TREE/MDTX-patches"
cp -r "$REPO_ROOT/docs" "$TREE/MDTX-docs"
cp "$REPO_ROOT/README.md" "$TREE/MDTX-README.md"

JAR="$REPO_ROOT/dist/mindustryx-unified-server-$VERSION.jar"
JAR_SHA="（未找到本地发布 JAR，见 Release 的 SHA256SUMS）"
if [ -f "$JAR" ]; then JAR_SHA="$(sha256sum "$JAR" | cut -d' ' -f1)"; fi

cat > "$TREE/SOURCE.md" <<EOF
# 源码包说明（\`$NAME\`）

本压缩包是 Release 附件 \`mindustryx-unified-server-$VERSION.jar\` 对应的**完整可构建源码快照**，
用于满足 GPL-3.0 对「分发二进制时同时提供对应源码」的要求。

- 发布 JAR SHA-256：\`$JAR_SHA\`

## 一、来源与版本锁定

| 组件 | 上游仓库 | Commit | 包内位置 |
| :--- | :--- | :--- | :--- |
| MindustryX 骨架 | https://github.com/TinyLake/MindustryX | \`$MX_REF\` | 包根目录 |
| 游戏核心 \`work/\` | https://github.com/Anuken/Mindustry | \`$WORK_REF\` | \`work/\` |
| Arc | https://github.com/Anuken/Arc | \`$ARC_REF\` | \`Arc/\` |

三个上游仓库均以源码快照（不含 \`.git\`）平铺在本包中。

## 二、已应用的补丁顺序

1. MindustryX \`patches/picked/*\`
2. MindustryX \`patches/client/0001\` ~ \`0080\`
3. MDTX Narrowband \`MDTX-patches/0081\`（Line A 带宽优化 + Line B C++20 原生接入点）
4. MDTX Narrowband \`MDTX-patches/0082\`（V2 协同协议服务端分流）

补丁已全部应用，包内源码即构建发布 JAR 时的最终状态，无需再运行 \`scripts/applyPatches.sh\`。

## 三、构建

要求 **JDK 17+**（发布版本使用 JDK 21）。

\`\`\`bash
bash build.sh
\`\`\`

产物：\`work/server/build/libs/server-release.jar\`。

## 四、许可

上游 Mindustry / MindustryX / Arc 与本项目覆盖层均为 **GPL-3.0**。
EOF

cat > "$TREE/build.sh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
[ -x work/gradlew ] || chmod +x work/gradlew 2>/dev/null || true
(cd work && ./gradlew :server:dist -Pbuildversion=160.8 -x :tools:pack)
echo "构建完成：$(pwd)/work/server/build/libs/server-release.jar"
EOF

find "$TREE" -name .git -type d -prune -exec rm -rf {} +
mkdir -p "$OUT_DIR"
TARBALL="$OUT_DIR/$NAME.tar.gz"
echo ">> 打包 $TARBALL"
tar -czf "$TARBALL" -C "$TMP/tree" "$NAME"

echo
echo "完成：$TARBALL"
echo "大小：$(du -h "$TARBALL" | cut -f1)"
echo "SHA-256：$(sha256sum "$TARBALL" | cut -d' ' -f1)"
