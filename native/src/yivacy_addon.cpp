#include "yivacy_addon.h"

#include "yivacy_punctuation.h"

#include <algorithm>
#include <chrono>
#include <filesystem>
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

class YivacyCandidateList final : public fcitx::CommonCandidateList {
public:
    YivacyCandidateList(YivacyAddon *owner, uint64_t version) : addon(owner), generation(version) {}

    YivacyAddon *const addon;
    std::optional<uint64_t> generation; // Empty while the visible rows are stale.
};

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

std::string formatFfiError(uint32_t code) {
    std::string out = "code=" + std::to_string(code);
    if (const auto detail = lastFfiError(); !detail.empty()) {
        out.append(" (");
        out.append(detail);
        out.push_back(')');
    }
    return out;
}

constexpr uint16_t kPageSize = 9;

LogicalKeyEvent logicalKey(const fcitx::Key &key) {
    switch (key.sym()) {
    case FcitxKey_BackSpace: return {LogicalKeyKind::Backspace, 0};
    case FcitxKey_Delete: return {LogicalKeyKind::Delete, 0};
    case FcitxKey_Left: return {LogicalKeyKind::Left, 0};
    case FcitxKey_Right: return {LogicalKeyKind::Right, 0};
    case FcitxKey_Home: return {LogicalKeyKind::Home, 0};
    case FcitxKey_End: return {LogicalKeyKind::End, 0};
    case FcitxKey_Escape: return {LogicalKeyKind::Escape, 0};
    case FcitxKey_Return:
    case FcitxKey_KP_Enter: return {LogicalKeyKind::Enter, 0};
    default: return {LogicalKeyKind::Character, fcitx::Key::keySymToUnicode(key.sym())};
    }
}

template <typename List, typename... Args>
std::unique_ptr<List> makeCandidateList(Args &&...args) {
    auto list = std::make_unique<List>(std::forward<Args>(args)...);
    list->setPageSize(kPageSize);
    list->setSelectionKey(fcitx::Key::keyListFromString("1 2 3 4 5 6 7 8 9"));
    list->setLayoutHint(fcitx::CandidateLayoutHint::Horizontal);
    list->setCursorIncludeUnselected(false);
    return list;
}

bool navigateCandidates(const fcitx::Key &key, fcitx::CommonCandidateList *list) {
    if (key.check(FcitxKey_Page_Up)) {
        if (list && list->hasPrev()) {
            list->prev();
        }
    } else if (key.check(FcitxKey_Page_Down)) {
        if (list && list->hasNext()) {
            list->next();
        }
    } else if (key.check(FcitxKey_Tab) || (list && key.check(FcitxKey_Down))) {
        if (list) {
            list->nextCandidate();
        }
    } else if (list && key.check(FcitxKey_Up)) {
        list->prevCandidate();
    } else {
        return false;
    }
    return true;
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
        const auto *word = actionableWord(candidate);
        if (!word) {
            return;
        }
        uint32_t action = 0;
        int64_t delta = 0;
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
            action = YIVACY_CANDIDATE_ACTION_ADJUST_COUNT;
            delta = 1;
            break;
        case kDecreaseCount:
            action = YIVACY_CANDIDATE_ACTION_ADJUST_COUNT;
            delta = -1;
            break;
        default:
            return;
        }
        addon_->applyCandidateAction(ic_, word->candidateId(), action, delta);
    }

private:
    enum ActionId {
        kBlock = 0,
        kPin = 1,
        kDeleteUserEntry = 2,
        kIncreaseCount = 3,
        kDecreaseCount = 4,
    };
    static fcitx::CandidateAction makeAction(int id, const std::string &text) {
        fcitx::CandidateAction action;
        action.setId(id);
        action.setText(text);
        return action;
    }

    const YivacyCandidateWord *actionableWord(const fcitx::CandidateWord &candidate) const {
        const auto *word = dynamic_cast<const YivacyCandidateWord *>(&candidate);
        return word && word->actionable() && word->current(ic_) ? word : nullptr;
    }

    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
};

} // namespace

