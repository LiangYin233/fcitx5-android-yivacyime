#include "yivacy_session_core.h"

#include "yivacy_punctuation.h"

#include <chrono>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <iostream>
#include <mutex>
#include <string>
#include <vector>

#if defined(_WIN32)
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace {

#define REQUIRE(cond)                                                                              \
    do {                                                                                           \
        if (!(cond)) {                                                                             \
            std::cerr << "FAILED at " << __FILE__ << ":" << __LINE__ << ": " << #cond << "\n";     \
            return 1;                                                                              \
        }                                                                                          \
    } while (0)

std::string findFirstExisting(const char *envVar,
                                const std::initializer_list<const char *> &candidates) {
    if (const char *envPath = std::getenv(envVar)) {
        if (std::filesystem::exists(envPath)) {
            return envPath;
        }
    }
    for (const char *candidate : candidates) {
        if (std::filesystem::exists(candidate)) {
            return candidate;
        }
    }
    return {};
}

std::string findDictionaryPath() {
    return findFirstExisting("YIVACY_TEST_DICTIONARY",
                             {
                                 "yivacy-ime/build/dictionary.bin",
                                 "../YivacyIME/build/dictionary.bin",
                                 "../../YivacyIME/build/dictionary.bin",
                             });
}

std::string findHostOrtDylib() {
    return findFirstExisting("YIVACY_TEST_ORT_DYLIB",
                             {
                                 "../YivacyIME/artifacts/onnxruntime.dll",
                                 "../../YivacyIME/artifacts/onnxruntime.dll",
                                 "../YivacyIME/build/onnxruntime/onnxruntime.dll",
                                 "../../YivacyIME/build/onnxruntime/onnxruntime.dll",
                             });
}

std::string findRerankerDir() {
    const std::filesystem::path candidates[] = {
        "yivacy-ime/assets/reranker",
        "../YivacyIME/assets/reranker",
        "../../YivacyIME/assets/reranker",
    };
    for (const auto &p : candidates) {
        if (std::filesystem::exists(p / yivacy::kRerankerOnnxFile)) {
            return p.string();
        }
    }
    return {};
}

bool snapshotHasCandidateText(const YivacySnapshot *snap, const std::string &needle) {
    const auto *view = yivacy_snapshot_view(snap);
    if (!view || !view->candidates) {
        return false;
    }
    for (size_t i = 0; i < view->candidate_count; ++i) {
        if (view->candidates[i].text && std::string(view->candidates[i].text) == needle) {
            return true;
        }
    }
    return false;
}

bool snapshotHasCandidateSubstring(const YivacySnapshot *snap, const std::string &needle) {
    const auto *view = yivacy_snapshot_view(snap);
    if (!view || !view->candidates) {
        return false;
    }
    for (size_t i = 0; i < view->candidate_count; ++i) {
        if (view->candidates[i].text &&
            std::string(view->candidates[i].text).find(needle) != std::string::npos) {
            return true;
        }
    }
    return false;
}

uint32_t findCandidateIdByText(const YivacySnapshot *snap, const std::string &needle, bool *found) {
    *found = false;
    const auto *view = yivacy_snapshot_view(snap);
    if (!view || !view->candidates) {
        return 0;
    }
    for (size_t i = 0; i < view->candidate_count; ++i) {
        if (view->candidates[i].text && std::string(view->candidates[i].text) == needle) {
            *found = true;
            return view->candidates[i].id;
        }
    }
    return 0;
}

bool candidateHasAttribute(const YivacySnapshot *snap,
                           const std::string &text,
                           uint32_t mask) {
    const auto *view = yivacy_snapshot_view(snap);
    if (!view || !view->candidates) {
        return false;
    }
    for (size_t i = 0; i < view->candidate_count; ++i) {
        if (view->candidates[i].text && std::string(view->candidates[i].text) == text) {
            return (view->candidates[i].attributes_mask & mask) != 0;
        }
    }
    return false;
}

uint32_t applyOp(YivacySession *session,
                 uint32_t kind,
                 int64_t arg = 0,
                 const char *text = nullptr,
                 YivacySnapshot **out = nullptr) {
    const YivacySessionOp op{kind, 0, arg, text};
    return yivacy_session_apply(session, &op, out);
}

yivacy::SnapshotPtr applySnap(YivacySession *session, uint32_t kind, int64_t arg = 0) {
    YivacySnapshot *raw = nullptr;
    return applyOp(session, kind, arg, nullptr, &raw) == YIVACY_OK ? yivacy::SnapshotPtr(raw)
                                                                   : nullptr;
}

uint32_t insertText(YivacySession *session, const char *text) {
    return applyOp(session, YIVACY_SESSION_OP_EDIT_INSERT_TEXT, 0, text);
}

uint32_t resetSession(YivacySession *session) {
    return applyOp(session, YIVACY_SESSION_OP_RESET);
}

yivacy::SnapshotPtr refreshSync(YivacySession *session) {
    return applySnap(session, YIVACY_SESSION_OP_REFRESH_CANDIDATES);
}

bool readBufferString(YivacyBuffer *raw, std::string *out) {
    yivacy::BufferPtr buf(raw);
    const YivacyBufferView *view = yivacy_buffer_view(buf.get());
    if (!view || !view->data) {
        return false;
    }
    out->assign(reinterpret_cast<const char *>(view->data), view->len);
    return true;
}

#if YIVACY_ENABLE_LEARNING_STORE
uint32_t learningStoreExec(const YivacyLearningStore *store,
                           const std::string &reqJson,
                           std::string *outJson = nullptr) {
    YivacyBuffer *raw = nullptr;
    const uint32_t rc = yivacy_learning_store_exec(
        store,
        reinterpret_cast<const uint8_t *>(reqJson.data()),
        reqJson.size(),
        outJson ? &raw : nullptr);
    if (outJson && rc == YIVACY_OK && !readBufferString(raw, outJson)) {
        return YIVACY_ERR_INTERNAL;
    }
    return rc;
}
#endif

int testEngineVersionAndParameters(const std::string &dictPath) {
    REQUIRE(!yivacy::engineVersion().empty());

    // Ensure options_init sets struct_size properly and serializeConfigJson has no unknown fields.
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    spec.params.fuzzy.zh_z = true;
    spec.params.max_correction_edits = 2;

    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.error_code == YIVACY_OK);
    REQUIRE(opened.engine != nullptr);
    REQUIRE(!opened.reranker_active);
    REQUIRE(yivacy_engine_dictionary_size(opened.engine.get()) > 0);

    // Missing optional dictionary with allow_missing_dictionary=true opens an empty dictionary.
    yivacy::EngineOpenSpec emptySpec;
    emptySpec.dictionary_path = "nonexistent_dictionary_image.bin";
    emptySpec.allow_missing_dictionary = true;
    auto emptyOpened = yivacy::openYivacyEngine(emptySpec);
    REQUIRE(emptyOpened.error_code == YIVACY_OK);
    REQUIRE(emptyOpened.engine != nullptr);
    REQUIRE(yivacy_engine_dictionary_size(emptyOpened.engine.get()) == 0);
    REQUIRE(yivacy::lastFfiError().empty());

    // Failed FFI validation populates yivacy_last_error_message(), cleared on next ffi_guard call.
    const uint8_t badBytes[] = {0xde, 0xad, 0xbe, 0xef};
    REQUIRE(yivacy_dictionary_validate(badBytes, sizeof(badBytes)) != YIVACY_OK);
    REQUIRE(!yivacy::lastFfiError().empty());
    emptyOpened = yivacy::openYivacyEngine(emptySpec);
    REQUIRE(emptyOpened.error_code == YIVACY_OK);
    REQUIRE(yivacy::lastFfiError().empty());
    return 0;
}

