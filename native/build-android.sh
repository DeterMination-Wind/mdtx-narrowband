#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"

if [[ -z "$NDK" || ! -f "$NDK/build/cmake/android.toolchain.cmake" ]]; then
    echo "ERROR: ANDROID_NDK_HOME (or ANDROID_NDK_ROOT) must point to a valid Android NDK installation." >&2
    exit 1
fi

ABIS=("arm64-v8a" "armeabi-v7a" "x86_64")
ANDROID_PLATFORM="${ANDROID_PLATFORM:-android-21}"
JNILIBS_DIR="$ROOT_DIR/work/android/src/main/jniLibs"

for abi in "${ABIS[@]}"; do
    echo "[build-android.sh] Building Android ABI=$abi ($ANDROID_PLATFORM) ..."
    BUILD_OUT="$SCRIPT_DIR/build/android-$abi"
    cmake -S "$SCRIPT_DIR" -B "$BUILD_OUT" \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$abi" \
        -DANDROID_PLATFORM="$ANDROID_PLATFORM" \
        -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release
    cmake --build "$BUILD_OUT" --target mdtx_native --parallel

    mkdir -p "$JNILIBS_DIR/$abi"
    cp "$BUILD_OUT/libmdtx_native.so" "$JNILIBS_DIR/$abi/libmdtx_native.so"
    echo "[build-android.sh] Installed $JNILIBS_DIR/$abi/libmdtx_native.so ($(stat -c%s "$JNILIBS_DIR/$abi/libmdtx_native.so") bytes)"
done

echo "[build-android.sh] All Android ABIs built successfully."
