#include "yivacy_addon.h"

#include <filesystem>

#include <dlfcn.h>

#include <fcitx-config/iniparser.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/keysym.h>
#include <fcitx-utils/log.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx/inputcontext.h>
#include <fcitx/inputpanel.h>
#include <fcitx/text.h>

#ifndef YIVACY_ENABLE_RERANKER
#define YIVACY_ENABLE_RERANKER 1
#endif

#ifndef YIVACY_ENABLE_LEARNING_STORE
#define YIVACY_ENABLE_LEARNING_STORE 1
#endif

namespace yivacy {

namespace {

uint64_t nextSessionToken() {
    static uint64_t counter = 0;
    return ++counter;
}

bool startsWithModePrefix(const char *preedit) {
    if (!preedit) {
        return false;
    }
    const std::string_view sv(preedit);
    return sv.rfind("num\\", 0) == 0 || sv.rfind("time\\", 0) == 0;
}

bool isComposingInputChar(uint32_t cp) {
    if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') ||
        (cp >= '0' && cp <= '9')) {
        return true;
    }
    switch (cp) {
    case '\'':
    case '\\':
    case '.':
    case '-':
    case '_':
    case '/':
    case ':':
    case ',':
        return true;
    default:
        return false;
    }
}

bool handleCandidateListKey(fcitx::InputContext *ic,
                            const fcitx::Key &key,
                            const std::shared_ptr<fcitx::CandidateList> &candidateList,
                            bool inDigitMode) {
    if (!candidateList || candidateList->empty()) {
        return false;
    }
    if (key.check(FcitxKey_Page_Up) || (!inDigitMode && key.check(FcitxKey_minus))) {
        if (auto *pageable = candidateList->toPageable(); pageable && pageable->hasPrev()) {
            pageable->prev();
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }
    if (key.check(FcitxKey_Page_Down) || (!inDigitMode && key.check(FcitxKey_equal))) {
        if (auto *pageable = candidateList->toPageable(); pageable && pageable->hasNext()) {
            pageable->next();
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }
    if (key.check(FcitxKey_Up)) {
        if (auto *movable = candidateList->toCursorMovable()) {
            movable->prevCandidate();
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }
    if (key.check(FcitxKey_Down)) {
        if (auto *movable = candidateList->toCursorMovable()) {
            movable->nextCandidate();
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }
    if (!inDigitMode && key.isDigit()) {
        const int idx = key.digitSelection();
        if (idx >= 0 && idx < candidateList->size()) {
            candidateList->candidate(idx).select(ic);
            return true;
        }
    }
    return false;
}

#if YIVACY_ENABLE_RERANKER
int yivacyAddonAnchor() { return 0; }

std::string resolveSiblingOrtLibraryPath() {
    Dl_info info{};
    if (dladdr(reinterpret_cast<const void *>(&yivacyAddonAnchor), &info) == 0 ||
        !info.dli_fname) {
        return {};
    }
    const auto dir = std::filesystem::path(info.dli_fname).parent_path();
    if (dir.empty()) {
        return {};
    }
    return (dir / "libonnxruntime.so").string();
}

std::string resolveRerankerDir() {
    const auto onnxPath = fcitx::StandardPaths::global().locate(
        fcitx::StandardPathsType::PkgData, "yivacy/reranker/yivacyime_lm_v2.int8.onnx");
    if (onnxPath.empty()) {
        return {};
    }
    return onnxPath.parent_path().string();
}
#endif

} // namespace

YivacyCandidateWord::YivacyCandidateWord(YivacyAddon *addon,
                                         uint32_t candidateId,
                                         std::string text,
                                         const char *annotation)
    : fcitx::CandidateWord(fcitx::Text(std::move(text))),
      addon_(addon),
      candidateId_(candidateId) {
    if (annotation && annotation[0] != '\0') {
        setComment(fcitx::Text(annotation));
    }
}

void YivacyCandidateWord::select(fcitx::InputContext *inputContext) const {
    if (addon_ && inputContext) {
        addon_->selectCandidateById(inputContext, candidateId_);
    }
}

YivacyState::YivacyState(YivacyAddon *addon, fcitx::InputContext *ic)
    : addon_(addon), ic_(ic) {}

YivacyState::~YivacyState() { destroySession(); }

YivacySession *YivacyState::ensureSession() {
    if (!addon_ || !addon_->engineHandle()) {
        return nullptr;
    }
    if (session_ && engineGeneration_ == addon_->engineGeneration()) {
        return session_.get();
    }
    destroySession();
    YivacySession *raw = nullptr;
    const uint32_t rc = yivacy_session_new(addon_->engineHandle(), &raw);
    if (rc != YIVACY_OK || !raw) {
        FCITX_ERROR() << "yivacy_session_new failed: code=" << rc;
        return nullptr;
    }
    session_.reset(raw);
    engineGeneration_ = addon_->engineGeneration();
    sessionToken_ = nextSessionToken();
    querySeq_ = 0;
    return session_.get();
}

void YivacyState::resetSession() {
    ++querySeq_;
    if (!session_) {
        clearUi();
        return;
    }
    yivacy_session_cancel_query(session_.get());
    YivacySnapshot *rawSnap = nullptr;
    const uint32_t rc = yivacy_session_reset(session_.get(), &rawSnap);
    SnapshotPtr snap(rawSnap);
    if (rc == YIVACY_OK && snap) {
        renderSnapshot(snap.get(), true);
    } else {
        clearUi();
    }
}

void YivacyState::destroySession() {
    ++querySeq_;
    session_.reset();
    engineGeneration_ = 0;
    sessionToken_ = 0;
}

void YivacyState::clearUi() {
    if (!ic_) {
        return;
    }
    ic_->inputPanel().reset();
    ic_->updatePreedit();
    ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

void YivacyState::renderSnapshot(const YivacySnapshot *snapshot, bool updateCandidates) {
    if (!ic_ || !snapshot) {
        return;
    }
    const YivacySnapshotView *view = yivacy_snapshot_view(snapshot);
    if (!view) {
        return;
    }

    if (view->committed.has_commit && view->committed.text &&
        view->committed.text[0] != '\0') {
        ic_->commitString(view->committed.text);
    }

    auto &panel = ic_->inputPanel();
    if (view->status == YIVACY_SNAPSHOT_STATUS_IDLE || !view->preedit ||
        view->preedit[0] == '\0') {
        clearUi();
        return;
    }

    fcitx::Text preedit(view->preedit, fcitx::TextFormatFlag::Underline);
    preedit.setCursor(static_cast<int>(view->cursor_utf8_bytes));

    if (ic_->capabilityFlags().test(fcitx::CapabilityFlag::Preedit)) {
        panel.setClientPreedit(preedit);
        panel.setPreedit(fcitx::Text());
    } else {
        panel.setClientPreedit(fcitx::Text());
        panel.setPreedit(preedit);
    }

    if (updateCandidates) {
        if (view->candidate_count > 0 && view->candidates) {
            auto candidateList = std::make_unique<fcitx::CommonCandidateList>();
            candidateList->setPageSize(9);
            candidateList->setSelectionKey(fcitx::Key::keyListFromString("1 2 3 4 5 6 7 8 9"));
            candidateList->setLayoutHint(fcitx::CandidateLayoutHint::Horizontal);
            candidateList->setCursorIncludeUnselected(false);
            candidateList->setCursorKeepInSamePage(true);
            for (size_t i = 0; i < view->candidate_count; ++i) {
                const auto &cand = view->candidates[i];
                candidateList->append<YivacyCandidateWord>(
                    addon_, cand.id, cand.text ? cand.text : "", cand.annotation);
            }
            if (candidateList->totalSize() > 0) {
                candidateList->setGlobalCursorIndex(0);
            }
            panel.setCandidateList(std::move(candidateList));
        } else {
            panel.setCandidateList(nullptr);
        }
    }

    ic_->updatePreedit();
    ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

YivacyAddon::YivacyAddon(fcitx::Instance *instance)
    : instance_(instance),
      factory_([this](fcitx::InputContext &ic) { return new YivacyState(this, &ic); }) {
    std::string engineVer;
    if (!verifyFfiAbi(&engineVer)) {
        FCITX_ERROR() << "Yivacy FFI ABI version mismatch! Expected " << YIVACY_FFI_ABI_VERSION
                      << ", got " << yivacy_ffi_abi_version();
        return;
    }
    FCITX_INFO() << "Yivacy FFI ABI v" << YIVACY_FFI_ABI_VERSION
                 << ", engine version " << engineVer;

    fcitx::readAsIni(config_, "conf/yivacy.conf");

    worker_ = std::make_unique<CandidateWorker>(
        [this](uint64_t sessionToken, uint64_t engineGeneration, uint64_t querySeq,
               uint32_t statusCode, QueryResultPtr result) {
            onWorkerResult(sessionToken, engineGeneration, querySeq, statusCode,
                           std::move(result));
        });

    openEngineFromConfig();

    if (instance_) {
        instance_->inputContextManager().registerProperty("yivacyState", &factory_);
    }
}

YivacyAddon::~YivacyAddon() {
    if (alive_) {
        alive_->store(false, std::memory_order_release);
    }
    // 1. Stop worker thread first so no off-thread query outlives engine/store.
    if (worker_) {
        worker_->shutdown();
        worker_.reset();
    }
    // 2. Destroy all main-thread sessions before tearing down engine and store.
    destroyAllSessions();
    // 3. Destroy engine before flushing/destroying learning store.
    engine_.reset();
    // 4. Flush and destroy learning store.
    learningStore_.reset();
}

void YivacyAddon::destroyAllSessions() {
    if (!instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this](fcitx::InputContext *ic) {
        if (auto *state = ic->propertyFor(&factory_)) {
            state->destroySession();
        }
        return true;
    });
}

void YivacyAddon::openEngineFromConfig() {
    if (worker_) {
        worker_->clearPending();
    }
    destroyAllSessions();
    engine_.reset();
    learningStore_.reset();

#if YIVACY_ENABLE_LEARNING_STORE
    if (*config_.learningEnabled) {
        const auto userPkgDir =
            fcitx::StandardPaths::global().userDirectory(fcitx::StandardPathsType::PkgData);
        if (!userPkgDir.empty()) {
            const auto dbPath = (userPkgDir / "yivacy" / "user.db").string();
            uint32_t storeErr = YIVACY_OK;
            learningStore_ = openLearningStore(dbPath, &storeErr);
            if (!learningStore_) {
                FCITX_WARN() << "Failed to open Yivacy learning store at " << dbPath
                             << " (code=" << storeErr << ")";
            } else {
                FCITX_INFO() << "Opened Yivacy learning store: " << dbPath;
            }
        }
    }
#endif

    const auto dictPath = fcitx::StandardPaths::global().locate(
        fcitx::StandardPathsType::PkgData, "yivacy/dictionary.bin");
    const auto emojiPath = fcitx::StandardPaths::global().locate(
        fcitx::StandardPathsType::PkgData, "yivacy/emoji.json");
    const auto symbolPath = fcitx::StandardPaths::global().locate(
        fcitx::StandardPathsType::PkgData, "yivacy/symbol.json");

    EngineOpenSpec spec;
    spec.dictionary_path = dictPath.string();
    spec.allow_missing_dictionary = dictPath.empty();
    if (dictPath.empty()) {
        FCITX_WARN() << "yivacy/dictionary.bin not found in PkgData; opening empty dictionary";
    }
    if (!emojiPath.empty()) {
        spec.emoji_overrides_path = emojiPath.string();
    }
    if (!symbolPath.empty()) {
        spec.symbol_overrides_path = symbolPath.string();
    }

#if YIVACY_ENABLE_RERANKER
    constexpr bool kBuildHasReranker = true;
    spec.reranker_dir = resolveRerankerDir();
    spec.ort_dylib_path = resolveSiblingOrtLibraryPath();
#else
    constexpr bool kBuildHasReranker = false;
#endif

    spec.params = toRuntimeParameters(config_, kBuildHasReranker);
    spec.learning_store = learningStore_.get();

    EngineOpenResult opened = openYivacyEngine(spec);
    if (!opened.diagnostic.empty()) {
        FCITX_WARN() << "Yivacy engine open diagnostic: " << opened.diagnostic;
    }
    if (!opened.engine) {
        FCITX_ERROR() << "Failed to open Yivacy engine (code=" << opened.error_code
                      << ", stage=" << opened.open_stage << ")";
        return;
    }
    engine_ = std::move(opened.engine);
    ++engineGeneration_;
    FCITX_INFO() << "Yivacy engine opened: dict_size="
                 << yivacy_engine_dictionary_size(engine_.get())
                 << ", reranker_active=" << (opened.reranker_active ? "true" : "false")
                 << ", gen=" << engineGeneration_;
}

void YivacyAddon::setConfig(const fcitx::RawConfig &raw) {
    config_.load(raw, true);
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    reloadConfig();
}

void YivacyAddon::reloadConfig() {
    fcitx::readAsIni(config_, "conf/yivacy.conf");
    openEngineFromConfig();
}

void YivacyAddon::save() {
    if (learningStore_) {
        const uint32_t rc = yivacy_learning_store_flush(learningStore_.get());
        if (rc != YIVACY_OK) {
            FCITX_WARN() << "yivacy_learning_store_flush failed: code=" << rc;
        }
    }
}

void YivacyAddon::activate(const fcitx::InputMethodEntry & /*entry*/,
                           fcitx::InputContextEvent &event) {
    auto *ic = event.inputContext();
    if (auto *state = ic->propertyFor(&factory_)) {
        state->ensureSession();
    }
}

void YivacyAddon::deactivate(const fcitx::InputMethodEntry &entry,
                             fcitx::InputContextEvent &event) {
    reset(entry, event);
}

void YivacyAddon::reset(const fcitx::InputMethodEntry & /*entry*/,
                        fcitx::InputContextEvent &event) {
    if (worker_) {
        worker_->clearPending();
    }
    auto *ic = event.inputContext();
    if (auto *state = ic->propertyFor(&factory_)) {
        state->resetSession();
    }
}

void YivacyAddon::scheduleCandidateQuery(fcitx::InputContext *ic, YivacyState *state) {
    if (!ic || !state || !worker_) {
        return;
    }
    YivacySession *session = state->ensureSession();
    if (!session) {
        return;
    }

    YivacyCandidateQuery *rawQuery = nullptr;
    const uint32_t rc = yivacy_session_prepare_query(session, &rawQuery);
    if (rc != YIVACY_OK || !rawQuery) {
        return;
    }

    CandidateWorker::Job job;
    job.session_token = state->sessionToken();
    job.engine_generation = state->engineGeneration();
    job.query_seq = state->nextQuerySeq();
    job.query = rawQuery;
    worker_->submit(job);
}

void YivacyAddon::onWorkerResult(uint64_t sessionToken,
                                 uint64_t engineGeneration,
                                 uint64_t querySeq,
                                 uint32_t statusCode,
                                 QueryResultPtr result) {
    if (!instance_ || statusCode != YIVACY_OK || !result) {
        return;
    }

    // Wrap QueryResultPtr in shared_ptr so the std::function task is copyable,
    // releasing ownership on the main event thread directly into apply_query.
    auto holder = std::make_shared<QueryResultPtr>(std::move(result));
    auto alive = alive_;
    instance_->eventDispatcher().schedule(
        [this, alive, sessionToken, engineGeneration, querySeq, holder]() {
            QueryResultPtr localResult = std::move(*holder);
            if (!alive || !alive->load(std::memory_order_acquire) || !localResult) {
                return;
            }
            if (!instance_ || engineGeneration != engineGeneration_) {
                return;
            }

            fcitx::InputContext *targetIc = nullptr;
            YivacyState *targetState = nullptr;
            instance_->inputContextManager().foreach(
                [this, sessionToken, &targetIc, &targetState](fcitx::InputContext *ic) {
                    if (auto *state = ic->propertyFor(&factory_)) {
                        if (state->sessionToken() == sessionToken) {
                            targetIc = ic;
                            targetState = state;
                            return false;
                        }
                    }
                    return true;
                });

            if (!targetIc || !targetState || targetState->currentQuerySeq() != querySeq) {
                return;
            }
            YivacySession *session = targetState->ensureSession();
            if (!session) {
                return;
            }

            bool applied = false;
            YivacySnapshot *rawSnap = nullptr;
            const uint32_t rc = yivacy_session_apply_query(
                session, localResult.release(), &applied, &rawSnap);
            SnapshotPtr snap(rawSnap);
            if (rc == YIVACY_OK && applied && snap) {
                targetState->renderSnapshot(snap.get(), true);
            }
        });
}

void YivacyAddon::selectCandidateById(fcitx::InputContext *ic, uint32_t candidateId) {
    if (!ic) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    if (!state) {
        return;
    }
    YivacySession *session = state->ensureSession();
    if (!session) {
        return;
    }

    YivacySnapshot *rawSnap = nullptr;
    const uint32_t rc =
        yivacy_session_select_candidate_deferred(session, candidateId, &rawSnap);
    SnapshotPtr snap(rawSnap);
    if (rc != YIVACY_OK || !snap) {
        return;
    }
    const auto *view = yivacy_snapshot_view(snap.get());
    const bool stillComposing = view && view->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    state->renderSnapshot(snap.get(), !stillComposing);
    if (stillComposing) {
        scheduleCandidateQuery(ic, state);
    }
}

void YivacyAddon::cancelComposition(YivacySession *session, YivacyState *state) {
    yivacy_session_cancel_query(session);
    YivacySnapshot *raw = nullptr;
    if (yivacy_session_cancel(session, &raw) == YIVACY_OK && raw) {
        SnapshotPtr snap(raw);
        state->renderSnapshot(snap.get(), true);
    } else {
        state->clearUi();
    }
}

void YivacyAddon::applyEditAndSchedule(fcitx::InputContext *ic,
                                       YivacyState *state,
                                       YivacySnapshot *rawSnapshot,
                                       uint32_t statusCode) {
    SnapshotPtr snap(rawSnapshot);
    if (statusCode != YIVACY_OK || !snap) {
        return;
    }
    const auto *view = yivacy_snapshot_view(snap.get());
    const bool stillActive = view && view->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    state->renderSnapshot(snap.get(), !stillActive);
    if (stillActive) {
        scheduleCandidateQuery(ic, state);
    }
}

void YivacyAddon::keyEvent(const fcitx::InputMethodEntry & /*entry*/,
                           fcitx::KeyEvent &keyEvent) {
    if (keyEvent.isRelease()) {
        return;
    }

    auto *ic = keyEvent.inputContext();
    auto *state = ic ? ic->propertyFor(&factory_) : nullptr;
    YivacySession *session = state ? state->ensureSession() : nullptr;
    if (!session) {
        return;
    }

    const fcitx::Key key = keyEvent.key();
    if (key.states().testAny(fcitx::KeyStates{fcitx::KeyState::Ctrl,
                                              fcitx::KeyState::Alt,
                                              fcitx::KeyState::Super})) {
        return;
    }

    YivacySnapshot *curRaw = nullptr;
    if (yivacy_session_snapshot(session, &curRaw) != YIVACY_OK || !curRaw) {
        return;
    }
    SnapshotPtr curSnap(curRaw);
    const YivacySnapshotView *curView = yivacy_snapshot_view(curSnap.get());
    if (!curView) {
        return;
    }

    const bool composing = curView->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    const auto candidateList = ic->inputPanel().candidateList();
    const bool inDigitMode = startsWithModePrefix(curView->preedit);

    if (composing) {
        if (key.check(FcitxKey_Escape)) {
            cancelComposition(session, state);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_BackSpace)) {
            YivacySnapshot *raw = nullptr;
            applyEditAndSchedule(ic, state, raw, yivacy_session_edit_backspace(session, &raw));
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Delete)) {
            YivacySnapshot *raw = nullptr;
            applyEditAndSchedule(ic, state, raw, yivacy_session_edit_delete(session, &raw));
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Left) || key.check(FcitxKey_Right)) {
            YivacySnapshot *raw = nullptr;
            const int32_t delta = key.check(FcitxKey_Left) ? -1 : 1;
            applyEditAndSchedule(ic, state, raw,
                                 yivacy_session_edit_move_cursor(session, delta, &raw));
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Return) || key.check(FcitxKey_KP_Enter)) {
            if (curView->preedit && curView->preedit[0] != '\0') {
                ic->commitString(curView->preedit);
            }
            cancelComposition(session, state);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_space)) {
            if (candidateList && !candidateList->empty()) {
                int idx = candidateList->cursorIndex();
                if (idx < 0 || idx >= candidateList->size()) {
                    idx = 0;
                }
                candidateList->candidate(idx).select(ic);
            } else {
                YivacySnapshot *raw = nullptr;
                if (yivacy_session_commit(session, &raw) == YIVACY_OK && raw) {
                    SnapshotPtr snap(raw);
                    state->renderSnapshot(snap.get(), true);
                }
            }
            keyEvent.filterAndAccept();
            return;
        }
        if (handleCandidateListKey(ic, key, candidateList, inDigitMode)) {
            keyEvent.filterAndAccept();
            return;
        }
    }

    const uint32_t cp = fcitx::Key::keySymToUnicode(key.sym());
    const bool acceptChar = composing ? isComposingInputChar(cp) : (cp >= 'a' && cp <= 'z');
    if (!acceptChar) {
        return;
    }

    const uint32_t normalized = (cp >= 'A' && cp <= 'Z') ? (cp - 'A' + 'a') : cp;
    YivacySnapshot *raw = nullptr;
    const uint32_t rc = yivacy_session_edit_char(session, normalized, &raw);
    if (rc == YIVACY_OK && raw) {
        applyEditAndSchedule(ic, state, raw, rc);
        keyEvent.filterAndAccept();
    }
}

} // namespace yivacy

FCITX_ADDON_FACTORY(yivacy::YivacyAddonFactory);