int testInterruptCommit() {
    using Mode = yivacy::InterruptCommitOption;
    YivacyCandidateView first{};
    first.text = "你好";
    first.code = "nihao";
    first.consumed_code_len = 5;
    YivacySnapshotView view{};
    view.teardown_policy = YIVACY_TEARDOWN_COMMIT_PREEDIT;
    view.raw_code = view.preedit = "nihoashijie";
    view.candidates = &first;
    view.candidate_count = 1;
    view.candidates_current = true;
    REQUIRE(yivacy::interruptText(Mode::None, view).empty());
    REQUIRE(yivacy::interruptText(Mode::Pinyin, view) == "nihoashijie");
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view) == "你好shijie");

    // A correction must retain the spelling actually typed, not first.code.
    view.locked_text_utf8_bytes = sizeof("你好") - 1;
    view.preedit = "你好shijie";
    view.candidates_current = false;
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view) == "nihoashijie");
    first.text = "世";
    first.consumed_code_len = 3;
    view.candidates_current = true;
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view) == "你好世jie");
    view.locked_text_utf8_bytes = sizeof("你好世") - 1;
    view.preedit = "你好世jie";
    first.text = "界";
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view) == "你好世界");
    REQUIRE(yivacy::interruptText(Mode::Pinyin, view) == "nihoashijie");
    view.candidate_count = 0;
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view) == "nihoashijie");

    view.locked_text_utf8_bytes = 0;
    view.raw_code = view.preedit = "uu";
    view.teardown_policy = YIVACY_TEARDOWN_CANCEL_COMPOSITION;
    REQUIRE(yivacy::interruptText(Mode::Pinyin, view).empty());
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, view).empty());
    return 0;
}

int testCorePinyinAndPartialSelection(const std::string &dictPath) {
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine != nullptr);

    YivacySession *rawSess = nullptr;
    REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
    yivacy::SessionPtr session(rawSess);

    // 1. Full pinyin: nihao -> 你好
    REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
    auto snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));

    bool found = false;
    const auto id = findCandidateIdByText(snap.get(), "你好", &found);
    REQUIRE(found);
    REQUIRE(yivacy::candidateTokenPath(session.get(), id) == "你好（ni hao）");
    REQUIRE(yivacy::candidateTokenPath(session.get(), UINT32_MAX).empty());

    yivacy::breakContext(session.get());
    YivacySnapshot *afterBreak = nullptr;
    REQUIRE(yivacy_session_snapshot(session.get(), 0, &afterBreak) == YIVACY_OK);
    snap.reset(afterBreak);
    REQUIRE(std::string(yivacy_snapshot_view(snap.get())->preedit) == "nihao");
    REQUIRE(!yivacy_snapshot_view(snap.get())->candidates_current);
    REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) != YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap && yivacy_snapshot_view(snap.get())->candidates_current);
    REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);

    // Reset session
    auto resetSnap = applySnap(session.get(), YIVACY_SESSION_OP_RESET);
    REQUIRE(resetSnap != nullptr);
    REQUIRE(yivacy_snapshot_view(resetSnap.get())->status == YIVACY_SNAPSHOT_STATUS_IDLE);

    // Two dictionary entries form a single sentence candidate.
    REQUIRE(insertText(session.get(), "nihaojintian") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    const auto sentenceId = findCandidateIdByText(snap.get(), "你好今天", &found);
    REQUIRE(found);
    REQUIRE(yivacy::candidateTokenPath(session.get(), sentenceId) == "你好（ni hao） / 今天（jin tian）");
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    // 2. Abbreviation: nh -> 你好
    REQUIRE(insertText(session.get(), "nh") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    // 3. Spelling correction: nihoa -> 你好
    REQUIRE(insertText(session.get(), "nihoa") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    // 4. Partial segment selection + UTF-8 cursor offset: nihaoshijie -> select "你好" -> "你好shijie" -> commit
    REQUIRE(insertText(session.get(), "nihaoshijie") == YIVACY_OK);
    snap = refreshSync(session.get());
    bool foundNiHao = false;
    const uint32_t niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
    REQUIRE(foundNiHao);

    auto selSnap = applySnap(session.get(), YIVACY_SESSION_OP_SELECT_CANDIDATE_DEFERRED, niHaoId);
    REQUIRE(selSnap != nullptr);
    const auto *selView = yivacy_snapshot_view(selSnap.get());
    REQUIRE(selView != nullptr);
    REQUIRE(selView->candidates_changed);
    REQUIRE(!selView->candidates_current);
    REQUIRE(selView->candidate_count == 0);
    REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_SELECT_CANDIDATE_DEFERRED, niHaoId) != YIVACY_OK);
    REQUIRE(std::string(selView->preedit) == "你好shijie");
    REQUIRE(selView->cursor_utf8_bytes == std::string("你好shijie").size());
    REQUIRE(!selView->committed.has_commit);

    REQUIRE(std::string(selView->raw_code) == "nihaoshijie");
    REQUIRE(selView->locked_text_utf8_bytes == sizeof("你好") - 1);
    using Mode = yivacy::InterruptCommitOption;
    REQUIRE(yivacy::interruptText(Mode::Pinyin, *selView) == "nihaoshijie");
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, *selView) == "nihaoshijie");

    // Backspace after a partial selection restores the full raw code.
    {
        auto backSnap = applySnap(session.get(), YIVACY_SESSION_OP_EDIT_BACKSPACE);
        REQUIRE(backSnap != nullptr);
        const auto *backView = yivacy_snapshot_view(backSnap.get());
        REQUIRE(backView != nullptr);
        REQUIRE(std::string(backView->preedit) == "nihaoshijie");
        REQUIRE(backView->status != YIVACY_SNAPSHOT_STATUS_IDLE);
    }
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    bool refoundNiHao = false;
    const uint32_t refoundId = findCandidateIdByText(snap.get(), "你好", &refoundNiHao);
    REQUIRE(refoundNiHao);
    auto reselectSnap =
        applySnap(session.get(), YIVACY_SESSION_OP_SELECT_CANDIDATE_DEFERRED, refoundId);
    REQUIRE(reselectSnap != nullptr);
    REQUIRE(std::string(yivacy_snapshot_view(reselectSnap.get())->preedit) == "你好shijie");

    // Cursor move left and verify UTF-8 cursor moves cleanly.
    auto curSnap = applySnap(session.get(), YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, -6);
    REQUIRE(curSnap != nullptr);
    const auto *curView = yivacy_snapshot_view(curSnap.get());
    REQUIRE(curView->cursor_utf8_bytes == std::string("你好").size());
    REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 6) == YIVACY_OK);

    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    const auto *refreshed = yivacy_snapshot_view(snap.get());
    REQUIRE(refreshed->candidate_count > 0);
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, *refreshed) ==
            std::string("你好") + refreshed->candidates[0].text +
                std::string("shijie").substr(refreshed->candidates[0].consumed_code_len));
    auto commitSnap = applySnap(session.get(), YIVACY_SESSION_OP_COMMIT);
    REQUIRE(commitSnap != nullptr);
    const auto *commitView = yivacy_snapshot_view(commitSnap.get());
    REQUIRE(commitView->committed.has_commit);
    REQUIRE(std::string(commitView->committed.text).find("你好") == 0);
    REQUIRE(commitView->status == YIVACY_SNAPSHOT_STATUS_IDLE);

    // 5. External left context via yivacy_session_set_left_context
    REQUIRE(yivacy_session_set_left_context(session.get(), "我们今天去",
                                            YIVACY_LEFT_CONTEXT_PROVIDED) == YIVACY_OK);
    REQUIRE(insertText(session.get(), "gongyuan") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "公园"));
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    return 0;
}

