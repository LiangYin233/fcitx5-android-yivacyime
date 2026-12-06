#pragma once

#include <fcitx-config/configuration.h>
#include <fcitx-config/enum.h>
#include <fcitx-config/option.h>
#include <fcitx-utils/i18n.h>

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

FCITX_CONFIG_ENUM_NAME_WITH_I18N(OpenCCProfileOption,
                                 N_("Unchanged (Simplified)"),
                                 N_("Traditional (OpenCC s2t)"),
                                 N_("Traditional Taiwan (s2tw)"),
                                 N_("Traditional Taiwan Phrases (s2twp)"),
                                 N_("Traditional Hong Kong (s2hk)"),
                                 N_("Traditional Hong Kong Phrases (s2hkp)"));

FCITX_CONFIGURATION(
    YivacyFuzzyConfig,
    fcitx::Option<bool> zhZ{this, "ZhZ", _("zh <-> z"), false};
    fcitx::Option<bool> chC{this, "ChC", _("ch <-> c"), false};
    fcitx::Option<bool> shS{this, "ShS", _("sh <-> s"), false};
    fcitx::Option<bool> anAng{this, "AnAng", _("an <-> ang"), false};
    fcitx::Option<bool> enEng{this, "EnEng", _("en <-> eng"), false};
    fcitx::Option<bool> inIng{this, "InIng", _("in <-> ing"), false};
    fcitx::Option<bool> nl{this, "NL", _("n <-> l"), false};
    fcitx::Option<bool> fh{this, "FH", _("f <-> h"), false};
);

FCITX_CONFIGURATION(
    YivacyConfig,
    fcitx::Option<int, fcitx::IntConstrain> maxCorrectionEdits{
        this, "MaxCorrectionEdits", _("Max spelling correction edits (0-2)"), 1,
        fcitx::IntConstrain(0, 2)};
    fcitx::Option<bool> abbrevFirstLetter{
        this, "AbbrevFirstLetter", _("First-letter abbreviation"), true};
    fcitx::Option<bool> abbrevZhChSh{
        this, "AbbrevZhChSh", _("zh/ch/sh initial prefix abbreviation"), true};
    fcitx::Option<YivacyFuzzyConfig> fuzzy{this, "Fuzzy", _("Fuzzy Pinyin")};

    fcitx::Option<bool> emojiEnabled{this, "EmojiEnabled", _("Emoji candidates"), true};
    fcitx::Option<bool> symbolEnabled{this, "SymbolEnabled", _("Symbol candidates"), true};
    fcitx::OptionWithAnnotation<OpenCCProfileOption, OpenCCProfileOptionI18NAnnotation>
        openccProfile{this, "OpenCCProfile", _("Traditional Chinese (OpenCC)"),
                        OpenCCProfileOption::Unchanged};

    fcitx::Option<bool> rerankerEnabled{
        this, "RerankerEnabled", _("Neural sentence reranker (ONNX)"), true};
    fcitx::Option<bool> rerankerContextEnabled{
        this, "RerankerContextEnabled", _("Use recent committed context for reranker"), true};
    fcitx::Option<bool> learningEnabled{
        this, "LearningEnabled", _("User learning persistence"), true};
);

inline RuntimeParameters toRuntimeParameters(const YivacyConfig &cfg,
                                              bool allowReranker) {
    RuntimeParameters p;
    p.max_correction_edits = static_cast<uint8_t>(*cfg.maxCorrectionEdits);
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
    p.emoji_enabled = *cfg.emojiEnabled;
    p.symbol_enabled = *cfg.symbolEnabled;
    p.opencc_profile = static_cast<uint32_t>(*cfg.openccProfile);
    p.reranker_enabled = allowReranker && *cfg.rerankerEnabled;
    p.reranker_context_enabled = *cfg.rerankerContextEnabled;
    p.learning_enabled = *cfg.learningEnabled;
    return p;
}

} // namespace yivacy
