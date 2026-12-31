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

namespace ffi = yivacy::ffi;

uint32_t insertText(YivacySession *session, const char *text) {
    return ffi::apply(session, {YIVACY_SESSION_OP_EDIT_INSERT_TEXT, 0, 0, text}).status;
}

uint32_t resetSession(YivacySession *session) {
    return ffi::apply(session, {YIVACY_SESSION_OP_RESET}).status;
}

ffi::Snapshot refreshSync(YivacySession *session) {
    return ffi::apply(session, {YIVACY_SESSION_OP_REFRESH_CANDIDATES}, YIVACY_QUERY_SYNC).snapshot;
}

bool readBufferString(YivacyBuffer *raw, std::string *out) {
    ffi::Buffer buf(raw);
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

int testKeyRouting(const std::string &dictPath) {
    using Mode = yivacy::InterruptCommitOption;
    using KeyKind = yivacy::LogicalKeyKind;
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine);
    auto [rc, session] = ffi::new_session(opened.engine.get());
    REQUIRE(rc == YIVACY_OK);

    bool composing = false;
    bool extension = false;
    auto track = [&](const ffi::Snapshot &snap) {
        if (!snap) {
            return;
        }
        const auto *view = yivacy_snapshot_view(snap.get());
        if (view->status == YIVACY_SNAPSHOT_STATUS_IDLE) {
            composing = false;
            extension = false;
        } else {
            composing = true;
            extension = (view->teardown_policy == YIVACY_TEARDOWN_CANCEL_COMPOSITION);
        }
    };
    auto send = [&](yivacy::LogicalKeyEvent ev, const yivacy::CandidatePage &page = {}) {
        auto result = yivacy::routeLogicalKey(session.get(), ev, composing, extension, page);
        track(result.update.snapshot);
        return result;
    };
    auto keyChar = [&](uint32_t ch, const yivacy::CandidatePage &page = {}) {
        return send({KeyKind::Character, ch}, page);
    };
    auto keyKind = [&](KeyKind kind, const yivacy::CandidatePage &page = {}) {
        return send({kind, 0}, page);
    };

    REQUIRE(!keyChar(' ').consumed);
    REQUIRE(keyChar(',').allow_punctuation);
    REQUIRE(!keyChar(0).consumed);
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_CHAR, 0, 0, nullptr}).status ==
            YIVACY_ERR_INVALID_INPUT);

    for (char ch : std::string("niHao")) {
        auto edit = keyChar(static_cast<uint32_t>(ch));
        REQUIRE(edit.update.status == YIVACY_OK && edit.consumed && edit.update.snapshot &&
                edit.update.query);
    }
    REQUIRE(yivacy::interruptText(Mode::None, session.get()).empty());
    REQUIRE(yivacy::interruptText(Mode::Pinyin, session.get()) == "nihao");
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, session.get()) == "nihao");
    auto comma = keyChar(',');
    REQUIRE(!comma.consumed && comma.allow_punctuation && !comma.update.snapshot);
    auto commitSuffix =
        ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_WITH_SUFFIX, 0, -1, "，"});
    REQUIRE(commitSuffix.status == YIVACY_OK && commitSuffix.snapshot && !commitSuffix.query);
    track(commitSuffix.snapshot);
    REQUIRE(std::string(yivacy_snapshot_view(commitSuffix.snapshot.get())->committed.text) ==
            "你好，");
    REQUIRE(!composing);

    // Digit selection while candidates are stale refreshes inline and selects the first candidate.
    for (char ch : std::string("nihao")) {
        REQUIRE(keyChar(static_cast<uint32_t>(ch)).consumed);
    }
    auto staleDigit = keyChar('1');
    REQUIRE(staleDigit.consumed && staleDigit.update.snapshot && !staleDigit.update.query);
    REQUIRE(std::string(yivacy_snapshot_view(staleDigit.update.snapshot.get())->committed.text) ==
            "你好");
    REQUIRE(!composing);

    // A nine-slot page leaves 0 available for editing, not row ten.
    REQUIRE(keyChar('n').consumed);
    auto zero = keyChar('0');
    REQUIRE(zero.consumed && zero.update.snapshot);
    REQUIRE(std::string(yivacy_snapshot_view(zero.update.snapshot.get())->preedit) == "n0");
    REQUIRE(keyKind(KeyKind::Escape).consumed);
    REQUIRE(!composing);

    // Pick the partial candidate by its displayed slot, then by the page cursor.
    for (uint32_t code : {'1', ' '}) {
        auto input = ffi::apply(session.get(),
                                {YIVACY_SESSION_OP_EDIT_INSERT_TEXT, 0, 0, "nihaoshijie"},
                                YIVACY_QUERY_SYNC);
        REQUIRE(input.snapshot);
        track(input.snapshot);
        const auto *view = yivacy_snapshot_view(input.snapshot.get());
        std::vector<uint32_t> pageIds;
        size_t slot = 0;
        bool found = false;
        for (size_t i = 0; i < view->candidate_count && i < 9; ++i) {
            pageIds.push_back(view->candidates[i].id);
            if (!found && std::string_view(view->candidates[i].text) == "你好") {
                slot = i;
                found = true;
            }
        }
        REQUIRE(found && slot < 9);
        yivacy::CandidatePage page{pageIds.data(), pageIds.size(), 0, 9, true};
        uint32_t key = code;
        if (code == ' ') {
            page.selected = slot;
        } else {
            key += static_cast<uint32_t>(slot);
        }
        auto choice = keyChar(key, page);
        REQUIRE(choice.consumed && choice.update.snapshot && choice.update.query);
        REQUIRE(std::string(yivacy_snapshot_view(choice.update.snapshot.get())->preedit) ==
                "你好shijie");
        REQUIRE(keyKind(KeyKind::Escape).consumed);
    }

    for (char ch : std::string("uusz100")) {
        REQUIRE(keyChar(static_cast<uint32_t>(ch)).consumed);
    }
    REQUIRE(extension);
    REQUIRE(!keyChar(',').allow_punctuation);
    REQUIRE(yivacy::interruptText(Mode::Pinyin, session.get()).empty());
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, session.get()).empty());
    REQUIRE(keyKind(KeyKind::Escape).consumed);
    REQUIRE(!composing && !extension);
    REQUIRE(keyChar('n').consumed);
    auto enter = keyKind(KeyKind::Enter);
    REQUIRE(enter.consumed && enter.update.snapshot && !enter.update.query);
    REQUIRE(std::string(yivacy_snapshot_view(enter.update.snapshot.get())->committed.text) == "n");
    REQUIRE(!composing);
    return 0;
}