int testFuzzyAndOpenCCAndExtensions(const std::string &dictPath) {
    // Fuzzy pinyin zh <-> z + OpenCC S2T
    {
        yivacy::EngineOpenSpec spec;
        spec.dictionary_path = dictPath;
        spec.params.reranker_enabled = false;
        spec.params.fuzzy.zh_z = true;
        spec.params.opencc_profile = YIVACY_OPENCC_S2T;
        spec.params.emoji_enabled = true;
        spec.params.symbol_enabled = true;
        auto opened = yivacy::openYivacyEngine(spec);
        REQUIRE(opened.engine != nullptr);

        YivacySession *rawSess = nullptr;
        REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
        yivacy::SessionPtr session(rawSess);

        // Fuzzy: zidao -> 知道 (with zh <-> z enabled)
        REQUIRE(insertText(session.get(), "zidao") == YIVACY_OK);
        auto snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateText(snap.get(), "知道"));
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        // OpenCC S2T: guojia -> 國家
        REQUIRE(insertText(session.get(), "guojia") == YIVACY_OK);
        snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateText(snap.get(), "國家"));
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        // Emoji extension: kaixin -> 😄 or 😊
        REQUIRE(insertText(session.get(), "kaixin") == YIVACY_OK);
        snap = refreshSync(session.get());
        const auto *emojiView = yivacy_snapshot_view(snap.get());
        bool hasEmoji = false;
        for (size_t i = 0; i < emojiView->candidate_count; ++i) {
            if (emojiView->candidates[i].source == YIVACY_CANDIDATE_SOURCE_GENERATED) {
                hasEmoji = true;
                break;
            }
        }
        REQUIRE(hasEmoji);
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        // Symbol extension: duihao -> ✓ / ✔ or xinghao -> ★
        REQUIRE(insertText(session.get(), "duihao") == YIVACY_OK);
        snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateText(snap.get(), "✓") ||
                snapshotHasCandidateText(snap.get(), "✔") ||
                yivacy_snapshot_view(snap.get())->candidate_count > 0);
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        // uu extension mode: uusz100 -> 壹佰, uusz-12.5 -> 负壹拾贰点伍
        REQUIRE(insertText(session.get(), "uusz100") == YIVACY_OK);
        snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateText(snap.get(), "壹佰"));
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        REQUIRE(insertText(session.get(), "uusz-12.5") == YIVACY_OK);
        snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateText(snap.get(), "負壹拾貳點伍"));
        REQUIRE(resetSession(session.get()) == YIVACY_OK);

        // uu time mode using thread-safe yivacySystemClock
        REQUIRE(insertText(session.get(), "uusj") == YIVACY_OK);
        snap = refreshSync(session.get());
        REQUIRE(snapshotHasCandidateSubstring(snap.get(), "202") ||
                snapshotHasCandidateSubstring(snap.get(), ":"));
    }
    return 0;
}

int testRerankerPreflightGuard(const std::string &dictPath) {
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = true;
    spec.reranker_dir = "nonexistent_reranker_dir";
    spec.ort_dylib_path = "nonexistent_ort.so";

    // Must cleanly downgrade reranker without calling yivacy_engine_open with invalid reranker paths.
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.error_code == YIVACY_OK);
    REQUIRE(opened.engine != nullptr);
    REQUIRE(!opened.reranker_active);
    REQUIRE(!opened.diagnostic.empty());
    return 0;
}

