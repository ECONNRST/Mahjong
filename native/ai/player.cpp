#include <jni.h>
#include "mikiri/riichi/mjai_session.hpp"
#include <algorithm>
#include <cmath>
#include <chrono>
#include <iomanip>
#include <mutex>
#include <optional>
#include <sstream>

namespace mikiri::riichi { extern std::string catalog_path; }
namespace mikiri {
bool configure_gemm(int mode);
int active_gemm_threads();
bool review_gemm(bool parallel);
void close_gemm();
void single_event_gemm(bool enabled);
}

namespace {
using namespace mikiri;
using namespace mikiri::riichi;
std::mutex guard;
std::shared_ptr<const MikiriModel> model;

std::string readString(JNIEnv* env, jstring input) {
    if (!input) throw std::invalid_argument("null input");
    const char* bytes = env->GetStringUTFChars(input, nullptr);
    if (!bytes) throw std::bad_alloc();
    struct Release {
        JNIEnv* env;
        jstring input;
        const char* bytes;
        ~Release() { env->ReleaseStringUTFChars(input, bytes); }
    } release{env, input, bytes};
    return bytes;
}

void checkView(const JsonValue& event, int seat) {
    const auto& type = event.at("type").as_string();
    if (type == "start_kyoku") {
        const auto& hands = event.at("tehais").as_array();
        if (hands.size() != 4) throw std::invalid_argument("expected four seats");
        for (int s = 0; s < 4; ++s) {
            const auto& tiles = hands[s].as_array();
            if (tiles.size() != 13) throw std::invalid_argument("expected 13 tiles");
            for (const auto& tile : tiles) {
                if ((tile.as_string() == "?") == (s == seat))
                    throw std::invalid_argument("incorrect starting hand visibility");
            }
        }
    } else if (type == "tsumo") {
        if ((event.at("pai").as_string() == "?") == (event.at("actor").as_i32() == seat))
            throw std::invalid_argument("incorrect draw visibility");
    }
}

std::string reply(const SessionStepResult& step, bool afterReach) {
    std::string move = step.acted ? step.reply_mjai_json : R"({"type":"none"})";
    std::ostringstream candidates;
    candidates << std::setprecision(9);
    bool first = true;
    for (const auto& item : step.top_k) {
        std::string action = item.mjai_json;
        if (afterReach) {
            // Keep the original joint policy probabilities. A human may have
            // declared even when the highest-ranked move was a plain discard.
            auto pos = action.find("\"reach_dahai\"");
            if (pos == std::string::npos) continue;
            action.replace(pos, sizeof("\"reach_dahai\"") - 1, "\"dahai\"");
            if (first) move = action;
        }
        if (action.empty() || action.back() != '}' || !std::isfinite(item.probability))
            throw std::runtime_error("invalid policy candidate");
        if (!first) candidates << ',';
        first = false;
        action.pop_back();
        candidates << action << ",\"probability\":" << item.probability << '}';
    }
    if (afterReach && first) throw std::runtime_error("no riichi discard");
    if (move.empty() || move.back() != '}') throw std::runtime_error("invalid policy reply");
    move.pop_back();
    return move + ",\"candidates\":[" + candidates.str() + "]}";
}

// Time only required, full two-frame chunks of one cold review. The first
// chunk includes workspace allocation; exclude it. A=serial, B=parallel.
// Both balanced comparisons must beat the margin, otherwise stop exploring.
class ReviewTrial {
    using Clock = std::chrono::steady_clock;
    Clock::duration serial{}, parallel{};
    int index = -1;
    bool enabled;

public:
    explicit ReviewTrial(bool eligible) : enabled(eligible && review_gemm(false)) {}
    ~ReviewTrial() { if (enabled) review_gemm(false); }

    SessionStepResult feed(MjaiSession& session, const std::string& chunk, int count) {
        if (!enabled) return session.feed_json(chunk);
        if (count != 2 || index < 0) {
            review_gemm(false);
            if (count == 2) index = 0;
            return session.feed_json(chunk);
        }
        const bool useHelper = index == 8 || "ABBABAAB"[index] == 'B';
        const auto start = Clock::now();
        if (!review_gemm(useHelper)) enabled = false;
        auto result = session.feed_json(chunk);
        if (enabled && index < 8) {
            (useHelper ? parallel : serial) += Clock::now() - start;
            if (++index % 4 == 0) {
                if (parallel * 5 >= serial * 4) {
                    review_gemm(false);
                    enabled = false;
                }
                serial = parallel = Clock::duration::zero();
            }
        }
        return result;
    }
};

struct View {
    std::unique_ptr<MjaiSession> session;
    std::vector<std::string> prefix;
    SessionStepResult step;
    std::string result;
    int batch = 0;
    bool south = false;

