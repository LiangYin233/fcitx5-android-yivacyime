# fcitx5-android-yivacyime Agent Instructions

## Task scope and permissions

### Read-only requests

Do not modify code, configuration, documentation, tests, or packaged files when the user is asking a question, requesting an explanation, or asking for investigation, research, or an audit. Inspect, report, and stop.

Only edit files when the user explicitly asks to modify, implement, fix, add, remove, or execute a change (`修改`、`实施`、`执行`、`修复`、`添加`、`删除`). If intent is ambiguous, finish the read-only analysis and ask before editing.

### README changes

Do not create, modify, rename, or delete any `README` or `README.*` file without explicit user permission for that README change. General requests to implement, refactor, clean up, or update docs do not grant permission.

## Implementation conventions

### Direct implementation

Unless explicitly requested, do not add compatibility layers, legacy or migration shims, fallback paths, or defensive guards for inputs and states the current code cannot produce. Implement the requested behavior directly; if a real caller, stored format, or platform constraint genuinely requires handling, report and ask first.

### Submodule and native boundaries

- `third_party/yivacy-ime` is a pinned upstream Git submodule (`ENGINE` + `yivacy-ffi` C ABI `v2`). Do not edit files inside `third_party/yivacy-ime` from this repository; update the submodule pointer only when explicitly requested.
- Keep plugin-specific code under `native/` (C++20 addon `libyivacy.so`, pure-C JNI bridge `libyivacy_dict_jni.so`, and standalone Rust crate `native/dict_compiler`) and `app/` (Android plugin module; Kotlin + Jetpack Compose UI).
- Keep `libyivacy_dict_jni.so` pure C (`LINKER_LANGUAGE C`) with no dependency on `libc++_shared.so` or `libFcitx5*`.
- `libyivacy.so` links `Fcitx5::Core` dynamically and relies on the host `fcitx5-android` app to provide `libFcitx5Core.so`, `libFcitx5Config.so`, `libFcitx5Utils.so`, and `libc++_shared.so`; keep those excluded in `app/build.gradle.kts` (`packaging.jniLibs.excludes`).
- Preserve 16 KB ELF LOAD alignment (`-z,max-page-size=16384` in `native/CMakeLists.txt`) and `packaging.jniLibs.useLegacyPackaging = true` in `app/build.gradle.kts`.

### Unit tests

Keep host C++ unit tests for `yivacy_session_core` in `native/tests/yivacy_core_tests.cpp` and Rust unit tests for the on-device dictionary compiler in `native/dict_compiler/src/lib.rs` (`#[cfg(test)] mod tests`).

### Format, ABI, and plugin metadata versions

Do not bump `YIVACY_FFI_ABI_VERSION`, Fcitx5 plugin `<apiVersion>` (`0.1` in `app/src/main/res/xml/plugin.xml`), `descriptor.json` schema, or dictionary/config format versions unless explicitly requested. Keep the existing formats without adding migration or compatibility code for previous layouts.

## Concurrency, lifecycle, and storage

### Ownership model

- **Main-thread Fcitx5 affinity**: All `YivacyAddon`, `YivacyState`, `YivacySession`, and `fcitx::InputContext` operations run on the Fcitx5 main event loop thread. Never access `YivacySession` or `fcitx::InputContext` from `CandidateWorker`.
- **Single-worker async candidate pipeline**: `CandidateWorker` (`native/src/yivacy_session_core.cpp`) runs one background thread with a single-slot `pending_` mailbox guarded by `mutex_` + `cv_`; `submit()` destroys any superseded unstarted `YivacyCandidateQuery`. `yivacy_query_run` always consumes its query handle, and completions hop back to the main thread via `instance_->eventDispatcher().schedule(...)`, gated by `alive_`, `engineGeneration_`, `sessionToken_`, and `querySeq_` before calling `yivacy_session_apply_query`.
- **Strict teardown ordering**: `YivacyAddon::~YivacyAddon()` must preserve teardown order: set `alive_` to `false` → clear action connections and menu → `worker_->shutdown()` (joins worker so no off-thread query outlives engine/store) → `destroyAllSessions()` → `engine_.reset()` → `learningStore_.reset()` (flushes and destroys `user.db`).
- **No built-in dictionary & SAF sync**: No dictionary is bundled in the APK (`stageYivacyAssets` removes any stale `dictionary.bin` and `verify_apk.py` rejects it). Rime `.dict.yaml` parsing and merging stay exclusively in `native/dict_compiler` (`yivacy_dict::importer`, invoked through `YivacyDictCompiler` JNI inside `DictionaryCompileService`, a bound service in the separate `:dictionary_compiler` process, with an 8 MB Rust worker thread stack), writing `dictionary.bin` before `manifest.json` atomically via `.tmp` + `sync_all` + `rename` inside app-private storage, then copying `dictionary.bin` (and optional `octagram.gram`) to Fcitx5's `data/yivacy/` via SAF (`FcitxSyncHelper`).
- **Hot-reload on activation**: `YivacyAddon::activate` compares `FileSignature` (existence, path, size, mtime) of `yivacy/dictionary.bin` and `yivacy/octagram.gram` via `reloadIfDataChanged()` and reopens the engine when changed, or when a ready `yivacy/user.db.pending` exists (applied over `user.db` in `openEngineFromConfig`). A failed engine open clears the stored signatures so the next activation retries.
- **Reranker pre-flight & open fallbacks**: `openYivacyEngine` validates `yivacyime_lm_v4.int8.onnx`, `tokenizer.json`, `reranker.json`, and sibling `libonnxruntime.so` before enabling ONNX reranking; `openEngineFromConfig` retries without octagram on `YIVACY_OPEN_STAGE_OCTAGRAM` failure and with an empty dictionary on `YIVACY_OPEN_STAGE_DICTIONARY` failure.

