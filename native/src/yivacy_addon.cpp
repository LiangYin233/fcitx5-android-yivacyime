#include "yivacy_addon.h"

#include "yivacy_punctuation.h"

#include <algorithm>
#include <chrono>
#include <filesystem>
#include <limits>

#include <dlfcn.h>

#include <fcitx-config/iniparser.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/key.h>
#include <fcitx-utils/keysym.h>
#include <fcitx-utils/log.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx-utils/utf8.h>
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

SnapshotPtr captureSessionSnapshot(YivacySession *session,
                                   const YivacySnapshotView **viewOut) {
    *viewOut = nullptr;
    if (!session) {
        return nullptr;
    }
    YivacySnapshot *raw = nullptr;
    if (yivacy_session_snapshot(session, &raw) != YIVACY_OK || !raw) {
        return nullptr;
    }
    SnapshotPtr snap(raw);
    *viewOut = yivacy_snapshot_view(snap.get());
    if (!*viewOut) {
        return nullptr;
    }
    return snap;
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

bool isComposingInputChar(uint32_t cp) {
    if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') ||
        (cp >= '0' && cp <= '9')) {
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
        state->renderSnapshot(snap.get(), true);
    }
}

bool handleCandidateListKey(fcitx::InputContext *ic,
                            const fcitx::Key &key,
                            const std::shared_ptr<fcitx::CandidateList> &candidateList,
                            bool inExtensionMode) {
    if (!candidateList || candidateList->empty()) {
        return false;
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
    if (!inExtensionMode && key.isDigit()) {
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

std::filesystem::path locateYivacyData(const char *relPath) {
    return fcitx::StandardPaths::global().locate(fcitx::StandardPathsType::PkgData, relPath);
}

FileSignature inspectFileSignature(const std::filesystem::path &path) {
    FileSignature sig;
    if (path.empty()) {
        return sig;
    }
    std::error_code ec;
    if (!std::filesystem::exists(path, ec) || !std::filesystem::is_regular_file(path, ec)) {
        return sig;
    }
    sig.exists = true;
    sig.path = path.string();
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

bool hasReadyPendingUserDb(const std::filesystem::path &userYivacyDir) {
    if (userYivacyDir.empty()) {
        return false;
    }
    const auto pendingPath = userYivacyDir / "user.db.pending";
    std::error_code ec;
    if (!std::filesystem::exists(pendingPath, ec) ||
        !std::filesystem::is_regular_file(pendingPath, ec)) {
        return false;
    }
    const auto size = std::filesystem::file_size(pendingPath, ec);
    return !ec && size >= 100;
}

void applyPendingUserDb(const std::filesystem::path &userYivacyDir) {
    if (!hasReadyPendingUserDb(userYivacyDir)) {
        return;
    }
    const auto pendingPath = userYivacyDir / "user.db.pending";
    const auto dbPath = userYivacyDir / "user.db";
    std::error_code ec;
    std::filesystem::remove(userYivacyDir / "user.db-wal", ec);
    std::filesystem::remove(userYivacyDir / "user.db-shm", ec);
    std::filesystem::remove(dbPath, ec);
    std::filesystem::rename(pendingPath, dbPath, ec);
    if (ec) {
        FCITX_WARN() << "Failed to apply pending Yivacy user dictionary database: "
                     << ec.message();
    } else {
        FCITX_INFO() << "Applied pending Yivacy user dictionary database: " << dbPath.string();
    }
}

const char *kOpenCCActionNames[kOpenCCProfileCount] = {
    "yivacy-opencc-unchanged",
    "yivacy-opencc-s2t",
    "yivacy-opencc-s2tw",
    "yivacy-opencc-s2twp",
    "yivacy-opencc-s2hk",
    "yivacy-opencc-s2hkp",
};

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
    YivacyPredictionWord(YivacyAddon *addon, std::string text)
        : fcitx::CandidateWord(fcitx::Text(text)), addon_(addon), text_(std::move(text)) {}

    void select(fcitx::InputContext *inputContext) const override {
        if (addon_ && inputContext) {
            addon_->selectPrediction(inputContext, text_);
        }
    }

private:
    YivacyAddon *addon_;
    std::string text_;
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
        actions.push_back(makeAction(0, "屏蔽候选"));
        actions.push_back(makeAction(1, pinned ? "取消置顶候选" : "置顶候选"));
        actions.push_back(makeAction(3, "提高词频"));
        actions.push_back(makeAction(4, "降低词频"));
        if ((word->attributesMask() & YIVACY_CANDIDATE_ATTR_USER) != 0) {
            actions.push_back(makeAction(2, "删除用户词"));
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
        case 0:
            action = YIVACY_CANDIDATE_ACTION_BLOCK;
            break;
        case 1:
            action = YIVACY_CANDIDATE_ACTION_PIN;
            break;
        case 2:
            if ((word->attributesMask() & YIVACY_CANDIDATE_ATTR_USER) == 0) {
                return;
            }
            action = YIVACY_CANDIDATE_ACTION_DELETE_USER_ENTRY;
            break;
        case 3:
            addon_->adjustCandidateCount(ic_, word->candidateId(), 1);
            return;
        case 4:
            addon_->adjustCandidateCount(ic_, word->candidateId(), -1);
            return;
        default:
            return;
        }
        addon_->applyCandidateAction(ic_, word->candidateId(), action);
    }

private:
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
        if (!word || word->code().empty() ||
            (word->attributesMask() & YIVACY_CANDIDATE_ATTR_CORRECTION) != 0 ||
            word->source() == YIVACY_CANDIDATE_SOURCE_GENERATED) {
            return nullptr;
        }
        return word;
    }

    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
};

} // namespace