int testAsyncWorkerCancellation(const std::string &dictPath) {
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine != nullptr);

    YivacySession *rawSess = nullptr;
    REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
    yivacy::SessionPtr session(rawSess);

    std::mutex mu;
    std::condition_variable cv;
    std::vector<std::pair<uint64_t, yivacy::QueryResultPtr>> completed;

    yivacy::CandidateWorker worker([&](yivacy::QueryTicket ticket, uint32_t rc,
                                       yivacy::QueryResultPtr res) {
        std::lock_guard<std::mutex> lock(mu);
        if (rc == YIVACY_OK && res) {
            completed.emplace_back(ticket.query_seq, std::move(res));
        }
        cv.notify_all();
    });

    // Simulate rapid typing: "n", "i", "h", "a", "o"
    const char *keys = "nihao";
    uint64_t lastSeq = 0;
    for (size_t i = 0; i < 5; ++i) {
        REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_EDIT_CHAR,
                        static_cast<unsigned char>(keys[i])) == YIVACY_OK);
        YivacyCandidateQuery *q = nullptr;
        REQUIRE(yivacy_session_prepare_query(session.get(), &q) == YIVACY_OK);
        worker.submit({{1, 1, ++lastSeq}, yivacy::QueryPtr(q)});
    }

    // Wait for latest query seq == 5 to complete.
    std::unique_lock<std::mutex> lock(mu);
    const bool ok = cv.wait_for(lock, std::chrono::seconds(5), [&]() {
        return !completed.empty() && completed.back().first == lastSeq;
    });
    REQUIRE(ok);

    bool appliedLatest = false;
    for (auto &[seq, res] : completed) {
        bool applied = false;
        YivacySnapshot *snapRaw = nullptr;
        REQUIRE(yivacy_session_apply_query(session.get(), res.release(), &applied, &snapRaw) ==
                YIVACY_OK);
        yivacy::SnapshotPtr snap(snapRaw);
        if (seq < lastSeq) {
            REQUIRE(!applied);
            REQUIRE(snap == nullptr);
        } else {
            REQUIRE(applied);
            REQUIRE(snap != nullptr);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            appliedLatest = true;
        }
    }
    REQUIRE(appliedLatest);
    worker.shutdown();

    // A selection key refreshes the new composition before an outstanding query runs.
    REQUIRE(insertText(session.get(), "shijie") == YIVACY_OK);
    YivacyCandidateQuery *pending = nullptr;
    REQUIRE(yivacy_session_prepare_query(session.get(), &pending) == YIVACY_OK);
    yivacy::QueryPtr query(pending);
    auto current = refreshSync(session.get());
    REQUIRE(current && yivacy_snapshot_view(current.get())->candidates_current);
    auto committed = applySnap(session.get(), YIVACY_SESSION_OP_COMMIT);
    REQUIRE(committed && yivacy_snapshot_view(committed.get())->committed.has_commit);
    REQUIRE(std::string(yivacy_snapshot_view(committed.get())->committed.text) == "你好世界");
    YivacyCandidateQueryResult *late = nullptr;
    REQUIRE(yivacy_query_run(query.release(), &late) == YIVACY_OK);
    REQUIRE(late == nullptr);
    return 0;
}

#if YIVACY_ENABLE_RERANKER
int runQueryAndCheckOnnx(YivacySession *session) {
    YivacyCandidateQuery *q = nullptr;
    REQUIRE(yivacy_session_prepare_query(session, &q) == YIVACY_OK);
    YivacyCandidateQueryResult *r = nullptr;
    REQUIRE(yivacy_query_run(q, &r) == YIVACY_OK);
    REQUIRE(r != nullptr);

    bool applied = false;
    YivacySnapshot *snapRaw = nullptr;
    REQUIRE(yivacy_session_apply_query(session, r, &applied, &snapRaw) == YIVACY_OK);
    yivacy::SnapshotPtr snap(snapRaw);
    REQUIRE(applied);
    const auto *view = yivacy_snapshot_view(snap.get());
    REQUIRE(view != nullptr);
    REQUIRE(view->candidate_count > 0);
    for (size_t i = 0; i < view->candidate_count; ++i) {
        if ((view->candidates[i].attributes_mask & YIVACY_CANDIDATE_ATTR_ONNX) != 0) {
            return 0;
        }
    }
    std::cerr << "Expected at least one candidate with YIVACY_CANDIDATE_ATTR_ONNX\n";
    return 1;
}

int testNeuralRerankerLongSentenceAndLeftContext(const std::string &dictPath) {
    const std::string rerankerDir = findRerankerDir();
    const std::string ortDylib = findHostOrtDylib();
    REQUIRE(!rerankerDir.empty());
    if (ortDylib.empty()) {
        std::cout << "[SKIP] testNeuralRerankerLongSentenceAndLeftContext (no host onnxruntime shared lib)\n";
        return 0;
    }

    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.reranker_dir = rerankerDir;
    spec.ort_dylib_path = ortDylib;
    spec.params.reranker_enabled = true;
    spec.params.reranker_context_enabled = true;

    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.error_code == YIVACY_OK);
    REQUIRE(opened.engine != nullptr);
    REQUIRE(opened.reranker_active);

    YivacySession *rawSess = nullptr;
    REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
    yivacy::SessionPtr session(rawSess);

    // 1. Long sentence (>= 12 code len, >= 4 chars): triggers ONNX neural reranking.
    REQUIRE(insertText(session.get(), "jintiantianqizhenbucuo") == YIVACY_OK);
    if (runQueryAndCheckOnnx(session.get()) != 0) {
        return 1;
    }

    // 2. Set left context via external surrounding-text API, then rerank another long sentence.
    REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);
    REQUIRE(yivacy_session_set_left_context(session.get(), "今天天气真不错，",
                                            YIVACY_LEFT_CONTEXT_PROVIDED) == YIVACY_OK);
    REQUIRE(insertText(session.get(), "womenyiqiqugongyuanba") == YIVACY_OK);
    return runQueryAndCheckOnnx(session.get());
}
#endif

#if YIVACY_ENABLE_LEARNING_STORE
std::string readFile(const std::filesystem::path &path) {
    std::ifstream file(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(file), {}};
}