YivacyCandidateWord::YivacyCandidateWord(const YivacyCandidateList &list,
                                         const YivacyCandidateView &candidate,
                                         const char *annotation)
    : fcitx::CandidateWord(fcitx::Text(candidate.text ? candidate.text : "")),
      list_(list),
      candidateId_(candidate.id),
      attributesMask_(candidate.attributes_mask),
      actionable_(candidate.code && candidate.code[0] != '\0' &&
                  !(attributesMask_ & YIVACY_CANDIDATE_ATTR_CORRECTION) &&
                  candidate.source != YIVACY_CANDIDATE_SOURCE_GENERATED) {
    if (annotation && annotation[0] != '\0') {
        setComment(fcitx::Text(annotation));
    }
}

bool YivacyCandidateWord::current(fcitx::InputContext *ic) const {
    return list_.generation && ic->inputPanel().candidateList().get() == &list_;
}

void YivacyCandidateWord::select(fcitx::InputContext *inputContext) const {
    if (inputContext && current(inputContext)) {
        list_.addon->selectCandidateById(inputContext, candidateId_);
    }
}

YivacyState::YivacyState(YivacyAddon *addon, fcitx::InputContext *ic)
    : addon_(addon), ic_(ic) {}

YivacyState::~YivacyState() { destroySession(); }

YivacySession *YivacyState::ensureSession() {
    if (!addon_ || !addon_->engineHandle()) {
        return nullptr;
    }
    const bool privateInput = ic_->capabilityFlags().testAny(fcitx::CapabilityFlag::PasswordOrSensitive);
    if (session_ && engineGeneration_ == addon_->engineGeneration() &&
        privateInput_ == privateInput) {
        return session_.get();
    }
    if (session_) {
        clearUi();
    }
    destroySession();
    auto [rc, session] = ffi::new_session(addon_->engineHandle());
    if (rc == YIVACY_OK && privateInput) {
        rc = yivacy_session_set_capabilities(session.get(), 0);
    }
    if (rc != YIVACY_OK) {
        FCITX_ERROR() << "yivacy session initialization failed: " << formatFfiError(rc);
        return nullptr;
    }
    session_ = std::move(session);
    privateInput_ = privateInput;
    engineGeneration_ = addon_->engineGeneration();
    sessionToken_ = nextSessionToken();
    querySeq_ = 0;
    return session_.get();
}

void YivacyState::commitInterrupted() {
    if (!isComposing()) {
        return;
    }
    const auto text = interruptText(*addon_->config().interruptCommit, session_.get());
    if (!text.empty()) {
        ic_->commitString(text);
    }
}

void YivacyState::resetSession() {
    surrounding_ = {};
    ++querySeq_;
    if (session_) {
        (void)ffi::apply(session_.get(), {YIVACY_SESSION_OP_RESET, 0, 0, nullptr});
    }
    clearUi();
}

void YivacyState::destroySession() {
    surrounding_ = {};
    ++querySeq_;
    composing_ = false;
    extension_ = false;
    privateInput_ = false;
    nextSingleQuoteClosing_ = nextDoubleQuoteClosing_ = false;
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
    extension_ = false;
    if (!ic_) {
        return;
    }
    ic_->inputPanel().reset();
    ic_->updatePreedit();
    ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
}

void YivacyState::updateTokenPath() {
    auto &panel = ic_->inputPanel();
    const auto *list = dynamic_cast<const YivacyCandidateList *>(panel.candidateList().get());
    if (!*addon_->config().showTokenPath || !list) {
        panel.setAuxUp(fcitx::Text());
    } else if (list->generation) {
        const auto &first = static_cast<const YivacyCandidateWord &>(list->candidateFromAll(0));
        panel.setAuxUp(fcitx::Text(candidateTokenPath(session_.get(), first.candidateId())));
    }
}

