#include "yivacy_session_core.h"

#include <algorithm>
#include <cerrno>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <limits>
#include <locale>
#include <sstream>
#include <string_view>
#include <utility>
#include <vector>

#if !defined(_WIN32)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#else
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

namespace yivacy {

namespace {

constexpr bool isAsciiAlnum(uint32_t ch) noexcept {
    return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
}

constexpr bool acceptsCodeChar(uint32_t ch, bool composing, bool extension) noexcept {
    if (ch >= 'a' && ch <= 'z') {
        return true;
    }
    if ((ch >= 'A' && ch <= 'Z') || ch == '\'') {
        return composing;
    }
    if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '-') {
        return extension;
    }
    return false;
}

constexpr bool allowsPunctuationChar(uint32_t ch, bool extension) noexcept {
    return !extension && ch > 0x20 && ch < 0x7F && !isAsciiAlnum(ch);
}

int64_t selectedCandidateArg(const CandidatePage &page) noexcept {
    if (page.current && page.ids && page.selected < page.count) {
        return static_cast<int64_t>(page.ids[page.selected]);
    }
    return -1;
}

} // namespace

KeyRouteResult routeLogicalKey(YivacySession *session,
                               LogicalKeyEvent key,
                               bool composing,
                               bool extension,
                               const CandidatePage &page,
                               uint32_t mode) {
    auto applyOp = [&](YivacySessionOp op) -> KeyRouteResult {
        return {ffi::apply(session, op, mode), true, false};
    };

    switch (key.kind) {
    case LogicalKeyKind::Backspace:
        return composing ? applyOp({YIVACY_SESSION_OP_EDIT_BACKSPACE, 0, 0, nullptr})
                         : KeyRouteResult{};
    case LogicalKeyKind::Delete:
        return composing ? applyOp({YIVACY_SESSION_OP_EDIT_DELETE, 0, 0, nullptr})
                         : KeyRouteResult{};
    case LogicalKeyKind::Left:
        return composing ? applyOp({YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0, -1, nullptr})
                         : KeyRouteResult{};
    case LogicalKeyKind::Right:
        return composing ? applyOp({YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0, 1, nullptr})
                         : KeyRouteResult{};
    case LogicalKeyKind::Home:
        return composing
                   ? applyOp({YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0,
                              std::numeric_limits<int32_t>::min(), nullptr})
                   : KeyRouteResult{};
    case LogicalKeyKind::End:
        return composing
                   ? applyOp({YIVACY_SESSION_OP_EDIT_MOVE_CURSOR, 0,
                              std::numeric_limits<int32_t>::max(), nullptr})
                   : KeyRouteResult{};
    case LogicalKeyKind::Escape:
        return composing ? applyOp({YIVACY_SESSION_OP_CANCEL, 0, 0, nullptr}) : KeyRouteResult{};
    case LogicalKeyKind::Enter:
        return composing ? applyOp({YIVACY_SESSION_OP_COMMIT_PREEDIT, 0, 0, nullptr})
                         : KeyRouteResult{};
    case LogicalKeyKind::Character:
        break;
    }

    const uint32_t ch = key.unicode;
    if (ch == 0) {
        return {};
    }
    if (ch == ' ') {
        if (!composing) {
            return {};
        }
        return applyOp({YIVACY_SESSION_OP_COMMIT_WITH_SUFFIX, 0, selectedCandidateArg(page), ""});
    }
    if (acceptsCodeChar(ch, composing, extension)) {
        const uint32_t normalized = (ch >= 'A' && ch <= 'Z') ? (ch - 'A' + 'a') : ch;
        return applyOp({YIVACY_SESSION_OP_EDIT_CHAR, 0, static_cast<int64_t>(normalized), nullptr});
    }
    if (composing && ch >= '0' && ch <= '9') {
        const size_t offset = (ch == '0') ? 9 : static_cast<size_t>(ch - '1');
        if (offset < page.page_size) {
            if (page.current) {
                if (page.ids && offset < page.count) {
                    return applyOp({YIVACY_SESSION_OP_SELECT_CANDIDATE, 0,
                                    static_cast<int64_t>(page.ids[offset]), nullptr});
                }
            } else {
                auto refreshed = ffi::apply(
                    session, {YIVACY_SESSION_OP_REFRESH_CANDIDATES, 0, 0, nullptr},
                    YIVACY_QUERY_SYNC);
                if (refreshed.status != YIVACY_OK) {
                    return {std::move(refreshed), true, false};
                }
                const auto *view =
                    refreshed.snapshot ? yivacy_snapshot_view(refreshed.snapshot.get()) : nullptr;
                if (view && offset < view->candidate_count) {
                    return applyOp({YIVACY_SESSION_OP_SELECT_CANDIDATE, 0,
                                    static_cast<int64_t>(view->candidates[offset].id), nullptr});
                }
            }
        }
        return applyOp({YIVACY_SESSION_OP_EDIT_CHAR, 0, static_cast<int64_t>(ch), nullptr});
    }
    return {{YIVACY_OK, {}}, false, allowsPunctuationChar(ch, extension)};
}

