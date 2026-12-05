#include "mdtx_common.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <limits>
#include <new>

namespace mdtx {

namespace {

constexpr uint64_t PHYSICS_CTX_MAGIC = 0x4D44545850485953ULL; // "MDTXPHYS"
constexpr float PI_F = 3.14159265358979323846f;
constexpr float DEG_TO_RAD_F = PI_F / 180.0f;

struct NativePhysicsCtx {
    uint64_t magic = PHYSICS_CTX_MAGIC;

    // Independent XorShift128+ PRNG state (matches arc.math.Rand)
    uint64_t seed0 = 0;
    uint64_t seed1 = 0;

    // Per-layer non-throwing RAII spatial grid scratch buffers (zero shared global state)
    NoThrowBuf<int32_t> cellCount;
    NoThrowBuf<int32_t> cellOffset;
    NoThrowBuf<int32_t> cellWrite;
    NoThrowBuf<int32_t> sortedIdx;
    NoThrowBuf<int32_t> bodyCellX;
    NoThrowBuf<int32_t> bodyCellY;
    NoThrowBuf<uint8_t> collided;

    uint64_t nextLong() noexcept {
        uint64_t s1 = seed0;
        const uint64_t s0 = seed1;
        seed0 = s0;
        s1 ^= s1 << 23;
        seed1 = (s1 ^ s0 ^ (s1 >> 17) ^ (s0 >> 26));
        return seed1 + s0;
    }