void YivacyState::renderSnapshot(ffi::Snapshot snapshot) {
    if (!snapshot) {
        return;
    }
    const auto *view = yivacy_snapshot_view(snapshot.get());
    std::string predictionContext;
    if (view->committed.has_commit) {
        const auto flags = ic_->capabilityFlags();
        if (!privateInput_) {
            predictionContext = flags.test(fcitx::CapabilityFlag::SurroundingText)
                ? surrounding_.committed(view->committed.text) : view->committed.text;
        }
        ic_->commitString(view->committed.text);
    }

    auto &panel = ic_->inputPanel();
    if (view->status == YIVACY_SNAPSHOT_STATUS_IDLE) {
        clearUi();
        if (!predictionContext.empty()) {
            addon_->requestPredictions(ic_, std::move(predictionContext));
        }
        return;
    }
    composing_ = true;
    extension_ = (view->teardown_policy == YIVACY_TEARDOWN_CANCEL_COMPOSITION);
    const bool clientPreedit = ic_->capabilityFlags().test(fcitx::CapabilityFlag::Preedit);

    // Core may commit clientPreedit before deactivate() on focus-out.
    // Explicit commits use the engine snapshot, never the display text.
    fcitx::Text preedit(view->preedit,
                        {fcitx::TextFormatFlag::Underline, fcitx::TextFormatFlag::DontCommit});
    preedit.setCursor(static_cast<int>(view->cursor_utf8_bytes));

    if (clientPreedit) {
        panel.setClientPreedit(preedit);
        panel.setPreedit(fcitx::Text());
    } else {
        panel.setClientPreedit(fcitx::Text());
        panel.setPreedit(preedit);
    }

    auto *visible = dynamic_cast<YivacyCandidateList *>(panel.candidateList().get());
    if (!view->candidates_current) {
        // A pending query omits rows. Keep the last list visible but inert.
        if (visible) {
            visible->generation.reset();
        }
    } else if (!view->candidate_count) {
        panel.setCandidateList(nullptr);
        panel.setAuxUp(fcitx::Text());
    } else if (view->candidates_changed || !visible || !visible->generation) {
        auto list = makeCandidateList<YivacyCandidateList>(addon_, view->generation);
        list->setCursorKeepInSamePage(true);
        for (size_t i = 0; i < view->candidate_count; ++i) {
            const auto &candidate = view->candidates[i];
            const auto comment = formatCandidateComment(candidate, *addon_->config().candidateTags);
            list->append<YivacyCandidateWord>(*list, candidate, comment.c_str());
        }
        list->setGlobalCursorIndex(0);
        if (!privateInput_ && addon_->canActOnCandidates()) {
            list->setActionableImpl(std::make_unique<YivacyActionableCandidateList>(addon_, ic_));
        }
        panel.setCandidateList(std::move(list));
        updateTokenPath();
    } else {
        visible->generation = view->generation;
    }

    ic_->updatePreedit();
    if (view->candidates_current || !clientPreedit) {
        ic_->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
    }
}

