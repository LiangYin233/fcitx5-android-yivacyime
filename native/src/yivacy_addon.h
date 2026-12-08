#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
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

    bool operator==(const FileSignature &) const = default;
};

class YivacyCandidateWord final : public fcitx::CandidateWord {
public:
    YivacyCandidateWord(YivacyAddon *addon,
                        uint32_t candidateId,
                        std::string text,
                        std::string code,
                        uint32_t attributesMask,
                        const char *annotation);

    void select(fcitx::InputContext *inputContext) const override;

    const std::string &code() const noexcept { return code_; }
    uint32_t attributesMask() const noexcept { return attributesMask_; }

private:
    YivacyAddon *addon_;
    uint32_t candidateId_;
    std::string code_;
    uint32_t attributesMask_;
};

class YivacyState final : public fcitx::InputContextProperty {
public:
    YivacyState(YivacyAddon *addon, fcitx::InputContext *ic);
    ~YivacyState() override;

    YivacySession *ensureSession();
    void resetSession();
    void commitInterrupted();
    void destroySession();

    uint64_t sessionToken() const noexcept { return sessionToken_; }
    uint64_t engineGeneration() const noexcept { return engineGeneration_; }
    uint64_t nextQuerySeq() noexcept { return ++querySeq_; }
    uint64_t currentQuerySeq() const noexcept { return querySeq_; }
    bool isComposing() const noexcept { return composing_; }

    void renderSnapshot(const YivacySnapshot *snapshot, bool updateCandidates);
    void clearUi();

    /// Returns whether the next quote of `single` should be the closing one,
    /// then flips the toggle for the opposite quote character.
    bool takeQuoteClosing(bool single) noexcept {
        bool &closing = single ? nextSingleQuoteClosing_ : nextDoubleQuoteClosing_;
        const bool result = closing;
        closing = !closing;
        return result;
    }

private:
    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
    SessionPtr session_;
    uint64_t engineGeneration_ = 0;
    uint64_t sessionToken_ = 0;
    uint64_t querySeq_ = 0;
    bool composing_ = false;
    bool candidatesCurrent_ = false;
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
    bool canDeleteUserCandidate() const noexcept { return learningStore_ != nullptr; }

    void selectCandidateById(fcitx::InputContext *ic, uint32_t candidateId);
    void deleteUserCandidate(fcitx::InputContext *ic,
                             const std::string &code,
                             const std::string &text);
    void scheduleCandidateQuery(fcitx::InputContext *ic, YivacyState *state);

private:
    void initStatusActions();
    std::unique_ptr<fcitx::SimpleAction> registerToggleAction(
        fcitx::UserInterfaceManager &uiManager,
        const char *name,
        const char *shortText,
        const char *longText,
        std::function<void()> onActivated);
    void registerStatusActionsOnIc(fcitx::InputContext *ic);
    bool isCurrentEngineFor(fcitx::InputContext *ic) const;
    void updateActionStates(bool notifyIcs = true);
    void updateIcActions(fcitx::InputContext *ic) const;
    void setOpenCCProfile(OpenCCProfileOption profile);
    void toggleOpenCC();
    void toggleEmoji();
    void toggleSymbol();
    void toggleChinesePunctuation();
    void saveConfigAndReopen();
    void reloadIfDataChanged();

    void applyConfig();
    void openEngineFromConfig();
    void destroyAllSessions();
    void syncSurroundingText(fcitx::InputContext *ic);
    void cancelComposition(YivacySession *session, YivacyState *state);
    void applyEditAndSchedule(fcitx::InputContext *ic,
                              YivacyState *state,
                              YivacySnapshot *rawSnapshot,
                              uint32_t statusCode);
    void moveCompositionCursor(fcitx::InputContext *ic,
                               YivacyState *state,
                               YivacySession *session,
                               int32_t delta);
    void onWorkerResult(uint64_t sessionToken,
                        uint64_t engineGeneration,
                        uint64_t querySeq,
                        uint32_t statusCode,
                        QueryResultPtr result);

    fcitx::Instance *instance_;
    fcitx::FactoryFor<YivacyState> factory_;
    YivacyConfig config_;
    LearningStorePtr learningStore_;
    EnginePtr engine_;
    uint64_t engineGeneration_ = 0;
    std::unique_ptr<CandidateWorker> worker_;
    std::shared_ptr<std::atomic<bool>> alive_ = std::make_shared<std::atomic<bool>>(true);

    std::array<std::unique_ptr<fcitx::SimpleAction>, kOpenCCProfileCount> openccProfileActions_;
    std::unique_ptr<fcitx::Menu> openccMenu_;
    std::unique_ptr<fcitx::SimpleAction> openccAction_;
    std::unique_ptr<fcitx::SimpleAction> emojiAction_;
    std::unique_ptr<fcitx::SimpleAction> symbolAction_;
    // Named "punctuation" so fcitx5-android's PunctuationComponent relabels the
    // keyboard keys from the punctuation addon mapping. Null when the official
    // punctuation addon already owns that action name.
    std::unique_ptr<fcitx::SimpleAction> punctuationAction_;
    std::vector<fcitx::ScopedConnection> actionConnections_;
    std::unique_ptr<fcitx::HandlerTableEntry<fcitx::EventHandler>> surroundingTextConn_;
    OpenCCProfileOption lastTraditionalProfile_ = OpenCCProfileOption::S2T;
    FileSignature loadedDictSig_;
    FileSignature loadedOctagramSig_;
    RuntimeParameters loadedRuntimeParams_{};
    bool loadedOctagramEnabled_ = true;
    bool hasLoadedEngineConfig_ = false;
};

class YivacyAddonFactory final : public fcitx::AddonFactory {
public:
    fcitx::AddonInstance *create(fcitx::AddonManager *manager) override {
        return new YivacyAddon(manager->instance());
    }
};

} // namespace yivacy