### Accepted assumptions & known exposure

Do not flag these accepted conditions or triaged windows as missing concurrency protection unless the underlying assumptions change:

- `yivacySystemClock` is stateless and thread-safe (`localtime_r` on POSIX/Android, `localtime_s` on Windows) and may be invoked from worker threads.
- `FcitxSyncHelper::syncFileToFcitx` deletes-and-recreates or truncates (`"wt"`) remote files in Fcitx5's `data/yivacy/` via SAF; a race with an active `YivacyAddon::activate()` during copy is accepted (subsequent activation reloads on signature change, and unreadable files fall back to empty dictionary or no octagram).
- `LibraryViewModel` serializes import/compile/sync work with `storageMutex` behind a modal progress dialog, and `LibraryRepository` runs compilation via `DictionaryCompileService`, without cross-process file locks.
- `YivacyAddon` does not add cross-process locks on `user.db`, `conf/yivacy.conf`, or `yivacy/dictionary.bin`; Fcitx5 runs a single IME service process per Android user.
- **Interrupt commit**: `InterruptCommit` (`None` / `Pinyin` / `FirstCandidate`) is applied only in `YivacyAddon::deactivate` via `YivacyState::commitInterrupted()`, never in `reset` (client-initiated resets must not commit). It is skipped on focus-out when the client lacks `ClientUnfocusCommit`, because Fcitx5 core already commits `clientPreedit` there. `FirstCandidate` falls back to the pinyin when candidates are not current, and does not go through the session or learning store. Destroying sessions while composing (`destroyAllSessions`, engine-generation change in `ensureSession`) clears the preedit UI.
- Configuration (`conf/yivacy.conf`) is loaded on startup, `setConfig`/`reloadConfig`, and `StatusArea` quick toggles, reopening the engine and invalidating stale `engineGeneration_` worker results.

## Workspaces, versions, and packaging

### Components and version ownership

The plugin semantic version (`x.x.x`) is independent from the pinned upstream YivacyIME `ENGINE` version:

| Group | Scope | Canonical version | Synchronized files |
| --- | --- | --- | --- |
| PLUGIN | `app/`, `native/`, `native/dict_compiler` | `app/build.gradle.kts` (`versionName`, `versionCode`) | `native/CMakeLists.txt` (`VERSION`), `native/dict_compiler/Cargo.toml` (`package.version`), `app/src/main/assets/usr/share/fcitx5/addon/yivacy.conf` (`Version`) |
| ENGINE | `third_party/yivacy-ime` submodule | `third_party/yivacy-ime/packages/engine/Cargo.toml`: `workspace.package.version` | Exposed at runtime via `yivacy_ffi_engine_version()`; updated only via submodule bumps |

Keep `app/src/main/res/xml/plugin.xml` `<apiVersion>` (`0.1`) aligned with `fcitx5-android`'s plugin API rather than the plugin release version.

