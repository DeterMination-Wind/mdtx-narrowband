#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC_DIR="$SCRIPT_DIR/src"
TEST_DIR="$SCRIPT_DIR/test"
TP_LZ4="$SCRIPT_DIR/third_party/lz4"
TP_ZLIB="$SCRIPT_DIR/third_party/zlib"
TP_WIN_JNI="$SCRIPT_DIR/third_party/win_jni"
BUILD_DIR="$SCRIPT_DIR/build"
RES_DIR="$(cd "$SCRIPT_DIR/.." && pwd)/work/server/src/main/resources/META-INF/native"

mkdir -p "$BUILD_DIR"

# Auto-detect JAVA_HOME if unset
if [[ -z "${JAVA_HOME:-}" ]]; then
    JAVAC_BIN="$(readlink -f "$(command -v javac)")"
    JAVA_HOME="$(dirname "$(dirname "$JAVAC_BIN")")"
fi

if [[ ! -f "$JAVA_HOME/include/jni.h" ]]; then
    echo "ERROR: jni.h not found under JAVA_HOME=$JAVA_HOME" >&2
    exit 1
fi

echo "[build.sh] Using JAVA_HOME=$JAVA_HOME"

CPP_SRCS=(
    "$SRC_DIR/mdtx_jni.cpp"
    "$SRC_DIR/mdtx_codec.cpp"
    "$SRC_DIR/mdtx_physics.cpp"
    "$SRC_DIR/mdtx_pathfinder.cpp"
)

C_TP_SRCS=(
    "$TP_LZ4/lz4.c"
    "$TP_LZ4/lz4hc.c"
    "$TP_ZLIB/adler32.c"
    "$TP_ZLIB/compress.c"
    "$TP_ZLIB/crc32.c"
    "$TP_ZLIB/deflate.c"
    "$TP_ZLIB/infback.c"
    "$TP_ZLIB/inffast.c"
    "$TP_ZLIB/inflate.c"
    "$TP_ZLIB/inftrees.c"
    "$TP_ZLIB/trees.c"
    "$TP_ZLIB/uncompr.c"
    "$TP_ZLIB/zutil.c"
)

# Helper to compile bundled C sources + C++20 JNI sources into a self-contained shared library
build_target() {
    local target="$1"
    local cc="$2"
    local cxx="$3"
    local arch_flags="$4"
    local jni_md_inc="$5"
    local extra_ldflags="$6"
    local out_file="$7"

    local obj_dir="$BUILD_DIR/obj-$target"
    rm -rf "$obj_dir"
    mkdir -p "$obj_dir" "$(dirname "$out_file")"

    local objs=()
    for csrc in "${C_TP_SRCS[@]}"; do
        local base
        base="$(basename "$csrc" .c)"
        local obj="$obj_dir/${base}.o"
        "$cc" -O3 -fPIC -fvisibility=hidden -ffp-contract=off \
            -DLZ4LIB_VISIBILITY= \
            $arch_flags \
            -I"$TP_LZ4" -I"$TP_ZLIB" \
            -c "$csrc" -o "$obj"
        objs+=("$obj")
    done

    for cppsrc in "${CPP_SRCS[@]}"; do
        local base
        base="$(basename "$cppsrc" .cpp)"
        local obj="$obj_dir/${base}.o"
        "$cxx" -std=c++20 -O3 -fPIC -fvisibility=hidden -fno-exceptions -fno-rtti -ffp-contract=off \
            -Wall -Wextra -Werror=return-type \
            $arch_flags \
            -I"$JAVA_HOME/include" -I"$jni_md_inc" \
            -I"$TP_LZ4" -I"$TP_ZLIB" -I"$SRC_DIR" \
            -c "$cppsrc" -o "$obj"
        objs+=("$obj")
    done

    "$cxx" -shared "${objs[@]}" $extra_ldflags -o "$out_file"
    echo "[build.sh] Built $out_file ($(stat -c%s "$out_file") bytes)"
}

