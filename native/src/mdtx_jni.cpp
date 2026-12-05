#include "mdtx_common.hpp"

#include <jni.h>

#include <cstdint>

extern "C" {

// ============================================================================
// NativeAccel
// ============================================================================
MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativeAccel_nativeGetAbiVersion(
    JNIEnv* /*env*/, jclass /*cls*/) noexcept {
    return static_cast<jint>(mdtx::MDTX_ABI_VERSION);
}

// ============================================================================
// NativeCodec
// ============================================================================
MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativeCodec_lz4CompressDirect(
    JNIEnv* env, jclass /*cls*/,
    jobject src, jint srcOff, jint srcLen,
    jobject dst, jint dstOff, jint dstCap,
    jint mode, jint level) noexcept {

    MDTX_GET_DIRECT_BUF(env, src, srcPtr, srcCap);
    MDTX_GET_DIRECT_BUF(env, dst, dstPtr, dstBufCap);
    MDTX_CHECK_RANGE(srcCap, srcOff, srcLen);
    MDTX_CHECK_RANGE(dstBufCap, dstOff, dstCap);

    const auto* s = static_cast<const uint8_t*>(srcPtr) + static_cast<int64_t>(srcOff);
    auto* d = static_cast<uint8_t*>(dstPtr) + static_cast<int64_t>(dstOff);

    return static_cast<jint>(mdtx::lz4_compress(
        s, static_cast<int32_t>(srcLen),
        d, static_cast<int32_t>(dstCap),
        static_cast<int32_t>(mode),
        static_cast<int32_t>(level)));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativeCodec_lz4DecompressDirect(
    JNIEnv* env, jclass /*cls*/,
    jobject src, jint srcOff, jint srcLen,
    jobject dst, jint dstOff, jint expectedUncompressedLen) noexcept {

    MDTX_GET_DIRECT_BUF(env, src, srcPtr, srcCap);
    MDTX_GET_DIRECT_BUF(env, dst, dstPtr, dstBufCap);
    MDTX_CHECK_RANGE(srcCap, srcOff, srcLen);
    MDTX_CHECK_RANGE(dstBufCap, dstOff, expectedUncompressedLen);

    const auto* s = static_cast<const uint8_t*>(srcPtr) + static_cast<int64_t>(srcOff);
    auto* d = static_cast<uint8_t*>(dstPtr) + static_cast<int64_t>(dstOff);

    return static_cast<jint>(mdtx::lz4_decompress(
        s, static_cast<int32_t>(srcLen),
        d, static_cast<int32_t>(expectedUncompressedLen)));
}

MDTX_API jlong JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibCreateDeflater(
    JNIEnv* /*env*/, jclass /*cls*/, jint level) noexcept {
    return static_cast<jlong>(mdtx::zlib_create_deflater(static_cast<int32_t>(level)));
}

MDTX_API void JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibDestroyDeflater(
    JNIEnv* /*env*/, jclass /*cls*/, jlong handle) noexcept {
    mdtx::zlib_destroy_deflater(static_cast<int64_t>(handle));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibDeflateChunk(
    JNIEnv* env, jclass /*cls*/,
    jlong handle,
    jobject src, jint srcOff, jint srcLen,
    jobject dst, jint dstOff, jint dstCap,
    jboolean finish) noexcept {

    MDTX_GET_DIRECT_BUF(env, src, srcPtr, srcCap);
    MDTX_GET_DIRECT_BUF(env, dst, dstPtr, dstBufCap);
    MDTX_CHECK_RANGE(srcCap, srcOff, srcLen);
    MDTX_CHECK_RANGE(dstBufCap, dstOff, dstCap);

    const auto* s = static_cast<const uint8_t*>(srcPtr) + static_cast<int64_t>(srcOff);
    auto* d = static_cast<uint8_t*>(dstPtr) + static_cast<int64_t>(dstOff);

    return static_cast<jint>(mdtx::zlib_deflate_chunk(
        static_cast<int64_t>(handle),
        s, static_cast<int32_t>(srcLen),
        d, static_cast<int32_t>(dstCap),
        finish != JNI_FALSE));
}

MDTX_API jlong JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibCreateInflater(
    JNIEnv* /*env*/, jclass /*cls*/) noexcept {
    return static_cast<jlong>(mdtx::zlib_create_inflater());
}

MDTX_API void JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibDestroyInflater(
    JNIEnv* /*env*/, jclass /*cls*/, jlong handle) noexcept {
    mdtx::zlib_destroy_inflater(static_cast<int64_t>(handle));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativeCodec_zlibInflateChunk(
    JNIEnv* env, jclass /*cls*/,
    jlong handle,
    jobject src, jint srcOff, jint srcLen,
    jobject dst, jint dstOff, jint dstCap) noexcept {

    MDTX_GET_DIRECT_BUF(env, src, srcPtr, srcCap);
    MDTX_GET_DIRECT_BUF(env, dst, dstPtr, dstBufCap);
    MDTX_CHECK_RANGE(srcCap, srcOff, srcLen);
    MDTX_CHECK_RANGE(dstBufCap, dstOff, dstCap);

    const auto* s = static_cast<const uint8_t*>(srcPtr) + static_cast<int64_t>(srcOff);
    auto* d = static_cast<uint8_t*>(dstPtr) + static_cast<int64_t>(dstOff);

    return static_cast<jint>(mdtx::zlib_inflate_chunk(
        static_cast<int64_t>(handle),
        s, static_cast<int32_t>(srcLen),
        d, static_cast<int32_t>(dstCap)));
}

// ============================================================================
// NativePhysics
// ============================================================================
MDTX_API jlong JNICALL Java_mindustryX_nativeaccel_NativePhysics_createContext(
    JNIEnv* /*env*/, jclass /*cls*/, jlong seed0, jlong seed1) noexcept {
    return static_cast<jlong>(mdtx::physics_create_context(
        static_cast<uint64_t>(seed0),
        static_cast<uint64_t>(seed1)));
}

MDTX_API void JNICALL Java_mindustryX_nativeaccel_NativePhysics_destroyContext(
    JNIEnv* /*env*/, jclass /*cls*/, jlong handle) noexcept {
    mdtx::physics_destroy_context(static_cast<int64_t>(handle));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativePhysics_stepLayer(
    JNIEnv* env, jclass /*cls*/,
    jlong handle, jobject soaDirectBuf, jint count, jint capacity,
    jfloat minX, jfloat minY, jfloat worldW, jfloat worldH,
    jint iterations, jfloat scl) noexcept {

    MDTX_GET_DIRECT_BUF(env, soaDirectBuf, bufPtr, bufCap);

    return static_cast<jint>(mdtx::physics_step_layer(
        static_cast<int64_t>(handle),
        static_cast<uint8_t*>(bufPtr), bufCap,
        static_cast<int32_t>(count), static_cast<int32_t>(capacity),
        static_cast<float>(minX), static_cast<float>(minY),
        static_cast<float>(worldW), static_cast<float>(worldH),
        static_cast<int32_t>(iterations), static_cast<float>(scl)));
}

// ============================================================================
// NativePathfinder
// ============================================================================
MDTX_API jlong JNICALL Java_mindustryX_nativeaccel_NativePathfinder_createFlowfield(
    JNIEnv* /*env*/, jclass /*cls*/, jint w, jint h) noexcept {
    return static_cast<jlong>(mdtx::pathfinder_create_flowfield(
        static_cast<int32_t>(w), static_cast<int32_t>(h)));
}

MDTX_API void JNICALL Java_mindustryX_nativeaccel_NativePathfinder_destroyFlowfield(
    JNIEnv* /*env*/, jclass /*cls*/, jlong handle) noexcept {
    mdtx::pathfinder_destroy_flowfield(static_cast<int64_t>(handle));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativePathfinder_pushTargets(
    JNIEnv* env, jclass /*cls*/,
    jlong handle, jobject weightsBuf, jobject searchesBuf,
    jintArray targets, jint targetCount, jint w, jint h,
    jshort searchId, jboolean fillImpassable, jboolean resetSearches) noexcept {

    MDTX_GET_DIRECT_BUF(env, weightsBuf, weightsPtr, weightsCap);
    MDTX_GET_DIRECT_BUF(env, searchesBuf, searchesPtr, searchesCap);

    if (targetCount < 0) return static_cast<jint>(mdtx::MDTX_ERR_RANGE);

    int32_t stackTargets[256];
    mdtx::NoThrowBuf<int32_t> heapTargets;
    const int32_t* targetPtr = nullptr;

    if (targetCount > 0) {
        if (targets == nullptr) return static_cast<jint>(mdtx::MDTX_ERR_NULL);
        jsize arrLen = env->GetArrayLength(targets);
        if (targetCount > arrLen) return static_cast<jint>(mdtx::MDTX_ERR_RANGE);

        if (targetCount <= 256) {
            env->GetIntArrayRegion(targets, 0, targetCount, reinterpret_cast<jint*>(stackTargets));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return static_cast<jint>(mdtx::MDTX_ERR_RANGE);
            }
            targetPtr = stackTargets;
        } else {
            if (!heapTargets.ensure(static_cast<size_t>(targetCount))) {
                return static_cast<jint>(mdtx::MDTX_ERR_STATE);
            }
            env->GetIntArrayRegion(targets, 0, targetCount, reinterpret_cast<jint*>(heapTargets.data()));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return static_cast<jint>(mdtx::MDTX_ERR_RANGE);
            }
            targetPtr = heapTargets.data();
        }
    }

    return static_cast<jint>(mdtx::pathfinder_push_targets(
        static_cast<int64_t>(handle),
        static_cast<int32_t*>(weightsPtr), weightsCap,
        static_cast<int16_t*>(searchesPtr), searchesCap,
        targetPtr, static_cast<int32_t>(targetCount),
        static_cast<int32_t>(w), static_cast<int32_t>(h),
        static_cast<int16_t>(searchId),
        fillImpassable != JNI_FALSE,
        resetSearches != JNI_FALSE));
}

MDTX_API jint JNICALL Java_mindustryX_nativeaccel_NativePathfinder_stepFrontier(
    JNIEnv* env, jclass /*cls*/,
    jlong handle, jobject tilesBuf, jobject weightsBuf, jobject searchesBuf,
    jint w, jint h, jint teamId, jint costTypeId, jshort searchId, jlong nsToRun) noexcept {

    MDTX_GET_DIRECT_BUF(env, tilesBuf, tilesPtr, tilesCap);
    MDTX_GET_DIRECT_BUF(env, weightsBuf, weightsPtr, weightsCap);
    MDTX_GET_DIRECT_BUF(env, searchesBuf, searchesPtr, searchesCap);

    return static_cast<jint>(mdtx::pathfinder_step_frontier(
        static_cast<int64_t>(handle),
        static_cast<const uint32_t*>(tilesPtr), tilesCap,
        static_cast<int32_t*>(weightsPtr), weightsCap,
        static_cast<int16_t*>(searchesPtr), searchesCap,
        static_cast<int32_t>(w), static_cast<int32_t>(h),
        static_cast<int32_t>(teamId), static_cast<int32_t>(costTypeId),
        static_cast<int16_t>(searchId), static_cast<int64_t>(nsToRun)));
}

} // extern "C"
