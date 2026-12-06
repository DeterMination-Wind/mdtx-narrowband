#!/usr/bin/env bash
# 构建 MindustryX NetOpt 插件 JAR（classes + 三平台原生库）与 .sha256。
#
# 用法：
#   MINDUSTRY_JAR=/path/to/server-release.jar bash scripts/build_plugin.sh
#
# 环境变量：
#   MINDUSTRY_JAR  必填。MindustryX 服务端 JAR（用于编译期 classpath），
#                  例如上游构建产物 work/server/build/libs/server-release.jar。
#   JAVA_HOME      可选。用于定位 javac/jar（否则使用 PATH 中的 javac/jar）。
#   NATIVE_DIR     可选。原生库目录，默认 native/build（需先运行 native/build.sh）。
#   OUT_DIR        可选。产物目录，默认 dist/。
#
# 产物：
#   dist/mdtx-netopt-<VERSION>.jar          插件包（含 META-INF/native/<平台>/）
#   dist/mdtx-netopt-<VERSION>.jar.sha256   校验和
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

VERSION="$(tr -d '[:space:]' < VERSION)"
MINDUSTRY_JAR="${MINDUSTRY_JAR:-}"
NATIVE_DIR="${NATIVE_DIR:-$ROOT/native/build}"
OUT_DIR="${OUT_DIR:-$ROOT/dist}"

if [[ -z "$MINDUSTRY_JAR" ]]; then
  echo "ERROR: 请通过 MINDUSTRY_JAR 指定 MindustryX 服务端 JAR" >&2
  echo "       例如：MINDUSTRY_JAR=../MindustryX/work/server/build/libs/server-release.jar bash scripts/build_plugin.sh" >&2
  exit 1
fi
if [[ ! -f "$MINDUSTRY_JAR" ]]; then
  echo "ERROR: 找不到 MINDUSTRY_JAR: $MINDUSTRY_JAR" >&2
  exit 1
fi

if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVAC="${JAVAC:-$JAVA_HOME/bin/javac}"
  JAR="${JAR:-$JAVA_HOME/bin/jar}"
else
  JAVAC="${JAVAC:-javac}"
  JAR="${JAR:-jar}"
fi

BUILD_DIR="$ROOT/build/plugin"
CLASSES="$BUILD_DIR/classes"
STAGE="$BUILD_DIR/stage"

rm -rf "$BUILD_DIR"
mkdir -p "$CLASSES" "$STAGE/META-INF/native" "$OUT_DIR"

echo "[build_plugin] 编译 Java 源码 (release 17) ..."
mapfile -t SOURCES < <(find "$ROOT/plugin/src" -name '*.java' | sort)
"$JAVAC" --release 17 -encoding UTF-8 -Xlint:-options -cp "$MINDUSTRY_JAR" -d "$CLASSES" "${SOURCES[@]}"

echo "[build_plugin] 收集原生库 ..."
missing=0
for spec in "linux-x86_64:libmdtx_native.so" "linux-aarch64:libmdtx_native.so" "windows-x86_64:mdtx_native.dll"; do
  platform="${spec%%:*}"
  libname="${spec##*:}"
  src="$NATIVE_DIR/$platform/$libname"
  if [[ -f "$src" ]]; then
    mkdir -p "$STAGE/META-INF/native/$platform"
    cp "$src" "$STAGE/META-INF/native/$platform/$libname"
    echo "  + $platform/$libname ($(stat -c%s "$src") bytes)"
  else
    echo "  ! 缺少 $platform/$libname（该平台将自动回退纯 Java）" >&2
    missing=1
  fi
done

cp -R "$CLASSES/." "$STAGE/"

JARFILE="$OUT_DIR/mdtx-netopt-$VERSION.jar"
rm -f "$JARFILE"
"$JAR" --create --file "$JARFILE" -C "$STAGE" .

(
  cd "$OUT_DIR"
  # 统一成 "hash  filename"（两个空格）格式，与 Release 中 SHA256SUMS 一致
  sha256sum "mdtx-netopt-$VERSION.jar" \
    | awk -v f="mdtx-netopt-$VERSION.jar" '{print $1 "  " f}' > "mdtx-netopt-$VERSION.jar.sha256"
)

echo
echo "[build_plugin] 产物: $JARFILE ($(stat -c%s "$JARFILE") bytes)"
cat "$OUT_DIR/mdtx-netopt-$VERSION.jar.sha256"

if [[ "$missing" == "1" ]]; then
  echo "WARN: 原生库不完整，发布前请先运行 native/build.sh 生成三平台产物。" >&2
fi
