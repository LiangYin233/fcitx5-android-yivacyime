#pragma once

#include <cstddef>
#include <fcitx-config/configuration.h>
#include <fcitx-config/option.h>

#include "yivacy_session_core.h"

namespace yivacy {

enum class OpenCCProfileOption {
    Unchanged = 0,
    S2T = 1,
    S2TW = 2,
    S2TWP = 3,
    S2HK = 4,
    S2HKP = 5,
};

struct OpenCCProfileMeta {
    const char *configName;
    const char *legacyName;
    const char *label;
    const char *shortLabel;
};

inline constexpr size_t kOpenCCProfileCount = 6;

inline constexpr OpenCCProfileMeta kOpenCCProfiles[kOpenCCProfileCount] = {
    {"Unchanged", "Unchanged (Simplified)", "保持原文", "简体"},
    {"S2T", "Traditional (OpenCC s2t)", "简体 → 繁体", "繁体"},
    {"S2TW", "Traditional Taiwan (s2tw)", "简体 → 台湾正体", "台湾正体"},
    {"S2TWP", "Traditional Taiwan Phrases (s2twp)", "简体 → 台湾正体（含惯用词）", "台湾惯用"},
    {"S2HK", "Traditional Hong Kong (s2hk)", "简体 → 香港繁体", "香港繁体"},
    {"S2HKP", "Traditional Hong Kong Phrases (s2hkp)", "简体 → 香港繁体（含惯用词）", "香港惯用"},
};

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
        if (raw == kOpenCCProfiles[i].configName || raw == kOpenCCProfiles[i].legacyName) {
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
        config.setValueByPath("Tooltip", "候选显示与上屏使用所选字形");
    }
};

enum class MaxCorrectionEditsOption {
    Off = 0,
    One = 1,
    Two = 2,
};

struct MaxCorrectionEditsMeta {
    const char *configName;
    const char *label;
    uint8_t edits;
};

inline constexpr size_t kMaxCorrectionEditsCount = 3;

inline constexpr MaxCorrectionEditsMeta kMaxCorrectionEdits[kMaxCorrectionEditsCount] = {
    {"0", "关闭拼写纠错", 0},
    {"1", "最多 1 处容错（默认）", 1},
    {"2", "最多 2 处容错", 2},
};

inline void marshallOption(fcitx::RawConfig &config,
                           const MaxCorrectionEditsOption value) {
    const auto idx = static_cast<size_t>(value);
    config = kMaxCorrectionEdits[idx < kMaxCorrectionEditsCount ? idx : 1].configName;
}

inline bool unmarshallOption(MaxCorrectionEditsOption &value,
                             const fcitx::RawConfig &config,
                             bool /*partial*/) {
    const auto &raw = config.value();
    for (size_t i = 0; i < kMaxCorrectionEditsCount; ++i) {
        if (raw == kMaxCorrectionEdits[i].configName) {
            value = static_cast<MaxCorrectionEditsOption>(i);
            return true;
        }
    }
    return false;
}

inline void dumpDescriptionHelper(fcitx::RawConfig &config, MaxCorrectionEditsOption *) {
    for (size_t i = 0; i < kMaxCorrectionEditsCount; ++i) {
        config.setValueByPath("Enum/" + std::to_string(i), kMaxCorrectionEdits[i].configName);
    }
}

