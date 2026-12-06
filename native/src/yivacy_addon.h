#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>

#include <fcitx-config/rawconfig.h>
#include <fcitx/addonfactory.h>
#include <fcitx/addonmanager.h>
#include <fcitx/candidatelist.h>
#include <fcitx/inputcontextproperty.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/instance.h>

#include "yivacy_config.h"
#include "yivacy_session_core.h"

namespace yivacy {

class YivacyAddon;

class YivacyCandidateWord final : public fcitx::CandidateWord {
public:
    YivacyCandidateWord(YivacyAddon *addon,
                        uint32_t candidateId,
                        std::string text,
                        const char *annotation);

    void select(fcitx::InputContext *inputContext) const override;

private:
    YivacyAddon *addon_;
    uint32_t candidateId_;
};

class YivacyState final : public fcitx::InputContextProperty {
public:
    YivacyState(YivacyAddon *addon, fcitx::InputContext *ic);
    ~YivacyState() override;

    YivacySession *ensureSession();
    void resetSession();
    void destroySession();

    uint64_t sessionToken() const noexcept { return sessionToken_; }
    uint64_t engineGeneration() const noexcept { return engineGeneration_; }
    uint64_t nextQuerySeq() noexcept { return ++querySeq_; }
    uint64_t currentQuerySeq() const noexcept { return querySeq_; }

    void renderSnapshot(const YivacySnapshot *snapshot, bool updateCandidates);
    void clearUi();

private:
    YivacyAddon *addon_;
    fcitx::InputContext *ic_;
    SessionPtr session_;
    uint64_t engineGeneration_ = 0;
    uint64_t sessionToken_ = 0;
    uint64_t querySeq_ = 0;
};

class YivacyAddon final : public fcitx::InputMethodEngineV2 {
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

    const fcitx::Configuration *getConfig() const override { return &config_; }
    void setConfig(const fcitx::RawConfig &raw) override;
    void reloadConfig() override;
    void save() override;

    YivacyEngine *engineHandle() const noexcept { return engine_.get(); }
    uint64_t engineGeneration() const noexcept { return engineGeneration_; }

    void selectCandidateById(fcitx::InputContext *ic, uint32_t candidateId);
    void scheduleCandidateQuery(fcitx::InputContext *ic, YivacyState *state);

private:
    void openEngineFromConfig();
    void destroyAllSessions();
    void cancelComposition(YivacySession *session, YivacyState *state);
    void applyEditAndSchedule(fcitx::InputContext *ic,
                              YivacyState *state,
                              YivacySnapshot *rawSnapshot,
                              uint32_t statusCode);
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
};

class YivacyAddonFactory final : public fcitx::AddonFactory {
public:
    fcitx::AddonInstance *create(fcitx::AddonManager *manager) override {
        return new YivacyAddon(manager->instance());
    }
};

} // namespace yivacy
