// Standalone latency and bit parity probe. Uses synthetic operands at the
// exact dimensions and in the exact order of Miai 2613's 72 actor projections.
// Optional full actor mode accepts the public weights and synthetic history.
#include "mikiri/core/gemm.hpp"
#include "mikiri/core/runtime.hpp"
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <memory>
#include <random>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace mikiri {
bool configure_gemm(int requested);
int active_gemm_threads();
void close_gemm();
}

namespace {
using Clock = std::chrono::steady_clock;
using namespace mikiri;
struct Shape { int n, k; bool add; };
constexpr Shape layer[] = {
    {768,512,false}, {512,256,true}, {512,512,false}, {512,512,true},
    {640,512,false}, {512,384,true}, {512,512,false}, {512,512,true},
    {768,512,false}, {512,256,true}, {512,512,false}, {512,512,true}
};

std::mt19937 randomBits(2613);
float random_float() { return (int(randomBits() % 8192) - 4096) / 4073.f; }

struct Matrix {
    Shape shape;
    std::vector<uint16_t> b;
    TensorView view;

    explicit Matrix(Shape s) : shape(s), b(s.n * s.k),
        view{DType::BF16, {s.n, s.k}, reinterpret_cast<const uint8_t*>(b.data()), b.size() * 2} {
        for (auto& x : b) x = f32_to_bf16_rne(random_float());
    }
    void apply(int m, const float* a, const float* bias, float* c) const {
        linear_f32(m, shape.n, shape.k, a, view, bias, c, shape.add);
    }
};

void configure(int mode) {
    if (!configure_gemm(mode)) throw std::runtime_error("unsupported mode " + std::to_string(mode));
}

void check() {
    configure(3);
    for (int m : {1, 2, 3, 4, 7, 9, 17, 34, 39, 78, 117, 156, 312}) {
        for (bool add : {false, true}) {
            Matrix matrix({128, 256, add});
            std::vector<float> a(256 * m), c(128 * m), bias(128);
            for (auto* values : {&a, &c, &bias})
                std::generate(values->begin(), values->end(), random_float);
            matrix.apply(m, a.data(), bias.data(), c.data());
            matrix.apply(m, a.data(), nullptr, c.data());
        }
    }
}
struct Mode {
    int code;
    std::vector<double> times;
};

struct Actor {
    std::shared_ptr<const MikiriModel> model;
    MikiriRunner runner;
    RingHistory ring;
    Workspace ws;
    ForwardResult output;
    std::vector<int16_t> cells;
    std::vector<uint8_t> mask;
    int frames;

    Actor(const char* path, int history, int count)
        : model(MikiriModel::load_file(path)), runner(model), ring(*model), frames(count) {
        const ActorSpec& spec = model->actor();
        cells.resize(8 * spec.keys * spec.slots);
        mask.resize(8 * spec.actions, 1);
        if (history < 0 || history > 512) throw std::runtime_error("history outside 0..512");
        std::printf("Full actor  synthetic history=%d actions=%d\n", history, spec.actions);
        configure(1);
        for (;;) {
            for (auto& cell : cells)
                cell = (randomBits() % 3) ? -1 : static_cast<int16_t>(randomBits() % spec.cell_vocab);
            if (!history) break;
            const int n = std::min(history, 8);
            runner.advance(ring, cells.data(), mask.data(), n, false, ws, output);
            history -= n;
        }
    }