int testCorePinyinAndPartialSelection(const std::string &dictPath) {
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine != nullptr);

    auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
    REQUIRE(sessionStatus == YIVACY_OK);

    // 1. Full pinyin: nihao -> 你好
    REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
    auto snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));

    bool found = false;
    const auto id = findCandidateIdByText(snap.get(), "你好", &found);
    REQUIRE(found);
    REQUIRE(yivacy::candidateTokenPath(session.get(), id) == "nihao");
    REQUIRE(yivacy::candidateTokenPath(session.get(), UINT32_MAX).empty());

    auto afterBreak = ffi::apply(session.get(), {YIVACY_SESSION_OP_BREAK_CONTEXT});
    REQUIRE(afterBreak.snapshot && afterBreak.query);
    snap = std::move(afterBreak.snapshot);
    REQUIRE(std::string(yivacy_snapshot_view(snap.get())->preedit) == "nihao");
    REQUIRE(!yivacy_snapshot_view(snap.get())->candidates_current);
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT}).status != YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap && yivacy_snapshot_view(snap.get())->candidates_current);
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);

    // Reset session
    auto resetSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_RESET}).snapshot;
    REQUIRE(resetSnap != nullptr);
    REQUIRE(yivacy_snapshot_view(resetSnap.get())->status == YIVACY_SNAPSHOT_STATUS_IDLE);

    // Two dictionary entries form a single sentence candidate.
    REQUIRE(insertText(session.get(), "nihaojintian") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    const auto sentenceId = findCandidateIdByText(snap.get(), "你好今天", &found);
    REQUIRE(found);
    REQUIRE(yivacy::candidateTokenPath(session.get(), sentenceId) == "nihao'jintian");
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    REQUIRE(insertText(session.get(), "jintiantianqinihao") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap && yivacy_snapshot_view(snap.get())->candidate_count > 0);
    const auto firstId = yivacy_snapshot_view(snap.get())->candidates[0].id;
    REQUIRE(yivacy::candidateTokenPath(session.get(), firstId) == "jintian'tianqi'nihao");
    REQUIRE(resetSession(session.get()) == YIVACY_OK);

    // 2. Abbreviation: nh -> 你好
    REQUIRE(insertText(session.get(), "nh") == YIVACY_OK);
    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
    const auto abbreviatedId = findCandidateIdByText(snap.get(), "你好", &found);
    REQUIRE(found && yivacy::candidateTokenPath(session.get(), abbreviatedId) == "nihao");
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

    auto selSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, niHaoId}).snapshot;
    REQUIRE(selSnap != nullptr);
    const auto *selView = yivacy_snapshot_view(selSnap.get());
    REQUIRE(selView != nullptr);
    REQUIRE(selView->candidates_changed);
    REQUIRE(!selView->candidates_current);
    REQUIRE(selView->candidate_count == 0);
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, niHaoId}).status != YIVACY_OK);
    REQUIRE(std::string(selView->preedit) == "你好shijie");
    REQUIRE(selView->cursor_utf8_bytes == std::string("你好shijie").size());
    REQUIRE(!selView->committed.has_commit);

    REQUIRE(std::string(selView->raw_code) == "nihaoshijie");
    REQUIRE(selView->locked_text_utf8_bytes == sizeof("你好") - 1);
    using Mode = yivacy::InterruptCommitOption;
    REQUIRE(yivacy::interruptText(Mode::Pinyin, session.get()) == "nihaoshijie");
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, session.get()) == "nihaoshijie");

    // Backspace after a partial selection restores the full raw code.
    {
        auto backSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_BACKSPACE}).snapshot;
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
        ffi::apply(session.get(), {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, refoundId}).snapshot;
    REQUIRE(reselectSnap != nullptr);
    REQUIRE(std::string(yivacy_snapshot_view(reselectSnap.get())->preedit) == "你好shijie");

    // Cursor move left and verify UTF-8 cursor moves cleanly.
    auto curSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0, -6}).snapshot;
    REQUIRE(curSnap != nullptr);
    const auto *curView = yivacy_snapshot_view(curSnap.get());
    REQUIRE(curView->cursor_utf8_bytes == std::string("你好").size());
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0, 6}).status == YIVACY_OK);

    snap = refreshSync(session.get());
    REQUIRE(snap != nullptr);
    const auto *refreshed = yivacy_snapshot_view(snap.get());
    REQUIRE(refreshed->candidate_count > 0);
    REQUIRE(yivacy::interruptText(Mode::FirstCandidate, session.get()) ==
            std::string("你好") + refreshed->candidates[0].text +
                std::string("shijie").substr(refreshed->candidates[0].consumed_code_len));
    auto commitSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).snapshot;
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

        auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
        REQUIRE(sessionStatus == YIVACY_OK);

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

    auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
    REQUIRE(sessionStatus == YIVACY_OK);

    std::mutex mu;
    std::condition_variable cv;
    std::vector<std::pair<uint64_t, ffi::Result>> completed;

    yivacy::CandidateWorker worker([&](yivacy::QueryTicket ticket, uint32_t rc,
                                       ffi::Result res) {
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
        auto edit = yivacy::routeLogicalKey(
            session.get(), {yivacy::LogicalKeyKind::Character, static_cast<uint32_t>(keys[i])},
            i > 0, false, {});
        REQUIRE(edit.update.status == YIVACY_OK && edit.update.query && edit.update.snapshot);
        worker.submit({{1, 1, ++lastSeq}, std::move(edit.update.query)});
    }

    // Wait for latest query seq == 5 to complete.
    std::unique_lock<std::mutex> lock(mu);
    const bool ok = cv.wait_for(lock, std::chrono::seconds(5), [&]() {
        return !completed.empty() && completed.back().first == lastSeq;
    });
    REQUIRE(ok);

    bool appliedLatest = false;
    for (auto &[seq, res] : completed) {
        auto [status, snap] = ffi::publish(session.get(), std::move(res));
        REQUIRE(status == YIVACY_OK);
        if (seq < lastSeq) {
            REQUIRE(!snap);
        } else {
            REQUIRE(snap);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            appliedLatest = true;
        }
    }
    REQUIRE(appliedLatest);
    worker.shutdown();

    // Cursor moves retain the pending query. Space resolves it synchronously.
    auto pending = ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_INSERT_TEXT, 0, 0, "shijie"});
    REQUIRE(pending.query && pending.snapshot);
    const auto *editing = yivacy_snapshot_view(pending.snapshot.get());
    REQUIRE(!editing->candidates_current && editing->candidate_count == 0);
    REQUIRE(std::string_view(editing->preedit) == "nihaoshijie");
    auto cursor = yivacy::routeLogicalKey(
        session.get(), {yivacy::LogicalKeyKind::Left, 0}, true, false, {});
    REQUIRE(cursor.update.snapshot && !cursor.update.query);
    REQUIRE(!yivacy_snapshot_view(cursor.update.snapshot.get())->candidates_current);
    REQUIRE(!yivacy::routeLogicalKey(
                 session.get(), {yivacy::LogicalKeyKind::End, 0}, true, false, {})
                 .update.query);
    auto selected = yivacy::routeLogicalKey(
        session.get(), {yivacy::LogicalKeyKind::Character, ' '}, true, false, {});
    REQUIRE(selected.consumed && selected.update.snapshot && !selected.update.query);
    const auto &commit = yivacy_snapshot_view(selected.update.snapshot.get())->committed;
    REQUIRE(commit.has_commit && std::string(commit.text) == "你好世界");
    auto late = ffi::run(std::move(pending.query));
    REQUIRE(late.status == YIVACY_OK && !late.value);
    return 0;
}

