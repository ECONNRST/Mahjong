// The caller holds player.cpp's process-wide guard until every store finishes.
// Keep the stock and legacy two-thread paths available for comparisons.
#include "mikiri/core/gemm.hpp"
#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstring>
#include <exception>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <thread>
#include <vector>

#if defined(__ANDROID__) && defined(__aarch64__) && defined(__ARM_NEON)
#define MIAI_MOBILE 1
#include "mobile_gemm.hpp"
#include <sched.h>
#else
#define MIAI_MOBILE 0
#endif

namespace mikiri {
decltype(linear_f32) linear_f32_serial;

namespace {
struct Rows {
    int32_t m, n, k;
    const float* a;
    const TensorView& b;
    const float* bias;
    float* c;
    bool add;
    std::atomic<int32_t> next{0};

    std::exception_ptr run() noexcept {
        try {
            constexpr int32_t block = 8;
            for (;;) {
                const auto first = next.fetch_add(block, std::memory_order_relaxed);
                if (first >= m) return {};
                linear_f32_serial(std::min(block, m - first), n, k, a + first * k,
                                  b, bias, c + first * n, add);
            }
        } catch (...) {
            return std::current_exception();
        }
    }
};

class Helper {
    std::mutex mutex;
    std::condition_variable ready;
    Rows* job = nullptr;
    bool stop = false;
    std::exception_ptr error;
    std::thread thread;

    void loop() {
        std::unique_lock<std::mutex> lock(mutex);
        for (;;) {
            ready.wait(lock, [&] { return stop || job; });
            if (stop) return;
            Rows* current = job;
            lock.unlock();
            auto result = current->run();
            lock.lock();
            error = result;
            job = nullptr;
            ready.notify_one();
        }
    }

public:
    Helper() : thread(&Helper::loop, this) {}
    ~Helper() {
        {
            std::lock_guard<std::mutex> lock(mutex);
            stop = true;
        }
        ready.notify_one();
        thread.join();
    }

    void run(Rows& rows) {
        {
            std::lock_guard<std::mutex> lock(mutex);
            job = &rows;
        }
        ready.notify_one();
        auto localError = rows.run();
        std::unique_lock<std::mutex> lock(mutex);
        ready.wait(lock, [&] { return !job; }); // join before unwinding either side
        if (localError) std::rethrow_exception(localError);
        if (error) std::rethrow_exception(error);
    }
};

std::unique_ptr<Helper> helper;
int mode = 0;
bool singleEvent = false;
bool reviewParallel = false;
#if MIAI_MOBILE
std::unique_ptr<mobile::Team> team;
bool tiled = false;
bool attention = false;
bool temporal = false;
int participants = 0;

// Calibrate on real work. Ignore the cold first layer and alternate which
// implementation goes first to balance cache effects. A noisy initial loss
// gets a second, later trial before choosing the compatibility path.
struct Calibration {
    using Clock = std::chrono::steady_clock;
    int projections = 0;
    int pairs = 0;
    int wins = 0;
    bool settled = false;
    bool attentionChecked = false;
    unsigned temporalChecked = 0;

