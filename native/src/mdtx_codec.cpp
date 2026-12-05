#include "mdtx_common.hpp"

#include <lz4.h>
#include <lz4hc.h>
#include <zlib.h>

#include <algorithm>
#include <cstring>
#include <new>

namespace mdtx {

namespace {

constexpr uint64_t ZLIB_DEFLATER_MAGIC = 0x4D4454585A444546ULL; // "MDTXZDEF"
constexpr uint64_t ZLIB_INFLATER_MAGIC = 0x4D4454585A494E46ULL; // "MDTXZINF"

struct ZlibDeflaterCtx {
    uint64_t magic = ZLIB_DEFLATER_MAGIC;
    z_stream zs{};
    bool initialized = false;
};

struct ZlibInflaterCtx {
    uint64_t magic = ZLIB_INFLATER_MAGIC;
    z_stream zs{};
    bool initialized = false;
};

// Thread-local reusable non-throwing LZ4 state buffers (zero shared global mutable state)
void* get_lz4_fast_state() noexcept {
    thread_local NoThrowBuf<uint8_t> state;
    if (state.empty()) {
        int sz = LZ4_sizeofState();
        if (sz > 0) {
            if (!state.ensure(static_cast<size_t>(sz))) {
                return nullptr;
            }
        }
    }
    return state.empty() ? nullptr : static_cast<void*>(state.data());
}

void* get_lz4_hc_state() noexcept {
    thread_local NoThrowBuf<uint8_t> state;
    if (state.empty()) {
        int sz = LZ4_sizeofStateHC();
        if (sz > 0) {
            if (!state.ensure(static_cast<size_t>(sz))) {
                return nullptr;
            }
        }
    }
    return state.empty() ? nullptr : static_cast<void*>(state.data());
}

} // namespace

int32_t lz4_compress(
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap,
    int32_t mode, int32_t level) noexcept {

    if (src == nullptr || dst == nullptr) return MDTX_ERR_NULL;
    if (src_len < 0 || dst_cap < 0) return MDTX_ERR_RANGE;
    if (src_len == 0) return 0;
    if (src_len > LZ4_MAX_INPUT_SIZE) return MDTX_ERR_RANGE;
    if (dst_cap == 0) return MDTX_ERR_BUF;

    int ret = 0;
    if (mode == 0) {
        int acc = (level < 1) ? 1 : level;
        void* st = get_lz4_fast_state();
        if (st != nullptr) {
            ret = LZ4_compress_fast_extState(
                st,
                reinterpret_cast<const char*>(src),
                reinterpret_cast<char*>(dst),
                src_len, dst_cap, acc);
        } else {
            ret = LZ4_compress_fast(
                reinterpret_cast<const char*>(src),
                reinterpret_cast<char*>(dst),
                src_len, dst_cap, acc);
        }
    } else if (mode == 1) {
        int hc_level = (level <= 0) ? 6 : std::clamp(level, LZ4HC_CLEVEL_MIN, LZ4HC_CLEVEL_MAX);
        void* st = get_lz4_hc_state();
        if (st != nullptr) {
            ret = LZ4_compress_HC_extStateHC(
                st,
                reinterpret_cast<const char*>(src),
                reinterpret_cast<char*>(dst),
                src_len, dst_cap, hc_level);
        } else {
            ret = LZ4_compress_HC(
                reinterpret_cast<const char*>(src),
                reinterpret_cast<char*>(dst),
                src_len, dst_cap, hc_level);
        }
    } else {
        return MDTX_ERR_STATE;
    }

    if (ret <= 0) {
        return MDTX_ERR_BUF;
    }
    return static_cast<int32_t>(ret);
}

int32_t lz4_decompress(
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t expected_uncompressed_len) noexcept {

    if (src == nullptr || dst == nullptr) return MDTX_ERR_NULL;
    if (src_len < 0 || expected_uncompressed_len < 0) return MDTX_ERR_RANGE;
    if (expected_uncompressed_len == 0) {
        return (src_len == 0) ? 0 : MDTX_ERR_CODEC;
    }
    if (src_len == 0) return MDTX_ERR_CODEC;

    int ret = LZ4_decompress_safe(
        reinterpret_cast<const char*>(src),
        reinterpret_cast<char*>(dst),
        src_len,
        expected_uncompressed_len);

    if (ret < 0) {
        return MDTX_ERR_CODEC;
    }
    return static_cast<int32_t>(ret);
}

int64_t zlib_create_deflater(int32_t level) noexcept {
    int clamped = (level == Z_DEFAULT_COMPRESSION)
        ? Z_DEFAULT_COMPRESSION
        : std::clamp(level, Z_NO_COMPRESSION, Z_BEST_COMPRESSION);

    auto* ctx = new (std::nothrow) ZlibDeflaterCtx();
    if (ctx == nullptr) return 0;

    std::memset(&ctx->zs, 0, sizeof(ctx->zs));
    int ret = deflateInit(&ctx->zs, clamped);
    if (ret != Z_OK) {
        delete ctx;
        return 0;
    }
    ctx->initialized = true;
    return reinterpret_cast<int64_t>(ctx);
}

void zlib_destroy_deflater(int64_t handle) noexcept {
    if (handle == 0) return;
    auto* ctx = reinterpret_cast<ZlibDeflaterCtx*>(handle);
    if (ctx->magic != ZLIB_DEFLATER_MAGIC) return;
    ctx->magic = 0;
    if (ctx->initialized) {
        deflateEnd(&ctx->zs);
        ctx->initialized = false;
    }
    delete ctx;
}

// Single-frame whole-block zlib deflate: rejects truncated output or unconsumed input with MDTX_ERR_BUF
int32_t zlib_deflate_chunk(
    int64_t handle,
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap,
    bool finish) noexcept {

    if (handle == 0) return MDTX_ERR_STATE;
    auto* ctx = reinterpret_cast<ZlibDeflaterCtx*>(handle);
    if (ctx->magic != ZLIB_DEFLATER_MAGIC || !ctx->initialized) return MDTX_ERR_STATE;
    if (src == nullptr || dst == nullptr) return MDTX_ERR_NULL;
    if (src_len < 0 || dst_cap < 0) return MDTX_ERR_RANGE;
    if (dst_cap == 0) return MDTX_ERR_BUF;

    ctx->zs.next_in = const_cast<Bytef*>(reinterpret_cast<const Bytef*>(src));
    ctx->zs.avail_in = static_cast<uInt>(src_len);
    ctx->zs.next_out = reinterpret_cast<Bytef*>(dst);
    ctx->zs.avail_out = static_cast<uInt>(dst_cap);

    int flush = finish ? Z_FINISH : Z_NO_FLUSH;
    int ret = deflate(&ctx->zs, flush);
    int32_t written = dst_cap - static_cast<int32_t>(ctx->zs.avail_out);

    if (finish) {
        if (ret == Z_STREAM_END && ctx->zs.avail_in == 0) {
            deflateReset(&ctx->zs);
            return written;
        }
        if (ret == Z_OK || ret == Z_BUF_ERROR || (ret == Z_STREAM_END && ctx->zs.avail_in != 0)) {
            deflateReset(&ctx->zs);
            return MDTX_ERR_BUF;
        }
        deflateReset(&ctx->zs);
        return MDTX_ERR_CODEC;
    } else {
        if ((ret == Z_OK || ret == Z_BUF_ERROR) && ctx->zs.avail_in == 0) {
            return written;
        }
        if (ctx->zs.avail_in != 0 || ret == Z_BUF_ERROR) {
            deflateReset(&ctx->zs);
            return MDTX_ERR_BUF;
        }
        deflateReset(&ctx->zs);
        return MDTX_ERR_CODEC;
    }
}

int64_t zlib_create_inflater() noexcept {
    auto* ctx = new (std::nothrow) ZlibInflaterCtx();
    if (ctx == nullptr) return 0;

    std::memset(&ctx->zs, 0, sizeof(ctx->zs));
    int ret = inflateInit(&ctx->zs);
    if (ret != Z_OK) {
        delete ctx;
        return 0;
    }
    ctx->initialized = true;
    return reinterpret_cast<int64_t>(ctx);
}

void zlib_destroy_inflater(int64_t handle) noexcept {
    if (handle == 0) return;
    auto* ctx = reinterpret_cast<ZlibInflaterCtx*>(handle);
    if (ctx->magic != ZLIB_INFLATER_MAGIC) return;
    ctx->magic = 0;
    if (ctx->initialized) {
        inflateEnd(&ctx->zs);
        ctx->initialized = false;
    }
    delete ctx;
}

// Single-frame whole-block zlib inflate: resets and returns MDTX_ERR_BUF on truncation/unconsumed input
int32_t zlib_inflate_chunk(
    int64_t handle,
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap) noexcept {

    if (handle == 0) return MDTX_ERR_STATE;
    auto* ctx = reinterpret_cast<ZlibInflaterCtx*>(handle);
    if (ctx->magic != ZLIB_INFLATER_MAGIC || !ctx->initialized) return MDTX_ERR_STATE;
    if (src == nullptr || dst == nullptr) return MDTX_ERR_NULL;
    if (src_len < 0 || dst_cap < 0) return MDTX_ERR_RANGE;
    if (dst_cap == 0) return MDTX_ERR_BUF;

    ctx->zs.next_in = const_cast<Bytef*>(reinterpret_cast<const Bytef*>(src));
    ctx->zs.avail_in = static_cast<uInt>(src_len);
    ctx->zs.next_out = reinterpret_cast<Bytef*>(dst);
    ctx->zs.avail_out = static_cast<uInt>(dst_cap);

    int ret = inflate(&ctx->zs, Z_NO_FLUSH);
    int32_t written = dst_cap - static_cast<int32_t>(ctx->zs.avail_out);

    if (ret == Z_STREAM_END && ctx->zs.avail_in == 0) {
        inflateReset(&ctx->zs);
        return written;
    }
    if (ret == Z_OK || ret == Z_BUF_ERROR || (ret == Z_STREAM_END && ctx->zs.avail_in != 0)) {
        inflateReset(&ctx->zs);
        return MDTX_ERR_BUF;
    }
    inflateReset(&ctx->zs);
    return MDTX_ERR_CODEC;
}

} // namespace mdtx