    void pass() {
        runner.probe(ring, cells.data(), mask.data(), frames, false, ws, output);
    }
};

int run(int argc, char** argv) {
    const int frames = argc > 1 ? std::stoi(argv[1]) : 1;
    const int trials = argc > 2 ? std::stoi(argv[2]) : 5;
    const int burst = argc > 4 ? std::stoi(argv[4]) : 1;
    if (frames < 1 || frames > 8 || trials < 1 || trials > 100 || burst < 1 || burst > 100)
        throw std::runtime_error("usage: miai-bench [1..8 frames] [1..100 trials] [e.g. 1,4,5,6,7,8,9] [1..100 passes per trial]");
    const int m = frames * 39;
    std::vector<Mode> modes;
    std::stringstream codes(argc > 3 ? argv[3] : "0,1,2");
    for (std::string item; std::getline(codes, item, ',');)
        modes.push_back({std::stoi(item), {}});
    if (modes.empty()) throw std::runtime_error("no mode requested");
    std::printf("Miai actor GEMM  frames=%d cores=%u trials=%d burst=%d\n", frames,
                std::thread::hardware_concurrency(), trials, burst);
    check();
    std::vector<Matrix> weights;
    std::unique_ptr<Actor> actor;
    if (argc > 5) {
        actor = std::make_unique<Actor>(argv[5], argc > 6 ? std::stoi(argv[6]) : 0, frames);
    } else {
        weights.reserve(72);
        for (int i = 0; i < 6; ++i)
            for (auto s : layer) weights.emplace_back(s);
    }
    std::vector<float> a(m * 512), output(m * 768);
    std::generate(a.begin(), a.end(), random_float);
    auto pass = [&] {
        if (actor) return actor->pass();
        for (const auto& matrix : weights) matrix.apply(m, a.data(), nullptr, output.data());
    };
    // The first projection overwrites the entire destination. Compare every
    // logit and probability with the stock serial implementation in actor mode.
    configure(1);
    pass();
    const auto reference = actor ? actor->output.logits : output;
    const auto probabilities = actor ? actor->output.probabilities : std::vector<float>{};
    auto verify = [&] {
        auto checkFloats = [](const auto& lhs, const auto& rhs) {
            if (lhs.size() != rhs.size()) throw std::runtime_error("output size changed");
            if (std::memcmp(lhs.data(), rhs.data(), lhs.size() * sizeof(float))) {
                for (size_t i = 0; i < lhs.size(); ++i) {
                    if (std::memcmp(&lhs[i], &rhs[i], sizeof(float))) {
                        std::fprintf(stderr, "mismatch at %zu ref=%a actual=%a\n", i, lhs[i], rhs[i]);
                        throw std::runtime_error("output mismatch");
                    }
                }
            }
        };
        checkFloats(reference, actor ? actor->output.logits : output);
        if (actor) checkFloats(probabilities, actor->output.probabilities);
    };
    configure(3);
    pass();
    verify();
    std::puts("all projections, bias, residuals and tails: bitwise OK");
    for (int round = 0; round < trials; ++round) {
        for (size_t i = 0; i < modes.size(); ++i) {
            auto& mode = modes[round & 1 ? modes.size() - i - 1 : i];
            configure(mode.code);
            // Give all modes a warm pass after switching. Report the first
            // auto decision separately so calibration remains visible.
            const auto launch = Clock::now();
            pass();
            const double first = std::chrono::duration<double, std::milli>(Clock::now() - launch).count();
            verify();
            if (!mode.code)
                std::printf("auto-first=%d ms=%.3f threads=%d\n", round + 1, first, active_gemm_threads());
            if (!round || active_gemm_threads() < 0) {
                pass();
                verify();
            }
            const auto start = Clock::now();
            for (int repeat = 0; repeat < burst; ++repeat) pass();
            const double ms = std::chrono::duration<double, std::milli>(Clock::now() - start).count() / burst;
            verify();
            mode.times.push_back(ms);
            std::printf("trial=%d mode=%d ms=%.3f threads=%d\n", round + 1, mode.code, ms, active_gemm_threads());
            std::fflush(stdout);
        }
    }
    for (auto& mode : modes) {
        auto& t = mode.times;
        std::sort(t.begin(), t.end());
        const auto median = (t[t.size() / 2] + t[(t.size() - 1) / 2]) * .5;
        std::printf("mode=%d frames=%d min=%.3f median=%.3f max=%.3f perFrame=%.3f ms\n",
                    mode.code, frames, t.front(), median, t.back(), median / frames);
    }
    return 0;
}
}  // namespace

int main(int argc, char** argv) {
    struct End { ~End() { mikiri::close_gemm(); } } end;
    try { return run(argc, argv); }
    catch (const std::exception& e) {
        std::fprintf(stderr, "GEMM check failed: %s\n", e.what());
        return 1;
    }
}