YivacyCandidateWord::YivacyCandidateWord(YivacyAddon *addon,
                                         uint32_t candidateId,
                                         std::string text,
                                         std::string code,
                                         uint32_t attributesMask,
                                         uint32_t source,
                                         const char *annotation)
    : fcitx::CandidateWord(fcitx::Text(std::move(text))),
      addon_(addon),
      candidateId_(candidateId),
      code_(std::move(code)),
      attributesMask_(attributesMask),
      source_(source) {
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

void YivacyState::commitInterrupted() {
    if (!ic_ || !composing_ || !addon_) {
        return;
    }
    const auto mode = *addon_->config().interruptCommit;
    if (mode == InterruptCommitOption::None) {
        return;
    }
    // Fcitx5 core already commits clientPreedit on focus-out for clients
    // without ClientUnfocusCommit.
    if (!ic_->hasFocus() &&
        !ic_->capabilityFlags().test(fcitx::CapabilityFlag::ClientUnfocusCommit)) {
        return;
    }
    auto &panel = ic_->inputPanel();
    std::string text;
    if (mode == InterruptCommitOption::FirstCandidate && candidatesCurrent_) {
        if (const auto *list =
                dynamic_cast<const fcitx::CommonCandidateList *>(panel.candidateList().get());
            list && list->totalSize() > 0) {
            text = list->candidateFromAll(0).text().toString();
        }
    }
    if (text.empty()) {
        text = panel.clientPreedit().toStringForCommit();
        if (text.empty()) {
            text = panel.preedit().toStringForCommit();
        }
    }
    if (!text.empty()) {
        ic_->commitString(text);
    }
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
    composing_ = false;
    session_.reset();
    engineGeneration_ = 0;
    sessionToken_ = 0;
}

void YivacyState::clearUi() {
    composing_ = false;
    clearPredictionState();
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
        const std::string committed =
            (view->committed.has_commit && view->committed.text) ? view->committed.text : "";
        clearUi();
        if (addon_ && !committed.empty()) {
            addon_->requestPredictions(ic_, committed);
        }
        return;
    }
    composing_ = true;
    candidatesCurrent_ = view->candidates_current;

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
                const std::string comment = addon_
                    ? formatCandidateComment(cand, *addon_->config().candidateTags)
                    : (cand.annotation ? cand.annotation : "");
                candidateList->append<YivacyCandidateWord>(
                    addon_, cand.id, cand.text ? cand.text : "",
                    cand.code ? cand.code : "", cand.attributes_mask, cand.source,
                    comment.empty() ? nullptr : comment.c_str());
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

    openEngineFromConfig();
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

void YivacyAddon::destroyAllSessions() {
    if (!instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this](fcitx::InputContext *ic) {
        if (auto *state = ic->propertyFor(&factory_)) {
            const bool hadUi = state->isComposing() || state->hasPredictions();
            state->destroySession();
            if (hadUi) {
                state->clearUi();
            }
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
    const auto userYivacyDir = resolveUserYivacyDir();
    if (!userYivacyDir.empty()) {
        applyPendingUserDb(userYivacyDir);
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

    const auto dictPath = locateYivacyData("yivacy/dictionary.bin");
    const auto octagramPath =
        *config_.octagramEnabled ? locateYivacyData("yivacy/octagram.gram") : std::filesystem::path{};
    const auto emojiPath = locateYivacyData("yivacy/emoji.json");
    const auto symbolPath = locateYivacyData("yivacy/symbol.json");

    loadedEngine_ = currentEngineConfig();

    EngineOpenSpec spec;
    spec.dictionary_path = dictPath.string();
    spec.allow_missing_dictionary = dictPath.empty();
    if (dictPath.empty()) {
        FCITX_WARN() << "yivacy/dictionary.bin not found in PkgData; opening empty dictionary";
    }
    if (!octagramPath.empty()) {
        spec.octagram_path = octagramPath.string();
    }
    if (!emojiPath.empty()) {
        spec.emoji_overrides_path = emojiPath.string();
    }
    if (!symbolPath.empty()) {
        spec.symbol_overrides_path = symbolPath.string();
    }

#if YIVACY_ENABLE_RERANKER
    spec.reranker_dir = resolveRerankerDir();
    spec.ort_dylib_path = resolveSiblingOrtLibraryPath();
#endif

    spec.params = loadedEngine_->params;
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
    engine_ = std::move(opened.engine);
    rerankerActive_ = opened.reranker_active;
    ++engineGeneration_;
    FCITX_INFO() << "Yivacy engine opened: dict_size="
                 << yivacy_engine_dictionary_size(engine_.get())
                 << ", reranker_active=" << (opened.reranker_active ? "true" : "false")
                 << ", octagram=" << (!spec.octagram_path.empty() ? "true" : "false")
                 << ", gen=" << engineGeneration_;
}

LoadedEngineConfig YivacyAddon::currentEngineConfig() const {
    return {
        inspectFileSignature(locateYivacyData("yivacy/dictionary.bin")),
        *config_.octagramEnabled
            ? inspectFileSignature(locateYivacyData("yivacy/octagram.gram"))
            : FileSignature{},
        toRuntimeParameters(config_, kBuildHasReranker),
    };
}

void YivacyAddon::reloadIfDataChanged() {
    if (currentEngineConfig() != loadedEngine_ ||
        hasReadyPendingUserDb(resolveUserYivacyDir())) {
        FCITX_INFO() << "Detected updated Yivacy dictionary/octagram/user data; reopening engine";
        openEngineFromConfig();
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
            uiManager, kOpenCCActionNames[i], meta.label, meta.label,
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
        [this]() { toggleEmoji(); });
    symbolAction_ = registerToggleAction(
        uiManager, "yivacy-symbol", "符号联想", "完整词条匹配时显示符号候选",
        [this]() { toggleSymbol(); });
    predictionAction_ = registerToggleAction(
        uiManager, "yivacy-prediction", "联想", "上屏完成后预测下一个字",
        [this]() { togglePrediction(); });

    // fcitx5-android resolves keyboard key labels by looking for a status action
    // named "punctuation"; the mapping itself comes from the punctuation addon
    // that ships with the host app.
    punctuationAction_ = registerToggleAction(
        uiManager, "punctuation", "", "中文标点",
        [this]() { toggleChinesePunctuation(); });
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
    if (emojiAction_) {
        statusArea.addAction(fcitx::StatusGroup::InputMethod, emojiAction_.get());
    }
    if (symbolAction_) {
        statusArea.addAction(fcitx::StatusGroup::InputMethod, symbolAction_.get());
    }
    if (predictionAction_) {
        statusArea.addAction(fcitx::StatusGroup::InputMethod, predictionAction_.get());
    }
    if (punctuationAction_) {
        statusArea.addAction(fcitx::StatusGroup::InputMethod, punctuationAction_.get());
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
    if (emojiAction_) {
        emojiAction_->update(ic);
    }
    if (symbolAction_) {
        symbolAction_->update(ic);
    }
    if (predictionAction_) {
        predictionAction_->update(ic);
    }
    if (punctuationAction_) {
        punctuationAction_->update(ic);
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

void YivacyAddon::saveConfigAndReopen() {
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    openEngineFromConfig();
    updateActionStates();
}

void YivacyAddon::setOpenCCProfile(OpenCCProfileOption profile) {
    if (*config_.openccProfile == profile) {
        return;
    }
    config_.openccProfile.setValue(profile);
    saveConfigAndReopen();
}

void YivacyAddon::toggleOpenCC() {
    const auto current = *config_.openccProfile;
    const auto next = (current == OpenCCProfileOption::Unchanged)
                          ? lastTraditionalProfile_
                          : OpenCCProfileOption::Unchanged;
    setOpenCCProfile(next);
}

void YivacyAddon::toggleEmoji() {
    config_.emojiEnabled.setValue(!*config_.emojiEnabled);
    saveConfigAndReopen();
}

void YivacyAddon::toggleSymbol() {
    config_.symbolEnabled.setValue(!*config_.symbolEnabled);
    saveConfigAndReopen();
}

void YivacyAddon::togglePrediction() {
    // Purely input-layer behaviour, so no engine reopen and no session teardown.
    config_.predictionEnabled.setValue(!*config_.predictionEnabled);
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    if (!*config_.predictionEnabled) {
        clearAllPredictionUis();
    }
    updateActionStates();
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

void YivacyAddon::toggleChinesePunctuation() {
    // Purely input-layer behaviour, so no engine reopen and no session teardown.
    config_.chinesePunctuation.setValue(!*config_.chinesePunctuation);
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    updateActionStates();
}

void YivacyAddon::setConfig(const fcitx::RawConfig &raw) {
    config_.load(raw, true);
    fcitx::safeSaveAsIni(config_, "conf/yivacy.conf");
    applyConfig();
}

void YivacyAddon::reloadConfig() {
    fcitx::readAsIni(config_, "conf/yivacy.conf");
    applyConfig();
}

void YivacyAddon::applyConfig() {
    if (currentEngineConfig() != loadedEngine_) {
        openEngineFromConfig();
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
    reloadIfDataChanged();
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
    if (auto *state = ic->propertyFor(&factory_)) {
        state->commitInterrupted();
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

    CandidateWorker::Job job;
    job.ticket = state->issueTicket();
    job.query = rawQuery;
    worker_->submit(job);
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
                if (auto *state = ic->propertyFor(&factory_)) {
                    if (state->sessionToken() == ticket.session_token) {
                        targetState = state;
                        return false;
                    }
                }
                return true;
            });

        if (!targetState || !targetState->isLatest(ticket)) {
            return;
        }

        bool applied = false;
        YivacySnapshot *rawSnap = nullptr;
        const uint32_t rc = yivacy_session_apply_query(
            targetState->session(), localResult.release(), &applied, &rawSnap);
        SnapshotPtr snap(rawSnap);
        if (rc == YIVACY_OK && applied && snap) {
            targetState->renderSnapshot(snap.get(), true);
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
    YivacySession *session = state->ensureSession();
    if (!session) {
        return;
    }
    const auto flags = ic->capabilityFlags();
    if (flags.testAny(fcitx::CapabilityFlag::PasswordOrSensitive)) {
        yivacy_session_set_left_context(session, "");
        return;
    }
    if (!flags.test(fcitx::CapabilityFlag::SurroundingText)) {
        return;
    }
    if (!ic->surroundingText().isValid()) {
        yivacy_session_set_left_context(session, "");
        return;
    }
    const std::string prefix = extractSurroundingPrefix(ic->surroundingText(), 64);
    yivacy_session_set_left_context(session, prefix.c_str());
}

void YivacyAddon::applyCandidateAction(fcitx::InputContext *ic,
                                       uint32_t candidateId,
                                       uint32_t action) {
    if (!ic || !learningStore_) {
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
    YivacyCandidateActionResult *rawResult = nullptr;
    const uint32_t rc =
        yivacy_session_candidate_action(session, candidateId, action, &rawResult);
    if (rawResult) {
        yivacy_candidate_action_result_destroy(rawResult);
    }
    if (rc != YIVACY_OK) {
        FCITX_WARN() << "yivacy_session_candidate_action failed: action=" << action
                     << " code=" << rc;
        return;
    }
    scheduleCandidateQuery(state);
}

void YivacyAddon::adjustCandidateCount(fcitx::InputContext *ic,
                                       uint32_t candidateId,
                                       int64_t delta) {
    if (!ic || !learningStore_) {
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
    YivacyCandidateActionResult *rawResult = nullptr;
    const uint32_t rc =
        yivacy_session_candidate_adjust_count(session, candidateId, delta, &rawResult);
    if (rawResult) {
        yivacy_candidate_action_result_destroy(rawResult);
    }
    if (rc != YIVACY_OK) {
        FCITX_WARN() << "yivacy_session_candidate_adjust_count failed: delta=" << delta
                     << " code=" << rc;
        return;
    }
    scheduleCandidateQuery(state);
}

void YivacyAddon::requestPredictions(fcitx::InputContext *ic,
                                     const std::string &committedSuffix) {
    if (!ic) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    if (!state) {
        return;
    }
    std::string context;
    const auto flags = ic->capabilityFlags();
    if (!flags.testAny(fcitx::CapabilityFlag::PasswordOrSensitive) &&
        flags.test(fcitx::CapabilityFlag::SurroundingText) &&
        ic->surroundingText().isValid()) {
        context = extractSurroundingPrefix(ic->surroundingText(), 64);
    }
    context += committedSuffix;
    predictForContext(ic, state, context);
}

void YivacyAddon::selectPrediction(fcitx::InputContext *ic, const std::string &text) {
    if (!ic || text.empty()) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    if (!state) {
        return;
    }
    const std::string context = state->predictionContext() + text;
    state->clearPredictionState();
    ic->commitString(text);
    predictForContext(ic, state, context);
}

void YivacyAddon::predictForContext(fcitx::InputContext *ic,
                                    YivacyState *state,
                                    const std::string &context) {
    if (!ic || !state) {
        return;
    }
    if (!canPredict() || context.empty()) {
        clearPredictionUi(ic, state);
        return;
    }
    YivacyPrediction *raw = nullptr;
    const uint32_t rc =
        yivacy_engine_predict_next(engine_.get(), context.c_str(), 5, &raw);
    PredictionPtr prediction(raw);
    if (rc != YIVACY_OK || !prediction) {
        clearPredictionUi(ic, state);
        return;
    }
    const YivacyPredictionListView *view = yivacy_prediction_view(prediction.get());
    std::vector<std::string> texts;
    if (view && view->predictions) {
        for (size_t i = 0; i < view->count; ++i) {
            const char *text = view->predictions[i].text;
            if (text && text[0] != '\0') {
                texts.emplace_back(text);
            }
        }
    }
    if (texts.empty()) {
        clearPredictionUi(ic, state);
        return;
    }
    state->setPredictions(std::move(texts), context);

    auto candidateList = std::make_unique<fcitx::CommonCandidateList>();
    candidateList->setPageSize(9);
    candidateList->setSelectionKey(fcitx::Key::keyListFromString("1 2 3 4 5 6 7 8 9"));
    candidateList->setLayoutHint(fcitx::CandidateLayoutHint::Horizontal);
    candidateList->setCursorIncludeUnselected(false);
    for (const auto &text : state->predictions()) {
        candidateList->append<YivacyPredictionWord>(this, text);
    }
    ic->inputPanel().setCandidateList(std::move(candidateList));
    ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

void YivacyAddon::clearPredictionUi(fcitx::InputContext *ic, YivacyState *state) {
    if (!state || !state->hasPredictions()) {
        return;
    }
    state->clearPredictionState();
    if (ic && !state->isComposing()) {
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
        scheduleCandidateQuery(state);
    }
}

void YivacyAddon::cancelComposition(YivacyState *state) {
    yivacy_session_cancel_query(state->session());
    YivacySnapshot *raw = nullptr;
    if (yivacy_session_cancel(state->session(), &raw) == YIVACY_OK && raw) {
        SnapshotPtr snap(raw);
        state->renderSnapshot(snap.get(), true);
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
    state->renderSnapshot(snap.get(), !stillActive || view->candidates_changed);
    if (stillActive && !view->candidates_current) {
        scheduleCandidateQuery(state);
    }
}

void YivacyAddon::moveCompositionCursor(YivacyState *state, int32_t delta) {
    YivacySnapshot *raw = nullptr;
    const uint32_t rc = yivacy_session_edit_move_cursor(state->session(), delta, &raw);
    applyEditAndSchedule(state, raw, rc);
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

    const YivacySnapshotView *curView = nullptr;
    SnapshotPtr curSnap = captureSessionSnapshot(session, &curView);
    if (!curSnap) {
        return;
    }

    const bool composing = curView->status != YIVACY_SNAPSHOT_STATUS_IDLE;
    const auto candidateList = ic->inputPanel().candidateList();
    const bool inExtensionMode = startsWithExtensionPrefix(curView->preedit);

    if (!composing && state->hasPredictions()) {
        const auto &predictions = state->predictions();
        if (key.sym() >= FcitxKey_1 && key.sym() <= FcitxKey_9) {
            const size_t index = static_cast<size_t>(key.sym() - FcitxKey_1);
            if (index < predictions.size()) {
                const std::string text = predictions[index];
                keyEvent.filterAndAccept();
                selectPrediction(ic, text);
                return;
            }
        }
        // Any other key drops the idle predictions before normal processing.
        clearPredictionUi(ic, state);
    }

    if (composing) {
        if (key.check(FcitxKey_Escape)) {
            cancelComposition(state);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_BackSpace)) {
            YivacySnapshot *raw = nullptr;
            const uint32_t rc = yivacy_session_edit_backspace(session, &raw);
            applyEditAndSchedule(state, raw, rc);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Delete)) {
            YivacySnapshot *raw = nullptr;
            const uint32_t rc = yivacy_session_edit_delete(session, &raw);
            applyEditAndSchedule(state, raw, rc);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Home) || key.check(FcitxKey_End)) {
            const int target = key.check(FcitxKey_Home) ? 0 : std::numeric_limits<int>::max();
            const int32_t delta =
                computePreeditCursorDelta(curView->preedit, curView->cursor_utf8_bytes, target);
            if (delta != 0) {
                moveCompositionCursor(state, delta);
            }
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Tab) || key.check(FcitxKey_Page_Up) ||
            key.check(FcitxKey_Page_Down)) {
            if (candidateList && !candidateList->empty()) {
                if (key.check(FcitxKey_Tab)) {
                    if (auto *movable = candidateList->toCursorMovable()) {
                        movable->nextCandidate();
                    }
                } else if (auto *pageable = candidateList->toPageable()) {
                    if (key.check(FcitxKey_Page_Up)) {
                        if (pageable->hasPrev()) {
                            pageable->prev();
                        }
                    } else if (pageable->hasNext()) {
                        pageable->next();
                    }
                }
                ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
            }
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Left) || key.check(FcitxKey_Right)) {
            moveCompositionCursor(state, key.check(FcitxKey_Left) ? -1 : 1);
            keyEvent.filterAndAccept();
            return;
        }
        if (key.check(FcitxKey_Return) || key.check(FcitxKey_KP_Enter)) {
            if (curView->preedit && curView->preedit[0] != '\0') {
                ic->commitString(curView->preedit);
            }
            cancelComposition(state);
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
                commitComposition(state);
            }
            keyEvent.filterAndAccept();
            return;
        }
        if (handleCandidateListKey(ic, key, candidateList, inExtensionMode)) {
            keyEvent.filterAndAccept();
            return;
        }
    }

    const uint32_t cp = fcitx::Key::keySymToUnicode(key.sym());

    // Outside uu extension modes no symbol enters the input code: the composition
    // is committed first, then the symbol goes straight to the client.
    if (!inExtensionMode && *config_.chinesePunctuation) {
        const QuoteKind quote = quoteKind(key.sym());
        // While composing, the apostrophe stays the pinyin syllable separator.
        if (quote == QuoteKind::Double || (quote == QuoteKind::Single && !composing)) {
            if (composing) {
                commitComposition(state);
            }
            ic->commitString(
                quotePunctuation(quote, state->takeQuoteClosing(quote == QuoteKind::Single)));
            keyEvent.filterAndAccept();
            return;
        }
        if (const char *punct =
                chinesePunctuation(key.sym(), key.states().test(fcitx::KeyState::Shift))) {
            if (composing) {
                commitComposition(state);
            }
            ic->commitString(punct);
            keyEvent.filterAndAccept();
            return;
        }
        if (composing && cp >= 0x20 && cp != 0x7F && !isComposingInputChar(cp)) {
            // Not part of the Chinese punctuation set: keep the character as the
            // client sends it, but end the composition so no preedit is left.
            commitComposition(state);
            return;
        }
    }

    const bool acceptChar = composing ? isComposingInputChar(cp) : (cp >= 'a' && cp <= 'z');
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
    const YivacySnapshotView *curView = nullptr;
    SnapshotPtr curSnap = captureSessionSnapshot(session, &curView);
    if (!curSnap || curView->status == YIVACY_SNAPSHOT_STATUS_IDLE || !curView->preedit ||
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