YivacyAddon::YivacyAddon(fcitx::Instance *instance)
    : instance_(instance),
      factory_([this](fcitx::InputContext &ic) { return new YivacyState(this, &ic); }) {
    FCITX_INFO() << "Yivacy engine version " << engineVersion();

    readConfig();

    worker_ = std::make_unique<CandidateWorker>(
        [this](QueryTicket ticket, uint32_t statusCode, ffi::Result result) {
            onWorkerResult(ticket, statusCode, std::move(result));
        });

    openEngineFromConfig(currentEngineConfig());
    initStatusActions();

    if (instance_) {
        instance_->inputContextManager().registerProperty("yivacyState", &factory_);
        capabilityConn_ = instance_->watchEvent<fcitx::EventType::InputContextCapabilityChanged>(
            fcitx::EventWatcherPhase::PreInputMethod, [this](fcitx::CapabilityChangedEvent &event) {
                constexpr auto mask = fcitx::CapabilityFlag::PasswordOrSensitive;
                if (event.oldFlags().testAny(mask) == event.newFlags().testAny(mask)) {
                    return;
                }
                auto *ic = event.inputContext();
                if (auto *state = ic->propertyFor(&factory_); state && state->session()) {
                    // The editor capability change is a field boundary. Drop the
                    // old session; recreation uses the new capabilities.
                    state->destroySession();
                    if (isCurrentEngineFor(ic)) {
                        state->clearUi();
                    }
                }
            });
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
    capabilityConn_.reset();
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
    destroyAllSessions();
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
                             << " (" << formatFfiError(storeErr) << ")";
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
        *config_.models->octagramEnabled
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
        uiManager, "yivacy-prediction", "联想预测", "联想预测",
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

// The model subpage is a UI grouping. Keep its four INI keys at the root.
void YivacyAddon::readConfig() {
    fcitx::RawConfig raw;
    fcitx::readAsIni(raw, "conf/yivacy.conf");
    config_.load(raw);
    config_.models.mutableValue()->load(raw);
}

void YivacyAddon::saveConfigAndApply(bool checkEngine) {
    fcitx::RawConfig raw;
    config_.save(raw);
    raw.remove(config_.models.path());
    config_.models->save(raw);
    fcitx::safeSaveAsIni(raw, "conf/yivacy.conf");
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

void YivacyAddon::updatePanelOptions() {
    if (!instance_) {
        return;
    }
    instance_->inputContextManager().foreach([this](fcitx::InputContext *ic) {
        if (auto *state = ic->propertyFor(&factory_)) {
            if (state->isComposing()) {
                state->updateTokenPath();
                ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
            } else if (!*config_.predictionEnabled && state->hasPredictions()) {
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
    readConfig();
    applyConfig();
}

void YivacyAddon::applyConfig(bool checkEngine) {
    if (checkEngine) {
        reloadIfDataChanged();
    }
    updatePanelOptions();
    updateActionStates();
}

void YivacyAddon::save() {
    if (learningStore_) {
        const uint32_t rc = yivacy_learning_store_flush(learningStore_.get());
        if (rc != YIVACY_OK) {
            FCITX_WARN() << "yivacy_learning_store_flush failed: " << formatFfiError(rc);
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

void YivacyAddon::applyUpdate(YivacyState *state, ffi::Update update) {
    if (update.status != YIVACY_OK) {
        FCITX_WARN() << "yivacy update failed: " << formatFfiError(update.status);
        return;
    }
    // A cursor-only update can keep the previous query and its ticket alive.
    if (update.query) {
        worker_->submit({state->issueTicket(), std::move(update.query)});
    }
    state->renderSnapshot(std::move(update.snapshot));
}

void YivacyAddon::onWorkerResult(QueryTicket ticket,
                                 uint32_t statusCode,
                                 ffi::Result result) {
    if (!instance_ || statusCode != YIVACY_OK || !result) {
        return;
    }

    // The dispatcher copies the callback. Only the main thread consumes the result.
    auto holder = std::make_shared<ffi::Result>(std::move(result));
    instance_->eventDispatcher().schedule([this, alive = alive_, ticket, holder]() {
        if (!alive->load(std::memory_order_acquire) || ticket.engine_generation != engineGeneration_) {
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

        auto [rc, snapshot] = ffi::publish(targetState->session(), std::move(*holder));
        if (rc == YIVACY_OK) {
            targetState->renderSnapshot(std::move(snapshot));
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
    if (privateInput_ || !flags.test(fcitx::CapabilityFlag::SurroundingText)) {
        return;
    }
    const auto &text = ic_->surroundingText();
    if (!text.isValid()) {
        surrounding_ = {};
        breakContext(session);
        return;
    }
    surrounding_.sync(session, extractSurroundingPrefix(text, SurroundingContext::maxChars),
                      text.cursor() != text.anchor());
}

void YivacyState::commitExternal(const std::string &text) {
    // Direct commits bypass session learning and must break the previous pair.
    surrounding_ = {};
    breakContext(session_.get());
    ic_->commitString(text);
}

void YivacyAddon::applyCandidateAction(fcitx::InputContext *ic,
                                       uint32_t candidateId,
                                       uint32_t action,
                                       int64_t delta) {
    if (!ic || !learningStore_) {
        return;
    }
    auto *state = ic->propertyFor(&factory_);
    auto *session = state ? state->ensureSession() : nullptr;
    if (!session) {
        return;
    }
    applyUpdate(state, ffi::candidate_action(session, candidateId, action, delta));
}

void YivacyAddon::requestPredictions(fcitx::InputContext *ic, std::string context) {
    if (!predictForContext(ic, std::move(context))) {
        clearPredictionUi(ic);
    }
}

void YivacyAddon::selectPrediction(fcitx::InputContext *ic, const fcitx::CandidateWord &word) {
    if (!ic || !canPredict() || ic->capabilityFlags().testAny(fcitx::CapabilityFlag::PasswordOrSensitive)) {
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
    auto *state = ic->propertyFor(&factory_);
    if (!state || !state->session()) {
        return false;
    }
    auto [rc, prediction] = ffi::predict(state->session(), context.c_str(), 5);
    if (rc != YIVACY_OK) {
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
    auto *state = ic->propertyFor(&factory_);
    if (state && state->isComposing()) {
        applyUpdate(state, ffi::apply(state->session(),
                                      {YIVACY_SESSION_OP_SELECT_CANDIDATE, 0, candidateId, nullptr}));
    }
}

void YivacyAddon::keyEvent(const fcitx::InputMethodEntry & /*entry*/,
                           fcitx::KeyEvent &keyEvent) {
    if (keyEvent.isRelease()) {
        return;
    }

    auto *ic = keyEvent.inputContext();
    auto *state = ic ? ic->propertyFor(&factory_) : nullptr;
    if (!state || !state->ensureSession()) {
        return;
    }

    const fcitx::Key key = keyEvent.key();
    if (key.states().testAny(fcitx::KeyStates{fcitx::KeyState::Ctrl,
                                              fcitx::KeyState::Alt,
                                              fcitx::KeyState::Super})) {
        return;
    }

    const bool composing = state->isComposing();
    const auto candidateList = ic->inputPanel().candidateList();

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

    auto *list = dynamic_cast<YivacyCandidateList *>(candidateList.get());
    if (list && !list->generation) {
        list = nullptr;
    }
    if (composing && navigateCandidates(key, list)) {
        ic->updateUserInterface(fcitx::UserInterfaceComponent::InputPanel);
        keyEvent.filterAndAccept();
        return;
    }

    const LogicalKeyEvent event = logicalKey(key);
    if (event.kind == LogicalKeyKind::Character && event.unicode == 0) {
        return;
    }

    std::array<uint32_t, kPageSize> pageIds{};
    CandidatePage page;
    page.page_size = kPageSize;
    if (list) {
        const size_t count = std::min<size_t>(std::max(0, list->size()), kPageSize);
        for (size_t i = 0; i < count; ++i) {
            pageIds[i] = static_cast<const YivacyCandidateWord &>(
                             list->candidate(static_cast<int>(i)))
                             .candidateId();
        }
        page.ids = pageIds.data();
        page.count = count;
        const int cursor = list->cursorIndex();
        page.selected = (cursor >= 0 && static_cast<size_t>(cursor) < count)
                            ? static_cast<size_t>(cursor)
                            : 0;
        page.current = true;
    }

    auto routed = routeLogicalKey(state->session(), event, composing, state->isExtension(), page);
    if (routed.consumed) {
        keyEvent.filterAndAccept();
    }
    applyUpdate(state, std::move(routed.update));
    if (!routed.allow_punctuation || !*config_.chinesePunctuation) {
        return;
    }

    const auto quote = quoteKind(key.sym());
    const char *text = quote == QuoteKind::None
        ? chinesePunctuation(key.sym(), key.states().test(fcitx::KeyState::Shift))
        : quotePunctuation(quote, state->takeQuoteClosing(quote == QuoteKind::Single));
    if (state->isComposing()) {
        if (text) {
            const int64_t selectedId =
                (page.current && page.selected < page.count)
                    ? static_cast<int64_t>(page.ids[page.selected])
                    : -1;
            applyUpdate(state, ffi::apply(state->session(),
                                          {YIVACY_SESSION_OP_COMMIT_WITH_SUFFIX, 0, selectedId, text}));
            keyEvent.filterAndAccept();
        } else {
            applyUpdate(state, ffi::apply(state->session(),
                                          {YIVACY_SESSION_OP_COMMIT_CURRENT, 0, 0, nullptr}));
        }
    } else if (text) {
        state->commitExternal(text);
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
    if (!state || !state->isComposing()) {
        return;
    }
    const int cursor = event.cursor();
    if (event.action() != fcitx::InvokeActionEvent::Action::LeftClick || cursor < 0) {
        fcitx::InputMethodEngineV3::invokeActionImpl(entry, event);
        return;
    }

    applyUpdate(state, ffi::apply(state->session(),
                                  {YIVACY_SESSION_OP_EDIT_MOVE_CURSOR_TO_CHAR, 0, cursor, nullptr}));
    event.filter();
}

} // namespace yivacy

FCITX_ADDON_FACTORY(yivacy::YivacyAddonFactory);