    float nextRandomFloat360() noexcept {
        // Matches arc.math.Rand.nextFloat() * 360f
        constexpr float NORM_FLOAT = 1.0f / static_cast<float>(1ULL << 24);
        float f = static_cast<float>(nextLong() >> 40) * NORM_FLOAT;
        return f * 360.0f;
    }
};

} // namespace

int64_t physics_create_context(uint64_t seed0, uint64_t seed1) noexcept {
    auto* ctx = new (std::nothrow) NativePhysicsCtx();
    if (ctx == nullptr) return 0;

    if (seed0 == 0 && seed1 == 0) {
        seed0 = 0x9E3779B97F4A7C15ULL;
        seed1 = 0xBF58476D1CE4E5B9ULL;
    }
    ctx->seed0 = seed0;
    ctx->seed1 = seed1;
    return reinterpret_cast<int64_t>(ctx);
}

void physics_destroy_context(int64_t handle) noexcept {
    if (handle == 0) return;
    auto* ctx = reinterpret_cast<NativePhysicsCtx*>(handle);
    if (ctx->magic != PHYSICS_CTX_MAGIC) return;
    ctx->magic = 0;
    delete ctx;
}

int32_t physics_step_layer(
    int64_t handle,
    uint8_t* soa_buf, int64_t buf_cap,
    int32_t count, int32_t capacity,
    float min_x, float min_y, float world_w, float world_h,
    int32_t iterations, float scl) noexcept {

    if (handle == 0) return MDTX_ERR_STATE;
    auto* ctx = reinterpret_cast<NativePhysicsCtx*>(handle);
    if (ctx->magic != PHYSICS_CTX_MAGIC) return MDTX_ERR_STATE;

    if (soa_buf == nullptr) return MDTX_ERR_NULL;
    if (!is_aligned<float>(soa_buf)) return MDTX_ERR_STATE;
    if (count < 0 || capacity < 0 || count > capacity) return MDTX_ERR_RANGE;

    const int64_t required_bytes = static_cast<int64_t>(capacity) * 17LL;
    if (buf_cap < required_bytes) return MDTX_ERR_RANGE;

    if (iterations <= 0 || count <= 1) return 0;
    if (!(world_w > 0.0f) || !(world_h > 0.0f) || !(scl > 0.0f) ||
        !std::isfinite(min_x) || !std::isfinite(min_y) ||
        !std::isfinite(world_w) || !std::isfinite(world_h) || !std::isfinite(scl)) {
        return MDTX_ERR_STATE;
    }

    const size_t cap = static_cast<size_t>(capacity);
    float* const x = reinterpret_cast<float*>(soa_buf);
    float* const y = reinterpret_cast<float*>(soa_buf + cap * 4);
    const float* const r = reinterpret_cast<const float*>(soa_buf + cap * 8);
    const float* const m = reinterpret_cast<const float*>(soa_buf + cap * 12);
    const uint8_t* const local = soa_buf + cap * 16;

    const size_t n = static_cast<size_t>(count);
    if (!ctx->sortedIdx.ensure(n) ||
        !ctx->bodyCellX.ensure(n) ||
        !ctx->bodyCellY.ensure(n) ||
        !ctx->collided.ensure(n)) {
        return MDTX_ERR_STATE;
    }

    int64_t total_pairs = 0;

    for (int32_t iter = 0; iter < iterations; ++iter) {
        // Pass 0: compute maxR for adaptive cellSize
        float max_r = 0.0f;
        for (int32_t i = 0; i < count; ++i) {
            float ri = r[i];
            if (std::isfinite(ri) && ri > max_r) max_r = ri;
        }
        if (!std::isfinite(max_r) || max_r < 0.0f) max_r = 0.0f;

        const float cell_size = std::max(32.0f, 2.0f * max_r);
        const float gw_f = std::ceil(world_w / cell_size);
        const float gh_f = std::ceil(world_h / cell_size);
        const int32_t grid_w = std::isfinite(gw_f)
            ? static_cast<int32_t>(std::clamp(gw_f, 1.0f, 256.0f))
            : 256;
        const int32_t grid_h = std::isfinite(gh_f)
            ? static_cast<int32_t>(std::clamp(gh_f, 1.0f, 256.0f))
            : 256;
        const int32_t total_cells = grid_w * grid_h;
        const float inv_cell_x = static_cast<float>(grid_w) / world_w;
        const float inv_cell_y = static_cast<float>(grid_h) / world_h;

        if (!ctx->cellCount.ensure(static_cast<size_t>(total_cells)) ||
            !ctx->cellOffset.ensure(static_cast<size_t>(total_cells) + 1) ||
            !ctx->cellWrite.ensure(static_cast<size_t>(total_cells))) {
            return MDTX_ERR_STATE;
        }

        int32_t* const cell_count = ctx->cellCount.data();
        int32_t* const cell_offset = ctx->cellOffset.data();
        int32_t* const cell_write = ctx->cellWrite.data();
        int32_t* const sorted_idx = ctx->sortedIdx.data();
        int32_t* const body_cx = ctx->bodyCellX.data();
        int32_t* const body_cy = ctx->bodyCellY.data();
        uint8_t* const collided = ctx->collided.data();

        std::memset(cell_count, 0, static_cast<size_t>(total_cells) * sizeof(int32_t));
        std::memset(collided, 0, n * sizeof(uint8_t));

        const float max_cx_f = static_cast<float>(grid_w - 1);
        const float max_cy_f = static_cast<float>(grid_h - 1);
        const float grid_w_f = static_cast<float>(grid_w);
        const float grid_h_f = static_cast<float>(grid_h);

        // Pass 1: count bodies per cell (finite-guarded float clamp before int32_t cast)
        for (int32_t i = 0; i < count; ++i) {
            const float fx = std::floor((x[i] - min_x) * inv_cell_x);
            const float fy = std::floor((y[i] - min_y) * inv_cell_y);
            const int32_t cx = std::isfinite(fx)
                ? static_cast<int32_t>(std::clamp(fx, 0.0f, max_cx_f))
                : 0;
            const int32_t cy = std::isfinite(fy)
                ? static_cast<int32_t>(std::clamp(fy, 0.0f, max_cy_f))
                : 0;
            body_cx[i] = cx;
            body_cy[i] = cy;
            cell_count[cy * grid_w + cx]++;
        }

        // Prefix sum
        int32_t acc = 0;
        for (int32_t c = 0; c < total_cells; ++c) {
            cell_offset[c] = acc;
            cell_write[c] = acc;
            acc += cell_count[c];
        }
        cell_offset[total_cells] = acc;

        // Pass 2: scatter into sorted_idx
        for (int32_t i = 0; i < count; ++i) {
            int32_t cell = body_cy[i] * grid_w + body_cx[i];
            sorted_idx[cell_write[cell]++] = i;
        }

        // Pass 3: resolve collisions (exact IEEE-754 semantics matching PhysicsProcess.java)
        for (int32_t i = 0; i < count; ++i) {
            if (!local[i]) continue;

            float bx = x[i];
            float by = y[i];
            const float br = r[i];
            const float bm = m[i];

            const int32_t cx = body_cx[i];
            const int32_t cy = body_cy[i];

            // Dynamic neighborhood span clamped in float domain before int32_t cast (no overflow UB)
            const float sx_f = std::ceil((br + max_r) * inv_cell_x);
            const float sy_f = std::ceil((br + max_r) * inv_cell_y);
            const int32_t span_x = std::isfinite(sx_f)
                ? static_cast<int32_t>(std::clamp(sx_f, 1.0f, grid_w_f))
                : grid_w;
            const int32_t span_y = std::isfinite(sy_f)
                ? static_cast<int32_t>(std::clamp(sy_f, 1.0f, grid_h_f))
                : grid_h;

            const int32_t nx0 = std::max(0, cx - span_x);
            const int32_t nx1 = std::min(grid_w - 1, cx + span_x);
            const int32_t ny0 = std::max(0, cy - span_y);
            const int32_t ny1 = std::min(grid_h - 1, cy + span_y);

            for (int32_t ny = ny0; ny <= ny1; ++ny) {
                const int32_t row_base = ny * grid_w;
                for (int32_t nx = nx0; nx <= nx1; ++nx) {
                    const int32_t cell = row_base + nx;
                    const int32_t start = cell_offset[cell];
                    const int32_t end = cell_offset[cell + 1];

                    for (int32_t k = start; k < end; ++k) {
                        const int32_t j = sorted_idx[k];
                        if (j == i || collided[j]) continue;

                        const float rs = br + r[j];
                        const float dx = bx - x[j];
                        const float dy = by - y[j];
                        const float dst2 = dx * dx + dy * dy;

                        if (dst2 < rs * rs) {
                            ++total_pairs;
                            const float dst = std::sqrt(dst2);
                            float vx, vy;
                            if (dst == 0.0f) {
                                // Exact stacked or subnormal-underflow distance: 2D radial scatter (prevents /0 NaN)
                                const float ang = ctx->nextRandomFloat360() * DEG_TO_RAD_F;
                                vx = std::cos(ang) * rs;
                                vy = std::sin(ang) * rs;
                            } else {
                                const float len = (rs - dst) / dst;
                                vx = dx * len;
                                vy = dy * len;
                            }

                            const float mj = m[j];
                            const float ms = bm + mj;
                            const float m1 = (ms > 0.0f) ? (mj / ms) : 0.5f;
                            const float m2 = (ms > 0.0f) ? (bm / ms) : 0.5f;

                            bx += vx * m1 / scl;
                            by += vy * m1 / scl;
                            if (local[j]) {
                                x[j] -= vx * m2 / scl;
                                y[j] -= vy * m2 / scl;
                            }
                        }
                    }
                }
            }

            x[i] = bx;
            y[i] = by;
            collided[i] = 1;
        }
    }

    if (total_pairs > std::numeric_limits<int32_t>::max()) {
        return std::numeric_limits<int32_t>::max();
    }
    return static_cast<int32_t>(total_pairs);
}

} // namespace mdtx