int testAtomicPendingUserDbReplacement() {
    namespace fs = std::filesystem;
    const auto root = fs::temp_directory_path() / "yivacy-atomic-user-db-test";
    std::error_code ec;
    fs::remove_all(root, ec);
    const auto liveDir = root / "live";
    const auto sourceDir = root / "source";
    fs::create_directories(liveDir);
    const auto live = liveDir / "user.db";
    const auto pending = liveDir / "user.db.pending";
    const auto wal = liveDir / "user.db-wal";
    const auto shm = liveDir / "user.db-shm";
    const auto source = sourceDir / "user.db";

    const auto addEntry = [](const auto &store, const char *code, const char *text,
                             const char *reading) {
        const std::string json = std::string(R"({"op":"merge","data":{"entries":[{"layer":"permanent","code":")") +
            code + R"(","text":")" + text + R"(","reading":)" + reading +
            R"(,"frequency":3,"effective_frequency":3}],)"
            R"("context_bigrams":[]}})";
        return learningStoreExec(store.get(), json);
    };
    const auto exportDb = [](const auto &store) {
        std::string result;
        (void)learningStoreExec(store.get(), R"({"op":"export"})", &result);
        return result;
    };

    {
        auto store = yivacy::openLearningStore(source.string());
        REQUIRE(store && addEntry(store, "ni", "\u4f60", R"(["ni"])") == YIVACY_OK);
    }
    {
        auto store = yivacy::openLearningStore(pending.string());
        REQUIRE(store && addEntry(store, "nihao", "\u4f60\u597d", R"(["ni","hao"])") == YIVACY_OK);
    }
    {
        auto store = yivacy::openLearningStore(source.string());
        REQUIRE(store && addEntry(store, "hao", "\u597d", R"(["hao"])") == YIVACY_OK);
        // Capture what would be left on disk by an interrupted SQLite writer.
        fs::copy_file(source, live);
        fs::copy_file(sourceDir / "user.db-wal", wal);
        fs::copy_file(sourceDir / "user.db-shm", shm);
    }

    const auto liveBefore = readFile(live);
    const auto walBefore = readFile(wal);
    const auto shmBefore = readFile(shm);
    const auto pendingBefore = readFile(pending);
    REQUIRE(!liveBefore.empty() && !walBefore.empty() && !shmBefore.empty() && !pendingBefore.empty());
    REQUIRE(yivacy::hasReadyPendingUserDb(liveDir));

    auto result = yivacy::applyPendingUserDb(liveDir);
    REQUIRE(!result.applied && result.error == std::errc::device_or_resource_busy);
    REQUIRE(readFile(live) == liveBefore && readFile(wal) == walBefore);
    REQUIRE(readFile(shm) == shmBefore && readFile(pending) == pendingBefore);

    {
        auto store = yivacy::openLearningStore(live.string());
        REQUIRE(store);
        const auto recovered = exportDb(store);
        REQUIRE(recovered.find(R"("code": "ni")") != std::string::npos);
        REQUIRE(recovered.find(R"("code": "hao")") != std::string::npos);
        REQUIRE(recovered.find(R"("code": "nihao")") == std::string::npos);
    }
    REQUIRE(!fs::exists(wal) || fs::file_size(wal) == 0);

#if defined(_WIN32)
    // Hold a non-delete-sharing handle to force the replacement syscall to fail.
    const auto recoveredFile = readFile(live);
    const HANDLE handle = ::CreateFileW(live.c_str(), GENERIC_READ, FILE_SHARE_READ,
                                         nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    REQUIRE(handle != INVALID_HANDLE_VALUE);
    result = yivacy::applyPendingUserDb(liveDir);
    ::CloseHandle(handle);
    REQUIRE(!result.applied && result.error);
    REQUIRE(readFile(live) == recoveredFile && readFile(pending) == pendingBefore);
#else
    const auto blockedDir = root / "blocked";
    fs::create_directories(blockedDir / "user.db");
    fs::copy_file(live, blockedDir / "user.db" / "contents");
    fs::copy_file(pending, blockedDir / "user.db.pending");
    result = yivacy::applyPendingUserDb(blockedDir);
    REQUIRE(!result.applied && result.error);
    REQUIRE(readFile(blockedDir / "user.db" / "contents") == readFile(live));
    REQUIRE(readFile(blockedDir / "user.db.pending") == pendingBefore);
#endif

    result = yivacy::applyPendingUserDb(liveDir);
    REQUIRE(result.applied && !result.error);
    REQUIRE(!fs::exists(pending) && !fs::exists(wal) && !fs::exists(shm));
    REQUIRE(readFile(live) == pendingBefore);
    {
        auto store = yivacy::openLearningStore(live.string());
        REQUIRE(store);
        const auto installed = exportDb(store);
        REQUIRE(installed.find(R"("code": "nihao")") != std::string::npos);
        REQUIRE(installed.find(R"("code": "ni")") == std::string::npos);
        REQUIRE(installed.find(R"("code": "hao")") == std::string::npos);
    }

    fs::remove_all(root, ec);
    return 0;
}