struct MaxCorrectionEditsOptionAnnotation {
    bool skipDescription() const { return false; }
    bool skipSave() const { return false; }
    void dumpDescription(fcitx::RawConfig &config) const {
        for (size_t i = 0; i < kMaxCorrectionEditsCount; ++i) {
            config.setValueByPath("EnumI18n/" + std::to_string(i), kMaxCorrectionEdits[i].label);
        }
        config.setValueByPath("Tooltip", "允许拼音输入容错纠错的最大编辑数");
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
    fcitx::Option<bool> gram{this, "Gram", "gram（搭配模型）", true};
    fcitx::Option<bool> user{this, "User", "user（用户词典）", true};
    fcitx::Option<bool> onnx{this, "Onnx", "onnx（神经重排）", true};
    fcitx::Option<bool> correction{this, "Correction", "纠错（拼写纠错）", true};
);

using BoolTooltipOption =
    fcitx::OptionWithAnnotation<bool, fcitx::ToolTipAnnotation>;
using IntRangeTooltipOption =
    fcitx::Option<int, fcitx::IntConstrain, fcitx::DefaultMarshaller<int>, fcitx::ToolTipAnnotation>;
using FuzzyTooltipOption =
    fcitx::OptionWithAnnotation<YivacyFuzzyConfig, fcitx::ToolTipAnnotation>;
using CandidateTagsTooltipOption =
    fcitx::OptionWithAnnotation<YivacyCandidateTagsConfig, fcitx::ToolTipAnnotation>;
using OpenCCOption =
    fcitx::OptionWithAnnotation<OpenCCProfileOption, OpenCCProfileOptionAnnotation>;
using CorrectionEditsOption =
    fcitx::OptionWithAnnotation<MaxCorrectionEditsOption, MaxCorrectionEditsOptionAnnotation>;

FCITX_CONFIGURATION(
    YivacyConfig,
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
    CorrectionEditsOption maxCorrectionEdits{
        this, "MaxCorrectionEdits", "拼写纠错", MaxCorrectionEditsOption::One};
    FuzzyTooltipOption fuzzy{
        this, "Fuzzy", "模糊音", YivacyFuzzyConfig{},
        fcitx::NoConstrain<YivacyFuzzyConfig>(),
        fcitx::DefaultMarshaller<YivacyFuzzyConfig>(),
        fcitx::ToolTipAnnotation("关闭时仅匹配标准拼音")};

    BoolTooltipOption emojiEnabled{
        this, "EmojiEnabled", "表情联想", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("完整词条匹配时显示 Emoji 候选")};
    BoolTooltipOption symbolEnabled{
        this, "SymbolEnabled", "符号联想", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("完整词条匹配时显示符号候选")};
    OpenCCOption openccProfile{
        this, "OpenCCProfile", "输出字形", OpenCCProfileOption::Unchanged};

    CandidateTagsTooltipOption candidateTags{
        this, "CandidateTags", "候选标签显示", YivacyCandidateTagsConfig{},
        fcitx::NoConstrain<YivacyCandidateTagsConfig>(),
        fcitx::DefaultMarshaller<YivacyCandidateTagsConfig>(),
        fcitx::ToolTipAnnotation("选择要在候选中显示的来源、模型与纠错标签")};
    IntRangeTooltipOption candidatesPerPage{
        this, "CandidatesPerPage", "每页候选上限", 9,
        fcitx::IntConstrain(1, 9), fcitx::DefaultMarshaller<int>(),
        fcitx::ToolTipAnnotation("候选分页每页显示的候选词数量（1–9）")};
    BoolTooltipOption pagingPageUpDown{
        this, "PagingPageUpDown", "Page Up / Page Down 翻页", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("外接键盘中文输入时使用 Page Up / Page Down 翻页")};
    BoolTooltipOption pagingMinusEquals{
        this, "PagingMinusEquals", "- / = 翻页", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("外接键盘中文输入时使用减号 / 等号键翻页")};

    BoolTooltipOption rerankerEnabled{
        this, "RerankerEnabled", "YivacyIME-LM 神经重排", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("本地 INT8 量化语言模型，融合上下文语义与拼音特征对长句候选端侧精排")};
    BoolTooltipOption rerankerContextEnabled{
        this, "RerankerContextEnabled", "神经重排会话内连续上屏上下文", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("结合同会话最近已上屏文字做端侧条件重排")};
    BoolTooltipOption octagramEnabled{
        this, "OctagramEnabled", "启用 Octagram 搭配模型", true,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("加载已同步的 octagram.gram 搭配模型，提升长句召回")};
    BoolTooltipOption octagramContextEnabled{
        this, "OctagramContextEnabled", "Octagram 会话内连续上屏上下文", false,
        fcitx::NoConstrain<bool>(), fcitx::DefaultMarshaller<bool>(),
        fcitx::ToolTipAnnotation("保留同会话已上屏文字作搭配前文")};
);

inline RuntimeParameters toRuntimeParameters(const YivacyConfig &cfg,
                                              bool allowReranker) {
    RuntimeParameters p;
    const auto editsIdx = static_cast<size_t>(*cfg.maxCorrectionEdits);
    p.max_correction_edits =
        kMaxCorrectionEdits[editsIdx < kMaxCorrectionEditsCount ? editsIdx : 1].edits;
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
