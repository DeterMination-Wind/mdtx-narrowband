#include "mdtx_common.hpp"

#include <cstring>
#ifdef _WIN32
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#else
#include <ctime>
#endif
#include <limits>
#include <new>

namespace mdtx {

namespace {

constexpr uint64_t FLOWFIELD_CTX_MAGIC = 0x4D44545850415448ULL; // "MDTXPATH"
constexpr int32_t IMPASSABLE = -1;

struct NativeFlowfieldCtx {
    uint64_t magic = FLOWFIELD_CTX_MAGIC;
    int32_t width = 0;
    int32_t height = 0;
    uint32_t qCap = 0;
    uint32_t qMask = 0;
    uint32_t head = 0;
    uint32_t tail = 0;
    NoThrowBuf<uint32_t> queue;
};

inline int64_t monotonic_nanos() noexcept {
#ifdef _WIN32
    static const int64_t freq = []() noexcept -> int64_t {
        LARGE_INTEGER f{};
        QueryPerformanceFrequency(&f);
        return (f.QuadPart > 0) ? static_cast<int64_t>(f.QuadPart) : 10000000LL;
    }();
    LARGE_INTEGER now{};
    QueryPerformanceCounter(&now);
    const int64_t ticks = static_cast<int64_t>(now.QuadPart);
    const int64_t sec = ticks / freq;
    const int64_t rem = ticks % freq;
    return sec * 1000000000LL + (rem * 1000000000LL) / freq;
#else
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + static_cast<int64_t>(ts.tv_nsec);
#endif
}

inline uint32_t next_pow2(uint32_t v) noexcept {
    if (v <= 16u) return 16u;
    --v;
    v |= v >> 1;
    v |= v >> 2;
    v |= v >> 4;
    v |= v >> 8;
    v |= v >> 16;
    return v + 1u;
}

// 32-bit PathTile bitfield decoders (exact match to StructProcess.java / Pathfinder.java)
template <int CostType>
inline int32_t calc_cost(int32_t team, uint32_t t) noexcept {
    if constexpr (CostType == 4) {
        // costNone
        return 1;
    } else if constexpr (CostType == 0) {
        // costGround
        const int32_t health       = static_cast<int32_t>(t & 0xFFu);
        const int32_t tTeam        = static_cast<int32_t>((t >> 8) & 0xFFu);
        const bool solid           = (t & (1u << 16)) != 0;
        const bool nearLiquid      = (t & (1u << 19)) != 0;
        const bool nearSolid       = (t & (1u << 21)) != 0;
        const bool deep            = (t & (1u << 23)) != 0;
        const bool damages         = (t & (1u << 24)) != 0;
        const bool allDeep         = (t & (1u << 25)) != 0;
        const bool teamPassable    = (t & (1u << 27)) != 0;

        if (allDeep || (((tTeam == team && !teamPassable) || tTeam == 0) && solid)) {
            return IMPASSABLE;
        }
        return 1
            + health * 5
            + (nearSolid ? 2 : 0)
            + (nearLiquid ? 6 : 0)
            + (deep ? 6000 : 0)
            + (damages ? 30 : 0);
    } else if constexpr (CostType == 1) {
        // costLegs
        const bool solid    = (t & (1u << 16)) != 0;
        const bool legSolid = (t & (1u << 18)) != 0;
        const bool deep     = (t & (1u << 23)) != 0;

        if (legSolid) return IMPASSABLE;
        return 1 + (deep ? 6000 : 0) + (solid ? 5 : 0);
    } else if constexpr (CostType == 2) {
        // costNaval
        const int32_t health    = static_cast<int32_t>(t & 0xFFu);
        const int32_t tTeam     = static_cast<int32_t>((t >> 8) & 0xFFu);
        const bool solid        = (t & (1u << 16)) != 0;
        const bool liquid       = (t & (1u << 17)) != 0;
        const bool nearGround   = (t & (1u << 20)) != 0;
        const bool nearSolid    = (t & (1u << 21)) != 0;
        const bool deep         = (t & (1u << 23)) != 0;
        const bool damages      = (t & (1u << 24)) != 0;

        const int32_t base = (!liquid || (solid && (tTeam == team || tTeam == 0)))
            ? 7000
            : (1 + health * 5);
        return base
            + ((nearGround || nearSolid) ? 14 : 0)
            + (deep ? 0 : 1)
            + (damages ? 35 : 0);
    } else if constexpr (CostType == 3) {
        // costNeoplasm
        const int32_t health     = static_cast<int32_t>(t & 0xFFu);
        const int32_t tTeam      = static_cast<int32_t>((t >> 8) & 0xFFu);
        const bool solid         = (t & (1u << 16)) != 0;
        const bool nearLiquid    = (t & (1u << 19)) != 0;
        const bool nearSolid     = (t & (1u << 21)) != 0;
        const bool deep          = (t & (1u << 23)) != 0;

        if (deep || (tTeam == 0 && solid)) {
            return IMPASSABLE;
        }
        return 1
            + health * 3
            + (nearSolid ? 2 : 0)
            + (nearLiquid ? 2 : 0);
    } else if constexpr (CostType == 5) {
        // costHover
        const int32_t health       = static_cast<int32_t>(t & 0xFFu);
        const int32_t tTeam        = static_cast<int32_t>((t >> 8) & 0xFFu);
        const bool solid           = (t & (1u << 16)) != 0;
        const bool nearSolid       = (t & (1u << 21)) != 0;
        const bool teamPassable    = (t & (1u << 27)) != 0;

        if (((tTeam == team && !teamPassable) || tTeam == 0) && solid) {
            return IMPASSABLE;
        }
        return 1
            + health * 5
            + (nearSolid ? 2 : 0);
    } else {
        return IMPASSABLE;
    }
}

template <int CostType>
int32_t step_frontier_impl(
    NativeFlowfieldCtx* ctx,
    const uint32_t* tiles,
    int32_t* weights,
    int16_t* searches,
    int32_t w, int32_t h,
    int32_t team_id,
    int16_t search_id,
    int64_t ns_to_run) noexcept {

    if (ctx->head == ctx->tail) {
        return PF_STATUS_IDLE;
    }

    const int64_t start_ns = (ns_to_run >= 0) ? monotonic_nanos() : 0;

    uint32_t* const q = ctx->queue.data();
    const uint32_t q_mask = ctx->qMask;
    uint32_t head = ctx->head;
    uint32_t tail = ctx->tail;
    const uint32_t max_q = static_cast<uint32_t>(w) * static_cast<uint32_t>(h);

    int32_t counter = 0;

    auto relax = [&](int32_t nx, int32_t ny, int32_t np, int32_t cost) noexcept {
        // Strict C++20 compatible relaxed atomic load (tiles alignment verified at entry)
        const uint32_t raw_tile = __atomic_load_n(&tiles[np], __ATOMIC_RELAXED);
        const int32_t other_cost = calc_cost<CostType>(team_id, raw_tile);
        if (other_cost != IMPASSABLE) {
            // Overflow-safe saturating addition (prevents signed int32_t overflow UB on huge maps)
            const int64_t sum = static_cast<int64_t>(cost) + static_cast<int64_t>(other_cost);
            const int32_t new_cost = (sum > std::numeric_limits<int32_t>::max())
                ? std::numeric_limits<int32_t>::max()
                : static_cast<int32_t>(sum);
            if (weights[np] > new_cost || searches[np] < search_id) {
                q[tail++ & q_mask] = (static_cast<uint32_t>(ny) << 16) | static_cast<uint32_t>(nx);
                weights[np] = new_cost;
                searches[np] = search_id;
            }
        }
    };

    while (head != tail) {
        const uint32_t packed = q[head++ & q_mask];
        const int32_t tx = static_cast<int32_t>(packed & 0xFFFFu);
        const int32_t ty = static_cast<int32_t>(packed >> 16);
        const int32_t pos = ty * w + tx;
        const int32_t cost = weights[pos];

        // Overflow circuit breaker (exact match to Pathfinder.java:511-514)
        if ((tail - head) >= max_q) {
            ctx->head = 0;
            ctx->tail = 0;
            return PF_STATUS_OVERFLOW;
        }

        if (cost != IMPASSABLE) {
            // Strict Geometry.d4 order: (+1,0), (0,+1), (-1,0), (0,-1)
            if (tx + 1 < w) relax(tx + 1, ty, pos + 1, cost);
            if (ty + 1 < h) relax(tx, ty + 1, pos + w, cost);
            if (tx > 0)     relax(tx - 1, ty, pos - 1, cost);
            if (ty > 0)     relax(tx, ty - 1, pos - w, cost);
        }

        if (ns_to_run >= 0 && (counter++) >= 200) {
            counter = 0;
            const int64_t elapsed = monotonic_nanos() - start_ns;
            if (elapsed >= ns_to_run) {
                ctx->head = head;
                ctx->tail = tail;
                return (head == tail) ? PF_STATUS_COMPLETE : PF_STATUS_PARTIAL;
            }
        }
    }

    ctx->head = 0;
    ctx->tail = 0;
    return PF_STATUS_COMPLETE;
}

} // namespace

int64_t pathfinder_create_flowfield(int32_t w, int32_t h) noexcept {
    if (w <= 0 || h <= 0 || w > 65535 || h > 65535) return 0;
    int64_t total = static_cast<int64_t>(w) * static_cast<int64_t>(h);
    if (total > (1LL << 26)) return 0; // sanity cap (~67M tiles)

    auto* ctx = new (std::nothrow) NativeFlowfieldCtx();
    if (ctx == nullptr) return 0;

    // Ensure ring buffer can hold w*h + 4 elements without wrap-around before overflow check
    uint32_t cap = next_pow2(static_cast<uint32_t>(total) + 4u);
    if (!ctx->queue.ensure(cap)) {
        delete ctx;
        return 0;
    }
    ctx->width = w;
    ctx->height = h;
    ctx->qCap = cap;
    ctx->qMask = cap - 1u;
    ctx->head = 0;
    ctx->tail = 0;
    return reinterpret_cast<int64_t>(ctx);
}

void pathfinder_destroy_flowfield(int64_t handle) noexcept {
    if (handle == 0) return;
    auto* ctx = reinterpret_cast<NativeFlowfieldCtx*>(handle);
    if (ctx->magic != FLOWFIELD_CTX_MAGIC) return;
    ctx->magic = 0;
    delete ctx;
}

int32_t pathfinder_push_targets(
    int64_t handle,
    int32_t* weights, int64_t weights_cap_bytes,
    int16_t* searches, int64_t searches_cap_bytes,
    const int32_t* targets, int32_t target_count,
    int32_t w, int32_t h,
    int16_t search_id, bool fill_impassable, bool reset_searches) noexcept {

    if (handle == 0) return MDTX_ERR_STATE;
    auto* ctx = reinterpret_cast<NativeFlowfieldCtx*>(handle);
    if (ctx->magic != FLOWFIELD_CTX_MAGIC) return MDTX_ERR_STATE;
    if (w != ctx->width || h != ctx->height || w <= 0 || h <= 0) return MDTX_ERR_STATE;
    if (weights == nullptr || searches == nullptr) return MDTX_ERR_NULL;
    if (!is_aligned<int32_t>(weights) || !is_aligned<int16_t>(searches)) return MDTX_ERR_STATE;
    if (target_count < 0) return MDTX_ERR_RANGE;
    if (target_count > 0 && targets == nullptr) return MDTX_ERR_NULL;

    const int64_t total = static_cast<int64_t>(w) * static_cast<int64_t>(h);
    if (weights_cap_bytes < total * 4LL || searches_cap_bytes < total * 2LL) {
        return MDTX_ERR_RANGE;
    }

    if (fill_impassable) {
        for (int64_t i = 0; i < total; ++i) {
            weights[i] = IMPASSABLE;
        }
    }
    if (reset_searches) {
        std::memset(searches, 0, static_cast<size_t>(total) * sizeof(int16_t));
    }

    uint32_t* const q = ctx->queue.data();
    const uint32_t q_mask = ctx->qMask;
    const uint32_t max_q = static_cast<uint32_t>(total);
    int32_t pushed = 0;

    for (int32_t i = 0; i < target_count; ++i) {
        int32_t pos = targets[i];
        if (pos < 0 || pos >= total) continue;

        weights[pos] = 0;
        if (search_id != 0) {
            searches[pos] = search_id;
        }

        if ((ctx->tail - ctx->head) < max_q) {
            int32_t tx = pos % w;
            int32_t ty = pos / w;
            q[ctx->tail++ & q_mask] = (static_cast<uint32_t>(ty) << 16) | static_cast<uint32_t>(tx);
            ++pushed;
        }
    }

    return pushed;
}

int32_t pathfinder_step_frontier(
    int64_t handle,
    const uint32_t* tiles, int64_t tiles_cap_bytes,
    int32_t* weights, int64_t weights_cap_bytes,
    int16_t* searches, int64_t searches_cap_bytes,
    int32_t w, int32_t h,
    int32_t team_id, int32_t cost_type_id,
    int16_t search_id, int64_t ns_to_run) noexcept {

    if (handle == 0) return MDTX_ERR_STATE;
    auto* ctx = reinterpret_cast<NativeFlowfieldCtx*>(handle);
    if (ctx->magic != FLOWFIELD_CTX_MAGIC) return MDTX_ERR_STATE;
    if (w != ctx->width || h != ctx->height || w <= 0 || h <= 0) return MDTX_ERR_STATE;
    if (tiles == nullptr || weights == nullptr || searches == nullptr) return MDTX_ERR_NULL;
    if (!is_aligned<uint32_t>(tiles) || !is_aligned<int32_t>(weights) || !is_aligned<int16_t>(searches)) {
        return MDTX_ERR_STATE;
    }

    const int64_t total = static_cast<int64_t>(w) * static_cast<int64_t>(h);
    if (tiles_cap_bytes < total * 4LL ||
        weights_cap_bytes < total * 4LL ||
        searches_cap_bytes < total * 2LL) {
        return MDTX_ERR_RANGE;
    }

    switch (cost_type_id) {
        case 0: return step_frontier_impl<0>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        case 1: return step_frontier_impl<1>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        case 2: return step_frontier_impl<2>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        case 3: return step_frontier_impl<3>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        case 4: return step_frontier_impl<4>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        case 5: return step_frontier_impl<5>(ctx, tiles, weights, searches, w, h, team_id, search_id, ns_to_run);
        default: return MDTX_ERR_STATE;
    }
}

} // namespace mdtx
