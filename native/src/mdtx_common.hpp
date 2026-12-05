#pragma once

#include <cstddef>
#include <cstdint>
#include <cstdlib>

#if defined(_WIN32)
#define MDTX_API __declspec(dllexport)
#elif defined(__GNUC__) || defined(__clang__)
#define MDTX_API __attribute__((visibility("default")))
#else
#define MDTX_API
#endif

namespace mdtx {

// ABI version for Java <-> Native handshake
constexpr int32_t MDTX_ABI_VERSION = 1;

// Unified JNI error codes
constexpr int32_t MDTX_OK        =  0;
constexpr int32_t MDTX_ERR_NULL  = -1; // DirectByteBuffer address is null or not direct
constexpr int32_t MDTX_ERR_RANGE = -2; // offset/length out of bounds or integer overflow
constexpr int32_t MDTX_ERR_BUF   = -3; // destination buffer capacity insufficient
constexpr int32_t MDTX_ERR_CODEC = -4; // LZ4 / zlib compression or decompression failure
constexpr int32_t MDTX_ERR_STATE = -5; // invalid native handle, misalignment, OOM, or illegal parameter

// Overflow-safe range check using int64_t
inline bool check_range(int64_t cap, int64_t off, int64_t len) noexcept {
    return cap >= 0 && off >= 0 && len >= 0 && off <= cap && len <= (cap - off);
}

// Strict alignment check for DirectByteBuffer slices before typed pointer casts / atomics
template <typename T>
inline bool is_aligned(const void* ptr) noexcept {
    return (reinterpret_cast<uintptr_t>(ptr) % alignof(T)) == 0;
}

// Non-throwing RAII heap buffer using malloc/free (prevents std::terminate under -fno-exceptions)
template <typename T>
class NoThrowBuf {
public:
    NoThrowBuf() noexcept = default;
    ~NoThrowBuf() noexcept { reset(); }

    NoThrowBuf(const NoThrowBuf&) = delete;
    NoThrowBuf& operator=(const NoThrowBuf&) = delete;

    bool ensure(size_t count) noexcept {
        if (count <= cap_) return true;
        if (count > (static_cast<size_t>(-1) / sizeof(T))) return false;
        T* p = static_cast<T*>(std::malloc(count * sizeof(T)));
        if (p == nullptr) return false;
        std::free(ptr_);
        ptr_ = p;
        cap_ = count;
        return true;
    }

    void reset() noexcept {
        std::free(ptr_);
        ptr_ = nullptr;
        cap_ = 0;
    }

    T* data() noexcept { return ptr_; }
    const T* data() const noexcept { return ptr_; }
    size_t capacity() const noexcept { return cap_; }
    bool empty() const noexcept { return ptr_ == nullptr || cap_ == 0; }

private:
    T* ptr_ = nullptr;
    size_t cap_ = 0;
};

// ============================================================================
// Module 1: Codec (LZ4 fast/HC & zlib single-frame whole-block codec)
// ============================================================================
int32_t lz4_compress(
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap,
    int32_t mode, int32_t level) noexcept;

int32_t lz4_decompress(
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t expected_uncompressed_len) noexcept;

int64_t zlib_create_deflater(int32_t level) noexcept;
void    zlib_destroy_deflater(int64_t handle) noexcept;
int32_t zlib_deflate_chunk(
    int64_t handle,
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap,
    bool finish) noexcept;

int64_t zlib_create_inflater() noexcept;
void    zlib_destroy_inflater(int64_t handle) noexcept;
int32_t zlib_inflate_chunk(
    int64_t handle,
    const uint8_t* src, int32_t src_len,
    uint8_t* dst, int32_t dst_cap) noexcept;

// ============================================================================
// Module 2: Physics (Per-layer SoA Uniform Spatial Grid)
// ============================================================================
int64_t physics_create_context(uint64_t seed0, uint64_t seed1) noexcept;
void    physics_destroy_context(int64_t handle) noexcept;
int32_t physics_step_layer(
    int64_t handle,
    uint8_t* soa_buf, int64_t buf_cap,
    int32_t count, int32_t capacity,
    float min_x, float min_y, float world_w, float world_h,
    int32_t iterations, float scl) noexcept;

// ============================================================================
// Module 3: Pathfinder (Per-flowfield Divisionless Ring-Queue BFS)
// ============================================================================
constexpr int32_t PF_STATUS_COMPLETE = 0;
constexpr int32_t PF_STATUS_PARTIAL  = 1;
constexpr int32_t PF_STATUS_IDLE     = 2;
constexpr int32_t PF_STATUS_OVERFLOW = 3;

int64_t pathfinder_create_flowfield(int32_t w, int32_t h) noexcept;
void    pathfinder_destroy_flowfield(int64_t handle) noexcept;
int32_t pathfinder_push_targets(
    int64_t handle,
    int32_t* weights, int64_t weights_cap_bytes,
    int16_t* searches, int64_t searches_cap_bytes,
    const int32_t* targets, int32_t target_count,
    int32_t w, int32_t h,
    int16_t search_id, bool fill_impassable, bool reset_searches) noexcept;
int32_t pathfinder_step_frontier(
    int64_t handle,
    const uint32_t* tiles, int64_t tiles_cap_bytes,
    int32_t* weights, int64_t weights_cap_bytes,
    int16_t* searches, int64_t searches_cap_bytes,
    int32_t w, int32_t h,
    int32_t team_id, int32_t cost_type_id,
    int16_t search_id, int64_t ns_to_run) noexcept;

} // namespace mdtx

// Zero-trust JNI DirectByteBuffer extraction & range validation macros
#define MDTX_GET_DIRECT_BUF(env, jbuf, ptr_var, cap_var)                      \
    void* ptr_var = nullptr;                                                  \
    int64_t cap_var = 0;                                                      \
    do {                                                                      \
        if ((jbuf) == nullptr) return ::mdtx::MDTX_ERR_NULL;                  \
        ptr_var = (env)->GetDirectBufferAddress(jbuf);                        \
        cap_var = static_cast<int64_t>((env)->GetDirectBufferCapacity(jbuf)); \
        if (ptr_var == nullptr || cap_var < 0) return ::mdtx::MDTX_ERR_NULL;  \
    } while (0)

#define MDTX_CHECK_RANGE(cap, off, len)                                       \
    do {                                                                      \
        if (!::mdtx::check_range(static_cast<int64_t>(cap),                   \
                                 static_cast<int64_t>(off),                   \
                                 static_cast<int64_t>(len))) {                \
            return ::mdtx::MDTX_ERR_RANGE;                                    \
        }                                                                     \
    } while (0)
