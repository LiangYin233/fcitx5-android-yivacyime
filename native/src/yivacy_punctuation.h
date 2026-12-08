#pragma once

#include <cstdint>

namespace yivacy {

// Printable ASCII keysyms use their own code point, so this table stays free of
// Fcitx5 headers and is covered by the host unit tests.
namespace punct {
constexpr uint32_t kExclam = 0x21;
constexpr uint32_t kQuotedbl = 0x22;
constexpr uint32_t kDollar = 0x24;
constexpr uint32_t kApostrophe = 0x27;
constexpr uint32_t kParenLeft = 0x28;
constexpr uint32_t kParenRight = 0x29;
constexpr uint32_t kComma = 0x2C;
constexpr uint32_t kMinus = 0x2D;
constexpr uint32_t kPeriod = 0x2E;
constexpr uint32_t kSlash = 0x2F;
constexpr uint32_t kColon = 0x3A;
constexpr uint32_t kSemicolon = 0x3B;
constexpr uint32_t kLess = 0x3C;
constexpr uint32_t kGreater = 0x3E;
constexpr uint32_t kQuestion = 0x3F;
constexpr uint32_t kBracketLeft = 0x5B;
constexpr uint32_t kBackslash = 0x5C;
constexpr uint32_t kBracketRight = 0x5D;
constexpr uint32_t kAsciiCircum = 0x5E;
constexpr uint32_t kUnderscore = 0x5F;
constexpr uint32_t kBraceLeft = 0x7B;
constexpr uint32_t kBraceRight = 0x7D;
} // namespace punct

struct PunctuationEntry {
    uint32_t sym;
    bool shift;
    const char *text;
};

/// Chinese punctuation committed instead of the ASCII symbol, mirroring the
/// engine key-mapping table (`shared/host/src/key_mappings.rs`).
///
/// Shifted keys are listed twice: once as base symbol + Shift, and once as the
/// shifted keysym, because layouts normalise them either way. `\` is absent on
/// purpose: it stays an input-code character so `num\` / `time\` still open.
inline constexpr PunctuationEntry kChinesePunctuation[] = {
    {punct::kComma, false, "，"},
    {punct::kComma, true, "《"},
    {punct::kLess, false, "《"},
    {punct::kPeriod, false, "。"},
    {punct::kPeriod, true, "》"},
    {punct::kGreater, false, "》"},
    {punct::kSemicolon, false, "；"},
    {punct::kSemicolon, true, "："},
    {punct::kColon, false, "："},
    {punct::kSlash, false, "/"},
    {punct::kSlash, true, "？"},
    {punct::kQuestion, false, "？"},
    {punct::kBracketLeft, false, "【"},
    {punct::kBracketLeft, true, "「"},
    {punct::kBraceLeft, false, "「"},
    {punct::kBracketRight, false, "】"},
    {punct::kBracketRight, true, "」"},
    {punct::kBraceRight, false, "」"},
    {punct::kExclam, false, "！"},
    {punct::kDollar, false, "￥"},
    {punct::kAsciiCircum, false, "……"},
    {punct::kParenLeft, false, "（"},
    {punct::kParenRight, false, "）"},
    {punct::kUnderscore, false, "——"},
};

/// Returns the UTF-8 replacement for `sym`, or nullptr when the symbol is not
/// part of the Chinese punctuation set (letters, digits, quotes, `\`, `-`).
inline const char *chinesePunctuation(uint32_t sym, bool shift) noexcept {
    for (const auto &entry : kChinesePunctuation) {
        if (entry.sym == sym && entry.shift == shift) {
            return entry.text;
        }
    }
    return nullptr;
}

/// Quotes alternate between the opening and the closing character.
enum class QuoteKind { None, Single, Double };

inline QuoteKind quoteKind(uint32_t sym) noexcept {
    switch (sym) {
    case punct::kApostrophe:
        return QuoteKind::Single;
    case punct::kQuotedbl:
        return QuoteKind::Double;
    default:
        return QuoteKind::None;
    }
}

inline const char *quotePunctuation(QuoteKind kind, bool closing) noexcept {
    switch (kind) {
    case QuoteKind::Single:
        return closing ? "’" : "‘";
    case QuoteKind::Double:
        return closing ? "”" : "“";
    default:
        return nullptr;
    }
}

} // namespace yivacy
