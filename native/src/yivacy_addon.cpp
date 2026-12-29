#include "yivacy_addon.h"

#include "yivacy_punctuation.h"

#include <algorithm>
#include <chrono>
#include <filesystem>
#include <limits>
#include <utility>

#include <dlfcn.h>

#include <fcitx-config/iniparser.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/keysym.h>
#include <fcitx-utils/log.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx-utils/utf8.h>
#include <fcitx/event.h>
#include <fcitx/inputcontext.h>
#include <fcitx/inputpanel.h>
#include <fcitx/statusarea.h>
#include <fcitx/text.h>
#include <fcitx/userinterfacemanager.h>

#ifndef YIVACY_ENABLE_RERANKER
#define YIVACY_ENABLE_RERANKER 1
#endif

#ifndef YIVACY_ENABLE_LEARNING_STORE
#define YIVACY_ENABLE_LEARNING_STORE 1
#endif

namespace yivacy {

namespace {

#if YIVACY_ENABLE_RERANKER
constexpr bool kBuildHasReranker = true;
#else
constexpr bool kBuildHasReranker = false;
#endif

uint64_t nextSessionToken() {
    static uint64_t counter = 0;
    return ++counter;
}

SnapshotPtr captureSessionSnapshot(YivacySession *session) {
    YivacySnapshot *raw = nullptr;
    if (!session || yivacy_session_snapshot(session, &raw) != YIVACY_OK) {
        return nullptr;
    }
    return SnapshotPtr(raw);
}

// True when the preedit has entered the engine's `uu` extension namespace,
// where digits are query input instead of candidate selection keys.
bool startsWithExtensionPrefix(const char *preedit) {
    if (!preedit) {
        return false;
    }
    const std::string_view sv(preedit);
    return sv.size() >= 2 && (sv[0] == 'u' || sv[0] == 'U') &&
           (sv[1] == 'u' || sv[1] == 'U');
}

bool isComposingInputChar(uint32_t cp, bool inExtensionMode = false) {
    if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') ||
        (cp >= '0' && cp <= '9')) {
        return true;
    }
    if (inExtensionMode && (cp == '.' || cp == '-')) {
        return true;
    }
    return cp == '\'';
}

// Commits the default candidate and clears the preedit, without scheduling an
// off-thread candidate query: the composition is over.
void commitComposition(YivacyState *state) {
    YivacySnapshot *raw = nullptr;
    if (yivacy_session_commit(state->session(), &raw) == YIVACY_OK && raw) {
        SnapshotPtr snap(raw);
        state->renderSnapshot(yivacy_snapshot_view(snap.get()), true);
    }
}

template <typename List = fcitx::CommonCandidateList, typename... Args>
std::unique_ptr<List> makeCandidateList(Args &&...args) {
    auto list = std::make_unique<List>(std::forward<Args>(args)...);
    list->setPageSize(9);
    list->setSelectionKey(fcitx::Key::keyListFromString("1 2 3 4 5 6 7 8 9"));
    list->setLayoutHint(fcitx::CandidateLayoutHint::Horizontal);
    list->setCursorIncludeUnselected(false);
    return list;
}

bool handleCandidateListKey(fcitx::InputContext *ic,
                            const fcitx::Key &key,
                            fcitx::CandidateList *list,
                            bool inExtensionMode,
                            YivacyState *state) {
    const bool hasCandidates = list && !list->empty();
    if (key.check(FcitxKey_space)) {
        if (hasCandidates) {
            const int cursor = list->cursorIndex();
            list->candidate(cursor >= 0 && cursor < list->size() ? cursor : 0).select(ic);
        } else {
            commitComposition(state);
        }
        return true;
    }

    const bool tab = key.check(FcitxKey_Tab);
    const bool pageUp = key.check(FcitxKey_Page_Up);
    const bool pageDown = key.check(FcitxKey_Page_Down);
    if (tab || pageUp || pageDown) {
        if (hasCandidates) {
            if (tab) {
                if (auto *movable = list->toCursorMovable()) {
                    movable->nextCandidate();
                }
            } else if (auto *pageable = list->toPageable()) {
                if (pageUp && pageable->hasPrev()) {
                    pageable->prev();
                } else if (pageDown && pageable->hasNext()) {
                    pageable->next();
                }
            }
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }

    if (!hasCandidates) {
        return false;
    }
    const bool up = key.check(FcitxKey_Up);
    if (up || key.check(FcitxKey_Down)) {
        if (auto *movable = list->toCursorMovable()) {
            if (up) {
                movable->prevCandidate();
            } else {
                movable->nextCandidate();
            }
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return true;
    }
    if (!inExtensionMode && key.isDigit()) {
        const int idx = key.digitSelection();
        if (idx >= 0 && idx < list->size()) {
            list->candidate(idx).select(ic);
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
        fcitx::StandardPathsType::PkgData, std::string("yivacy/reranker/") + kRerankerOnnxFile);
    if (onnxPath.empty()) {
        return {};
    }
    return onnxPath.parent_path().string();
}
#endif

std::filesystem::path locateYivacyData(const char *relPath) {
    return fcitx::StandardPaths::global().locate(fcitx::StandardPathsType::PkgData, relPath);
}

FileSignature inspectFileSignature(const std::filesystem::path &path) {
    FileSignature sig;
    if (path.empty()) {
        return sig;
    }
    // Keep the located path for the engine's existing open/fallback logic even
    // if stat fails or the file changes between locating and inspecting it.
    sig.path = path.string();
    std::error_code ec;
    if (!std::filesystem::is_regular_file(path, ec)) {
        return sig;
    }
    sig.exists = true;
    sig.size = std::filesystem::file_size(path, ec);
    if (ec) {
        sig.size = 0;
    }
    const auto mtime = std::filesystem::last_write_time(path, ec);
    if (!ec) {
        sig.mtime_ns = std::chrono::duration_cast<std::chrono::nanoseconds>(
                           mtime.time_since_epoch())
                           .count();
    }
    return sig;
}

std::string formatCandidateComment(const YivacyCandidateView &cand,
                                     const YivacyCandidateTagsConfig &tags) {
    std::string comment;
    auto appendPart = [&comment](const char *part) {
        if (!part || part[0] == '\0') {
            return;
        }
        if (!comment.empty()) {
            comment.append(" · ");
        }
        comment.append(part);
    };
    const uint32_t mask = cand.attributes_mask;
    if (*tags.gram && (mask & YIVACY_CANDIDATE_ATTR_GRAM) != 0) {
        appendPart("gram");
    }
    if (*tags.user && (mask & YIVACY_CANDIDATE_ATTR_USER) != 0) {
        appendPart("user");
    }
    if (*tags.onnx && (mask & YIVACY_CANDIDATE_ATTR_ONNX) != 0) {
        appendPart("onnx");
    }
    if (*tags.correction && (mask & YIVACY_CANDIDATE_ATTR_CORRECTION) != 0) {
        appendPart("纠错");
    }
    appendPart(cand.annotation);
    return comment;
}

std::filesystem::path resolveUserYivacyDir() {
    const auto userPkgDir =
        fcitx::StandardPaths::global().userDirectory(fcitx::StandardPathsType::PkgData);
    return userPkgDir.empty() ? std::filesystem::path{} : (userPkgDir / "yivacy");
}

std::string extractSurroundingPrefix(const fcitx::SurroundingText &st, size_t maxChars) {
    const auto &fullText = st.text();
    const unsigned int prefixChars = std::min(st.cursor(), st.anchor());
    if (prefixChars == 0 || fullText.empty()) {
        return {};
    }
    const size_t totalChars = fcitx::utf8::length(fullText);
    const size_t clampedChars = std::min<size_t>(prefixChars, totalChars);
    const size_t startChar = clampedChars > maxChars ? clampedChars - maxChars : 0;
    auto startIt = fcitx::utf8::nextNChar(fullText.begin(), startChar);
    auto endIt = fcitx::utf8::nextNChar(startIt, clampedChars - startChar);
    return std::string(startIt, endIt);
}

class YivacyPredictionWord final : public fcitx::CandidateWord {
public:
    YivacyPredictionWord(YivacyAddon *addon, const char *text)
        : fcitx::CandidateWord(fcitx::Text(text)), addon_(addon) {}

    void select(fcitx::InputContext *inputContext) const override {
        if (addon_ && inputContext) {
            addon_->selectPrediction(inputContext, *this);
        }
    }

private:
    YivacyAddon *addon_;
};

class YivacyPredictionList final : public fcitx::CommonCandidateList {
public:
    explicit YivacyPredictionList(std::string context) : context_(std::move(context)) {}

    const std::string &context() const noexcept { return context_; }

private:
    std::string context_;
};

class YivacyActionableCandidateList final : public fcitx::ActionableCandidateList {
public:
    YivacyActionableCandidateList(YivacyAddon *addon, fcitx::InputContext *ic)
        : addon_(addon), ic_(ic) {}

    bool hasAction(const fcitx::CandidateWord &candidate) const override {
        return actionableWord(candidate) != nullptr;
    }

    std::vector<fcitx::CandidateAction>
    candidateActions(const fcitx::CandidateWord &candidate) const override {
        const auto *word = actionableWord(candidate);
        if (!word) {
            return {};
        }
        const bool pinned = (word->attributesMask() & YIVACY_CANDIDATE_ATTR_PINNED) != 0;
        std::vector<fcitx::CandidateAction> actions;
        actions.push_back(makeAction(kBlock, "屏蔽候选"));
        actions.push_back(makeAction(kPin, pinned ? "取消置顶候选" : "置顶候选"));
        actions.push_back(makeAction(kIncreaseCount, "提高词频"));
        actions.push_back(makeAction(kDecreaseCount, "降低词频"));
        if ((word->attributesMask() & YIVACY_CANDIDATE_ATTR_USER) != 0) {
            actions.push_back(makeAction(kDeleteUserEntry, "删除用户词"));
        }
        return actions;
    }

    void triggerAction(const fcitx::CandidateWord &candidate, int id) override {
        if (!ic_) {
            return;
        }
        const auto *word = actionableWord(candidate);
        if (!word) {
            return;
        }
        uint32_t action = 0;
        switch (id) {
        case kBlock:
            action = YIVACY_CANDIDATE_ACTION_BLOCK;
            break;
        case kPin:
            action = YIVACY_CANDIDATE_ACTION_PIN;
            break;
        case kDeleteUserEntry:
            if ((word->attributesMask() & YIVACY_CANDIDATE_ATTR_USER) == 0) {
                return;
            }
            action = YIVACY_CANDIDATE_ACTION_DELETE_USER_ENTRY;
            break;
        case kIncreaseCount:
            addon_->adjustCandidateCount(ic_, word->candidateId(), 1);
            return;
        case kDecreaseCount:
            addon_->adjustCandidateCount(ic_, word->candidateId(), -1);
            return;
        default:
            return;
        }
        addon_->applyCandidateAction(ic_, word->candidateId(), action);
    }

private:
    enum ActionId {
        kBlock = 0,
        kPin = 1,
        kDeleteUserEntry = 2,
        kIncreaseCount = 3,
        kDecreaseCount = 4,
    };
    static fcitx::CandidateAction makeAction(int id, const char *text) {
        fcitx::CandidateAction action;
        action.setId(id);
        action.setText(text);
        return action;
    }

    const YivacyCandidateWord *actionableWord(const fcitx::CandidateWord &candidate) const {
        if (!addon_ || !addon_->canActOnCandidates()) {
            return nullptr;
        }
        const auto *word = dynamic_cast<const YivacyCandidateWord *>(&candidate);
        return word && word->actionable() ? word : nullptr;
    }

    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
};

} // namespace

YivacyCandidateWord::YivacyCandidateWord(YivacyAddon *addon,
                                         const YivacyCandidateView &candidate,
                                         const char *annotation)
    : fcitx::CandidateWord(fcitx::Text(candidate.text ? candidate.text : "")),
      addon_(addon),
      candidateId_(candidate.id),
      attributesMask_(candidate.attributes_mask),
      actionable_(candidate.code && candidate.code[0] != '\0' &&
                  !(attributesMask_ & YIVACY_CANDIDATE_ATTR_CORRECTION) &&
                  candidate.source != YIVACY_CANDIDATE_SOURCE_GENERATED) {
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
    if (session_) {
        clearUi();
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

void YivacyState::recordSelection(const YivacySnapshotView &before, uint32_t candidateId) {
    for (size_t i = 0; i < before.candidate_count; ++i) {
        const auto &candidate = before.candidates[i];
        if (candidate.id == candidateId) {
            selectedPrefix_.append(before.preedit, candidate);
            return;
        }
    }
}

void YivacyState::commitInterrupted() {
    const auto mode = *addon_->config().interruptCommit;
    if (!composing_ || mode == InterruptCommitOption::None) {
        return;
    }
    const auto snapshot = captureSessionSnapshot(session_.get());
    if (const auto *view = yivacy_snapshot_view(snapshot.get())) {
        const auto text = selectedPrefix_.interruptText(mode, *view);
        if (!text.empty()) {
            ic_->commitString(text);
        }
    }
}

void YivacyState::resetSession() {
    surrounding_ = {};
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
        renderSnapshot(yivacy_snapshot_view(snap.get()), true);
    } else {
        clearUi();
    }
}

void YivacyState::destroySession() {
    surrounding_ = {};
    ++querySeq_;
    composing_ = false;
    clearSelection();
    session_.reset();
    engineGeneration_ = 0;
    sessionToken_ = 0;
}

bool YivacyState::hasPredictions() const {
    return ic_ && dynamic_cast<const YivacyPredictionList *>(
                      ic_->inputPanel().candidateList().get());
}

void YivacyState::clearUi() {
    composing_ = false;
    clearSelection();
    if (!ic_) {
        return;
    }
    ic_->inputPanel().reset();
    ic_->updatePreedit();
    ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

void YivacyState::renderSnapshot(const YivacySnapshotView *view, bool updateCandidates) {
    if (!ic_ || !view) {
        return;
    }

    std::string predictionContext;
    if (view->committed.has_commit && view->committed.text &&
        view->committed.text[0] != '\0') {
        const auto flags = ic_->capabilityFlags();
        if (!flags.testAny(fcitx::CapabilityFlag::PasswordOrSensitive) &&
            flags.test(fcitx::CapabilityFlag::SurroundingText)) {
            predictionContext = surrounding_.committed(view->committed.text);
        } else {
            predictionContext = view->committed.text;
        }
        ic_->commitString(view->committed.text);
    }

    auto &panel = ic_->inputPanel();
    if (view->status == YIVACY_SNAPSHOT_STATUS_IDLE || !view->preedit ||
        view->preedit[0] == '\0') {
        clearUi();
        if (addon_ && !predictionContext.empty()) {
            addon_->requestPredictions(ic_, std::move(predictionContext));
        }
        return;
    }
    composing_ = true;

    // Core may commit clientPreedit before deactivate() on focus-out.
    // Explicit commits use the engine snapshot, never the display text.
    fcitx::Text preedit(view->preedit,
                        {fcitx::TextFormatFlag::Underline, fcitx::TextFormatFlag::DontCommit});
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
            auto candidateList = makeCandidateList();
            candidateList->setCursorKeepInSamePage(true);
            for (size_t i = 0; i < view->candidate_count; ++i) {
                const auto &cand = view->candidates[i];
                const std::string comment = addon_
                    ? formatCandidateComment(cand, *addon_->config().candidateTags)
                    : (cand.annotation ? cand.annotation : "");
                candidateList->append<YivacyCandidateWord>(
                    addon_, cand, comment.c_str());
            }
            if (candidateList->totalSize() > 0) {
                candidateList->setGlobalCursorIndex(0);
                if (addon_ && addon_->canActOnCandidates()) {
                    candidateList->setActionableImpl(
                        std::make_unique<YivacyActionableCandidateList>(addon_, ic_));
                }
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
    FCITX_INFO() << "Yivacy engine version " << engineVersion();

    fcitx::readAsIni(config_, "conf/yivacy.conf");

    worker_ = std::make_unique<CandidateWorker>(
        [this](QueryTicket ticket, uint32_t statusCode, QueryResultPtr result) {
            onWorkerResult(ticket, statusCode, std::move(result));
        });

    openEngineFromConfig(currentEngineConfig());
    initStatusActions();

    if (instance_) {
        instance_->inputContextManager().registerProperty("yivacyState", &factory_);
        surroundingTextConn_ =
            instance_->watchEvent<fcitx::EventType::InputContextSurroundingTextUpdated>(
                fcitx::EventWatcherPhase::Default,
                [this](fcitx::SurroundingTextUpdatedEvent &event) {
                    auto *ic = event.inputContext();
                    if (ic && ic->hasFocus()) {
                        syncSurroundingText(ic);
                    }
                });
    }
}

YivacyAddon::~YivacyAddon() {
    if (alive_) {
        alive_->store(false, std::memory_order_release);
    }
    surroundingTextConn_.reset();
    actionConnections_.clear();
    if (openccAction_) {
        openccAction_->setMenu(nullptr);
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

void YivacyAddon::destroyAllSessions(bool cancelQueries) {
    if (!instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this, cancelQueries](fcitx::InputContext *ic) {
        if (auto *state = ic->propertyFor(&factory_)) {
            if (cancelQueries && state->session()) {
                yivacy_session_cancel_query(state->session());
            }
            const bool hadUi = state->isComposing() || state->hasPredictions();
            state->destroySession();
            if (hadUi) {
                state->clearUi();
            }
        }
        return true;
    });
}

void YivacyAddon::openEngineFromConfig(EngineConfigSnapshot snapshot) {
    if (worker_) {
        worker_->clearPending();
    }
#if YIVACY_ENABLE_LEARNING_STORE
    const auto userYivacyDir = resolveUserYivacyDir();
    const bool replaceUserDb = hasReadyPendingUserDb(userYivacyDir);
#else
    const bool replaceUserDb = false;
#endif
    destroyAllSessions(replaceUserDb);
    if (replaceUserDb && worker_) {
        // An in-flight query retains an engine (and its learning store) until
        // yivacy_query_run returns. No main-thread result delivery is needed.
        worker_->waitUntilIdle();
    }
    engine_.reset();
    learningStore_.reset();

#if YIVACY_ENABLE_LEARNING_STORE
    if (!userYivacyDir.empty()) {
        if (replaceUserDb) {
            const auto result = applyPendingUserDb(userYivacyDir);
            if (result.error) {
                FCITX_WARN() << (result.applied ? "Could not sync replaced Yivacy user database: "
                                                : "Kept pending Yivacy user database: ")
                             << result.error.message();
            } else if (result.applied) {
                FCITX_INFO() << "Applied pending Yivacy user dictionary database: "
                             << (userYivacyDir / "user.db").string();
            }
        }
        if (*config_.learningEnabled) {
            const auto dbPath = (userYivacyDir / "user.db").string();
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

    EngineOpenSpec spec;
    spec.dictionary_path = snapshot.dictSig.path;
    spec.allow_missing_dictionary = spec.dictionary_path.empty();
    if (spec.allow_missing_dictionary) {
        FCITX_WARN() << "yivacy/dictionary.bin not found in PkgData; opening empty dictionary";
    }
    spec.octagram_path = snapshot.octagramSig.path;
    spec.emoji_overrides_path = locateYivacyData("yivacy/emoji.json").string();
    spec.symbol_overrides_path = locateYivacyData("yivacy/symbol.json").string();

#if YIVACY_ENABLE_RERANKER
    spec.reranker_dir = resolveRerankerDir();
    spec.ort_dylib_path = resolveSiblingOrtLibraryPath();
#endif

    spec.params = snapshot.params;
    spec.learning_store = learningStore_.get();

    EngineOpenResult opened = openYivacyEngine(spec);
    if (!opened.engine && opened.open_stage == YIVACY_OPEN_STAGE_OCTAGRAM &&
        !spec.octagram_path.empty()) {
        FCITX_WARN() << "Failed to load octagram model at " << spec.octagram_path
                     << " (code=" << opened.error_code << "); retrying without octagram";
        spec.octagram_path.clear();
        opened = openYivacyEngine(spec);
    }
    if (!opened.engine && opened.open_stage == YIVACY_OPEN_STAGE_DICTIONARY &&
        !spec.dictionary_path.empty()) {
        FCITX_WARN() << "Failed to load dictionary at " << spec.dictionary_path
                     << " (code=" << opened.error_code << "); retrying with empty dictionary";
        spec.dictionary_path.clear();
        spec.allow_missing_dictionary = true;
        opened = openYivacyEngine(spec);
    }
    if (!opened.diagnostic.empty()) {
        FCITX_WARN() << "Yivacy engine open diagnostic: " << opened.diagnostic;
    }
    if (!opened.engine) {
        FCITX_ERROR() << "Failed to open Yivacy engine (code=" << opened.error_code
                      << ", stage=" << opened.open_stage << ")";
        // Make the next activation retry opening.
        loadedEngine_.reset();
        return;
    }
    loadedEngine_ = std::move(snapshot);
    engine_ = std::move(opened.engine);
    rerankerActive_ = opened.reranker_active;
    ++engineGeneration_;
    FCITX_INFO() << "Yivacy engine opened: dict_size="
                 << yivacy_engine_dictionary_size(engine_.get())
                 << ", reranker_active=" << (opened.reranker_active ? "true" : "false")
                 << ", octagram=" << (!spec.octagram_path.empty() ? "true" : "false")
                 << ", gen=" << engineGeneration_;
}

EngineConfigSnapshot YivacyAddon::currentEngineConfig() const {
    return {
        inspectFileSignature(locateYivacyData("yivacy/dictionary.bin")),
        *config_.octagramEnabled
            ? inspectFileSignature(locateYivacyData("yivacy/octagram.gram"))
            : FileSignature{},
        toRuntimeParameters(config_, kBuildHasReranker),
    };
}

void YivacyAddon::reloadIfDataChanged(bool checkPendingUserDb) {
    auto snapshot = currentEngineConfig();
    if (snapshot != loadedEngine_ ||
        (checkPendingUserDb && hasReadyPendingUserDb(resolveUserYivacyDir()))) {
        FCITX_INFO() << "Detected updated Yivacy dictionary/octagram/user data; reopening engine";
        openEngineFromConfig(std::move(snapshot));
    }
}

std::unique_ptr<fcitx::SimpleAction> YivacyAddon::registerToggleAction(
    fcitx::UserInterfaceManager &uiManager,
    const char *name,
    const char *shortText,
    const char *longText,
    std::function<void()> onActivated) {
    auto action = std::make_unique<fcitx::SimpleAction>();
    action->setCheckable(true);
    action->setShortText(shortText);
    action->setLongText(longText);
    if (action->registerAction(name, &uiManager)) {
        actionConnections_.emplace_back(
            action->connect<fcitx::SimpleAction::Activated>(
                [cb = std::move(onActivated)](fcitx::InputContext * /*ic*/) { cb(); }));
    }
    return action;
}

void YivacyAddon::initStatusActions() {
    if (!instance_) {
        return;
    }
    auto &uiManager = instance_->userInterfaceManager();

    openccMenu_ = std::make_unique<fcitx::Menu>();
    for (size_t i = 0; i < kOpenCCProfileCount; ++i) {
        const auto profile = static_cast<OpenCCProfileOption>(i);
        const auto &meta = openccProfileMeta(profile);
        auto action = registerToggleAction(
            uiManager, meta.actionName, meta.label, meta.label,
            [this, profile]() { setOpenCCProfile(profile); });
        if (action->id() != 0) {
            openccMenu_->addAction(action.get());
        }
        openccProfileActions_[i] = std::move(action);
    }

    openccAction_ = registerToggleAction(
        uiManager, "yivacy-opencc", "", "输出字形 / 简繁转换",
        [this]() { toggleOpenCC(); });
    openccAction_->setMenu(openccMenu_.get());

    emojiAction_ = registerToggleAction(
        uiManager, "yivacy-emoji", "表情联想", "完整词条匹配时显示 Emoji 候选",
        [this]() { toggleOption(config_.emojiEnabled); });
    symbolAction_ = registerToggleAction(
        uiManager, "yivacy-symbol", "符号联想", "完整词条匹配时显示符号候选",
        [this]() { toggleOption(config_.symbolEnabled); });
    // Prediction and punctuation are purely input-layer behaviour, so no engine reopen.
    predictionAction_ = registerToggleAction(
        uiManager, "yivacy-prediction", "联想", "上屏后联想下一个字或词",
        [this]() { toggleOption(config_.predictionEnabled, false); });

    // fcitx5-android resolves keyboard key labels by looking for a status action
    // named "punctuation"; the mapping itself comes from the punctuation addon
    // that ships with the host app.
    punctuationAction_ = registerToggleAction(
        uiManager, "punctuation", "", "中文标点",
        [this]() { toggleOption(config_.chinesePunctuation, false); });
    if (punctuationAction_->id() == 0) {
        // The official punctuation addon already owns this name, so the host
        // keeps reading its mapping and we only keep our own conversion.
        FCITX_INFO() << "punctuation action name is taken, key labels stay with the addon";
        punctuationAction_.reset();
    }

    updateActionStates(false);
}

void YivacyAddon::registerStatusActionsOnIc(fcitx::InputContext *ic) {
    if (!ic) {
        return;
    }
    auto &statusArea = ic->statusArea();
    if (openccAction_) {
        statusArea.addAction(fcitx::StatusGroup::InputMethod, openccAction_.get());
    }
    for (auto *action : toggleActions()) {
        if (action) {
            statusArea.addAction(fcitx::StatusGroup::InputMethod, action);
        }
    }
}

bool YivacyAddon::isCurrentEngineFor(fcitx::InputContext *ic) const {
    if (!instance_ || !ic) {
        return false;
    }
    const auto *entry = instance_->inputMethodEntry(ic);
    return entry && instance_->addonManager().lookupAddon(entry->addon()) == this;
}

void YivacyAddon::updateIcActions(fcitx::InputContext *ic) const {
    if (!ic) {
        return;
    }
    if (openccAction_) {
        openccAction_->update(ic);
    }
    for (const auto &sub : openccProfileActions_) {
        if (sub) {
            sub->update(ic);
        }
    }
    for (auto *action : toggleActions()) {
        if (action) {
            action->update(ic);
        }
    }
    if (isCurrentEngineFor(ic)) {
        ic->updateUserInterface(fcitx::UserInterfaceComponent::StatusArea);
    }
}

void YivacyAddon::updateActionStates(bool notifyIcs) {
    const auto profile = *config_.openccProfile;
    if (profile != OpenCCProfileOption::Unchanged) {
        lastTraditionalProfile_ = profile;
    }
    const bool traditionalActive = (profile != OpenCCProfileOption::Unchanged);
    if (openccAction_) {
        openccAction_->setChecked(traditionalActive);
        openccAction_->setIcon(traditionalActive ? "fcitx-chttrans-active"
                                                 : "fcitx-chttrans-inactive");
        openccAction_->setShortText(openccProfileMeta(profile).shortLabel);
    }
    for (size_t i = 0; i < openccProfileActions_.size(); ++i) {
        if (openccProfileActions_[i]) {
            openccProfileActions_[i]->setChecked(i == static_cast<size_t>(profile));
        }
    }
    if (emojiAction_) {
        emojiAction_->setChecked(*config_.emojiEnabled);
    }
    if (symbolAction_) {
        symbolAction_->setChecked(*config_.symbolEnabled);
    }
    if (predictionAction_) {
        predictionAction_->setChecked(*config_.predictionEnabled);
    }
    if (punctuationAction_) {
        const bool punctuationOn = *config_.chinesePunctuation;
        punctuationAction_->setChecked(punctuationOn);
        punctuationAction_->setIcon(punctuationOn ? "fcitx-punc-active"
                                                 : "fcitx-punc-inactive");
        punctuationAction_->setShortText(punctuationOn ? "全角" : "半角");
    }
    if (!notifyIcs || !instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this](fcitx::InputContext *ic) {
        updateIcActions(ic);
        return true;
    });
}

void YivacyAddon::saveConfigAndApply(bool checkEngine) {
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    applyConfig(checkEngine);
}

void YivacyAddon::setOpenCCProfile(OpenCCProfileOption profile) {
    if (*config_.openccProfile == profile) {
        return;
    }
    config_.openccProfile.setValue(profile);
    saveConfigAndApply();
}

void YivacyAddon::toggleOpenCC() {
    const auto current = *config_.openccProfile;
    const auto next = (current == OpenCCProfileOption::Unchanged)
                          ? lastTraditionalProfile_
                          : OpenCCProfileOption::Unchanged;
    setOpenCCProfile(next);
}

void YivacyAddon::toggleOption(BoolTooltipOption &option, bool checkEngine) {
    option.setValue(!*option);
    saveConfigAndApply(checkEngine);
}

void YivacyAddon::clearAllPredictionUis() {
    if (!instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this](fcitx::InputContext *ic) {
        if (auto *state = ic->propertyFor(&factory_)) {
            if (state->hasPredictions() && !state->isComposing()) {
                state->clearUi();
            }
        }
        return true;
    });
}

void YivacyAddon::setConfig(const fcitx::RawConfig &raw) {
    config_.load(raw, true);
    saveConfigAndApply();
}

void YivacyAddon::reloadConfig() {
    fcitx::readAsIni(config_, "conf/yivacy.conf");
    applyConfig();
}

void YivacyAddon::applyConfig(bool checkEngine) {
    if (checkEngine) {
        reloadIfDataChanged();
    }
    if (!*config_.predictionEnabled) {
        clearAllPredictionUis();
    }
    updateActionStates();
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
    reloadIfDataChanged(true);
    auto *ic = event.inputContext();
    registerStatusActionsOnIc(ic);
    updateIcActions(ic);
    if (auto *state = ic->propertyFor(&factory_)) {
        state->ensureSession();
        syncSurroundingText(ic);
    }
}

void YivacyAddon::deactivate(const fcitx::InputMethodEntry &entry,
                             fcitx::InputContextEvent &event) {
    auto *ic = event.inputContext();
    // Android can cycle focus after an app has replaced the composing range.
    // Direct IM selection uses Other. Capability changes are editor-driven.
    if (event.type() == fcitx::EventType::InputContextSwitchInputMethod &&
        static_cast<fcitx::InputContextSwitchInputMethodEvent &>(event).reason() !=
            fcitx::InputMethodSwitchedReason::CapabilityChanged) {
        if (auto *state = ic->propertyFor(&factory_)) {
            state->commitInterrupted();
        }
    }
    reset(entry, event);
    save();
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

void YivacyAddon::scheduleCandidateQuery(YivacyState *state) {
    if (!state || !worker_) {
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

    worker_->submit({state->issueTicket(), QueryPtr(rawQuery)});
}

void YivacyAddon::onWorkerResult(QueryTicket ticket,
                                 uint32_t statusCode,
                                 QueryResultPtr result) {
    if (!instance_ || statusCode != YIVACY_OK || !result) {
        return;
    }

    // Wrap QueryResultPtr in shared_ptr so the std::function task is copyable,
    // releasing ownership on the main event thread directly into apply_query.
    auto holder = std::make_shared<QueryResultPtr>(std::move(result));
    auto alive = alive_;
    instance_->eventDispatcher().schedule([this, alive, ticket, holder]() {
        QueryResultPtr localResult = std::move(*holder);
        if (!alive || !alive->load(std::memory_order_acquire) || !localResult) {
            return;
        }
        if (!instance_ || ticket.engine_generation != engineGeneration_) {
            return;
        }

        YivacyState *targetState = nullptr;
        instance_->inputContextManager().foreach(
            [this, &ticket, &targetState](fcitx::InputContext *ic) {
                if (auto *state = ic->propertyFor(&factory_); state && state->accepts(ticket)) {
                    targetState = state;
                    return false;
                }
                return true;
            });

        if (!targetState) {
            return;
        }

        bool applied = false;
        YivacySnapshot *rawSnap = nullptr;
        const uint32_t rc = yivacy_session_apply_query(
            targetState->session(), localResult.release(), &applied, &rawSnap);
        SnapshotPtr snap(rawSnap);
        if (rc == YIVACY_OK && applied && snap) {
            targetState->renderSnapshot(yivacy_snapshot_view(snap.get()), true);
        }
    });
}

void YivacyAddon::syncSurroundingText(fcitx::InputContext *ic) {
    if (!isCurrentEngineFor(ic)) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    if (!state || state->isComposing()) {
        return;
    }
    state->syncSurroundingText();
}

void YivacyState::syncSurroundingText() {
    YivacySession *session = ensureSession();
    if (!session) {
        return;
    }
    const auto flags = ic_->capabilityFlags();
    if (flags.testAny(fcitx::CapabilityFlag::PasswordOrSensitive)) {
        surrounding_ = {};
        yivacy_session_set_left_context(session, "");
        return;
    }
    if (!flags.test(fcitx::CapabilityFlag::SurroundingText)) {
        return;
    }
    const auto &text = ic_->surroundingText();
    if (!text.isValid()) {
        surrounding_ = {};
        yivacy_session_set_left_context(session, "");
        return;
    }
    surrounding_.sync(session, extractSurroundingPrefix(text, SurroundingContext::maxChars),
                      text.cursor() != text.anchor());
}

void YivacyState::commitExternal(const std::string &text) {
    // Direct commits bypass session learning and must break the previous pair.
    surrounding_ = {};
    yivacy_session_set_left_context(session_.get(), "");
    ic_->commitString(text);
}

void YivacyAddon::runCandidateAction(fcitx::InputContext *ic, uint32_t id, auto operation,
                                      auto value, const char *description) {
    if (!ic || !learningStore_) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    auto *session = state ? state->ensureSession() : nullptr;
    if (!session) {
        return;
    }
    const uint32_t rc = operation(session, id, value, nullptr);
    if (rc != YIVACY_OK) {
        FCITX_WARN() << description << value << " code=" << rc;
        return;
    }
    scheduleCandidateQuery(state);
}

void YivacyAddon::applyCandidateAction(fcitx::InputContext *ic,
                                       uint32_t candidateId,
                                       uint32_t action) {
    runCandidateAction(ic, candidateId, yivacy_session_candidate_action, action,
                       "yivacy_session_candidate_action failed: action=");
}

void YivacyAddon::adjustCandidateCount(fcitx::InputContext *ic,
                                       uint32_t candidateId,
                                       int64_t delta) {
    runCandidateAction(ic, candidateId, yivacy_session_candidate_adjust_count, delta,
                       "yivacy_session_candidate_adjust_count failed: delta=");
}

void YivacyAddon::requestPredictions(fcitx::InputContext *ic, std::string context) {
    if (!predictForContext(ic, std::move(context))) {
        clearPredictionUi(ic);
    }
}

void YivacyAddon::selectPrediction(fcitx::InputContext *ic, const fcitx::CandidateWord &word) {
    if (!ic || !canPredict()) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    if (!state || state->isComposing()) {
        return;
    }
    const auto candidateList = ic->inputPanel().candidateList();
    const auto *predictions = dynamic_cast<const YivacyPredictionList *>(candidateList.get());
    if (!predictions) {
        return;
    }
    // A delayed selection must not commit a word from a previous prediction list.
    for (int i = 0; i < predictions->size(); ++i) {
        if (&predictions->candidate(i) != &word) {
            continue;
        }
        const std::string text = word.text().toString();
        auto context = predictions->context() + text;
        ic->inputPanel().setCandidateList(nullptr);
        state->commitExternal(text);
        if (!predictForContext(ic, std::move(context))) {
            ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        }
        return;
    }
}

bool YivacyAddon::predictForContext(fcitx::InputContext *ic, std::string context) {
    if (!canPredict() || context.empty()) {
        return false;
    }
    YivacyPrediction *raw = nullptr;
    const uint32_t rc =
        yivacy_engine_predict_next(engine_.get(), context.c_str(), 5, &raw);
    PredictionPtr prediction(raw);
    if (rc != YIVACY_OK || !prediction) {
        return false;
    }

    const auto *view = yivacy_prediction_view(prediction.get());
    if (!view || !view->predictions) {
        return false;
    }
    auto candidateList = makeCandidateList<YivacyPredictionList>(std::move(context));
    for (size_t i = 0; i < view->count; ++i) {
        const char *text = view->predictions[i].text;
        if (text && text[0] != '\0') {
            candidateList->append<YivacyPredictionWord>(this, text);
        }
    }
    if (candidateList->empty()) {
        return false;
    }
    ic->inputPanel().setCandidateList(std::move(candidateList));
    ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
    return true;
}

void YivacyAddon::clearPredictionUi(fcitx::InputContext *ic) {
    if (dynamic_cast<const YivacyPredictionList *>(ic->inputPanel().candidateList().get())) {
        ic->inputPanel().setCandidateList(nullptr);
        ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
    }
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

    const auto before = captureSessionSnapshot(session);
    if (!before) {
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
    if (stillComposing) {
        state->recordSelection(*yivacy_snapshot_view(before.get()), candidateId);
    }
    state->renderSnapshot(view, !stillComposing);
    if (stillComposing) {
        scheduleCandidateQuery(state);
    }
}

void YivacyAddon::cancelComposition(YivacyState *state) {
    yivacy_session_cancel_query(state->session());
    YivacySnapshot *raw = nullptr;
    if (yivacy_session_cancel(state->session(), &raw) == YIVACY_OK && raw) {
        SnapshotPtr snap(raw);
        state->renderSnapshot(yivacy_snapshot_view(snap.get()), true);
    } else {
        state->clearUi();
    }
}

void YivacyAddon::applyEditAndSchedule(YivacyState *state,
                                       YivacySnapshot *rawSnapshot,
                                       uint32_t statusCode) {
    SnapshotPtr snap(rawSnapshot);
    if (statusCode != YIVACY_OK || !snap) {
        return;
    }
    const auto *view = yivacy_snapshot_view(snap.get());
    const bool stillActive = view && view->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    state->renderSnapshot(view, !stillActive || view->candidates_changed);
    if (stillActive && !view->candidates_current) {
        scheduleCandidateQuery(state);
    }
}

void YivacyAddon::moveCompositionCursor(YivacyState *state, int32_t delta) {
    YivacySnapshot *raw = nullptr;
    const uint32_t rc = yivacy_session_edit_move_cursor(state->session(), delta, &raw);
    applyEditAndSchedule(state, raw, rc);
}

bool YivacyAddon::handleComposingKey(fcitx::InputContext *ic,
                                     YivacyState *state,
                                     YivacySession *session,
                                     const fcitx::Key &key,
                                     const YivacySnapshotView &curView,
                                     fcitx::CandidateList *candidateList,
                                     bool inExtensionMode) {
    if (key.check(FcitxKey_Escape)) {
        cancelComposition(state);
        return true;
    }
    if (key.check(FcitxKey_BackSpace)) {
        YivacySnapshot *raw = nullptr;
        const uint32_t rc = yivacy_session_edit_backspace(session, &raw);
        // Backspace restores all locked segments to raw input in one edit.
        if (rc == YIVACY_OK) {
            state->clearSelection();
        }
        applyEditAndSchedule(state, raw, rc);
        return true;
    }
    if (key.check(FcitxKey_Delete)) {
        YivacySnapshot *raw = nullptr;
        const uint32_t rc = yivacy_session_edit_delete(session, &raw);
        applyEditAndSchedule(state, raw, rc);
        return true;
    }
    if (key.check(FcitxKey_Home) || key.check(FcitxKey_End)) {
        const int target = key.check(FcitxKey_Home) ? 0 : std::numeric_limits<int>::max();
        const int32_t delta =
            computePreeditCursorDelta(curView.preedit, curView.cursor_utf8_bytes, target);
        if (delta != 0) {
            moveCompositionCursor(state, delta);
        }
        return true;
    }
    if (key.check(FcitxKey_Left) || key.check(FcitxKey_Right)) {
        moveCompositionCursor(state, key.check(FcitxKey_Left) ? -1 : 1);
        return true;
    }
    if (key.check(FcitxKey_Return) || key.check(FcitxKey_KP_Enter)) {
        if (curView.preedit && curView.preedit[0] != '\0') {
            state->commitExternal(curView.preedit);
        }
        cancelComposition(state);
        return true;
    }
    return handleCandidateListKey(ic, key, candidateList, inExtensionMode, state);
}

bool YivacyAddon::handleChinesePunctuationKey(YivacyState *state,
                                              const fcitx::Key &key,
                                              uint32_t cp,
                                              bool composing,
                                              fcitx::KeyEvent &keyEvent) {
    const QuoteKind quote = quoteKind(key.sym());
    // While composing, the apostrophe stays the pinyin syllable separator.
    if (quote == QuoteKind::Double || (quote == QuoteKind::Single && !composing)) {
        if (composing) {
            commitComposition(state);
        }
        state->commitExternal(
            quotePunctuation(quote, state->takeQuoteClosing(quote == QuoteKind::Single)));
        keyEvent.filterAndAccept();
        return true;
    }
    if (const char *punct =
            chinesePunctuation(key.sym(), key.states().test(fcitx::KeyState::Shift))) {
        if (composing) {
            commitComposition(state);
        }
        state->commitExternal(punct);
        keyEvent.filterAndAccept();
        return true;
    }
    if (composing && cp >= 0x20 && cp != 0x7F && !isComposingInputChar(cp)) {
        // Not part of the Chinese punctuation set: keep the character as the
        // client sends it, but end the composition so no preedit is left.
        commitComposition(state);
        return true;
    }
    return false;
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

    const auto curSnap = captureSessionSnapshot(session);
    const auto *curView = yivacy_snapshot_view(curSnap.get());
    if (!curView) {
        return;
    }

    const bool composing = curView->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    const auto candidateList = ic->inputPanel().candidateList();
    const bool inExtensionMode = startsWithExtensionPrefix(curView->preedit);

    if (!composing && dynamic_cast<YivacyPredictionList *>(candidateList.get())) {
        if (key.sym() >= FcitxKey_1 && key.sym() <= FcitxKey_9) {
            const int index = key.sym() - FcitxKey_1;
            if (index < candidateList->size()) {
                keyEvent.filterAndAccept();
                candidateList->candidate(index).select(ic);
                return;
            }
        }
        clearPredictionUi(ic);
        if (key.check(FcitxKey_BackSpace)) {
            keyEvent.filterAndAccept();
            return;
        }
    }

    if (composing &&
        handleComposingKey(ic, state, session, key, *curView, candidateList.get(), inExtensionMode)) {
        keyEvent.filterAndAccept();
        return;
    }

    const uint32_t cp = fcitx::Key::keySymToUnicode(key.sym());

    // Outside uu extension modes no symbol enters the input code: the composition
    // is committed first, then the symbol goes straight to the client.
    if (!inExtensionMode && *config_.chinesePunctuation &&
        handleChinesePunctuationKey(state, key, cp, composing, keyEvent)) {
        return;
    }

    const bool acceptChar =
        composing ? isComposingInputChar(cp, inExtensionMode) : (cp >= 'a' && cp <= 'z');
    if (!acceptChar) {
        return;
    }

    const uint32_t normalized = (cp >= 'A' && cp <= 'Z') ? (cp - 'A' + 'a') : cp;
    YivacySnapshot *raw = nullptr;
    const uint32_t rc = yivacy_session_edit_char(session, normalized, &raw);
    if (rc == YIVACY_OK && raw) {
        applyEditAndSchedule(state, raw, rc);
        keyEvent.filterAndAccept();
    }
}

std::string YivacyAddon::subMode(const fcitx::InputMethodEntry & /*entry*/,
                                 fcitx::InputContext & /*ic*/) {
    return openccProfileMeta(*config_.openccProfile).shortLabel;
}

std::string YivacyAddon::subModeIconImpl(const fcitx::InputMethodEntry &entry,
                                         fcitx::InputContext & /*ic*/) {
    if (*config_.openccProfile != OpenCCProfileOption::Unchanged) {
        return "fcitx-chttrans-active";
    }
    return entry.icon().empty() ? "fcitx-pinyin" : entry.icon();
}

std::string YivacyAddon::subModeLabelImpl(const fcitx::InputMethodEntry & /*entry*/,
                                          fcitx::InputContext & /*ic*/) {
    return openccProfileMeta(*config_.openccProfile).shortLabel;
}

void YivacyAddon::invokeActionImpl(const fcitx::InputMethodEntry &entry,
                                   fcitx::InvokeActionEvent &event) {
    auto *ic = event.inputContext();
    auto *state = ic ? ic->propertyFor(&factory_) : nullptr;
    if (!ic || !state || !state->isComposing()) {
        return;
    }
    const int cursor = event.cursor();
    if (event.action() != fcitx::InvokeActionEvent::Action::LeftClick || cursor < 0) {
        fcitx::InputMethodEngineV3::invokeActionImpl(entry, event);
        return;
    }

    YivacySession *session = state->ensureSession();
    const auto curSnap = captureSessionSnapshot(session);
    const auto *curView = yivacy_snapshot_view(curSnap.get());
    if (!curView || curView->status == YIVACY_SNAPSHOT_STATUS_IDLE || !curView->preedit ||
        curView->preedit[0] == '\0') {
        return;
    }

    const int32_t delta =
        computePreeditCursorDelta(curView->preedit, curView->cursor_utf8_bytes, cursor);
    if (delta != 0) {
        moveCompositionCursor(state, delta);
    }
    event.filter();
}

} // namespace yivacy

FCITX_ADDON_FACTORY(yivacy::YivacyAddonFactory);