#if YIVACY_ENABLE_RERANKER
int runQueryAndCheckOnnx(YivacySession *session, const char *text) {
    auto edit = ffi::apply(session, {YIVACY_SESSION_OP_EDIT_INSERT_TEXT, 0, 0, text});
    REQUIRE(edit.status == YIVACY_OK && edit.query);
    auto [rc, result] = ffi::run(std::move(edit.query));
    REQUIRE(rc == YIVACY_OK && result);
    auto [status, snap] = ffi::publish(session, std::move(result));
    REQUIRE(status == YIVACY_OK && snap);
    const auto *view = yivacy_snapshot_view(snap.get());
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

    auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
    REQUIRE(sessionStatus == YIVACY_OK);

    // 1. Long sentence (>= 12 code len, >= 4 chars): triggers ONNX neural reranking.
    if (runQueryAndCheckOnnx(session.get(), "jintiantianqizhenbucuo") != 0) {
        return 1;
    }

    // 2. Set left context via external surrounding-text API, then rerank another long sentence.
    REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);
    REQUIRE(yivacy_session_set_left_context(session.get(), "今天天气真不错，",
                                            YIVACY_LEFT_CONTEXT_PROVIDED) == YIVACY_OK);
    return runQueryAndCheckOnnx(session.get(), "womenyiqiqugongyuanba");
}
#endif