void breakContext(YivacySession *session) {
    (void)ffi::apply(session, {YIVACY_SESSION_OP_BREAK_CONTEXT, 0, 0, nullptr});
}

std::string candidateTokenPath(YivacySession *session, uint32_t candidateId) {
    YivacyTokenPathView path{};
    if (yivacy_session_candidate_token_path(session, candidateId, &path) != YIVACY_OK) {
        return {};
    }
    std::string text;
    for (size_t i = 0; i < path.count; ++i) {
        if (i) {
            text += "'";
        }
        text += ffi::text(path.tokens[i].code);
    }
    return text;
}

std::string interruptText(InterruptCommitOption mode, YivacySession *session) {
    YivacyStr text{};
    if (mode == InterruptCommitOption::None ||
        yivacy_session_interrupt_preview(session, static_cast<uint32_t>(mode), &text) != YIVACY_OK) {
        return {};
    }
    return std::string(ffi::text(text));
}

namespace {

const uint8_t kEmptyBufferSentinel = 0;

#if !defined(_WIN32)
struct MappedRegion {
    void *addr = nullptr;
    size_t len = 0;
};

void releaseMappedRegion(void *userData) {
    auto *region = static_cast<MappedRegion *>(userData);
    if (!region) {
        return;
    }
    if (region->addr && region->len > 0) {
        ::munmap(region->addr, region->len);
    }
    delete region;
}
#else
void releaseVectorBuffer(void *userData) {
    delete static_cast<std::vector<uint8_t> *>(userData);
}
#endif

class OwnedBytesView {
public:
    OwnedBytesView() = default;
    ~OwnedBytesView() { reset(); }

    OwnedBytesView(const OwnedBytesView &) = delete;
    OwnedBytesView &operator=(const OwnedBytesView &) = delete;
    OwnedBytesView(OwnedBytesView &&) = delete;
    OwnedBytesView &operator=(OwnedBytesView &&) = delete;

    void reset() noexcept {
        if (view_.release) {
            view_.release(view_.user_data);
        }
        view_ = {};
    }

    void set(YivacyBytesView view) noexcept {
        reset();
        view_ = view;
    }