Native Rust builds use Rust toolchain `1.96.0` (`scripts/build_rust_ffi.py` and `.github/workflows/build.yml`). `native/dict_compiler` has its own standalone Cargo workspace (`[workspace]` in `native/dict_compiler/Cargo.toml`, target dir `native/dict_compiler/target/`), while upstream `yivacy-ffi` builds from `third_party/yivacy-ime/packages/engine/Cargo.toml` (target dir `third_party/yivacy-ime/packages/engine/target/`), and both stage static libraries into `build/rust-ffi/<abi>/` (or `build/rust-ffi/host/`).

### Version increments & build variants

For implementation tasks, autonomously bump the PLUGIN semantic version once after the implementation settles (`patch` for fixes and internal refactors, `minor` for backward-compatible features; never `major` without explicit user confirmation), increment `versionCode` in `app/build.gradle.kts`, and keep all four PLUGIN version declarations synchronized. Honor user-specified versions, and keep current versions on doc-only, test-only, or commit-only tasks unless asked.

Build variants must pair with matching `fcitx5-android` host builds:
- `debug`: `org.fcitx.fcitx5.android.plugin.yivacy.debug` → pairs with `org.fcitx.fcitx5.android.debug`
- `release`: `org.fcitx.fcitx5.android.plugin.yivacy` → pairs with `org.fcitx.fcitx5.android` (release signing reads `KEYSTORE_PATH`/`KEYSTORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD` or untracked `signing.properties`; never commit signing configs, keystores, or `local.properties`)

## Validation and packaging

### Local checks & test scope

- **Prepare dependencies** (once per checkout or when `.deps/` is missing): `python3 scripts/prepare_fcitx5_deps.py` (fetches pinned `fcitx5` commit and `fcitx5-android/prebuilt` `libuv` + `libintl-lite`).
- **Rust unit tests**:
  - `cargo +1.96.0 test --manifest-path native/dict_compiler/Cargo.toml`
  - `cargo +1.96.0 test --manifest-path third_party/yivacy-ime/packages/engine/Cargo.toml -p yivacy-ffi`
- **Host C++ core tests** (run when changing `native/src/yivacy_session_core.*`, `native/tests/`, or FFI integration):
  - `python3 scripts/gen_smoke_dict.py build/ci/dictionary.bin`
  - `python3 scripts/build_rust_ffi.py --host-only --features-mode full`
  - Configure and build `yivacy_core_tests` via CMake (`-DYIVACY_BUILD_TESTS=ON -DYIVACY_ENABLE_RERANKER=ON -DYIVACY_ENABLE_LEARNING_STORE=ON -DYIVACY_FFI_LIB=<path>`) and run it with `YIVACY_TEST_DICTIONARY` pointing to `build/ci/dictionary.bin`.

### Packaging & runtime resources

Before committing changes that touch shipped code or packaged runtime inputs (`native/`, `app/`, Gradle/CMake config, `scripts/`, or submodule pin), rebuild and verify the plugin APK (skip for read-only, doc-only, or test-only tasks unless explicitly requested):

1. Cross-compile Rust staticlibs when `native/dict_compiler`, `third_party/yivacy-ime`, or `build/rust-ffi/` outputs changed or are missing: `python3 scripts/build_rust_ffi.py --abis arm64-v8a --features-mode full`
2. Assemble APKs: `./gradlew :app:assembleDebug :app:assembleRelease` (`.\gradlew.bat` on Windows). Gradle automatically runs `stageYivacyAssets` (staging `reranker/` assets from `third_party/yivacy-ime/assets/reranker/` when `yivacy.enableReranker=true`) and `generateDataDescriptor` (regenerating gitignored `app/src/main/assets/descriptor.json`).
3. Verify built APKs: `python3 scripts/verify_apk.py <apk_path> --abi <abi> --expect-reranker --ndk <ndk_path>` (checks required `.so` files, exclusion of `libc++_shared.so`/`libFcitx5*`, absence of built-in `dictionary.bin`, `descriptor.json` SHA-256 digests, exported addon/JNI/ORT symbols, and 16 KB ELF alignment).

Never claim an Android plugin build is complete from Cargo or CMake outputs alone; verify the assembled APK under `app/build/outputs/apk/`.

## Commit messages

Follow the repository format `<type>(<scope>): <subject>` (omit `(<scope>)` for repo-wide changes; join multiple scopes with commas, e.g., `fix(native,jni,app): ...`):

- **Types**: `feat`, `fix`, `refactor`, `perf`, `docs`, `test`, `chore`.
- **Subject**: Concise English imperative mood, lowercase, no trailing period.
- **Version suffix**: Append `(plugin X.Y.Z)` at the end of the subject when that commit updates the plugin semantic version.