# 1. Linux x86_64 (-march=x86-64-v2 for broad VPS compatibility, zero external lz4/z deps)
echo "[build.sh] === Building linux-x86_64 ==="
build_target "linux-x86_64" "gcc" "g++" "-march=x86-64-v2" "$JAVA_HOME/include/linux" "" \
    "$BUILD_DIR/linux-x86_64/libmdtx_native.so"
cp "$BUILD_DIR/linux-x86_64/libmdtx_native.so" "$BUILD_DIR/libmdtx_native.so"
mkdir -p "$RES_DIR/linux-x86_64"
cp "$BUILD_DIR/linux-x86_64/libmdtx_native.so" "$RES_DIR/linux-x86_64/libmdtx_native.so"

# 2. Linux ARM64 (aarch64-linux-gnu-g++)
if command -v aarch64-linux-gnu-g++ >/dev/null 2>&1; then
    echo "[build.sh] === Building linux-aarch64 ==="
    build_target "linux-aarch64" "aarch64-linux-gnu-gcc" "aarch64-linux-gnu-g++" "" "$JAVA_HOME/include/linux" "" \
        "$BUILD_DIR/linux-aarch64/libmdtx_native.so"
    mkdir -p "$RES_DIR/linux-aarch64"
    cp "$BUILD_DIR/linux-aarch64/libmdtx_native.so" "$RES_DIR/linux-aarch64/libmdtx_native.so"
else
    echo "[build.sh] Skipping linux-aarch64 (aarch64-linux-gnu-g++ not found)"
fi

# 3. Windows x86_64 (x86_64-w64-mingw32-g++, static libgcc/libstdc++, zero MinGW DLL deps)
if command -v x86_64-w64-mingw32-g++ >/dev/null 2>&1; then
    echo "[build.sh] === Building windows-x86_64 ==="
    build_target "windows-x86_64" "x86_64-w64-mingw32-gcc" "x86_64-w64-mingw32-g++" "-march=x86-64-v2" "$TP_WIN_JNI" \
        "-static-libgcc -static-libstdc++ -Wl,--kill-at" \
        "$BUILD_DIR/windows-x86_64/mdtx_native.dll"
    mkdir -p "$RES_DIR/windows-x86_64"
    cp "$BUILD_DIR/windows-x86_64/mdtx_native.dll" "$RES_DIR/windows-x86_64/mdtx_native.dll"
else
    echo "[build.sh] Skipping windows-x86_64 (x86_64-w64-mingw32-g++ not found)"
fi

# 4. Linux x86_64 ASan + LSan + UBSan C++ unit test
if [[ "${1:-all}" != "--lib-only" ]]; then
    echo "[build.sh] === Building & running x86_64 ASan+LSan+UBSan unit tests ==="
    local_asan_dir="$BUILD_DIR/obj-asan"
    rm -rf "$local_asan_dir"
    mkdir -p "$local_asan_dir"
    asan_objs=()
    for csrc in "${C_TP_SRCS[@]}"; do
        base="$(basename "$csrc" .c)"
        gcc -O2 -g -march=x86-64-v2 -fsanitize=address,undefined -fno-omit-frame-pointer \
            -I"$TP_LZ4" -I"$TP_ZLIB" -c "$csrc" -o "$local_asan_dir/${base}.o"
        asan_objs+=("$local_asan_dir/${base}.o")
    done

    g++ -std=c++20 -O2 -g \
        -march=x86-64-v2 \
        -fno-exceptions -fno-rtti -ffp-contract=off \
        -fsanitize=address,undefined -fno-omit-frame-pointer \
        -Wall -Wextra -Werror=return-type \
        -I"$SRC_DIR" -I"$TP_LZ4" -I"$TP_ZLIB" \
        "$TEST_DIR/test_native.cpp" \
        "$SRC_DIR/mdtx_codec.cpp" \
        "$SRC_DIR/mdtx_physics.cpp" \
        "$SRC_DIR/mdtx_pathfinder.cpp" \
        "${asan_objs[@]}" \
        -lpthread \
        -o "$BUILD_DIR/test_native_asan"

    ASAN_OPTIONS=detect_leaks=1:halt_on_error=1 \
    UBSAN_OPTIONS=print_stacktrace=1:halt_on_error=1 \
        "$BUILD_DIR/test_native_asan"
fi
