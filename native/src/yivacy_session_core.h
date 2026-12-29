#pragma once

#include <cstdint>
#include <deque>
#include <filesystem>
#include <functional>
#include <memory>
#include <mutex>
#include <condition_variable>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>

#include "yivacy_ffi.h"

namespace yivacy {

enum class InterruptCommitOption {
    None = 0,
    Pinyin = 1,
    FirstCandidate = 2,
};

// The engine exposes selected text and unconverted ASCII code as one preedit.
// Keep the original spelling separately, including corrections and separators.
struct SelectedPrefix {
    std::string code;
    size_t textBytes = 0;

    void append(std::string_view preedit, const YivacyCandidateView &candidate);
    std::string interruptText(InterruptCommitOption mode, const YivacySnapshotView &view) const;
};

inline constexpr const char *kRerankerOnnxFile = "yivacyime_lm_v6.int8.onnx";

class SurroundingContext {
public:
    static constexpr size_t maxChars = 64;
    std::string committed(std::string_view text);
    void sync(YivacySession *session, std::string prefix, bool selection = false);

private:
    std::string confirmed_;
    std::deque<std::string> pending_;
};

struct SnapshotDeleter {
    void operator()(YivacySnapshot *ptr) const noexcept { yivacy_snapshot_destroy(ptr); }
};
struct EngineDeleter {
    void operator()(YivacyEngine *ptr) const noexcept { yivacy_engine_destroy(ptr); }
};
struct SessionDeleter {
    void operator()(YivacySession *ptr) const noexcept { yivacy_session_destroy(ptr); }
};
struct LearningStoreDeleter {
    void operator()(YivacyLearningStore *ptr) const noexcept {
        if (ptr) {
            yivacy_learning_store_flush(ptr);
            yivacy_learning_store_destroy(ptr);
        }
    }
};
struct QueryDeleter {
    void operator()(YivacyCandidateQuery *ptr) const noexcept { yivacy_query_destroy(ptr); }
};
struct QueryResultDeleter {
    void operator()(YivacyCandidateQueryResult *ptr) const noexcept {
        yivacy_query_result_destroy(ptr);
    }
};
struct BufferDeleter {
    void operator()(YivacyBuffer *ptr) const noexcept { yivacy_buffer_destroy(ptr); }
};
struct PredictionDeleter {
    void operator()(YivacyPrediction *ptr) const noexcept { yivacy_prediction_destroy(ptr); }
};

using SnapshotPtr = std::unique_ptr<YivacySnapshot, SnapshotDeleter>;
using EnginePtr = std::unique_ptr<YivacyEngine, EngineDeleter>;
using SessionPtr = std::unique_ptr<YivacySession, SessionDeleter>;
using LearningStorePtr = std::unique_ptr<YivacyLearningStore, LearningStoreDeleter>;
using QueryPtr = std::unique_ptr<YivacyCandidateQuery, QueryDeleter>;
using QueryResultPtr = std::unique_ptr<YivacyCandidateQueryResult, QueryResultDeleter>;
using BufferPtr = std::unique_ptr<YivacyBuffer, BufferDeleter>;
using PredictionPtr = std::unique_ptr<YivacyPrediction, PredictionDeleter>;

/// Returns the privacy-safe error message from the most recent FFI call on this thread.
inline std::string_view lastFfiError() noexcept {
    const char *msg = yivacy_last_error_message();
    return msg ? std::string_view(msg) : std::string_view{};
}

struct FuzzyPinyinOptions {
    bool zh_z = false;
    bool ch_c = false;
    bool sh_s = false;
    bool an_ang = false;
    bool en_eng = false;
    bool in_ing = false;
    bool n_l = false;
    bool f_h = false;

    bool operator==(const FuzzyPinyinOptions &) const = default;
};

struct RuntimeParameters {
    uint8_t max_correction_edits = 1;
    bool abbrev_first_letter = true;
    bool abbrev_zh_ch_sh = true;
    FuzzyPinyinOptions fuzzy;

    bool octagram_context_enabled = true;

    bool reranker_enabled = false;
    bool reranker_context_enabled = true;
    uint8_t reranker_min_chars = 4;
    uint8_t reranker_min_code_len = 12;
    uint8_t reranker_max_candidates = 20;

    bool learning_enabled = true;
    uint8_t learning_max_auto_learn_chars = 6;