    YivacyBytesView transfer() noexcept {
        return std::exchange(view_, {});
    }

private:
    YivacyBytesView view_{};
};

std::filesystem::path pathFromUtf8(const std::string &utf8) {
#if defined(_WIN32)
    return std::filesystem::path(std::u8string_view(
        reinterpret_cast<const char8_t *>(utf8.data()), utf8.size()));
#else
    return std::filesystem::path(utf8);
#endif
}

std::string pathToUtf8(const std::filesystem::path &path) {
#if defined(_WIN32)
    const auto u8 = path.u8string();
    return std::string(reinterpret_cast<const char *>(u8.data()), u8.size());
#else
    return path.string();
#endif
}

// A nonempty sidecar can contain committed/recoverable data. An unrecognized
// filesystem object or failed stat is also a reason not to replace the database.
std::error_code checkEmptyOrMissing(const std::filesystem::path &path) {
    std::error_code ec;
    const auto size = std::filesystem::file_size(path, ec);
    if (ec == std::errc::no_such_file_or_directory) {
        return {};
    }
    if (ec) {
        return ec;
    }
    return size == 0 ? std::error_code{} : std::make_error_code(std::errc::device_or_resource_busy);
}

#if !defined(_WIN32)
std::error_code syncPath(const std::filesystem::path &path, int extraFlags = 0) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | extraFlags);
    if (fd < 0) {
        return {errno, std::generic_category()};
    }
    int rc;
    do {
        rc = ::fsync(fd);
    } while (rc < 0 && errno == EINTR);
    const int syncErrno = rc < 0 ? errno : 0;
    (void)::close(fd);
    return {syncErrno, std::generic_category()};
}
#endif

bool isReadableRegularFile(const std::filesystem::path &path) {
    std::error_code ec;
    if (!std::filesystem::is_regular_file(path, ec)) {
        return false;
    }
    std::ifstream ifs(path, std::ios::binary);
    return ifs.good();
}

bool loadResourceView(const std::string &pathStr,
                      bool allowMissing,
                      OwnedBytesView &out,
                      std::string &error) {
    if (pathStr.empty()) {
        return true;
    }
#if !defined(_WIN32)
    const int fd = ::open(pathStr.c_str(), O_RDONLY);
    if (fd < 0) {
        const int err = errno;
        if (allowMissing && err == ENOENT) {
            return true;
        }
        error = "failed to open " + pathStr + ": " + std::strerror(err);
        return false;
    }
    struct stat st{};
    if (::fstat(fd, &st) != 0) {
        const int err = errno;
        ::close(fd);
        error = "failed to stat " + pathStr + ": " + std::strerror(err);
        return false;
    }
    if (!S_ISREG(st.st_mode) || st.st_size < 0) {
        ::close(fd);
        error = "not a regular file: " + pathStr;
        return false;
    }
    const size_t len = static_cast<size_t>(st.st_size);
    if (len == 0) {
        ::close(fd);
        out.set({&kEmptyBufferSentinel, 0, nullptr, nullptr});
        return true;
    }
    void *mapped = ::mmap(nullptr, len, PROT_READ, MAP_PRIVATE, fd, 0);
    const int mapErr = errno;
    ::close(fd);
    if (mapped == MAP_FAILED) {
        error = "mmap failed for " + pathStr + ": " + std::strerror(mapErr);
        return false;
    }
    out.set({static_cast<const uint8_t *>(mapped), len, releaseMappedRegion,
             new MappedRegion{mapped, len}});
    return true;
#else
    const std::filesystem::path fsPath = pathFromUtf8(pathStr);
    std::error_code ec;
    const auto status = std::filesystem::status(fsPath, ec);
    if (ec == std::errc::no_such_file_or_directory) {
        if (allowMissing) {
            return true;
        }
        error = "resource file not found: " + pathStr;
        return false;
    }
    if (ec || !std::filesystem::is_regular_file(status)) {
        error = "not a regular file: " + pathStr;
        return false;
    }
    std::ifstream ifs(fsPath, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) {
        error = "failed to open " + pathStr;
        return false;
    }
    const std::streamsize size = ifs.tellg();
    if (size < 0) {
        error = "failed to query size of " + pathStr;
        return false;
    }
    if (size == 0) {
        out.set({&kEmptyBufferSentinel, 0, nullptr, nullptr});
        return true;
    }
    auto buffer = std::make_unique<std::vector<uint8_t>>(static_cast<size_t>(size));
    ifs.seekg(0, std::ios::beg);
    if (!ifs.read(reinterpret_cast<char *>(buffer->data()), size)) {
        error = "failed to read " + pathStr;
        return false;
    }
    out.set({buffer->data(), buffer->size(), releaseVectorBuffer, buffer.release()});
    return true;
#endif
}

