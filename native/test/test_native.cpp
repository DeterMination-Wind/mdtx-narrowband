#include "mdtx_common.hpp"

#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <thread>
#include <vector>

using namespace mdtx;

#define ASSERT_TRUE(cond) do { \
    if (!(cond)) { \
        std::fprintf(stderr, "FAIL at %s:%d: %s\n", __FILE__, __LINE__, #cond); \
        std::exit(1); \
    } \
} while (0)

static void test_range_checks() {
    ASSERT_TRUE(check_range(100, 0, 100));
    ASSERT_TRUE(check_range(100, 50, 50));
    ASSERT_TRUE(!check_range(100, 51, 50));
    ASSERT_TRUE(!check_range(100, -1, 10));
    ASSERT_TRUE(!check_range(100, 0, -1));
    ASSERT_TRUE(!check_range(-1, 0, 0));
    // int32_t overflow trap
    ASSERT_TRUE(!check_range(100, 0x7FFFFFF0LL, 0x7FFFFFF0LL));
    std::printf("[PASS] test_range_checks\n");
}

static void test_codec_lz4_and_zlib() {
    const int sizes[] = {0, 1, 35, 36, 800, 16384, 32768};
    for (int sz : sizes) {
        std::vector<uint8_t> src(static_cast<size_t>(sz));
        for (int i = 0; i < sz; ++i) {
            src[static_cast<size_t>(i)] = static_cast<uint8_t>((i * 37 + (i / 16)) & 0xFF);
        }
        std::vector<uint8_t> dst(static_cast<size_t>(sz) + 1024);
        std::vector<uint8_t> out(static_cast<size_t>(sz) + 16);

        for (int mode = 0; mode <= 1; ++mode) {
            int level = (mode == 0) ? 1 : 6;
            uint8_t dummy = 0;
            const uint8_t* sp = sz > 0 ? src.data() : &dummy;
            int32_t clen = lz4_compress(sp, sz, dst.data(), static_cast<int32_t>(dst.size()), mode, level);
            if (sz == 0) {
                ASSERT_TRUE(clen == 0);
            } else {
                ASSERT_TRUE(clen > 0);
                int32_t dlen = lz4_decompress(dst.data(), clen, out.data(), sz);
                ASSERT_TRUE(dlen == sz);
                ASSERT_TRUE(std::memcmp(src.data(), out.data(), static_cast<size_t>(sz)) == 0);
            }
        }
    }

    uint8_t buf[64] = {};
    ASSERT_TRUE(lz4_compress(nullptr, 10, buf, 64, 0, 1) == MDTX_ERR_NULL);
    ASSERT_TRUE(lz4_compress(buf, -1, buf, 64, 0, 1) == MDTX_ERR_RANGE);
    ASSERT_TRUE(lz4_compress(buf, 64, buf, 2, 0, 1) == MDTX_ERR_BUF);
    ASSERT_TRUE(lz4_compress(buf, 64, buf, 64, 99, 1) == MDTX_ERR_STATE);

    uint8_t corrupt[16] = {0xFF, 0xFF, 0xFF, 0xFF, 0x01, 0x02, 0xFF, 0xAA, 0xBB, 0xCC, 0xDD, 0xEE, 0xFF, 0x00, 0x11, 0x22};
    ASSERT_TRUE(lz4_decompress(corrupt, 16, buf, 64) == MDTX_ERR_CODEC);

    // Zlib roundtrip + P1-5 truncation tests
    int64_t def = zlib_create_deflater(1);
    int64_t inf = zlib_create_inflater();
    ASSERT_TRUE(def != 0 && inf != 0);

    std::vector<uint8_t> raw(4096);
    for (size_t i = 0; i < raw.size(); ++i) raw[i] = static_cast<uint8_t>((i / 7) & 0xFF);
    std::vector<uint8_t> zcomp(8192);
    std::vector<uint8_t> zdecomp(4096);

    int32_t zlen = zlib_deflate_chunk(def, raw.data(), static_cast<int32_t>(raw.size()),
                                      zcomp.data(), static_cast<int32_t>(zcomp.size()), true);
    ASSERT_TRUE(zlen > 0 && zlen < 4096);

    // P1-5: truncated deflate output buffer must return MDTX_ERR_BUF and reset cleanly
    ASSERT_TRUE(zlib_deflate_chunk(def, raw.data(), 4096, zcomp.data(), 4, true) == MDTX_ERR_BUF);

    // P1-5: truncated inflate output buffer (dst_cap too small -> avail_in != 0 / not Z_STREAM_END) must return MDTX_ERR_BUF
    ASSERT_TRUE(zlib_inflate_chunk(inf, zcomp.data(), zlen, zdecomp.data(), 100) == MDTX_ERR_BUF);

    // P1-5: truncated compressed input stream (incomplete frame -> not Z_STREAM_END) must return MDTX_ERR_BUF
    ASSERT_TRUE(zlib_inflate_chunk(inf, zcomp.data(), zlen / 2, zdecomp.data(), 4096) == MDTX_ERR_BUF);

    // Verify both handles remain cleanly usable after truncation resets
    int32_t zlen2 = zlib_deflate_chunk(def, raw.data(), 512, zcomp.data(), static_cast<int32_t>(zcomp.size()), true);
    ASSERT_TRUE(zlen2 > 0);
    int32_t ulen2 = zlib_inflate_chunk(inf, zcomp.data(), zlen2, zdecomp.data(), 512);
    ASSERT_TRUE(ulen2 == 512);
    ASSERT_TRUE(std::memcmp(raw.data(), zdecomp.data(), 512) == 0);

    // Corrupt zlib stream
    ASSERT_TRUE(zlib_inflate_chunk(inf, corrupt, 16, zdecomp.data(), 64) == MDTX_ERR_CODEC);

    zlib_destroy_deflater(def);
    zlib_destroy_inflater(inf);
    std::printf("[PASS] test_codec_lz4_and_zlib (including P1-5 zlib truncation)\n");
}