    std::optional<std::string> decide(int seat, const std::string& history, int batchSize,
                                      JNIEnv* env, jobject active, bool* more = nullptr) {
        jmethodID poll = nullptr;
        if (active) {
            jclass supplier = env->GetObjectClass(active);
            if (!supplier) return std::nullopt;
            poll = env->GetMethodID(supplier, "getAsBoolean", "()Z");
            env->DeleteLocalRef(supplier);
            if (!poll) return std::nullopt;
        }
        std::istringstream stream(history);
        std::vector<std::string> events;
        // The format survives start_kyoku's reset of the temporal state.
        // The same deal can have a different policy in an east-only match.
        bool requestedSouth = false;
        for (std::string line; std::getline(stream, line);) {
            if (line.find_first_not_of(" \t\r") == std::string::npos) continue;
            if (line.find("start_") != std::string::npos) {
                const auto event = parse_json(line);
                const auto& type = event.at("type").as_string();
                if (type == "start_game")
                    requestedSouth = event.has("south") && event.at("south").as_bool();
                if (type == "start_kyoku") events.clear();
            }
            events.push_back(std::move(line));
        }
        if (events.empty() || parse_json(events.front()).at("type").as_string() != "start_kyoku")
            throw std::invalid_argument("missing start_kyoku");
        const bool sameConfig = batch == batchSize && south == requestedSouth;
        if (sameConfig && prefix == events) return result;
        if (!session || !sameConfig || prefix.size() > events.size() ||
            !std::equal(prefix.begin(), prefix.end(), events.begin())) {
            *this = View{};
            batch = batchSize;
            south = requestedSouth;
            SessionConfig config("B");
            config.seat = seat;
            config.east_only = !south;
            config.top_k = model->actor().actions;
            session = std::make_unique<MjaiSession>(model, config);
        }
        // An idle slice advances the *same* per-seat state as an ordinary
        // decision. Release the player lock after at most two known events,
        // with a complete prefix so a real move can take over immediately.
        if (more && events.size() > prefix.size() + 2) {
            events.resize(prefix.size() + 2);
            *more = true;
        }
        // feed_json returns the last frame's policy evaluated against the
        // final table. Only batch consecutive frame-producing events. In
        // particular the viewer's reach needs the *preceding* joint policy.
        ReviewTrial trial(active && batchSize == 2 && prefix.empty() && events.size() >= 32);
        std::string chunk;
        int count = 0;
        for (size_t i = prefix.size(); i < events.size(); ++i) {
            const auto event = parse_json(events[i]);
            checkView(event, seat);
            const auto& type = event.at("type").as_string();
            const bool frame = type == "tsumo" || type == "dahai" || type == "chi" ||
                               type == "pon" || type == "ankan" || type == "kakan";
            if (frame && batchSize > 1) {
                chunk += count++ ? ',' : '[';
                chunk += events[i];
                if (count < batchSize && i + 1 < events.size()) continue;
            }
            if (poll && (!env->CallBooleanMethod(active, poll) || env->ExceptionCheck())) {
                // A cancelled live turn or review can have uncommitted
                // frames. Never reuse them as an earlier prefix.
                *this = View{};
                return std::nullopt;
            }
            if (count) {
                chunk += ']';
                step = trial.feed(*session, chunk, count);
                count = 0;
                chunk.clear();
                if (frame) {
                    if (i + 1 == events.size()) result = reply(step, false);
                    continue;
                }
            }
            const bool reach = type == "reach" && event.at("actor").as_i32() == seat;
            auto next = session->feed_json(events[i]);
            if (i + 1 == events.size()) result = reach ? reply(step, true) : reply(next, false);
            step = std::move(next);
        }
        prefix = std::move(events);
        return result;
    }
};
std::array<View, 4> views;
View review; // Seeking must not invalidate seat zero's live autoplay prefix.
View statistics; // Lazily allocated, independent of live play and review.

void clearViews() {
    views = {};
    review = {};
    statistics = {};
}

// For statistics an empty response asks Kotlin to yield before the next
// two-event slice. Poll cancellation on either side of that whole slice so
// the saved prefix and its session always describe the same table.
jstring decision(JNIEnv* env, View& view, jint seat, jstring history, jint batchSize,
                 jobject active, bool sliced = false) {
    try {
        if (!model) throw std::runtime_error("player not initialized");
        mikiri::single_event_gemm(batchSize == 1);
        bool more = false;
        const auto result = view.decide(seat, readString(env, history), batchSize, env, active,
                                        sliced ? &more : nullptr);
        return result ? env->NewStringUTF(more ? "" : result->c_str()) : nullptr;
    } catch (const std::exception& e) {
        // A failed feed can partially advance the session. Replay on retry.
        view = View{};
        if (env->ExceptionCheck()) return nullptr;
        std::string error = e.what();
        for (char& c : error) if (c < 32 || c == '"' || c == '\\') c = ' ';
        return env->NewStringUTF(("{\"error\":\"" + error + "\"}").c_str());
    }
}
} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_dev_riichi_table_Player_init(JNIEnv* env, jobject, jstring directory, jboolean accelerated) {
    std::lock_guard<std::mutex> lock(guard);
    clearViews();
    mikiri::close_gemm();
    model.reset();
    try {
        auto root = readString(env, directory);
        mikiri::riichi::catalog_path = root + "/mikiri.json";
        mikiri::riichi::load_bots();
        auto loaded = mikiri::MikiriModel::load_file(root + "/riichi-4p-2613.safetensors");
        std::ostringstream sha;
        for (auto byte : loaded->identity()) sha << std::hex << std::setw(2) << std::setfill('0') << int(byte);
        if (sha.str() != "18fcb4e40aab77cb4d652614c27719f87ad446c97b5a6a218fa3cb1c30ef6a69")
            throw std::runtime_error("Miai weight checksum mismatch");
        mikiri::configure_gemm(accelerated ? 0 : 1);
        model = std::move(loaded);
        return env->NewStringUTF("");
    } catch (const std::exception& e) {
        return env->ExceptionCheck() ? nullptr : env->NewStringUTF(e.what());
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_riichi_table_Player_decide(JNIEnv* env, jobject, jint seat, jstring history,
                                   jint batchSize, jobject active, jboolean reviewing) {
    std::lock_guard<std::mutex> lock(guard);
    if (seat < 0 || seat >= 4 || (reviewing && seat != 0) || batchSize < 1 || batchSize > 8)
        return env->NewStringUTF(R"({"error":"invalid inference arguments"})");
    auto& view = reviewing ? review : views[seat];
    return decision(env, view, seat, history, batchSize, active);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_riichi_table_Player_statistics(JNIEnv* env, jobject, jstring history) {
    std::lock_guard<std::mutex> lock(guard);
    return decision(env, statistics, 0, history, 2, nullptr, true);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_riichi_table_Player_clearStatistics(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(guard);
    statistics = {};
}

// No action, hand or policy crosses this boundary. Only an opponent's own
// masked history can be used, and each slice is safe to abandon on return.
extern "C" JNIEXPORT jint JNICALL
Java_dev_riichi_table_Player_prime(JNIEnv* env, jobject, jint seat, jstring history) {
    std::lock_guard<std::mutex> lock(guard);
    if (!model || seat < 1 || seat > 3) return -1;
    auto& view = views[seat];
    try {
        bool more = false;
        mikiri::single_event_gemm(false);
        view.decide(seat, readString(env, history), 4, env, nullptr, &more);
        return more ? 1 : 0;
    } catch (const std::exception&) {
        // Optional work can fail without preventing a normal cold decision.
        view = View{};
        return -1;
    }
}

// A mode change invalidates all views, including a partially primed seat.
extern "C" JNIEXPORT jboolean JNICALL
Java_dev_riichi_table_Player_configureGemm(JNIEnv*, jobject, jint mode) {
    std::lock_guard<std::mutex> lock(guard);
    if (!model) return JNI_FALSE;
    clearViews();
    return mikiri::configure_gemm(mode) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_riichi_table_Player_activeThreads(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(guard);
    return model ? mikiri::active_gemm_threads() : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_riichi_table_Player_close(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(guard);
    clearViews();
    mikiri::close_gemm();
    model.reset();
}