    bool emoji_enabled = true;
    bool symbol_enabled = true;
    uint32_t opencc_profile = YIVACY_OPENCC_UNCHANGED;

    bool operator==(const RuntimeParameters &) const = default;
};

struct EngineOpenSpec {
    std::string dictionary_path;
    bool allow_missing_dictionary = false;
    std::string octagram_path;
    std::string reranker_dir;
    std::string ort_dylib_path;
    std::string emoji_overrides_path;
    std::string symbol_overrides_path;
    RuntimeParameters params;
    const YivacyLearningStore *learning_store = nullptr;
};

struct EngineOpenResult {
    EnginePtr engine;
    uint32_t error_code = YIVACY_OK;
    uint32_t open_stage = YIVACY_OPEN_STAGE_NONE;
    bool reranker_active = false;
    std::string diagnostic;
};

/// Returns the version string reported by the linked yivacy-ffi static library.
std::string engineVersion();

/// Computes the signed Unicode-scalar cursor delta to move from `cursorUtf8Bytes`
/// to `targetCharIndex` within a UTF-8 `preedit` string (clamping negative or
/// out-of-range targets to `[0, codepoint_count]`).
int32_t computePreeditCursorDelta(std::string_view preedit,
                                  size_t cursorUtf8Bytes,
                                  int targetCharIndex) noexcept;

/// Thread-safe system clock callback compatible with YivacyClockFn.
extern "C" bool yivacySystemClock(void *user_data, YivacyLocalDateTime *out_time);

/// Serializes EngineParameters JSON matching yivacy-rules' deny_unknown_fields schema.
std::string serializeParametersJson(const RuntimeParameters &params);

/// Verifies that all required ONNX reranker files and libonnxruntime.so exist and are readable.
bool validateRerankerAssets(const std::string &rerankerDir,
                            const std::string &ortDylibPath,
                            std::string *reasonOut = nullptr);

/// Opens a learning store at dbPath (creating parent directories if needed).
LearningStorePtr openLearningStore(const std::string &dbPath, uint32_t *errorCodeOut = nullptr);

bool hasReadyPendingUserDb(const std::filesystem::path &userDir);

struct PendingUserDbResult {
    bool applied = false;
    std::error_code error; // If applied, the rename succeeded but its durability sync failed.
};

/// Install user.db.pending by atomic rename. All learning-store handles must already be closed.
/// A nonempty WAL or journal is never unlinked, even if installing the pending file fails.
PendingUserDbResult applyPendingUserDb(const std::filesystem::path &userDir);

/// Opens a YivacyEngine using yivacy_engine_open_options_init and safe reranker pre-flight checks.
EngineOpenResult openYivacyEngine(const EngineOpenSpec &spec);

/// Identifies the session, engine generation, and query sequence a candidate query was
/// prepared for, so a late result can be matched against the state that issued it.
struct QueryTicket {
    uint64_t session_token = 0;
    uint64_t engine_generation = 0;
    uint64_t query_seq = 0;
};

/// Single-thread background worker for cancellable off-thread candidate queries.
class CandidateWorker {
public:
    struct Job {
        QueryTicket ticket;
        QueryPtr query;
    };

    using CompletionCallback =
        std::function<void(QueryTicket ticket, uint32_t status_code, QueryResultPtr result)>;

    explicit CandidateWorker(CompletionCallback onComplete);
    ~CandidateWorker();

    CandidateWorker(const CandidateWorker &) = delete;
    CandidateWorker &operator=(const CandidateWorker &) = delete;

    /// Replaces any pending unstarted query with `job` (destroying the superseded unstarted query).
    void submit(Job job);

    /// Drops any pending unstarted query without touching an in-flight query (already owned by worker).
    void clearPending();

    /// Waits for dropped/cancelled work to release the engine before maintenance.
    /// Completion callbacks may still be dispatched; they don't own an engine.
    void waitUntilIdle();

    /// Stops the worker thread cleanly and destroys any unstarted pending query.
    void shutdown();

private:
    void runLoop();

    CompletionCallback onComplete_;
    std::mutex mutex_;
    std::condition_variable cv_;
    bool stopping_ = false;
    bool runningQuery_ = false;
    Job pending_; // An empty query means there is no pending job.
    std::thread thread_;
};

} // namespace yivacy