static void test_physics_semantics() {
    int64_t ctx = physics_create_context(12345ULL, 67890ULL);
    ASSERT_TRUE(ctx != 0);

    const int cap = 8;
    std::vector<uint8_t> soa(static_cast<size_t>(cap) * 17 + 16, 0);
    // Ensure aligned base
    uint8_t* aligned_base = soa.data() + ((4 - (reinterpret_cast<uintptr_t>(soa.data()) % 4)) % 4);
    auto* x = reinterpret_cast<float*>(aligned_base);
    auto* y = reinterpret_cast<float*>(aligned_base + cap * 4);
    auto* r = reinterpret_cast<float*>(aligned_base + cap * 8);
    auto* m = reinterpret_cast<float*>(aligned_base + cap * 12);
    auto* local = aligned_base + cap * 16;

    // 1. Overlapping units at exact same negative coordinates -> 2D radial scatter
    x[0] = -100.0f; y[0] = -100.0f; r[0] = 10.0f; m[0] = 2.0f; local[0] = 1;
    x[1] = -100.0f; y[1] = -100.0f; r[1] = 10.0f; m[1] = 2.0f; local[1] = 1;
    int32_t pairs = physics_step_layer(ctx, aligned_base, cap * 17,
                                       2, cap, -200.0f, -200.0f, 1000.0f, 1000.0f, 1, 1.25f);
    ASSERT_TRUE(pairs == 1);
    float sep = std::hypot(x[0] - x[1], y[0] - y[1]);
    ASSERT_TRUE(std::fabs(sep - (20.0f / 1.25f)) < 1e-3f);

    // 2. P1-1: Tiny non-zero distance where dx*dx underflows to 0.0f (must NOT produce NaN/Inf!)
    x[0] = 0.0f;   y[0] = 0.0f; r[0] = 10.0f; m[0] = 1.0f; local[0] = 1;
    x[1] = 1e-25f; y[1] = 0.0f; r[1] = 10.0f; m[1] = 1.0f; local[1] = 1;
    pairs = physics_step_layer(ctx, aligned_base, cap * 17,
                               2, cap, -100.0f, -100.0f, 500.0f, 500.0f, 1, 1.25f);
    ASSERT_TRUE(pairs == 1);
    ASSERT_TRUE(std::isfinite(x[0]) && std::isfinite(y[0]) && std::isfinite(x[1]) && std::isfinite(y[1]));

    // 3. P1-2: Extreme / NaN / Inf coordinates (must NOT trigger UBSan float-cast-overflow!)
    x[0] = 1e35f;  y[0] = -1e35f; r[0] = 1e30f; m[0] = 1.0f; local[0] = 1;
    x[1] = std::numeric_limits<float>::quiet_NaN();
    y[1] = std::numeric_limits<float>::infinity();
    r[1] = 10.0f; m[1] = 1.0f; local[1] = 1;
    pairs = physics_step_layer(ctx, aligned_base, cap * 17,
                               2, cap, 0.0f, 0.0f, 500.0f, 500.0f, 1, 1.25f);
    ASSERT_TRUE(pairs >= 0);

    // 4. Zero-mass protection (no NaN)
    x[0] = 10.0f; y[0] = 10.0f; r[0] = 8.0f; m[0] = 0.0f; local[0] = 1;
    x[1] = 14.0f; y[1] = 10.0f; r[1] = 8.0f; m[1] = 0.0f; local[1] = 1;
    pairs = physics_step_layer(ctx, aligned_base, cap * 17,
                               2, cap, 0.0f, 0.0f, 500.0f, 500.0f, 1, 1.25f);
    ASSERT_TRUE(pairs == 1);
    ASSERT_TRUE(std::isfinite(x[0]) && std::isfinite(x[1]));

    // 5. local flag semantics
    x[0] = 10.0f; y[0] = 10.0f; r[0] = 10.0f; m[0] = 1.0f; local[0] = 1;
    x[1] = 15.0f; y[1] = 10.0f; r[1] = 10.0f; m[1] = 1.0f; local[1] = 0;
    pairs = physics_step_layer(ctx, aligned_base, cap * 17,
                               2, cap, 0.0f, 0.0f, 500.0f, 500.0f, 1, 1.25f);
    ASSERT_TRUE(pairs == 1);
    ASSERT_TRUE(x[0] < 10.0f && x[1] == 15.0f && y[1] == 10.0f);

    // 6. P1-4: Unaligned SoA buffer must return MDTX_ERR_STATE
    ASSERT_TRUE(physics_step_layer(ctx, aligned_base + 1, cap * 17,
                                   2, cap, 0.0f, 0.0f, 500.0f, 500.0f, 1, 1.25f) == MDTX_ERR_STATE);

    // 7. Invalid args
    ASSERT_TRUE(physics_step_layer(0, aligned_base, cap * 17, 2, cap, 0, 0, 100, 100, 1, 1.25f) == MDTX_ERR_STATE);
    ASSERT_TRUE(physics_step_layer(ctx, aligned_base, 10, 2, cap, 0, 0, 100, 100, 1, 1.25f) == MDTX_ERR_RANGE);

    physics_destroy_context(ctx);
    std::printf("[PASS] test_physics_semantics (including P1-1 underflow, P1-2 NaN/Inf, P1-4 alignment)\n");
}