bool loadRerankerResources(const EngineOpenSpec &spec,
                           OwnedBytesView &onnxView,
                           OwnedBytesView &tokenizerView,
                           OwnedBytesView &weightsView,
                           std::string &reason) {
    if (spec.reranker_dir.empty() || spec.ort_dylib_path.empty()) {
        reason = spec.reranker_dir.empty() ? "reranker directory is empty"
                                              : "onnxruntime library path is empty";
        return false;
    }
    const auto dir = pathFromUtf8(spec.reranker_dir);
    const auto onnx = dir / kRerankerOnnxFile;
    const auto tokenizer = dir / "tokenizer.json";
    const auto weights = dir / "reranker.json";
    for (const auto &path : {onnx, tokenizer, weights, pathFromUtf8(spec.ort_dylib_path)}) {
        if (!isReadableRegularFile(path)) {
            reason = "missing or unreadable reranker asset: " + pathToUtf8(path);
            return false;
        }
    }
    return loadResourceView(pathToUtf8(onnx), false, onnxView, reason) &&
           loadResourceView(pathToUtf8(tokenizer), false, tokenizerView, reason) &&
           loadResourceView(pathToUtf8(weights), false, weightsView, reason);
}

int computeUtcOffsetMinutes(const std::tm &localTm, std::time_t now) {
#if defined(_WIN32)
    std::tm utcTm{};
    if (gmtime_s(&utcTm, &now) != 0) {
        return 0;
    }
    std::tm localCopy = localTm;
    std::tm utcCopy = utcTm;
    // mktime interprets struct tm as local time; set isdst=0 for utcCopy to get exact difference.
    localCopy.tm_isdst = -1;
    utcCopy.tm_isdst = 0;
    const std::time_t localAsLocal = std::mktime(&localCopy);
    const std::time_t utcAsLocal = std::mktime(&utcCopy);
    if (localAsLocal == static_cast<std::time_t>(-1) ||
        utcAsLocal == static_cast<std::time_t>(-1)) {
        return 0;
    }
    return static_cast<int>(std::difftime(localAsLocal, utcAsLocal) / 60.0);
#else
    (void)now;
    return static_cast<int>(localTm.tm_gmtoff / 60);
#endif
}

} // namespace

std::string SurroundingContext::committed(std::string_view text) {
    std::string prefix = pending_.empty() ? confirmed_ : pending_.back();
    prefix.append(text);
    size_t chars = 0;
    for (size_t i = prefix.size(); i > 0; --i) {
        if ((prefix[i - 1] & 0xc0) != 0x80 && ++chars == maxChars) {
            prefix.erase(0, i - 1);
            break;
        }
    }
    // The client can acknowledge several commits in a single update.
    pending_.push_back(prefix);
    if (pending_.size() > maxChars) {
        pending_.pop_front();
    }
    return prefix;
}

void SurroundingContext::sync(YivacySession *session, std::string prefix, bool selection) {
    // Reinjecting our own text clears the engine's previous learning word.
    if (!selection) {
        auto echo = std::find(pending_.begin(), pending_.end(), prefix);
        if (echo != pending_.end()) {
            pending_.erase(pending_.begin(), std::next(echo));
            confirmed_ = std::move(prefix);
            return;
        }
        if (prefix == confirmed_) {
            return;
        }
    }
    pending_.clear();
    confirmed_ = std::move(prefix);
    yivacy_session_set_left_context(session, confirmed_.c_str(), YIVACY_LEFT_CONTEXT_PROVIDED);
}

bool hasReadyPendingUserDb(const std::filesystem::path &userDir) {
    if (userDir.empty()) {
        return false;
    }
    std::error_code ec;
    const auto size = std::filesystem::file_size(userDir / "user.db.pending", ec);
    return !ec && size >= 100;
}