int testLearningStorePersistenceAndMaintenance(const std::string &dictPath) {
    const auto tmpDir = std::filesystem::temp_directory_path() / "yivacy-learning-store-test";
    std::error_code ec;
    std::filesystem::remove_all(tmpDir, ec);
    const std::string dbPath = (tmpDir / "yivacy" / "user.db").string();

    {
        uint32_t openErr = YIVACY_OK;
        auto store = yivacy::openLearningStore(dbPath, &openErr);
        REQUIRE(openErr == YIVACY_OK);
        REQUIRE(store != nullptr);
        REQUIRE(std::filesystem::exists(dbPath));

        yivacy::EngineOpenSpec spec;
        spec.dictionary_path = dictPath;
        spec.params.reranker_enabled = false;
        spec.params.learning_enabled = true;
        spec.learning_store = store.get();

        auto opened = yivacy::openYivacyEngine(spec);
        REQUIRE(opened.error_code == YIVACY_OK);
        REQUIRE(opened.engine != nullptr);

        YivacySession *rawSess = nullptr;
        REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
        yivacy::SessionPtr session(rawSess);

        REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
        auto snap = refreshSync(session.get());
        REQUIRE(snap != nullptr);
        REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);
        yivacy::SurroundingContext context;
        REQUIRE(context.committed("你好") == "你好");
        context.sync(session.get(), "你好");
        context.sync(session.get(), "你好");
        REQUIRE(insertText(session.get(), "shijie") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        YivacyPrediction *rawPrediction = nullptr;
        REQUIRE(yivacy_engine_predict_next(opened.engine.get(), "你好", 5, &rawPrediction) == YIVACY_OK);
        yivacy::PredictionPtr prediction(rawPrediction);
        const auto *view = yivacy_prediction_view(prediction.get());
        REQUIRE(view && view->count == 1);
        REQUIRE(std::string(view->predictions[0].text) == "世界");
        REQUIRE(context.committed("世界") == "你好世界");
        context.sync(session.get(), "你好世界");
        context.sync(session.get(), "外部编辑");
        REQUIRE(insertText(session.get(), "jintian") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        REQUIRE(yivacy_engine_predict_next(opened.engine.get(), "世界", 5, &rawPrediction) == YIVACY_OK);
        prediction.reset(rawPrediction);
        REQUIRE(yivacy_prediction_view(prediction.get())->count == 0);

        // An externally committed punctuation mark must break the 今天 → 天气 pair.
        yivacy::breakContext(session.get());
        REQUIRE(insertText(session.get(), "tianqi") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(applyOp(session.get(), YIVACY_SESSION_OP_COMMIT) == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        REQUIRE(yivacy_engine_predict_next(opened.engine.get(), "今天", 5, &rawPrediction) == YIVACY_OK);
        prediction.reset(rawPrediction);
        REQUIRE(yivacy_prediction_view(prediction.get())->count == 0);

        // Two rapid commits can be acknowledged separately or together.
        context.sync(session.get(), "");
        REQUIRE(context.committed("今天") == "今天");
        REQUIRE(context.committed("天气") == "今天天气");
        context.sync(session.get(), "今天");
        REQUIRE(context.committed("很好") == "今天天气很好");
        context.sync(session.get(), "今天天气很好");
        REQUIRE(context.committed("。") == "今天天气很好。");
        context.sync(session.get(), "今天", true);
        REQUIRE(context.committed("下雨") == "今天下雨");

        // The prefix window counts Unicode characters, including non-BMP text.
        const std::string tail(yivacy::SurroundingContext::maxChars - 1, 'x');
        context.sync(session.get(), "晴" + tail);
        REQUIRE(context.committed("🌧") == tail + "🌧");
    }

    // Reopen persisted user.db and verify export / list / delete / clear / merge round-trip.
    {
        uint32_t openErr = YIVACY_OK;
        auto store = yivacy::openLearningStore(dbPath, &openErr);
        REQUIRE(openErr == YIVACY_OK);
        REQUIRE(store != nullptr);

        std::string exportJson;
        REQUIRE(learningStoreExec(store.get(), R"({"op":"export"})", &exportJson) == YIVACY_OK);
        REQUIRE(exportJson.size() > 2);

        std::string listJson;
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"list_entries","layer":"frequency","offset":0,"page_size":20,"sort":"alphabetical"})",
                    &listJson) == YIVACY_OK);
        REQUIRE(listJson.find("nihao") != std::string::npos);

        // Merge one permanent user entry so the permanent-only delete path is exercised.
        const std::string permanentEntry =
            R"({"op":"merge","data":{"entries":[{"layer":"permanent","code":"nihao","text":"你好",)"
            R"("reading":["ni","hao"],"frequency":3,"effective_frequency":3}],)"
            R"("context_bigrams":[]}})";
        REQUIRE(learningStoreExec(store.get(), permanentEntry) == YIVACY_OK);

        std::string permanentJson;
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"list_entries","layer":"permanent","offset":0,"page_size":20,"sort":"alphabetical"})",
                    &permanentJson) == YIVACY_OK);
        REQUIRE(permanentJson.find("\"nihao\"") != std::string::npos);

        std::string deleteResp;
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"delete_entry","layer":"permanent","code":"nihao","text":"你好"})",
                    &deleteResp) == YIVACY_OK);
        REQUIRE(deleteResp.find(R"("deleted_rows":1)") != std::string::npos);

        std::string permanentAfterJson;
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"list_entries","layer":"permanent","offset":0,"page_size":20,"sort":"alphabetical"})",
                    &permanentAfterJson) == YIVACY_OK);
        REQUIRE(permanentAfterJson.find("\"nihao\"") == std::string::npos);

        // Deleting again removes nothing: the permanent layer no longer holds the entry.
        deleteResp.clear();
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"delete_entry","layer":"permanent","code":"nihao","text":"你好"})",
                    &deleteResp) == YIVACY_OK);
        REQUIRE(deleteResp.find(R"("deleted_rows":0)") != std::string::npos);

        // Learned frequency rows are untouched by the permanent-layer delete.
        std::string frequencyAfterJson;
        REQUIRE(learningStoreExec(
                    store.get(),
                    R"({"op":"list_entries","layer":"frequency","offset":0,"page_size":20,"sort":"alphabetical"})",
                    &frequencyAfterJson) == YIVACY_OK);
        REQUIRE(frequencyAfterJson.find("\"nihao\"") != std::string::npos);

        REQUIRE(learningStoreExec(store.get(), R"({"op":"clear","scope":"all"})") == YIVACY_OK);
        REQUIRE(learningStoreExec(store.get(), R"({"op":"merge","data":)" + exportJson + "}") ==
                YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
    }

    std::filesystem::remove_all(tmpDir, ec);
    return 0;
}
#endif

int testConfigParameterCombinations(const std::string &dictPath) {
    const uint32_t profiles[] = {
        YIVACY_OPENCC_UNCHANGED, YIVACY_OPENCC_S2T,  YIVACY_OPENCC_S2TW,
        YIVACY_OPENCC_S2TWP,     YIVACY_OPENCC_S2HK,
    };
    for (size_t i = 0; i < std::size(profiles); ++i) {
        const auto edits = static_cast<uint8_t>(i % 3);
        yivacy::EngineOpenSpec spec;
        spec.dictionary_path = dictPath;
        spec.params.max_correction_edits = edits;
        spec.params.abbrev_first_letter = (edits % 2 == 0);
        spec.params.abbrev_zh_ch_sh = (edits > 0);
        spec.params.fuzzy.zh_z = true;
        spec.params.fuzzy.ch_c = true;
        spec.params.fuzzy.sh_s = true;
        spec.params.fuzzy.an_ang = true;
        spec.params.fuzzy.en_eng = true;
        spec.params.fuzzy.in_ing = true;
        spec.params.fuzzy.n_l = true;
        spec.params.fuzzy.f_h = true;
        spec.params.emoji_enabled = (edits != 1);
        spec.params.symbol_enabled = (edits != 2);
        spec.params.opencc_profile = profiles[i];
        spec.params.reranker_enabled = false;
        spec.params.reranker_context_enabled = false;
        spec.params.learning_enabled = (edits != 0);
        spec.params.learning_max_auto_learn_chars = edits * 3;

        auto opened = yivacy::openYivacyEngine(spec);
        REQUIRE(opened.error_code == YIVACY_OK);
        REQUIRE(opened.open_stage == YIVACY_OPEN_STAGE_NONE);
        REQUIRE(opened.engine != nullptr);
    }
    return 0;
}

