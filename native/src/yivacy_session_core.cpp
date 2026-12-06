#include "yivacy_session_core.h"

#include <algorithm>
#include <ctime>
#include <fstream>
#include <sstream>
#include <utility>

namespace yivacy {

namespace {

bool isReadableRegularFile(const std::filesystem::path &path) {
    std::error_code ec;
    if (!std::filesystem::exists(path, ec) || !std::filesystem::is_regular_file(path, ec)) {
        return false;
    }
    std::ifstream ifs(path, std::ios::binary);
    return ifs.good();
}

int computeUtcOffsetMinutes(const std::tm &localTm, std::time_t now) {
#if defined(_WIN32)
    std::tm utcTm{};
    if (gmtime_s(&utcTm, &now) != 0) {
        return 0;
    }
    std::tm localCopy = localTm;
    std::tm utcCopy = utcTm;
    // mktime interprets struct tm as local time; set isdst=0 for utcCopy to get exact difference.
    localCopy.tm_isdst = -1;
    utcCopy.tm_isdst = 0;
    const std::time_t localAsLocal = std::mktime(&localCopy);
    const std::time_t utcAsLocal = std::mktime(&utcCopy);
    if (localAsLocal == static_cast<std::time_t>(-1) ||
        utcAsLocal == static_cast<std::time_t>(-1)) {
        return 0;
    }
    return static_cast<int>(std::difftime(localAsLocal, utcAsLocal) / 60.0);
#else
    (void)now;
    return static_cast<int>(localTm.tm_gmtoff / 60);
#endif
}

} // namespace

bool verifyFfiAbi(std::string *engineVersionOut) {
    const uint32_t abi = yivacy_ffi_abi_version();
    if (abi != YIVACY_FFI_ABI_VERSION) {
        return false;
    }
    if (engineVersionOut) {
        const char *ver = yivacy_ffi_engine_version();
        *engineVersionOut = ver ? ver : "";
    }
    return true;
}

extern "C" bool yivacySystemClock(void * /*user_data*/, YivacyLocalDateTime *out_time) {
    if (!out_time) {
        return false;
    }
    const std::time_t now = std::time(nullptr);
    if (now == static_cast<std::time_t>(-1)) {
        return false;
    }
    std::tm localTm{};
#if defined(_WIN32)
    if (localtime_s(&localTm, &now) != 0) {
        return false;
    }
#else
    if (!localtime_r(&now, &localTm)) {
        return false;
    }
#endif
    // Rust LocalDateTime expects weekday 0=Sunday..6=Saturday (matches tm_wday) and 1-based month.
    out_time->year = static_cast<int32_t>(localTm.tm_year + 1900);
    out_time->month = static_cast<uint8_t>(localTm.tm_mon + 1);
    out_time->day = static_cast<uint8_t>(localTm.tm_mday);
    out_time->weekday = static_cast<uint8_t>(localTm.tm_wday);
    out_time->hour = static_cast<uint8_t>(localTm.tm_hour);
    out_time->minute = static_cast<uint8_t>(localTm.tm_min);
    out_time->second = static_cast<uint8_t>(std::min(localTm.tm_sec, 59));
    out_time->utc_offset_minutes = static_cast<int16_t>(computeUtcOffsetMinutes(localTm, now));
    out_time->unix_seconds = static_cast<int64_t>(now);
    return true;
}

std::string serializeParametersJson(const RuntimeParameters &params) {
    const uint8_t maxEdits = std::min<uint8_t>(params.max_correction_edits, 2);
    const uint8_t minChars = std::clamp<uint8_t>(params.reranker_min_chars, 2, 32);
    const uint8_t minCodeLen = std::min<uint8_t>(params.reranker_min_code_len, 64);
    const uint8_t maxCandidates = std::clamp<uint8_t>(params.reranker_max_candidates, 2, 50);

    std::ostringstream oss;
    oss << "{";
    oss << "\"pinyin\":{";
    oss << "\"max_correction_edits\":" << static_cast<unsigned>(maxEdits) << ",";
    oss << "\"abbreviations\":[";
    bool firstAbbrev = true;
    if (params.abbrev_first_letter) {
        oss << "{\"kind\":\"first_letter\"}";
        firstAbbrev = false;
    }
    if (params.abbrev_zh_ch_sh) {
        if (!firstAbbrev) {
            oss << ",";
        }
        oss << "{\"kind\":\"initial_prefixes\",\"prefixes\":[\"zh\",\"ch\",\"sh\"]}";
    }
    oss << "],";
    oss << "\"fuzzy\":{";
    oss << "\"zh_z\":" << (params.fuzzy.zh_z ? "true" : "false") << ",";
    oss << "\"ch_c\":" << (params.fuzzy.ch_c ? "true" : "false") << ",";
    oss << "\"sh_s\":" << (params.fuzzy.sh_s ? "true" : "false") << ",";
    oss << "\"an_ang\":" << (params.fuzzy.an_ang ? "true" : "false") << ",";
    oss << "\"en_eng\":" << (params.fuzzy.en_eng ? "true" : "false") << ",";
    oss << "\"in_ing\":" << (params.fuzzy.in_ing ? "true" : "false") << ",";
    oss << "\"n_l\":" << (params.fuzzy.n_l ? "true" : "false") << ",";
    oss << "\"f_h\":" << (params.fuzzy.f_h ? "true" : "false");
    oss << "}";
    oss << "},";

    oss << "\"octagram\":{\"context_enabled\":"
        << (params.octagram_context_enabled ? "true" : "false") << "},";

    oss << "\"reranker\":{";
    oss << "\"enabled\":" << (params.reranker_enabled ? "true" : "false") << ",";
    oss << "\"context_enabled\":" << (params.reranker_context_enabled ? "true" : "false") << ",";
    oss << "\"min_chars\":" << static_cast<unsigned>(minChars) << ",";
    oss << "\"min_code_len\":" << static_cast<unsigned>(minCodeLen) << ",";
    oss << "\"max_candidates\":" << static_cast<unsigned>(maxCandidates);
    oss << "},";

    oss << "\"learning\":{\"enabled\":" << (params.learning_enabled ? "true" : "false") << "}";
    oss << "}";
    return oss.str();
}

bool validateRerankerAssets(const std::string &rerankerDir,
                            const std::string &ortDylibPath,
                            std::string *reasonOut) {
    if (rerankerDir.empty()) {
        if (reasonOut) {
            *reasonOut = "reranker directory is empty";
        }
        return false;
    }
    if (ortDylibPath.empty()) {
        if (reasonOut) {
            *reasonOut = "onnxruntime library path is empty";
        }
        return false;
    }
    const std::filesystem::path dir(rerankerDir);
    const std::filesystem::path required[] = {
        dir / "yivacyime_lm_v2.int8.onnx",
        dir / "tokenizer.json",
        dir / "reranker.json",
        std::filesystem::path(ortDylibPath),
    };
    for (const auto &p : required) {
        if (!isReadableRegularFile(p)) {
            if (reasonOut) {
                *reasonOut = "missing or unreadable reranker asset: " + p.string();
            }
            return false;
        }
    }
    return true;
}

LearningStorePtr openLearningStore(const std::string &dbPath, uint32_t *errorCodeOut) {
    if (dbPath.empty()) {
        if (errorCodeOut) {
            *errorCodeOut = YIVACY_ERR_INVALID_INPUT;
        }
        return nullptr;
    }
    std::error_code ec;
    const auto parent = std::filesystem::path(dbPath).parent_path();
    if (!parent.empty()) {
        std::filesystem::create_directories(parent, ec);
    }
    YivacyLearningStore *raw = nullptr;
    const uint32_t rc = yivacy_learning_store_open(dbPath.c_str(), &raw);
    if (errorCodeOut) {
        *errorCodeOut = rc;
    }
    if (rc != YIVACY_OK || !raw) {
        return nullptr;
    }
    return LearningStorePtr(raw);
}

EngineOpenResult openYivacyEngine(const EngineOpenSpec &spec) {
    EngineOpenResult res;
    if (!verifyFfiAbi()) {
        res.error_code = YIVACY_ERR_INTERNAL;
        res.diagnostic = "yivacy_ffi ABI version mismatch";
        return res;
    }

    RuntimeParameters effectiveParams = spec.params;
    std::string rerankerReason;
    bool useReranker = false;
    if (effectiveParams.reranker_enabled) {
        if (validateRerankerAssets(spec.reranker_dir, spec.ort_dylib_path, &rerankerReason)) {
            useReranker = true;
        } else {
            effectiveParams.reranker_enabled = false;
            res.diagnostic = rerankerReason;
        }
    }

    const std::string paramsJson = serializeParametersJson(effectiveParams);

    YivacyEngineOpenOptions opts{};
    yivacy_engine_open_options_init(&opts);
    opts.dictionary_path = spec.dictionary_path.empty() ? nullptr : spec.dictionary_path.c_str();
    opts.allow_missing_dictionary = spec.allow_missing_dictionary;
    opts.octagram_path = spec.octagram_path.empty() ? nullptr : spec.octagram_path.c_str();
    if (useReranker) {
        opts.reranker_dir = spec.reranker_dir.c_str();
        opts.ort_dylib_path = spec.ort_dylib_path.c_str();
    } else {
        opts.reranker_dir = nullptr;
        opts.ort_dylib_path = nullptr;
    }
    opts.parameters_json = paramsJson.c_str();
    opts.extension_config.emoji_enabled = effectiveParams.emoji_enabled;
    opts.extension_config.symbol_enabled = effectiveParams.symbol_enabled;
    opts.extension_config.opencc_profile = effectiveParams.opencc_profile;
    opts.emoji_overrides_path =
        spec.emoji_overrides_path.empty() ? nullptr : spec.emoji_overrides_path.c_str();
    opts.symbol_overrides_path =
        spec.symbol_overrides_path.empty() ? nullptr : spec.symbol_overrides_path.c_str();
    opts.clock_fn = &yivacySystemClock;
    opts.clock_user_data = nullptr;
    opts.learning_store = spec.learning_store;

    YivacyEngine *rawEngine = nullptr;
    uint32_t stage = YIVACY_OPEN_STAGE_NONE;
    const uint32_t rc = yivacy_engine_open(&opts, &rawEngine, &stage);
    res.error_code = rc;
    res.open_stage = stage;
    if (rc == YIVACY_OK && rawEngine) {
        res.engine.reset(rawEngine);
        res.reranker_active = useReranker;
    } else if (res.diagnostic.empty()) {
        std::ostringstream msg;
        msg << "yivacy_engine_open failed: code=" << rc << " stage=" << stage;
        res.diagnostic = msg.str();
    }
    return res;
}

CandidateWorker::CandidateWorker(CompletionCallback onComplete)
    : onComplete_(std::move(onComplete)),
      thread_(&CandidateWorker::runLoop, this) {}

CandidateWorker::~CandidateWorker() {
    shutdown();
}

void CandidateWorker::submit(Job job) {
    if (!job.query) {
        return;
    }
    YivacyCandidateQuery *superseded = nullptr;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (stopping_) {
            superseded = job.query;
        } else {
            if (pending_.has_value()) {
                superseded = pending_->query;
            }
            pending_ = job;
        }
    }
    if (superseded) {
        yivacy_query_destroy(superseded);
    }
    cv_.notify_one();
}

