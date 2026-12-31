#pragma once

#include <cstdint>

namespace yivacy {

struct PunctuationEntry {
    uint32_t sym;
    bool shift;
    const char *text;
};

/// Chinese punctuation committed instead of the ASCII symbol, mirroring the
/// engine key-mapping table (`shared/host/src/key_mappings.rs`).
///
/// Shifted keys are listed twice: once as base symbol + Shift, and once as the
/// shifted keysym, because layouts normalise them either way.
inline constexpr PunctuationEntry kChinesePunctuation[] = {
    {',', false, "，"},
    {',', true, "《"},
    {'<', false, "《"},
    {'.', false, "。"},
    {'.', true, "》"},
    {'>', false, "》"},
    {';', false, "；"},
    {';', true, "："},
    {':', false, "："},
    {'/', false, "/"},
    {'/', true, "？"},
    {'?', false, "？"},
    {'[', false, "【"},
    {'[', true, "「"},
    {'{', false, "「"},
    {']', false, "】"},
    {']', true, "」"},
    {'}', false, "」"},
    {'!', false, "！"},
    {'$', false, "￥"},
    {'^', false, "……"},
    {'(', false, "（"},
    {')', false, "）"},
    {'_', false, "——"},
    {'\\', false, "、"},
};

inline const char *chinesePunctuation(uint32_t sym, bool shift) noexcept {
    for (const auto &entry : kChinesePunctuation) {
        if (entry.sym == sym && entry.shift == shift) {
            return entry.text;
        }
    }
    return nullptr;
}

inline bool isQuoteKey(uint32_t sym) noexcept {
    return sym == '\'' || sym == '"';
}

inline const char *quotePunctuation(uint32_t sym, bool closing) noexcept {
    if (sym == '\'') {
        return closing ? "’" : "‘";
    }
    if (sym == '"') {
        return closing ? "”" : "“";
    }
    return nullptr;
}

} // namespace yivacy