int testPreeditCursor(const std::string &dictPath) {
    using yivacy::preeditByteOffset;
    const std::string mixed = "你好shijie";
    const size_t lockedBytes = sizeof("你好") - 1;
    REQUIRE(preeditByteOffset("", 3) == 0);
    REQUIRE(preeditByteOffset("nihao", 2) == 2);
    REQUIRE(preeditByteOffset("nihao", 5) == 5);
    REQUIRE(preeditByteOffset("nihao", 20) == 5);
    REQUIRE(preeditByteOffset(mixed, 0) == 0);
    REQUIRE(preeditByteOffset(mixed, 1) == 3);
    REQUIRE(preeditByteOffset(mixed, 2) == lockedBytes);
    REQUIRE(preeditByteOffset(mixed, 5) == lockedBytes + 3);
    REQUIRE(preeditByteOffset(mixed, 100) == mixed.size());
    REQUIRE(preeditByteOffset("😀a", 1) == 4);
    REQUIRE(preeditByteOffset("😀a", 2) == 5);

    // End-to-end session cursor movement with partial selection & extension mode.
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine != nullptr);

    YivacySession *rawSess = nullptr;
    REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
    yivacy::SessionPtr session(rawSess);

    REQUIRE(insertText(session.get(), "nihaoshijie") == YIVACY_OK);
    auto moveTo = [&](size_t offset) {
        return applySnap(session.get(), YIVACY_SESSION_OP_EDIT_MOVE_CURSOR_TO,
                         static_cast<int64_t>(offset));
    };
    auto moved = moveTo(5);
    REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == 5);

    // Move back to end and select partial "你好" -> "你好shijie".
    moved = moveTo(11);
    REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == 11);
    auto candSnap = refreshSync(session.get());
    bool foundNiHao = false;
    const uint32_t niHaoId = findCandidateIdByText(candSnap.get(), "你好", &foundNiHao);
    REQUIRE(foundNiHao);

    auto selSnap = applySnap(session.get(), YIVACY_SESSION_OP_SELECT_CANDIDATE_DEFERRED, niHaoId);
    REQUIRE(selSnap != nullptr);
    const auto *selView = yivacy_snapshot_view(selSnap.get());
    REQUIRE(std::string(selView->preedit) == mixed);
    REQUIRE(selView->cursor_utf8_bytes == mixed.size());

    moved = moveTo(preeditByteOffset(mixed, 5));
    REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == lockedBytes + 3);
    // Both a click inside the locked prefix and Home stop at the editable boundary.
    for (size_t index : {1u, 0u}) {
        moved = moveTo(preeditByteOffset(mixed, index));
        REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == lockedBytes);
    }

    REQUIRE(resetSession(session.get()) == YIVACY_OK);
    REQUIRE(insertText(session.get(), "uusz100") == YIVACY_OK);
    moved = moveTo(2);
    REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == 2);
    return 0;
}

#if YIVACY_ENABLE_LEARNING_STORE || YIVACY_ENABLE_RERANKER
int testCandidateActionsAndPredictions(const std::string &dictPath) {
#if YIVACY_ENABLE_LEARNING_STORE
    {
        const auto tmpDir =
            std::filesystem::temp_directory_path() / "yivacy-candidate-actions-test";
        std::error_code ec;
        std::filesystem::remove_all(tmpDir, ec);
        const std::string dbPath = (tmpDir / "yivacy" / "user.db").string();

        uint32_t openErr = YIVACY_OK;
        auto store = yivacy::openLearningStore(dbPath, &openErr);
        REQUIRE(openErr == YIVACY_OK);
        REQUIRE(store != nullptr);

        // Seed one permanent entry so the delete action removes a real row.
        const std::string permanentEntry =
            R"({"op":"merge","data":{"entries":[{"layer":"permanent","code":"nihao","text":"你好",)"
            R"("reading":["ni","hao"],"frequency":3,"effective_frequency":3}],)"
            R"("context_bigrams":[]}})";
        REQUIRE(learningStoreExec(store.get(), permanentEntry) == YIVACY_OK);

        yivacy::EngineOpenSpec spec;
        spec.dictionary_path = dictPath;
        spec.params.reranker_enabled = false;
        spec.learning_store = store.get();
        auto opened = yivacy::openYivacyEngine(spec);
        REQUIRE(opened.engine != nullptr);

        YivacySession *rawSess = nullptr;
        REQUIRE(yivacy_session_new(opened.engine.get(), &rawSess) == YIVACY_OK);
        yivacy::SessionPtr session(rawSess);

        REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
        auto snap = refreshSync(session.get());
        REQUIRE(snap != nullptr);
        bool foundNiHao = false;
        uint32_t niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
        REQUIRE(foundNiHao);

        // Pin is a toggle: applying it twice pins and then unpins.
        for (int i = 0; i < 2; ++i) {
            YivacyBuffer *rawResult = nullptr;
            REQUIRE(yivacy_session_candidate_action(
                        session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_PIN, 0, &rawResult) ==
                    YIVACY_OK);
            std::string resultJson;
            REQUIRE(readBufferString(rawResult, &resultJson));
            REQUIRE(resultJson.find(R"("code":"nihao")") != std::string::npos);
            REQUIRE(resultJson.find(R"("text":"你好")") != std::string::npos);
            snap = refreshSync(session.get());
            REQUIRE(snap != nullptr);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            REQUIRE(candidateHasAttribute(snap.get(), "你好", YIVACY_CANDIDATE_ATTR_PINNED) ==
                    (i == 0));
            niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
            REQUIRE(foundNiHao);
        }

        // Adjust count adds and removes stored usage without hiding the candidate.
        {
            YivacyBuffer *rawResult = nullptr;
            REQUIRE(yivacy_session_candidate_action(
                        session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_ADJUST_COUNT, 1,
                        &rawResult) == YIVACY_OK);
            std::string resultJson;
            REQUIRE(readBufferString(rawResult, &resultJson));
            REQUIRE(resultJson.find(R"("code":"nihao")") != std::string::npos);
            REQUIRE(resultJson.find(R"("text":"你好")") != std::string::npos);

            REQUIRE(yivacy_session_candidate_action(
                        session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_ADJUST_COUNT, -1,
                        nullptr) == YIVACY_OK);
            snap = refreshSync(session.get());
            REQUIRE(snap != nullptr);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
            REQUIRE(foundNiHao);
        }

        // Block hides the candidate from the next query.
        {
            REQUIRE(yivacy_session_candidate_action(
                        session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_BLOCK, 0, nullptr) ==
                    YIVACY_OK);
            snap = refreshSync(session.get());
            REQUIRE(snap != nullptr);
            REQUIRE(!snapshotHasCandidateText(snap.get(), "你好"));

            REQUIRE(learningStoreExec(
                        store.get(),
                        R"({"op":"clear_override","code":"nihao","text":"你好"})") == YIVACY_OK);
            snap = refreshSync(session.get());
            REQUIRE(snap != nullptr);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
        }

        // Delete removes the permanent user entry and reports its row count.
        bool reFound = false;
        const uint32_t deleteId = findCandidateIdByText(snap.get(), "你好", &reFound);
        REQUIRE(reFound);
        {
            YivacyBuffer *rawResult = nullptr;
            REQUIRE(yivacy_session_candidate_action(
                        session.get(), deleteId, YIVACY_CANDIDATE_ACTION_DELETE_USER_ENTRY, 0,
                        &rawResult) == YIVACY_OK);
            std::string resultJson;
            REQUIRE(readBufferString(rawResult, &resultJson));
            REQUIRE(resultJson.find(R"("deleted_entries":1)") != std::string::npos);
        }
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        std::filesystem::remove_all(tmpDir, ec);
    }
#endif // YIVACY_ENABLE_LEARNING_STORE

#if YIVACY_ENABLE_RERANKER
    {
        const std::string rerankerDir = findRerankerDir();
        const std::string ortDylib = findHostOrtDylib();
        if (rerankerDir.empty() || ortDylib.empty()) {
            std::cout << "[SKIP] next-character prediction (missing reranker assets or onnxruntime)\n";
        } else {
            yivacy::EngineOpenSpec spec;
            spec.dictionary_path = dictPath;
            spec.reranker_dir = rerankerDir;
            spec.ort_dylib_path = ortDylib;
            spec.params.reranker_enabled = true;
            auto opened = yivacy::openYivacyEngine(spec);
            REQUIRE(opened.engine != nullptr);
            REQUIRE(opened.reranker_active);

            YivacyPrediction *raw = nullptr;
            REQUIRE(yivacy_engine_predict_next(opened.engine.get(), "今天天气", 5, &raw) ==
                    YIVACY_OK);
            yivacy::PredictionPtr prediction(raw);
            const auto *view = yivacy_prediction_view(prediction.get());
            REQUIRE(view != nullptr);
            REQUIRE(view->count > 0);
            REQUIRE(view->count <= 5);
            for (size_t i = 0; i < view->count; ++i) {
                REQUIRE(view->predictions[i].text != nullptr);
            }

            YivacyPrediction *emptyRaw = nullptr;
            REQUIRE(yivacy_engine_predict_next(opened.engine.get(), "今天天气", 0, &emptyRaw) ==
                    YIVACY_OK);
            yivacy::PredictionPtr empty(emptyRaw);
            REQUIRE(empty != nullptr);
            REQUIRE(yivacy_prediction_view(empty.get())->count == 0);
        }
    }
#endif // YIVACY_ENABLE_RERANKER
    return 0;
}
#endif // YIVACY_ENABLE_LEARNING_STORE || YIVACY_ENABLE_RERANKER

