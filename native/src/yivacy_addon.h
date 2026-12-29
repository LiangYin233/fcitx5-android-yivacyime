#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <optional>
#include <string>
#include <vector>

#include <fcitx-config/rawconfig.h>
#include <fcitx-utils/signals.h>
#include <fcitx/action.h>
#include <fcitx/addonfactory.h>
#include <fcitx/addonmanager.h>
#include <fcitx/candidatelist.h>
#include <fcitx/inputcontextproperty.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/instance.h>
#include <fcitx/menu.h>

#include "yivacy_config.h"
#include "yivacy_session_core.h"

namespace yivacy {

class YivacyAddon;

struct FileSignature {
    bool exists = false;
    std::string path;
    uintmax_t size = 0;
    int64_t mtime_ns = 0;

    bool operator==(const FileSignature &other) const {
        // Non-regular/unavailable resources all count as missing for reloads.
        return exists == other.exists &&
               (!exists || (path == other.path && size == other.size && mtime_ns == other.mtime_ns));
    }
};

/// Requested resources and parameters, before any engine-open fallback.
struct EngineConfigSnapshot {
    FileSignature dictSig;
    FileSignature octagramSig;
    RuntimeParameters params;

    bool operator==(const EngineConfigSnapshot &) const = default;
};

class YivacyCandidateWord final : public fcitx::CandidateWord {
public:
    YivacyCandidateWord(YivacyAddon *addon,
                        const YivacyCandidateView &candidate,
                        const char *annotation);

    void select(fcitx::InputContext *inputContext) const override;

    uint32_t candidateId() const noexcept { return candidateId_; }
    bool actionable() const noexcept { return actionable_; }
    uint32_t attributesMask() const noexcept { return attributesMask_; }

private:
    YivacyAddon *addon_;
    uint32_t candidateId_;
    uint32_t attributesMask_;
    bool actionable_;
};

class YivacyState final : public fcitx::InputContextProperty {
public:
    YivacyState(YivacyAddon *addon, fcitx::InputContext *ic);
    ~YivacyState() override;

    YivacySession *ensureSession();
    YivacySession *session() const noexcept { return session_.get(); }
    void resetSession();
    void commitInterrupted();
    void recordSelection(const YivacySnapshotView &before, uint32_t candidateId);
    void clearSelection() { selectedPrefix_ = {}; }
    void destroySession();
    void syncSurroundingText();
    void commitExternal(const std::string &text);

    QueryTicket issueTicket() noexcept {
        return {sessionToken_, engineGeneration_, ++querySeq_};
    }
    /// True when no newer query was issued and the session was not reset since `ticket`.
    bool accepts(const QueryTicket &ticket) const noexcept {
        return ticket.session_token == sessionToken_ && ticket.query_seq == querySeq_;
    }
    bool isComposing() const noexcept { return composing_; }
    std::string_view preedit() const noexcept { return preedit_; }
    size_t cursorUtf8Bytes() const noexcept { return cursorUtf8Bytes_; }

    void renderSnapshot(const YivacySnapshotView *view, bool updateCandidates);
    void clearUi();

    /// Next-character predictions shown while no composition is active.
    bool hasPredictions() const;

    /// Returns whether the next quote of `single` should be the closing one,
    /// then flips the toggle for the opposite quote character.
    bool takeQuoteClosing(bool single) noexcept {
        bool &closing = single ? nextSingleQuoteClosing_ : nextDoubleQuoteClosing_;
        const bool result = closing;
        closing = !closing;
        return result;
    }

private:
    void clearCompositionState() noexcept {
        composing_ = false;
        preedit_.clear();
        cursorUtf8Bytes_ = 0;
        clearSelection();
    }

    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
    SessionPtr session_;
    SurroundingContext surrounding_;
    uint64_t engineGeneration_ = 0;
    uint64_t sessionToken_ = 0;
    uint64_t querySeq_ = 0;
    bool composing_ = false;
    std::string preedit_;
    size_t cursorUtf8Bytes_ = 0;
    SelectedPrefix selectedPrefix_;
    bool nextSingleQuoteClosing_ = false;
    bool nextDoubleQuoteClosing_ = false;
};

class YivacyAddon final : public fcitx::InputMethodEngineV3 {
public:
    explicit YivacyAddon(fcitx::Instance *instance);
    ~YivacyAddon() override;

    void activate(const fcitx::InputMethodEntry &entry,
                  fcitx::InputContextEvent &event) override;
    void deactivate(const fcitx::InputMethodEntry &entry,
                    fcitx::InputContextEvent &event) override;
    void reset(const fcitx::InputMethodEntry &entry,
               fcitx::InputContextEvent &event) override;
    void keyEvent(const fcitx::InputMethodEntry &entry,
                  fcitx::KeyEvent &keyEvent) override;
    std::string subMode(const fcitx::InputMethodEntry &entry,
                        fcitx::InputContext &ic) override;
    std::string subModeIconImpl(const fcitx::InputMethodEntry &entry,
                                fcitx::InputContext &ic) override;
    std::string subModeLabelImpl(const fcitx::InputMethodEntry &entry,
                                 fcitx::InputContext &ic) override;
    void invokeActionImpl(const fcitx::InputMethodEntry &entry,
                          fcitx::InvokeActionEvent &event) override;