PendingUserDbResult applyPendingUserDb(const std::filesystem::path &userDir) {
    if (!hasReadyPendingUserDb(userDir)) {
        return {};
    }
    const auto pending = userDir / "user.db.pending";
    const auto live = userDir / "user.db";
    // Closing the last SQLite connection normally checkpoints and deletes the
    // WAL and SHM. If recovery data remains, keep both databases intact and let
    // reopening the original store recover it. The next activation can retry.
    for (const char *name :
         {"user.db-wal", "user.db-journal", "user.db.pending-wal", "user.db.pending-journal"}) {
        if (const auto ec = checkEmptyOrMissing(userDir / name)) {
            return {false, ec};
        }
    }

#if !defined(_WIN32)
    if (const auto ec = syncPath(pending)) {
        return {false, ec};
    }
#endif
    // SHM is a rebuildable index; remove it only after verifying there is no
    // WAL data to recover. Any removal failure leaves both database files intact.
    for (const char *name : {"user.db-wal", "user.db-shm", "user.db-journal"}) {
        const auto sidecar = userDir / name;
        std::error_code ec;
        std::filesystem::remove(sidecar, ec);
        if (ec) {
            return {false, ec};
        }
    }

    // The two files share a directory. Never unlink the live database first.
#if defined(_WIN32)
    if (!::MoveFileExW(pending.c_str(), live.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
        return {false, {static_cast<int>(::GetLastError()), std::system_category()}};
    }
    return {true, {}};
#else
    // Persist the removal of the old sidecars before the new database could
    // reach disk under the live name, even if power is lost right after rename.
    if (const auto ec = syncPath(userDir, O_DIRECTORY)) {
        return {false, ec};
    }
    std::error_code ec;
    std::filesystem::rename(pending, live, ec);
    if (ec) {
        return {false, ec};
    }
    // Persist the directory entry as well as the file contents on Android.
    return {true, syncPath(userDir, O_DIRECTORY)};
#endif
}


std::string engineVersion() {
    const char *ver = yivacy_ffi_engine_version();
    return ver ? ver : "";
}

extern "C" bool yivacySystemClock(void * /*user_data*/, YivacyLocalDateTime *out_time) {
    if (!out_time) {
        return false;
    }
    const std::time_t now = std::time(nullptr);
    if (now == static_cast<std::time_t>(-1)) {
        return false;
    }
    std::tm localTm{};
#if defined(_WIN32)
    if (localtime_s(&localTm, &now) != 0) {
        return false;
    }
#else
    if (!localtime_r(&now, &localTm)) {
        return false;
    }
#endif
    // Rust LocalDateTime expects weekday 0=Sunday..6=Saturday (matches tm_wday) and 1-based month.
    out_time->year = static_cast<int32_t>(localTm.tm_year + 1900);
    out_time->month = static_cast<uint8_t>(localTm.tm_mon + 1);
    out_time->day = static_cast<uint8_t>(localTm.tm_mday);
    out_time->weekday = static_cast<uint8_t>(localTm.tm_wday);
    out_time->hour = static_cast<uint8_t>(localTm.tm_hour);
    out_time->minute = static_cast<uint8_t>(localTm.tm_min);
    out_time->second = static_cast<uint8_t>(std::min(localTm.tm_sec, 59));
    out_time->utc_offset_minutes = static_cast<int16_t>(computeUtcOffsetMinutes(localTm, now));
    out_time->unix_seconds = static_cast<int64_t>(now);
    return true;
}

static std::string serializeConfigJson(const RuntimeParameters &params) {
    const uint8_t maxEdits = std::min<uint8_t>(params.max_correction_edits, 2);
    const uint8_t minChars = std::clamp<uint8_t>(params.reranker_min_chars, 2, 32);
    const uint8_t minCodeLen = std::min<uint8_t>(params.reranker_min_code_len, 64);
    const uint8_t maxCandidates = std::clamp<uint8_t>(params.reranker_max_candidates, 2, 50);

    std::ostringstream oss;
    oss.imbue(std::locale::classic());
    oss << std::boolalpha;
    static constexpr const char *profiles[] = {"unchanged", "s2t", "s2tw", "s2twp", "s2hk"};
    oss << "{";
    oss << "\"extensions\":{";
    oss << "\"emoji_enabled\":" << params.emoji_enabled << ",";
    oss << "\"symbol_enabled\":" << params.symbol_enabled << ",";
    oss << "\"opencc_profile\":\"" << profiles[params.opencc_profile] << "\"},";
    oss << "\"pinyin\":{";
    oss << "\"max_correction_edits\":" << static_cast<unsigned>(maxEdits) << ",";
    oss << "\"abbreviations\":[";
    if (params.abbrev_first_letter) {
        oss << "{\"kind\":\"first_letter\"}";
    }
    if (params.abbrev_zh_ch_sh) {
        if (params.abbrev_first_letter) {
            oss << ",";
        }
        oss << "{\"kind\":\"initial_prefixes\",\"prefixes\":[\"zh\",\"ch\",\"sh\"]}";
    }
    oss << "],";
    oss << "\"fuzzy\":{";
    oss << "\"zh_z\":" << params.fuzzy.zh_z << ",";
    oss << "\"ch_c\":" << params.fuzzy.ch_c << ",";
    oss << "\"sh_s\":" << params.fuzzy.sh_s << ",";
    oss << "\"an_ang\":" << params.fuzzy.an_ang << ",";
    oss << "\"en_eng\":" << params.fuzzy.en_eng << ",";
    oss << "\"in_ing\":" << params.fuzzy.in_ing << ",";
    oss << "\"n_l\":" << params.fuzzy.n_l << ",";
    oss << "\"f_h\":" << params.fuzzy.f_h;
    oss << "}";
    oss << "},";

    oss << "\"octagram\":{\"context_enabled\":"
        << params.octagram_context_enabled << "},";

    oss << "\"reranker\":{";
    oss << "\"enabled\":" << params.reranker_enabled << ",";
    oss << "\"context_enabled\":" << params.reranker_context_enabled << ",";
    oss << "\"min_chars\":" << static_cast<unsigned>(minChars) << ",";
    oss << "\"min_code_len\":" << static_cast<unsigned>(minCodeLen) << ",";
    oss << "\"max_candidates\":" << static_cast<unsigned>(maxCandidates);
    oss << "},";

    const uint8_t maxAutoLearnChars = std::min<uint8_t>(params.learning_max_auto_learn_chars, 32);

    oss << "\"learning\":{\"enabled\":" << params.learning_enabled
        << ",\"max_auto_learn_chars\":" << static_cast<unsigned>(maxAutoLearnChars) << "}";
    oss << "}";
    return oss.str();
}

LearningStorePtr openLearningStore(const std::string &dbPath, uint32_t *errorCodeOut) {
    if (dbPath.empty()) {
        if (errorCodeOut) {
            *errorCodeOut = YIVACY_ERR_INVALID_INPUT;
        }
        return nullptr;
    }
    std::error_code ec;
    const auto parent = pathFromUtf8(dbPath).parent_path();
    if (!parent.empty()) {
        std::filesystem::create_directories(parent, ec);
    }
    YivacyLearningStore *raw = nullptr;
    const uint32_t rc = yivacy_learning_store_open(dbPath.c_str(), &raw);
    if (errorCodeOut) {
        *errorCodeOut = rc;
    }
    if (rc != YIVACY_OK || !raw) {
        return nullptr;
    }
    return LearningStorePtr(raw);
}

EngineOpenResult openYivacyEngine(const EngineOpenSpec &spec) {
    EngineOpenResult res;

    auto load = [&](const std::string &path, OwnedBytesView &view, uint32_t stage,
                    bool allowMissing = false) {
        if (loadResourceView(path, allowMissing, view, res.diagnostic)) {
            return true;
        }
        res.error_code = YIVACY_ERR_IO;
        res.open_stage = stage;
        return false;
    };
    OwnedBytesView dictView, octagramView, emojiOverridesView, symbolOverridesView;
    if (!load(spec.dictionary_path, dictView, YIVACY_OPEN_STAGE_DICTIONARY,
              spec.allow_missing_dictionary) ||
        !load(spec.octagram_path, octagramView, YIVACY_OPEN_STAGE_OCTAGRAM) ||
        !load(spec.emoji_overrides_path, emojiOverridesView, YIVACY_OPEN_STAGE_NONE) ||
        !load(spec.symbol_overrides_path, symbolOverridesView, YIVACY_OPEN_STAGE_NONE)) {
        return res;
    }

    RuntimeParameters effectiveParams = spec.params;
    OwnedBytesView rerankerOnnxView, rerankerTokenizerView, rerankerWeightsView;
    if (effectiveParams.reranker_enabled) {
        effectiveParams.reranker_enabled =
            loadRerankerResources(spec, rerankerOnnxView, rerankerTokenizerView,
                                  rerankerWeightsView, res.diagnostic);
    }

    const std::string configJson = serializeConfigJson(effectiveParams);

    YivacyEngineOpenOptions opts{};
    yivacy_engine_open_options_init(&opts);
    opts.dictionary = dictView.transfer();
    opts.octagram = octagramView.transfer();
    if (effectiveParams.reranker_enabled) {
        opts.reranker_onnx = rerankerOnnxView.transfer();
        opts.reranker_tokenizer = rerankerTokenizerView.transfer();
        opts.reranker_weights = rerankerWeightsView.transfer();
        opts.ort_dylib_path = spec.ort_dylib_path.c_str();
    }
    opts.config_json = configJson.c_str();
    opts.emoji_overrides_json = emojiOverridesView.transfer();
    opts.symbol_overrides_json = symbolOverridesView.transfer();
    opts.clock_fn = &yivacySystemClock;
    opts.learning_store = spec.learning_store;

    YivacyEngine *rawEngine = nullptr;
    uint32_t stage = YIVACY_OPEN_STAGE_NONE;
    const uint32_t rc = yivacy_engine_open(&opts, &rawEngine, &stage);
    res.error_code = rc;
    res.open_stage = stage;
    if (rc == YIVACY_OK && rawEngine) {
        res.engine.reset(rawEngine);
        res.reranker_active = effectiveParams.reranker_enabled;
    } else if (res.diagnostic.empty()) {
        std::ostringstream msg;
        msg << "yivacy_engine_open failed: code=" << rc << " stage=" << stage;
        if (const auto detail = lastFfiError(); !detail.empty()) {
            msg << " (" << detail << ")";
        }
        res.diagnostic = msg.str();
    }
    return res;
}

CandidateWorker::CandidateWorker(CompletionCallback onComplete)
    : onComplete_(std::move(onComplete)),
      thread_(&CandidateWorker::runLoop, this) {}

CandidateWorker::~CandidateWorker() {
    shutdown();
}

void CandidateWorker::submit(Job job) {
    if (!job.query) {
        return;
    }
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (stopping_) {
            return;
        }
        // The parameter owns the superseded query and releases it after unlocking.
        std::swap(pending_, job);
    }
    cv_.notify_one();
}

void CandidateWorker::clearPending() {
    ffi::Query dropped;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        dropped = std::move(pending_.query);
    }
}

void CandidateWorker::waitUntilIdle() {
    std::unique_lock<std::mutex> lock(mutex_);
    cv_.wait(lock, [this]() { return !runningQuery_ && !pending_.query; });
}

void CandidateWorker::shutdown() {
    ffi::Query dropped;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (stopping_) {
            return;
        }
        stopping_ = true;
        dropped = std::move(pending_.query);
    }
    dropped.reset();
    cv_.notify_all();
    if (thread_.joinable()) {
        thread_.join();
    }
}

void CandidateWorker::runLoop() {
    for (;;) {
        Job job;
        {
            std::unique_lock<std::mutex> lock(mutex_);
            cv_.wait(lock, [this]() { return stopping_ || pending_.query; });
            if (stopping_) {
                return;
            }
            job = std::move(pending_);
            runningQuery_ = true;
        }

        auto [rc, result] = ffi::run(std::move(job.query));
        {
            std::lock_guard<std::mutex> lock(mutex_);
            runningQuery_ = false;
        }
        cv_.notify_all();
        if (onComplete_) {
            onComplete_(job.ticket, rc, std::move(result));
        }
    }
}

} // namespace yivacy
