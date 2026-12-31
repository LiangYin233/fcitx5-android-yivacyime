#pragma once

#include <cstddef>
#include <iterator>
#include <string>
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

template <typename Enum>
struct EnumConfigTraits;

template <typename Enum>
concept ConfigEnum = requires {
    EnumConfigTraits<Enum>::kEntries;
};

template <ConfigEnum Enum>
inline const auto &enumConfigMeta(Enum value) noexcept {
    const auto &entries = EnumConfigTraits<Enum>::kEntries;
    const auto idx = static_cast<size_t>(value);
    return entries[idx < std::size(entries) ? idx : 0];
}

template <ConfigEnum Enum>
inline void marshallOption(fcitx::RawConfig &config, const Enum value) {
    config = enumConfigMeta(value).configName;
}

template <ConfigEnum Enum>
inline bool unmarshallOption(Enum &value,
                             const fcitx::RawConfig &config,
                             bool /*partial*/) {
    const auto &entries = EnumConfigTraits<Enum>::kEntries;
    const auto &raw = config.value();
    for (size_t i = 0; i < std::size(entries); ++i) {
        if (raw == entries[i].configName) {
            value = static_cast<Enum>(i);
            return true;
        }
    }
    return false;
}

template <ConfigEnum Enum>
inline void dumpDescriptionHelper(fcitx::RawConfig &config, Enum *) {
    const auto &entries = EnumConfigTraits<Enum>::kEntries;
    for (size_t i = 0; i < std::size(entries); ++i) {
        config.setValueByPath("Enum/" + std::to_string(i), entries[i].configName);
    }
}

template <ConfigEnum Enum>
struct EnumOptionAnnotation {
    bool skipDescription() const { return false; }
    bool skipSave() const { return false; }
    void dumpDescription(fcitx::RawConfig &config) const {
        const auto &entries = EnumConfigTraits<Enum>::kEntries;
        for (size_t i = 0; i < std::size(entries); ++i) {
            config.setValueByPath("EnumI18n/" + std::to_string(i), entries[i].label);
        }
    }
};

template <>
struct EnumConfigTraits<OpenCCProfileOption> {
    static constexpr const auto &kEntries = kOpenCCProfiles;
};

inline const OpenCCProfileMeta &openccProfileMeta(OpenCCProfileOption profile) noexcept {
    return enumConfigMeta(profile);
}

struct InterruptCommitMeta {
    const char *configName;
    const char *label;
};

inline constexpr InterruptCommitMeta kInterruptCommits[] = {
    {"None", "不上屏"},
    {"Pinyin", "上屏拼音"},
    {"FirstCandidate", "上屏首选词"},
};

template <>
struct EnumConfigTraits<InterruptCommitOption> {
    static constexpr const auto &kEntries = kInterruptCommits;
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
    fcitx::OptionWithAnnotation<OpenCCProfileOption, EnumOptionAnnotation<OpenCCProfileOption>>;

using InterruptCommitConfigOption =
    fcitx::OptionWithAnnotation<InterruptCommitOption, EnumOptionAnnotation<InterruptCommitOption>>;

FCITX_CONFIGURATION(
    YivacyModelConfig,
    BoolTooltipOption rerankerEnabled{
        this, "RerankerEnabled", "神经重排", true, {}, {},
        fcitx::ToolTipAnnotation("使用本地 YivacyIME-LM 模型调整长句候选顺序")};
    BoolTooltipOption rerankerContextEnabled{
        this, "RerankerContextEnabled", "神经重排上下文", true, {}, {},
        fcitx::ToolTipAnnotation("重排时参考本次会话已上屏的文字或光标前的内容")};
    BoolTooltipOption octagramEnabled{
        this, "OctagramEnabled", "Octagram 搭配模型", true, {}, {},
        fcitx::ToolTipAnnotation("使用已同步的 octagram.gram 匹配长句中的词语搭配")};
    BoolTooltipOption octagramContextEnabled{
        this, "OctagramContextEnabled", "Octagram 上下文", true, {}, {},
        fcitx::ToolTipAnnotation("匹配搭配时参考本次会话已上屏的文字或光标前的内容")};
);

FCITX_CONFIGURATION(
    YivacyConfig,
    BoolTooltipOption predictionEnabled{
        this, "PredictionEnabled", "联想预测", true, {}, {},
        fcitx::ToolTipAnnotation("上屏后，根据上下文和学习记录推荐下一个字或词")};
    fcitx::Option<bool> learningEnabled{
        this, "LearningEnabled", "个性化学习", true};
    BoolTooltipOption emojiEnabled{
        this, "EmojiEnabled", "表情联想", true, {}, {},
        fcitx::ToolTipAnnotation("匹配完整词条时显示相关表情")};
    BoolTooltipOption symbolEnabled{
        this, "SymbolEnabled", "符号联想", true, {}, {},
        fcitx::ToolTipAnnotation("匹配完整词条时显示相关符号")};

    BoolTooltipOption chinesePunctuation{
        this, "ChinesePunctuation", "中文标点", true, {}, {},
        fcitx::ToolTipAnnotation("将英文标点转为中文标点，uu 扩展模式除外")};
    OpenCCOption openccProfile{
        this, "OpenCCProfile", "输出字形", OpenCCProfileOption::Unchanged};
    InterruptCommitConfigOption interruptCommit{
        this, "InterruptCommit", "切换输入法时的上屏方式", InterruptCommitOption::None};

    BoolTooltipOption abbrevFirstLetter{
        this, "AbbrevFirstLetter", "首字母简拼", true, {}, {},
        fcitx::ToolTipAnnotation("输入 nh 可匹配「你好」")};
    BoolTooltipOption abbrevZhChSh{
        this, "AbbrevZhChSh", "zh / ch / sh 简拼", true, {}, {},
        fcitx::ToolTipAnnotation("使用双字母声母简拼，不影响末尾拼音补全")};
    FuzzyTooltipOption fuzzy{
        this, "Fuzzy", "模糊音", {}, {}, {},
        fcitx::ToolTipAnnotation("选择可混用的声母和韵母")};

    fcitx::Option<bool> showTokenPath{
        this, "ShowTokenPath", "显示首选分词路径（拼音）", false};
    CandidateTagsTooltipOption candidateTags{
        this, "CandidateTags", "候选标签", {}, {}, {},
        fcitx::ToolTipAnnotation("选择候选词旁显示的来源、模型和纠错标签")};

    fcitx::OptionWithAnnotation<YivacyModelConfig, fcitx::ToolTipAnnotation> models{
        this, "Models", "语言模型", {}, {}, {},
        fcitx::ToolTipAnnotation("神经重排、Octagram 搭配模型及上下文设置")};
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
    p.octagram_context_enabled = *cfg.models->octagramContextEnabled;
    p.emoji_enabled = *cfg.emojiEnabled;
    p.symbol_enabled = *cfg.symbolEnabled;
    p.opencc_profile = static_cast<uint32_t>(*cfg.openccProfile);
    p.reranker_enabled = allowReranker && *cfg.models->rerankerEnabled;
    p.reranker_context_enabled = *cfg.models->rerankerContextEnabled;
    p.learning_enabled = *cfg.learningEnabled;
    return p;
}

} // namespace yivacy