void CandidateWorker::clearPending() {
    YivacyCandidateQuery *superseded = nullptr;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (pending_.has_value()) {
            superseded = pending_->query;
            pending_.reset();
        }
    }
    if (superseded) {
        yivacy_query_destroy(superseded);
    }
}

void CandidateWorker::shutdown() {
    YivacyCandidateQuery *superseded = nullptr;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (stopping_) {
            return;
        }
        stopping_ = true;
        if (pending_.has_value()) {
            superseded = pending_->query;
            pending_.reset();
        }
    }
    if (superseded) {
        yivacy_query_destroy(superseded);
    }
    cv_.notify_all();
    if (thread_.joinable()) {
        thread_.join();
    }
}

void CandidateWorker::runLoop() {
    for (;;) {
        Job job;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            cv_.wait(lock, [this]() { return stopping_ || pending_.has_value(); });
            if (stopping_) {
                if (pending_.has_value()) {
                    yivacy_query_destroy(pending_->query);
                    pending_.reset();
                }
                return;
            }
            job = *pending_;
            pending_.reset();
        }

        YivacyCandidateQueryResult *rawResult = nullptr;
        // yivacy_query_run ALWAYS consumes job.query.
        const uint32_t rc = yivacy_query_run(job.query, &rawResult);
        QueryResultPtr result(rawResult);
        if (onComplete_) {
            onComplete_(job.session_token, job.engine_generation, job.query_seq, rc,
                        std::move(result));
        }
    }
}

} // namespace yivacy
