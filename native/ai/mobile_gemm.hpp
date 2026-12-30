// Only baseline ARMv8-A Advanced SIMD is required. The BF16 weights are
// widened by an integer shift. Never narrow an activation or change a dot
// product's four partial sums, including when replaying several frames.
#pragma once

#include "mikiri/core/gemm.hpp"
#include <arm_neon.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <mutex>
#include <thread>

namespace mikiri::mobile {

struct Job {
    int m, n, k;
    const float* a;
    const uint16_t* b;
    const float* bias;
    float* c;
    bool add;
};

inline bool supported(int m, int n, int k, const TensorView& b) {
    return m > 0 && n >= 128 && n % 16 == 0 && k >= 32 && k % 4 == 0 &&
           b.dtype == DType::BF16 && b.shape.size() == 2 && b.shape[0] == n && b.shape[1] == k;
}

// Pairwise reductions along the same lanes as four independent vaddvq_f32.
inline float32x4_t reduce(const float32x4_t (&sums)[4]) {
    return vpaddq_f32(vpaddq_f32(sums[0], sums[1]), vpaddq_f32(sums[2], sums[3]));
}

template<int Rows>
inline void tile(const Job& job, const float* a, const uint16_t* b, const float* bias,
                 float* c) noexcept {
    const int k = job.k;
    float32x4_t sums[Rows][4] = {};
    for (int d = 0; d < k; d += 4) {
        float32x4_t x[Rows];
#pragma clang loop unroll(full)
        for (int i = 0; i < Rows; ++i)
            x[i] = vld1q_f32(a + i * k + d);
#pragma clang loop unroll(full)
        for (int j = 0; j < 4; ++j) {
            const auto weight = vreinterpretq_f32_u32(vshll_n_u16(vld1_u16(b + j * k + d), 16));
#pragma clang loop unroll(full)
            for (int i = 0; i < Rows; ++i)
                sums[i][j] = vfmaq_f32(sums[i][j], x[i], weight);
        }
    }
    const auto offset = bias ? vld1q_f32(bias) : vdupq_n_f32(0);
#pragma clang loop unroll(full)
    for (int i = 0; i < Rows; ++i) {
        const auto out = vaddq_f32(reduce(sums[i]), offset);
        float* dst = c + i * job.n;
        vst1q_f32(dst, job.add ? vaddq_f32(vld1q_f32(dst), out) : out);
    }
}

template<int Rows>
inline void panel(const Job& job, int row, int column, int width) noexcept {
    const float* a = job.a + row * job.k;
    float* c = job.c + row * job.n;
    for (int j = column; j < column + width; j += 4)
        tile<Rows>(job, a, job.b + j * job.k, job.bias ? job.bias + j : nullptr, c + j);
}

// Eight columns at K=512 occupy 8 KiB. Reuse that slice while it is
// resident in L1 instead of streaming the full 512 KiB matrix per four rows.
// A complete output column belongs to one worker, including the residual.
inline constexpr int columns = 8;
inline void compute(const Job& job, int block) noexcept {
    const int column = block * columns;
    int row = 0;
    for (; row + 4 <= job.m; row += 4) panel<4>(job, row, column, columns);
    switch (job.m - row) {
        case 3: panel<3>(job, row, column, columns); break;
        case 2: panel<2>(job, row, column, columns); break;
        case 1: panel<1>(job, row, column, columns); break;
    }
}

inline void serial(const Job& job) noexcept {
    for (int b = 0; b < job.n / columns; ++b) compute(job, b);
}

// One producer, protected by the player's guard. Workers claim independent
// panels dynamically so a slow or descheduled core never owns a fixed share.
// Complete the call when all claimed panels have been stored, without waiting
// for a worker which did not pick up any work. Idle workers sleep.
class Team {
    std::array<std::thread, 5> threads;
    std::mutex gate;
    std::condition_variable posted;
    std::condition_variable done;
    bool stop = false;
    int sleepers = 0;
    bool waiting = false;
    Job job{};
    alignas(64) std::atomic<int> available{0};
    alignas(64) std::atomic<int> remaining{0};

    // The next layer often arrives before a sleeping helper could be woken.
    // Limit this handoff window to a few tens of microseconds and park on a
    // condition variable even if a model call ends between two projections.
    template<class Ready>
    static bool spin(Ready ready) noexcept {
        if (ready()) return true;
        using Clock = std::chrono::steady_clock;
        const auto deadline = Clock::now() + std::chrono::microseconds(45);
        do {
            for (int i = 0; i < 128; ++i) if (ready()) return true;
        } while (Clock::now() < deadline);
        return false;
    }

    void help(bool worker) noexcept {
        int next = available.load(std::memory_order_relaxed);
        while (next > 0) {
            if (!available.compare_exchange_weak(next, next - 1,
                    std::memory_order_acquire, std::memory_order_relaxed)) continue;
            // A claim is the lifetime token. Read job only after the acquire
            // succeeds, even if an earlier load belonged to a previous call.
            compute(job, next - 1);
            if (remaining.fetch_sub(1, std::memory_order_acq_rel) == 1) {
                if (worker) {
                    std::lock_guard<std::mutex> lock(gate);
                    if (waiting) done.notify_one();
                }
                return;
            }
            next = available.load(std::memory_order_relaxed);
        }
    }

    void loop() {
        for (;;) {
            if (!spin([&] { return available.load(std::memory_order_relaxed) > 0; })) {
                std::unique_lock<std::mutex> lock(gate);
                ++sleepers;
                posted.wait(lock, [&] {
                    return stop || available.load(std::memory_order_relaxed) > 0;
                });
                --sleepers;
                if (stop) return;
            }
            help(true);
        }
    }

public:
    // Separate start so a failed thread creation unwinds through ~Team.
    void start(int workers) {
        for (int i = 0; i < workers; ++i) threads.at(i) = std::thread(&Team::loop, this);
    }

    ~Team() {
        {
            std::lock_guard<std::mutex> lock(gate);
            stop = true;
        }
        posted.notify_all();
        for (auto& worker : threads) if (worker.joinable()) worker.join();
    }

    void run(const Job& task) {
        bool wake;
        {
            std::lock_guard<std::mutex> lock(gate);
            job = task;
            const int count = task.n / columns;
            remaining.store(count, std::memory_order_relaxed);
            available.store(count, std::memory_order_release);
            wake = sleepers > 0;
        }
        if (wake) posted.notify_all();
        help(false);
        if (spin([&] { return remaining.load(std::memory_order_acquire) == 0; })) return;
        std::unique_lock<std::mutex> lock(gate);
        waiting = true;
        done.wait(lock, [&] { return remaining.load(std::memory_order_acquire) == 0; });
        waiting = false;
    }
};

}  // namespace mikiri::mobile
