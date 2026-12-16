#pragma once

#include <cstddef>
#include <iterator>
#include <fcitx-config/configuration.h>
#include <fcitx-config/option.h>

#include "yivacy_session_core.h"

namespace yivacy {

enum class OpenCCProfileOption {
    Unchanged = YIVACY_OPENCC_UNCHANGED,
    S2T = YIVACY_OPENCC_S2T,
    S2TW = YIVACY_OPENCC_S2TW,
    S2TWP = YIVACY_OPENCC_S2TWP,
    S2HK = YIVACY_OPENCC_S2HK,
};

struct OpenCCProfileMeta {
    const char *configName;
    const char *label;
    const char *shortLabel;
    const char *actionName;
};

inline constexpr OpenCCProfileMeta kOpenCCProfiles[] = {
    {"Unchanged", "保持原文", "简体", "yivacy-opencc-unchanged"},
    {"S2T", "简体 → 繁体", "繁体", "yivacy-opencc-s2t"},
    {"S2TW", "简体 → 台湾正体", "台湾正体", "yivacy-opencc-s2tw"},
    {"S2TWP", "简体 → 台湾正体（含惯用词）", "台湾惯用", "yivacy-opencc-s2twp"},
    {"S2HK", "简体 → 香港繁体", "香港繁体", "yivacy-opencc-s2hk"},
};
inline constexpr size_t kOpenCCProfileCount = std::size(kOpenCCProfiles);

inline const OpenCCProfileMeta &openccProfileMeta(OpenCCProfileOption profile) noexcept {
    const auto idx = static_cast<size_t>(profile);
    return kOpenCCProfiles[idx < kOpenCCProfileCount ? idx : 0];
}

inline void marshallOption(fcitx::RawConfig &config,
                           const OpenCCProfileOption value) {
    config = openccProfileMeta(value).configName;
}

inline bool unmarshallOption(OpenCCProfileOption &value,
                             const fcitx::RawConfig &config,
                             bool /*partial*/) {
    const auto &raw = config.value();
    for (size_t i = 0; i < kOpenCCProfileCount; ++i) {
        if (raw == kOpenCCProfiles[i].configName) {
            value = static_cast<OpenCCProfileOption>(i);
            return true;
        }
    }
    return false;
}

inline void dumpDescriptionHelper(fcitx::RawConfig &config, OpenCCProfileOption *) {
    for (size_t i = 0; i < kOpenCCProfileCount; ++i) {
        config.setValueByPath("Enum/" + std::to_string(i), kOpenCCProfiles[i].configName);
    }
}

struct OpenCCProfileOptionAnnotation {
    bool skipDescription() const { return false; }
    bool skipSave() const { return false; }
    void dumpDescription(fcitx::RawConfig &config) const {
        for (size_t i = 0; i < kOpenCCProfileCount; ++i) {
            config.setValueByPath("EnumI18n/" + std::to_string(i), kOpenCCProfiles[i].label);
        }
    }
};

enum class InterruptCommitOption {
    None = 0,
    Pinyin = 1,
    FirstCandidate = 2,
};

struct InterruptCommitMeta {
    const char *configName;
    const char *label;
};

inline constexpr size_t kInterruptCommitCount = 3;
inline constexpr InterruptCommitMeta kInterruptCommits[kInterruptCommitCount] = {
    {"None", "不上屏"},
    {"Pinyin", "上屏拼音"},
    {"FirstCandidate", "上屏第一个选项"},
};

inline void marshallOption(fcitx::RawConfig &config,
                           const InterruptCommitOption value) {
    config = kInterruptCommits[static_cast<size_t>(value)].configName;
}

inline bool unmarshallOption(InterruptCommitOption &value,
                             const fcitx::RawConfig &config,
                             bool /*partial*/) {
    for (size_t i = 0; i < kInterruptCommitCount; ++i) {
        if (config.value() == kInterruptCommits[i].configName) {
            value = static_cast<InterruptCommitOption>(i);
            return true;
        }
    }
    return false;
}

inline void dumpDescriptionHelper(fcitx::RawConfig &config, InterruptCommitOption *) {
    for (size_t i = 0; i < kInterruptCommitCount; ++i) {
        config.setValueByPath("Enum/" + std::to_string(i), kInterruptCommits[i].configName);
    }
}

struct InterruptCommitOptionAnnotation {
    bool skipDescription() const { return false; }
    bool skipSave() const { return false; }
    void dumpDescription(fcitx::RawConfig &config) const {
        for (size_t i = 0; i < kInterruptCommitCount; ++i) {
            config.setValueByPath("EnumI18n/" + std::to_string(i), kInterruptCommits[i].label);
        }
    }
};

FCITX_CONFIGURATION(
    YivacyFuzzyConfig,
    fcitx::Option<bool> zhZ{this, "ZhZ", "zh / z", false};
    fcitx::Option<bool> chC{this, "ChC", "ch / c", false};
    fcitx::Option<bool> shS{this, "ShS", "sh / s", false};
    fcitx::Option<bool> anAng{this, "AnAng", "an / ang", false};
    fcitx::Option<bool> enEng{this, "EnEng", "en / eng", false};
    fcitx::Option<bool> inIng{this, "InIng", "in / ing", false};
    fcitx::Option<bool> nl{this, "NL", "n / l", false};
    fcitx::Option<bool> fh{this, "FH", "f / h", false};
);

FCITX_CONFIGURATION(
    YivacyCandidateTagsConfig,
    fcitx::Option<bool> gram{this, "Gram", "gram（搭配模型）", false};
    fcitx::Option<bool> user{this, "User", "user（用户词典）", false};
    fcitx::Option<bool> onnx{this, "Onnx", "onnx（神经重排）", false};
    fcitx::Option<bool> correction{this, "Correction", "纠错（拼写纠错）", false};
);

using BoolTooltipOption =
    fcitx::OptionWithAnnotation<bool, fcitx::ToolTipAnnotation>;
using FuzzyTooltipOption =
    fcitx::OptionWithAnnotation<YivacyFuzzyConfig, fcitx::ToolTipAnnotation>;
using CandidateTagsTooltipOption =
    fcitx::OptionWithAnnotation<YivacyCandidateTagsConfig, fcitx::ToolTipAnnotation>;
using OpenCCOption =
    fcitx::OptionWithAnnotation<OpenCCProfileOption, OpenCCProfileOptionAnnotation>;

using InterruptCommitConfigOption =
    fcitx::OptionWithAnnotation<InterruptCommitOption, InterruptCommitOptionAnnotation>;

FCITX_CONFIGURATION(
    YivacyConfig,
    InterruptCommitConfigOption interruptCommit{
        this, "InterruptCommit", "中断时预编辑处理", InterruptCommitOption::None};
    fcitx::Option<bool> learningEnabled{
        this, "LearningEnabled", "个性化学习", true};
    BoolTooltipOption abbrevFirstLetter{
        this, "AbbrevFirstLetter", "首字母简拼", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("例如 nh → 你好")};
    BoolTooltipOption abbrevZhChSh{
        this, "AbbrevZhChSh", "zh / ch / sh 简拼", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("使用双字母声母简拼；末尾拼音补全始终保留")};
    BoolTooltipOption emojiEnabled{
        this, "EmojiEnabled", "表情联想", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("完整词条匹配时显示 Emoji 候选")};
    BoolTooltipOption symbolEnabled{
        this, "SymbolEnabled", "符号联想", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("完整词条匹配时显示符号候选")};
    BoolTooltipOption predictionEnabled{
        this, "PredictionEnabled", "上屏后联想下一个字或词", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("上屏后，在候选栏显示神经模型预测的单字和根据学习记录联想的词语")};
    BoolTooltipOption chinesePunctuation{
        this, "ChinesePunctuation", "中文标点", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("按 , . ' \" 等键直接上屏 ，。‘’“” 等全角标点（uu 扩展模式除外）；关闭后保持半角")};
    OpenCCOption openccProfile{
        this, "OpenCCProfile", "输出字形", OpenCCProfileOption::Unchanged};

    BoolTooltipOption rerankerEnabled{
        this, "RerankerEnabled", "YivacyIME-LM 神经重排", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("本地 INT8 量化语言模型，融合上下文语义与拼音特征对长句候选端侧精排")};
    BoolTooltipOption rerankerContextEnabled{
        this, "RerankerContextEnabled", "神经重排会话内连续上屏上下文", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("使用同会话已上屏文字或编辑器提供的光标前文做端侧重排")};
    BoolTooltipOption octagramEnabled{
        this, "OctagramEnabled", "启用 Octagram 搭配模型", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("加载已同步的 octagram.gram 搭配模型，提升长句召回")};
    BoolTooltipOption octagramContextEnabled{
        this, "OctagramContextEnabled", "Octagram 会话内连续上屏上下文", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("使用同会话已上屏文字或编辑器提供的光标前文辅助搭配")};

    FuzzyTooltipOption fuzzy{
        this, "Fuzzy", "模糊音", YivacyFuzzyConfig{},
        fcitx::NoConstrain<YivacyFuzzyConfig>(),
        fcitx::DefaultMarshaller<YivacyFuzzyConfig>(),
        fcitx::ToolTipAnnotation("关闭时仅匹配标准拼音")};
    CandidateTagsTooltipOption candidateTags{
        this, "CandidateTags", "候选标签显示", YivacyCandidateTagsConfig{},
        fcitx::NoConstrain<YivacyCandidateTagsConfig>(),
        fcitx::DefaultMarshaller<YivacyCandidateTagsConfig>(),
        fcitx::ToolTipAnnotation("选择要在候选中显示的来源、模型与纠错标签")};
);

inline RuntimeParameters toRuntimeParameters(const YivacyConfig &cfg,
                                              bool allowReranker) {
    RuntimeParameters p;
    p.abbrev_first_letter = *cfg.abbrevFirstLetter;
    p.abbrev_zh_ch_sh = *cfg.abbrevZhChSh;
    p.fuzzy.zh_z = *cfg.fuzzy->zhZ;
    p.fuzzy.ch_c = *cfg.fuzzy->chC;
    p.fuzzy.sh_s = *cfg.fuzzy->shS;
    p.fuzzy.an_ang = *cfg.fuzzy->anAng;
    p.fuzzy.en_eng = *cfg.fuzzy->enEng;
    p.fuzzy.in_ing = *cfg.fuzzy->inIng;
    p.fuzzy.n_l = *cfg.fuzzy->nl;
    p.fuzzy.f_h = *cfg.fuzzy->fh;
    p.octagram_context_enabled = *cfg.octagramContextEnabled;
    p.emoji_enabled = *cfg.emojiEnabled;
    p.symbol_enabled = *cfg.symbolEnabled;
    p.opencc_profile = static_cast<uint32_t>(*cfg.openccProfile);
    p.reranker_enabled = allowReranker && *cfg.rerankerEnabled;
    p.reranker_context_enabled = *cfg.rerankerContextEnabled;
    p.learning_enabled = *cfg.learningEnabled;
    return p;
}

} // namespace yivacy