    const fcitx::Configuration *getConfig() const override { return &config_; }
    const YivacyConfig &config() const noexcept { return config_; }
    void setConfig(const fcitx::RawConfig &raw) override;
    void reloadConfig() override;
    void save() override;

    YivacyEngine *engineHandle() const noexcept { return engine_.get(); }
    uint64_t engineGeneration() const noexcept { return engineGeneration_; }
    bool canActOnCandidates() const noexcept { return learningStore_ != nullptr; }

    void selectCandidateById(fcitx::InputContext *ic, uint32_t candidateId);
    void applyCandidateAction(fcitx::InputContext *ic,
                              uint32_t candidateId,
                              uint32_t action,
                              int64_t delta = 0);
    void requestPredictions(fcitx::InputContext *ic, std::string context);
    void selectPrediction(fcitx::InputContext *ic, const fcitx::CandidateWord &word);
    void scheduleCandidateQuery(YivacyState *state);

private:
    bool canPredict() const noexcept {
        return engine_ && (rerankerActive_ || learningStore_) && *config_.predictionEnabled;
    }
    void clearAllPredictionUis();
    bool predictForContext(fcitx::InputContext *ic, std::string context);
    void clearPredictionUi(fcitx::InputContext *ic);
    void initStatusActions();
    std::unique_ptr<fcitx::SimpleAction> registerToggleAction(
        fcitx::UserInterfaceManager &uiManager,
        const char *name,
        const char *shortText,
        const char *longText,
        std::function<void()> onActivated);
    std::array<fcitx::SimpleAction *, 4> toggleActions() const noexcept {
        return {emojiAction_.get(), symbolAction_.get(), predictionAction_.get(),
                punctuationAction_.get()};
    }
    void registerStatusActionsOnIc(fcitx::InputContext *ic);
    bool isCurrentEngineFor(fcitx::InputContext *ic) const;
    void updateActionStates(bool notifyIcs = true);
    void updateIcActions(fcitx::InputContext *ic) const;
    void setOpenCCProfile(OpenCCProfileOption profile);
    void toggleOpenCC();
    void toggleOption(BoolTooltipOption &option, bool checkEngine = true);
    void saveConfigAndApply(bool checkEngine = true);
    void reloadIfDataChanged(bool checkPendingUserDb = false);
    EngineConfigSnapshot currentEngineConfig() const;

    void applyConfig(bool checkEngine = true);
    void openEngineFromConfig(EngineConfigSnapshot snapshot);
    void destroyAllSessions(bool cancelQueries = false);
    void syncSurroundingText(fcitx::InputContext *ic);
    void cancelComposition(YivacyState *state);
    void applyEditAndSchedule(YivacyState *state, SnapshotPtr snap);
    void moveCompositionCursor(YivacyState *state, int32_t delta);
    bool handleComposingKey(fcitx::InputContext *ic,
                            YivacyState *state,
                            YivacySession *session,
                            const fcitx::Key &key,
                            fcitx::CandidateList *candidateList,
                            bool inExtensionMode);
    bool handleChinesePunctuationKey(YivacyState *state,
                                     const fcitx::Key &key,
                                     uint32_t cp,
                                     bool composing,
                                     fcitx::KeyEvent &keyEvent);
    void onWorkerResult(QueryTicket ticket, uint32_t statusCode, QueryResultPtr result);

    fcitx::Instance *instance_;
    fcitx::FactoryFor<YivacyState> factory_;
    YivacyConfig config_;
    LearningStorePtr learningStore_;
    EnginePtr engine_;
    uint64_t engineGeneration_ = 0;
    bool rerankerActive_ = false;
    std::unique_ptr<CandidateWorker> worker_;
    std::shared_ptr<std::atomic<bool>> alive_ = std::make_shared<std::atomic<bool>>(true);

    std::array<std::unique_ptr<fcitx::SimpleAction>, kOpenCCProfileCount> openccProfileActions_;
    std::unique_ptr<fcitx::Menu> openccMenu_;
    std::unique_ptr<fcitx::SimpleAction> openccAction_;
    std::unique_ptr<fcitx::SimpleAction> emojiAction_;
    std::unique_ptr<fcitx::SimpleAction> symbolAction_;
    std::unique_ptr<fcitx::SimpleAction> predictionAction_;
    // Named "punctuation" so fcitx5-android's PunctuationComponent relabels the
    // keyboard keys from the punctuation addon mapping. Null when the official
    // punctuation addon already owns that action name.
    std::unique_ptr<fcitx::SimpleAction> punctuationAction_;
    std::vector<fcitx::ScopedConnection> actionConnections_;
    std::unique_ptr<fcitx::HandlerTableEntry<fcitx::EventHandler>> surroundingTextConn_;
    OpenCCProfileOption lastTraditionalProfile_ = OpenCCProfileOption::S2T;
    std::optional<EngineConfigSnapshot> loadedEngine_;
};

class YivacyAddonFactory final : public fcitx::AddonFactory {
public:
    fcitx::AddonInstance *create(fcitx::AddonManager *manager) override {
        return new YivacyAddon(manager->instance());
    }
};

} // namespace yivacy