static void test_pathfinder_non_pow2_and_timeslice() {
    const int w = 53, h = 37;
    const int total = w * h;
    std::vector<uint32_t> tiles(static_cast<size_t>(total), 0u);
    for (int y = 0; y < 31; ++y) {
        tiles[static_cast<size_t>(y * w + 25)] = (1u << 16);
    }

    // P1-4: Unaligned buffer checks for pathfinder
    {
        int64_t ff = pathfinder_create_flowfield(4, 4);
        ASSERT_TRUE(ff != 0);
        std::vector<uint8_t> raw(128, 0);
        uint8_t* aligned = raw.data() + ((4 - (reinterpret_cast<uintptr_t>(raw.data()) % 4)) % 4);
        int32_t t = 0;
        ASSERT_TRUE(pathfinder_push_targets(ff, reinterpret_cast<int32_t*>(aligned + 1), 64,
                                            reinterpret_cast<int16_t*>(aligned), 32,
                                            &t, 1, 4, 4, 1, true, true) == MDTX_ERR_STATE);
        ASSERT_TRUE(pathfinder_step_frontier(ff, reinterpret_cast<const uint32_t*>(aligned + 1), 64,
                                             reinterpret_cast<int32_t*>(aligned), 64,
                                             reinterpret_cast<int16_t*>(aligned), 32,
                                             4, 4, 1, 0, 1, -1) == MDTX_ERR_STATE);
        pathfinder_destroy_flowfield(ff);
    }

    for (int cost_type = 0; cost_type <= 5; ++cost_type) {
        int64_t ff_full = pathfinder_create_flowfield(w, h);
        int64_t ff_slice = pathfinder_create_flowfield(w, h);
        ASSERT_TRUE(ff_full != 0 && ff_slice != 0);

        std::vector<int32_t> w_full(static_cast<size_t>(total), 0);
        std::vector<int16_t> s_full(static_cast<size_t>(total), 0);
        std::vector<int32_t> w_slice(static_cast<size_t>(total), 0);
        std::vector<int16_t> s_slice(static_cast<size_t>(total), 0);

        int32_t target = 10 * w + 5;
        ASSERT_TRUE(pathfinder_push_targets(ff_full, w_full.data(), total * 4LL, s_full.data(), total * 2LL,
                                            &target, 1, w, h, 1, true, true) == 1);
        ASSERT_TRUE(pathfinder_push_targets(ff_slice, w_slice.data(), total * 4LL, s_slice.data(), total * 2LL,
                                            &target, 1, w, h, 1, true, true) == 1);

        int32_t st = pathfinder_step_frontier(ff_full, tiles.data(), total * 4LL,
                                              w_full.data(), total * 4LL, s_full.data(), total * 2LL,
                                              w, h, 2, cost_type, 1, -1);
        ASSERT_TRUE(st == PF_STATUS_COMPLETE);

        int steps = 0;
        int32_t st2 = PF_STATUS_PARTIAL;
        while (st2 == PF_STATUS_PARTIAL) {
            st2 = pathfinder_step_frontier(ff_slice, tiles.data(), total * 4LL,
                                           w_slice.data(), total * 4LL, s_slice.data(), total * 2LL,
                                           w, h, 2, cost_type, 1, 0);
            ++steps;
            ASSERT_TRUE(steps < 10000);
        }
        ASSERT_TRUE(st2 == PF_STATUS_COMPLETE);
        ASSERT_TRUE(steps > 1);
        ASSERT_TRUE(w_full == w_slice);

        ASSERT_TRUE(pathfinder_step_frontier(ff_full, tiles.data(), total * 4LL,
                                             w_full.data(), total * 4LL, s_full.data(), total * 2LL,
                                             w, h, 2, cost_type, 1, -1) == PF_STATUS_IDLE);

        pathfinder_destroy_flowfield(ff_full);
        pathfinder_destroy_flowfield(ff_slice);
    }
    std::printf("[PASS] test_pathfinder_non_pow2_and_timeslice (including P1-4 alignment)\n");
}