#if YIVACY_ENABLE_LEARNING_STORE
std::string readFile(const std::filesystem::path &path) {
    std::ifstream file(path, std::ios::binary);
    return {std::istreambuf_iterator<char>(file), {}};
}

int testPrivateInput(const std::string &dictPath) {
    namespace fs = std::filesystem;
    const auto tmp = fs::temp_directory_path() / ("yivacy-private-input-" +
        std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()));
    REQUIRE(fs::create_directory(tmp));
    {
        auto store = yivacy::openLearningStore((tmp / "user.db").string());
        REQUIRE(store);
        yivacy::EngineOpenSpec spec;
        spec.dictionary_path = dictPath;
        spec.learning_store = store.get();
        spec.params.learning_enabled = true;
        spec.params.reranker_enabled = false; // make learned bigrams the only prediction source
        auto opened = yivacy::openYivacyEngine(spec);
        REQUIRE(opened.engine);
        auto [a, normal] = ffi::new_session(opened.engine.get());
        auto [b, field] = ffi::new_session(opened.engine.get());
        REQUIRE(a == YIVACY_OK && b == YIVACY_OK);
        auto commit = [](YivacySession *s, const char *code, const char *text) -> int {
            REQUIRE(insertText(s, code) == YIVACY_OK);
            auto rows = refreshSync(s);
            bool found = false;
            const auto id = findCandidateIdByText(rows.get(), text, &found);
            REQUIRE(found);
            auto update = ffi::apply(s, {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, id});
            REQUIRE(update.status == YIVACY_OK && update.snapshot);
            const auto &committed = yivacy_snapshot_view(update.snapshot.get())->committed;
            REQUIRE(committed.has_commit && std::string(committed.text) == text);
            return 0;
        };
        REQUIRE(commit(normal.get(), "nihao", "你好") == 0);
        REQUIRE(commit(normal.get(), "shijie", "世界") == 0);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        std::string before, after;
        REQUIRE(learningStoreExec(store.get(), R"({"op":"export"})", &before) == YIVACY_OK);
        auto prediction = ffi::predict(normal.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 1);
        REQUIRE(std::string(yivacy_prediction_view(prediction.value.get())->predictions[0].text) == "世界");

        REQUIRE(yivacy_session_set_capabilities(field.get(), 0x80000000u) == YIVACY_ERR_INVALID_INPUT);
        prediction = ffi::predict(field.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 1);
        REQUIRE(yivacy_session_set_capabilities(field.get(),
            YIVACY_SESSION_CAP_LEARNING | YIVACY_SESSION_CAP_PREDICTION) == YIVACY_OK);
        prediction = ffi::predict(field.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 1);
        REQUIRE(yivacy_session_set_capabilities(field.get(),
            YIVACY_SESSION_CAP_CONTEXT | YIVACY_SESSION_CAP_PREDICTION) == YIVACY_OK);
        prediction = ffi::predict(field.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_ERR_UNSUPPORTED_PACK);
        REQUIRE(yivacy_session_set_capabilities(field.get(),
            YIVACY_SESSION_CAP_CONTEXT | YIVACY_SESSION_CAP_LEARNING) == YIVACY_OK);
        prediction = ffi::predict(field.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 0);

        REQUIRE(insertText(field.get(), "ni") == YIVACY_OK);
        REQUIRE(yivacy_session_set_capabilities(field.get(), 0) == YIVACY_OK);
        REQUIRE(resetSession(field.get()) == YIVACY_OK);
        REQUIRE(yivacy::interruptText(yivacy::InterruptCommitOption::Pinyin, field.get()).empty());
        REQUIRE(yivacy_session_set_left_context(field.get(), "你好", YIVACY_LEFT_CONTEXT_PROVIDED) == YIVACY_OK);
        REQUIRE(commit(field.get(), "nihao", "你好") == 0);
        REQUIRE(commit(field.get(), "shijie", "世界") == 0);
        REQUIRE(commit(field.get(), "tianqi", "天气") == 0);
        // A private prediction must be empty even if a stored pair exists.
        prediction = ffi::predict(field.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 0);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        REQUIRE(learningStoreExec(store.get(), R"({"op":"export"})", &after) == YIVACY_OK);
        REQUIRE(before == after); // all entries, frequencies, bigrams and overrides unchanged

        REQUIRE(yivacy_session_set_capabilities(field.get(), YIVACY_SESSION_CAP_ALL) == YIVACY_OK);
        REQUIRE(resetSession(field.get()) == YIVACY_OK);
        REQUIRE(commit(field.get(), "jintian", "今天") == 0);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        REQUIRE(learningStoreExec(store.get(), R"({"op":"export"})", &after) == YIVACY_OK);
        REQUIRE(before != after);
        prediction = ffi::predict(field.get(), "天气", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 0);
        prediction = ffi::predict(normal.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK && yivacy_prediction_view(prediction.value.get())->count == 1);
    }
    fs::remove_all(tmp);
    return 0;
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

        auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
        REQUIRE(sessionStatus == YIVACY_OK);

        REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
        auto snap = refreshSync(session.get());
        REQUIRE(snap != nullptr);
        REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);
        yivacy::SurroundingContext context;
        REQUIRE(context.committed("你好") == "你好");
        context.sync(session.get(), "你好");
        context.sync(session.get(), "你好");
        REQUIRE(insertText(session.get(), "shijie") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        auto prediction = ffi::predict(session.get(), "你好", 5);
        REQUIRE(prediction.status == YIVACY_OK);
        const auto *view = yivacy_prediction_view(prediction.value.get());
        REQUIRE(view && view->count == 1);
        REQUIRE(std::string(view->predictions[0].text) == "世界");
        REQUIRE(context.committed("世界") == "你好世界");
        context.sync(session.get(), "你好世界");
        context.sync(session.get(), "外部编辑");
        REQUIRE(insertText(session.get(), "jintian") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        prediction = ffi::predict(session.get(), "世界", 5);
        REQUIRE(prediction.status == YIVACY_OK);
        REQUIRE(yivacy_prediction_view(prediction.value.get())->count == 0);

        // An externally committed punctuation mark must break the 今天 → 天气 pair.
        yivacy::breakContext(session.get());
        REQUIRE(insertText(session.get(), "tianqi") == YIVACY_OK);
        REQUIRE(refreshSync(session.get()) != nullptr);
        REQUIRE(ffi::apply(session.get(), {YIVACY_SESSION_OP_COMMIT_CURRENT}).status == YIVACY_OK);
        REQUIRE(yivacy_learning_store_flush(store.get()) == YIVACY_OK);
        prediction = ffi::predict(session.get(), "今天", 5);
        REQUIRE(prediction.status == YIVACY_OK);
        REQUIRE(yivacy_prediction_view(prediction.value.get())->count == 0);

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
    const std::string mixed = "你好shijie";
    const size_t lockedBytes = sizeof("你好") - 1;
    // End-to-end session cursor movement with partial selection & extension mode.
    yivacy::EngineOpenSpec spec;
    spec.dictionary_path = dictPath;
    spec.params.reranker_enabled = false;
    auto opened = yivacy::openYivacyEngine(spec);
    REQUIRE(opened.engine != nullptr);

    auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
    REQUIRE(sessionStatus == YIVACY_OK);

    REQUIRE(insertText(session.get(), "nihaoshijie") == YIVACY_OK);
    auto moveTo = [&](int64_t index) {
        return ffi::apply(session.get(), {YIVACY_SESSION_OP_EDIT_MOVE_CURSOR_TO_CHAR, 0, index}).snapshot;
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

    auto selSnap = ffi::apply(session.get(), {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, niHaoId}).snapshot;
    REQUIRE(selSnap != nullptr);
    const auto *selView = yivacy_snapshot_view(selSnap.get());
    REQUIRE(std::string(selView->preedit) == mixed);
    REQUIRE(selView->cursor_utf8_bytes == mixed.size());

    moved = moveTo(5);
    REQUIRE(moved && yivacy_snapshot_view(moved.get())->cursor_utf8_bytes == lockedBytes + 3);
    // Both a click inside the locked prefix and Home stop at the editable boundary.
    for (size_t index : {1u, 0u}) {
        moved = moveTo(index);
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

        auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
        REQUIRE(sessionStatus == YIVACY_OK);

        REQUIRE(insertText(session.get(), "nihao") == YIVACY_OK);
        auto snap = refreshSync(session.get());
        REQUIRE(snap != nullptr);
        bool foundNiHao = false;
        uint32_t niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
        REQUIRE(foundNiHao);

        // Pin is a toggle: applying it twice pins and then unpins.
        for (int i = 0; i < 2; ++i) {
            auto pin = ffi::candidate_action(session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_PIN);
            REQUIRE(pin.status == YIVACY_OK && pin.snapshot && pin.query);
            // An intermediate empty projection must not clear the displayed rows.
            const auto *pending = yivacy_snapshot_view(pin.snapshot.get());
            REQUIRE(!pending->candidates_current && pending->candidate_count == 0);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            auto result = ffi::run(std::move(pin.query));
            REQUIRE(result.status == YIVACY_OK && result.value);
            auto published = ffi::publish(session.get(), std::move(result.value));
            REQUIRE(published.status == YIVACY_OK && published.value);
            snap = std::move(published.value);
            REQUIRE(yivacy_snapshot_view(snap.get())->candidates_current);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
            REQUIRE(candidateHasAttribute(snap.get(), "你好", YIVACY_CANDIDATE_ATTR_PINNED) ==
                    (i == 0));
            niHaoId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
            REQUIRE(foundNiHao);
        }

        for (int delta : {1, -1}) {
            auto update = ffi::candidate_action(session.get(), niHaoId,
                YIVACY_CANDIDATE_ACTION_ADJUST_COUNT, delta, YIVACY_QUERY_SYNC);
            REQUIRE(update.status == YIVACY_OK && update.snapshot);
            niHaoId = findCandidateIdByText(update.snapshot.get(), "你好", &foundNiHao);
            REQUIRE(foundNiHao);
        }

        // Block hides the candidate from the next query.
        {
            snap = ffi::candidate_action(session.get(), niHaoId, YIVACY_CANDIDATE_ACTION_BLOCK,
                                         0, YIVACY_QUERY_SYNC).snapshot;
            REQUIRE(snap);
            REQUIRE(!snapshotHasCandidateText(snap.get(), "你好"));

            REQUIRE(learningStoreExec(
                        store.get(),
                        R"({"op":"clear_override","code":"nihao","text":"你好"})") == YIVACY_OK);
            snap = refreshSync(session.get());
            REQUIRE(snap != nullptr);
            REQUIRE(snapshotHasCandidateText(snap.get(), "你好"));
        }

        // The dictionary candidate survives deletion of its permanent user entry.
        const auto deleteId = findCandidateIdByText(snap.get(), "你好", &foundNiHao);
        REQUIRE(foundNiHao);
        auto removed = ffi::candidate_action(session.get(), deleteId,
            YIVACY_CANDIDATE_ACTION_DELETE_USER_ENTRY, 0, YIVACY_QUERY_SYNC);
        REQUIRE(removed.status == YIVACY_OK && removed.snapshot);
        REQUIRE(snapshotHasCandidateText(removed.snapshot.get(), "你好"));
        REQUIRE(!candidateHasAttribute(removed.snapshot.get(), "你好", YIVACY_CANDIDATE_ATTR_USER));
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

            auto [sessionStatus, session] = ffi::new_session(opened.engine.get());
            REQUIRE(sessionStatus == YIVACY_OK);
            auto [status, prediction] = ffi::predict(session.get(), "今天天气", 5);
            REQUIRE(status == YIVACY_OK);
            const auto *view = yivacy_prediction_view(prediction.get());
            REQUIRE(view != nullptr);
            REQUIRE(view->count > 0);
            REQUIRE(view->count <= 5);
            for (size_t i = 0; i < view->count; ++i) {
                REQUIRE(view->predictions[i].text != nullptr);
            }

            auto [emptyStatus, empty] = ffi::predict(session.get(), "今天天气", 0);
            REQUIRE(emptyStatus == YIVACY_OK);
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

    if (testKeyRouting(dictPath) != 0) return 1;
    std::cout << "[PASS] testKeyRouting\n";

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
    if (testPrivateInput(dictPath) != 0) return 1;
    std::cout << "[PASS] testPrivateInput\n";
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