    bool sample(int m) {
        if (settled || m < 32) return false;
        const int index = projections++;
        return index == 0 || (index >= 12 && (index - 12) % 5 == 0);
    }
    bool accept(Clock::duration stock, Clock::duration candidate) {
        if (projections == 1) return true;
        if (candidate * 10 <= stock * 9) ++wins;
        if (++pairs == 4 && wins == 4) {
            settled = true;
        } else if (pairs % 8 == 0) {
            if (wins >= 5) settled = true;
            else if (pairs >= 16) return false;
            wins = 0;
        }
        return true;
    }
};
Calibration trial;

int available_threads() {
    cpu_set_t allowed;
    CPU_ZERO(&allowed);
    int count = sched_getaffinity(0, sizeof(allowed), &allowed) == 0 ?
        CPU_COUNT(&allowed) : static_cast<int>(std::thread::hardware_concurrency());
    return std::clamp(count - 1, 1, 5);
}

bool configure_mobile(int wanted) {
    if (wanted == participants) return true;
    team.reset();
    tiled = false;
    participants = 0;
    if (wanted <= 0) return true;
    if (wanted > 1) {
        try {
            auto candidate = std::make_unique<mobile::Team>();
            candidate->start(wanted - 1);
            team = std::move(candidate);
        } catch (const std::exception&) {
            return false;
        }
    }
    participants = wanted;
    tiled = true;
    return true;
}

void fallback() {
    configure_mobile(0);
    attention = false;
    mode = 1;
}

void project(const mobile::Job& job) {
    if (team && job.m >= 8) team->run(job);
    else mobile::serial(job);
}

void checked_project(const mobile::Job& job, const TensorView& b) {
    const auto count = static_cast<size_t>(job.m) * job.n;
    std::vector<float> reference;
    try {
        reference.resize(count);
    } catch (const std::bad_alloc&) {
        if (mode == 3) throw;
        fallback();
        linear_f32_serial(job.m, job.n, job.k, job.a, b, job.bias, job.c, job.add);
        return;
    }
    if (job.add) std::copy_n(job.c, count, reference.data());
    auto original = [&] {
        linear_f32_serial(job.m, job.n, job.k, job.a, b, job.bias, reference.data(), job.add);
    };
    using Clock = Calibration::Clock;
    const bool stockFirst = ((trial.pairs + 1) & 2) == 0;  // A B B A
    const auto start = Clock::now();
    if (stockFirst) original(); else project(job);
    const auto middle = Clock::now();
    if (stockFirst) project(job); else original();
    const auto stop = Clock::now();
    const auto stock = stockFirst ? middle - start : stop - middle;
    const auto candidate = stockFirst ? stop - middle : middle - start;
    const bool exact = std::memcmp(job.c, reference.data(), count * sizeof(float)) == 0;
    if (!exact && mode == 3) throw std::runtime_error("Miai mobile GEMM differs from serial");
    if (!exact || (mode == 0 && !trial.accept(stock, candidate))) {
        std::copy_n(reference.data(), count, job.c);
        fallback();
    }
}
#endif

bool ensure_helper() {
    if (!helper) {
        try {
            helper = std::make_unique<Helper>();
        } catch (const std::exception&) {
            return false;
        }
    }
    return true;
}
} // namespace

// 0=automatic, 1=stock serial, 2=legacy parallel, 3=bitwise oracle.
// 4..9=Android arm64 column kernel with 1..6 total threads, for benchmarks.
// 14..19=the same worker counts with spatial attention.
// 24..29=spatial and temporal attention.
bool configure_gemm(int requested) {
#if MIAI_MOBILE
    const bool gqa = requested >= 24 && requested <= 29;
    if (gqa) requested -= 10;
    const bool simd = requested >= 14 && requested <= 19;
    if (simd) requested -= 10;
#endif
    if (requested < 0 || requested > (MIAI_MOBILE ? 9 : 3)) return false;
    mode = requested == 0 && MIAI_PARALLEL_DEFAULT ? 2 : requested;
    reviewParallel = false;
#if MIAI_MOBILE
    helper.reset();
    trial = {};
    attention = simd || mode == 0 || mode == 3;
    temporal = gqa || mode == 0 || mode == 3;
    const int threads = mode >= 4 ? mode - 3 :
        mode == 0 || mode == 3 ? available_threads() : 0;
    if (!configure_mobile(threads)) {
        mode = 1;
        return requested == 0;
    }
    if (tiled) return true;
#endif
    if (mode >= 2 && !ensure_helper()) {
        mode = 1;
        return requested == 0; // Resource exhaustion must not prevent play.
    }
    return true;
}

// Read under player.cpp's guard. Zero identifies the compatibility path.
int active_gemm_threads() {
#if MIAI_MOBILE
    if (tiled) return mode == 0 && !trial.settled ? -1 : participants;
#endif
    return 0;
}

// Called only under player.cpp's guard. Never override an explicit CPU mode.
bool review_gemm(bool parallel) {
#if MIAI_MOBILE
    if (tiled) return false;
#endif
    if (mode != 0) return false;
    reviewParallel = parallel && ensure_helper();
    return !parallel || reviewParallel;
}

void close_gemm() {
#if MIAI_MOBILE
    team.reset();
    tiled = false;
    participants = 0;
#endif
    helper.reset();
}
void single_event_gemm(bool enabled) { singleEvent = enabled; }

#if MIAI_MOBILE
namespace mobile {
bool attention_enabled() { return attention && tiled && (!singleEvent || mode != 0); }
bool check_attention() { return mode == 3 || (mode == 0 && !trial.attentionChecked); }
void accept_attention(bool exact) {
    if (!exact && mode == 3) throw std::runtime_error("Miai spatial attention differs from serial");
    if (!exact) fallback();
    else trial.attentionChecked = true;
}
bool temporal_enabled() { return temporal && attention_enabled(); }
unsigned temporal_case(int length) { return 1u << ((length >= 12 ? 4 : 0) + length % 4); }
bool check_temporal(int length) {
    return mode == 3 || (mode == 0 && !(trial.temporalChecked & temporal_case(length)));
}
void accept_temporal(int length, bool exact) {
    if (!exact && mode == 3) throw std::runtime_error("Miai temporal attention differs from serial");
    if (!exact) fallback();
    else trial.temporalChecked |= temporal_case(length);
}
}
#endif

void linear_f32(int32_t m, int32_t n, int32_t k, const float* a, const TensorView& b,
                const float* bias, float* c, bool add) {
#if MIAI_MOBILE
    // Batch=1 is the game's explicit event-by-event reference route. A
    // regular batch can still have a single frame after an incremental feed.
    if (tiled && (!singleEvent || mode != 0) && mobile::supported(m, n, k, b)) {
        const mobile::Job job{m, n, k, a, b.bf16(), bias, c, add};
        if (mode == 3 || (mode == 0 && trial.sample(m))) checked_project(job, b);
        else project(job);
        return;
    }
#endif
    if (singleEvent || (mode < 2 && !reviewParallel) || !helper || m < 39 || n < 512) {
        linear_f32_serial(m, n, k, a, b, bias, c, add);
        return;
    }
    std::vector<float> reference;
    if (mode == 3) {
        reference.resize(static_cast<size_t>(m) * n);
        if (add) std::copy_n(c, reference.size(), reference.data());
        linear_f32_serial(m, n, k, a, b, bias, reference.data(), add);
    }
    Rows rows{m, n, k, a, b, bias, c, add};
    helper->run(rows);
    if (mode == 3 && std::memcmp(c, reference.data(), reference.size() * sizeof(float)) != 0)
        throw std::runtime_error("Miai parallel GEMM differs from serial");
}
} // namespace mikiri