static void test_multithread_stress() {
    constexpr int NUM_THREADS = 4;
    std::atomic<int> failures{0};

    std::vector<std::thread> threads;
    for (int t = 0; t < NUM_THREADS; ++t) {
        threads.emplace_back([t, &failures]() {
            int64_t pctx = physics_create_context(1000ULL + t, 2000ULL + t);
            int64_t def = zlib_create_deflater(1);
            int64_t inf = zlib_create_inflater();
            if (!pctx || !def || !inf) { failures.fetch_add(1); return; }

            const int cap = 64;
            std::vector<uint8_t> soa(cap * 17, 0);
            auto* x = reinterpret_cast<float*>(soa.data());
            auto* y = reinterpret_cast<float*>(soa.data() + cap * 4);
            auto* r = reinterpret_cast<float*>(soa.data() + cap * 8);
            auto* m = reinterpret_cast<float*>(soa.data() + cap * 12);
            auto* local = soa.data() + cap * 16;

            uint8_t raw[256], comp[512], decomp[256];
            for (int i = 0; i < 256; ++i) raw[i] = static_cast<uint8_t>((i + t * 13) & 0xFF);

            for (int iter = 0; iter < 500; ++iter) {
                for (int i = 0; i < 32; ++i) {
                    x[i] = static_cast<float>((i % 8) * 12 + (iter % 3));
                    y[i] = static_cast<float>((i / 8) * 12);
                    r[i] = 8.0f;
                    m[i] = 1.0f;
                    local[i] = 1;
                }
                if (physics_step_layer(pctx, soa.data(), static_cast<int64_t>(soa.size()),
                                       32, cap, 0.0f, 0.0f, 500.0f, 500.0f, 1, 1.25f) < 0) {
                    failures.fetch_add(1);
                }
                int32_t cl = lz4_compress(raw, 256, comp, 512, 0, 1);
                int32_t dl = lz4_decompress(comp, cl, decomp, 256);
                if (dl != 256 || std::memcmp(raw, decomp, 256) != 0) {
                    failures.fetch_add(1);
                }
                int32_t zl = zlib_deflate_chunk(def, raw, 256, comp, 512, true);
                int32_t ul = zlib_inflate_chunk(inf, comp, zl, decomp, 256);
                if (ul != 256 || std::memcmp(raw, decomp, 256) != 0) {
                    failures.fetch_add(1);
                }
            }

            physics_destroy_context(pctx);
            zlib_destroy_deflater(def);
            zlib_destroy_inflater(inf);
        });
    }
    for (auto& th : threads) th.join();
    ASSERT_TRUE(failures.load() == 0);
    std::printf("[PASS] test_multithread_stress (4 threads x 500 iters)\n");
}

int main() {
    test_range_checks();
    test_codec_lz4_and_zlib();
    test_physics_semantics();
    test_pathfinder_non_pow2_and_timeslice();
    test_multithread_stress();
    std::printf("ALL NATIVE C++20 TESTS PASSED!\n");
    return 0;
}