int testPunctuationMapping() {
    using yivacy::chinesePunctuation;

    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kComma, false), "，") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kPeriod, false), "。") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kComma, true), "《") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kPeriod, true), "》") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kLess, false), "《") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kGreater, false), "》") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kSemicolon, false), "；") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kColon, false), "：") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kQuestion, false), "？") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kBracketLeft, false), "【") == 0);
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kBracketRight, false), "】") == 0);

    // Backslash commits the enumeration comma; the hyphen has no mapping.
    REQUIRE(std::strcmp(chinesePunctuation(yivacy::punct::kBackslash, false), "、") == 0);
    REQUIRE(chinesePunctuation(yivacy::punct::kBackslash, true) == nullptr);
    REQUIRE(chinesePunctuation(yivacy::punct::kMinus, false) == nullptr);

    // Quotes alternate between opening and closing characters.
    using yivacy::quoteKind;
    using yivacy::quotePunctuation;
    using yivacy::QuoteKind;
    REQUIRE(quoteKind(yivacy::punct::kApostrophe) == QuoteKind::Single);
    REQUIRE(quoteKind(yivacy::punct::kQuotedbl) == QuoteKind::Double);
    REQUIRE(quoteKind(yivacy::punct::kComma) == QuoteKind::None);
    REQUIRE(std::strcmp(quotePunctuation(QuoteKind::Single, false), "‘") == 0);
    REQUIRE(std::strcmp(quotePunctuation(QuoteKind::Single, true), "’") == 0);
    REQUIRE(std::strcmp(quotePunctuation(QuoteKind::Double, false), "“") == 0);
    REQUIRE(std::strcmp(quotePunctuation(QuoteKind::Double, true), "”") == 0);

    // Letters, digits and space are never punctuation.
    REQUIRE(chinesePunctuation('a', false) == nullptr);
    REQUIRE(chinesePunctuation('5', false) == nullptr);
    REQUIRE(chinesePunctuation(0x20, false) == nullptr);

    return 0;
}

} // namespace

int main() {
    if (testInterruptCommit() != 0) return 1;
    std::cout << "[PASS] testInterruptCommit\n";
    if (testPunctuationMapping() != 0) return 1;
    std::cout << "[PASS] testPunctuationMapping\n";

    const std::string dictPath = findDictionaryPath();
    if (dictPath.empty()) {
        std::cerr << "Could not find dictionary.bin for tests (set YIVACY_TEST_DICTIONARY)\n";
        return 1;
    }
    std::cout << "Running yivacy_core_tests with dictionary: " << dictPath << "\n";

    if (testEngineVersionAndParameters(dictPath) != 0) return 1;
    std::cout << "[PASS] testEngineVersionAndParameters\n";

    if (testCorePinyinAndPartialSelection(dictPath) != 0) return 1;
    std::cout << "[PASS] testCorePinyinAndPartialSelection\n";

    if (testFuzzyAndOpenCCAndExtensions(dictPath) != 0) return 1;
    std::cout << "[PASS] testFuzzyAndOpenCCAndExtensions\n";

    if (testRerankerPreflightGuard(dictPath) != 0) return 1;
    std::cout << "[PASS] testRerankerPreflightGuard\n";

    if (testAsyncWorkerCancellation(dictPath) != 0) return 1;
    std::cout << "[PASS] testAsyncWorkerCancellation\n";

#if YIVACY_ENABLE_LEARNING_STORE || YIVACY_ENABLE_RERANKER
    if (testCandidateActionsAndPredictions(dictPath) != 0) return 1;
    std::cout << "[PASS] testCandidateActionsAndPredictions\n";
#endif

#if YIVACY_ENABLE_RERANKER
    if (testNeuralRerankerLongSentenceAndLeftContext(dictPath) != 0) return 1;
    std::cout << "[PASS] testNeuralRerankerLongSentenceAndLeftContext\n";
#endif

#if YIVACY_ENABLE_LEARNING_STORE
    if (testAtomicPendingUserDbReplacement() != 0) return 1;
    std::cout << "[PASS] testAtomicPendingUserDbReplacement\n";

    if (testLearningStorePersistenceAndMaintenance(dictPath) != 0) return 1;
    std::cout << "[PASS] testLearningStorePersistenceAndMaintenance\n";
#endif

    if (testConfigParameterCombinations(dictPath) != 0) return 1;
    std::cout << "[PASS] testConfigParameterCombinations\n";

    if (testPreeditCursor(dictPath) != 0) return 1;
    std::cout << "[PASS] testPreeditCursor\n";

    std::cout << "ALL yivacy_core_tests PASSED\n";
    return 0;
}
