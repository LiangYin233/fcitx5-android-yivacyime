//! Android dictionary compilation and user dictionary management behind the C JNI bridge.

use serde::Deserialize;
use serde_json::{json, Value};
use std::ffi::{c_char, CString};
use std::fs;
use std::io::Write;
use std::panic::catch_unwind;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::UNIX_EPOCH;
use yivacy_dict::importer::{
    build_sources_to_bytes, dictionary_source_parts, BuildOptions, DiagnosticSeverity,
    DictionarySourceInput,
};
use yivacy_dict::MemoryDictionary;
use yivacy_user::{
    LearningStore, UserDictionaryClearScope, UserDictionaryLayer, UserDictionarySort,
};

// Large Rime dictionaries allocate millions of small objects during compilation.
#[cfg(target_os = "android")]
#[global_allocator]
static ALLOCATOR: mimalloc::MiMalloc = mimalloc::MiMalloc;

const MAX_USER_IMPORT_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq)]
#[serde(rename_all = "snake_case")]
enum UserDictionaryCategory {
    Permanent,
    Frequency,
    Context,
    Candidates,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case")]
enum Request {
    CompileDirectory {
        src_dir: PathBuf,
        out_bin: PathBuf,
        out_manifest: PathBuf,
    },
    ValidateBin {
        path: PathBuf,
    },
    ValidateOctagram {
        path: PathBuf,
    },
    UserDictionaryState {
        db_path: PathBuf,
        category: UserDictionaryCategory,
        #[serde(default)]
        page: u64,
        #[serde(default)]
        sort: UserDictionarySort,
        #[serde(default)]
        search: String,
        page_size: u8,
    },
    DeleteUserEntry {
        db_path: PathBuf,
        layer: UserDictionaryLayer,
        code: String,
        text: String,
    },
    DeleteBigram {
        db_path: PathBuf,
        previous_word: String,
        next_word: String,
    },
    ClearUserDictionary {
        db_path: PathBuf,
        scope: UserDictionaryClearScope,
    },
    ClearUserOverride {
        db_path: PathBuf,
        code: String,
        text: String,
    },
    ClearAllUserOverrides {
        db_path: PathBuf,
    },
    ExportUserJson {
        db_path: PathBuf,
        out_json: PathBuf,
    },
    MergeUserJson {
        db_path: PathBuf,
        json: PathBuf,
    },
}

fn error_json(message: impl AsRef<str>) -> Value {
    json!({"ok": false, "error": message.as_ref()})
}

fn json_to_cstring(value: Value) -> *mut c_char {
    // JSON escaping guarantees that any NUL in a value is encoded as an escape sequence.
    CString::new(value.to_string()).map_or(std::ptr::null_mut(), CString::into_raw)
}

fn write_atomic_bytes(path: &Path, bytes: &[u8]) -> Result<(), Value> {
    let parent = path
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent).map_err(|err| error_json(format!("创建目录失败: {err}")))?;
    let mut temp = tempfile::Builder::new()
        .prefix(".yivacy-out-")
        .suffix(".tmp")
        .tempfile_in(parent)
        .map_err(|err| error_json(format!("创建临时文件失败: {err}")))?;
    temp.write_all(bytes)
        .and_then(|()| temp.as_file().sync_all())
        .map_err(|err| error_json(format!("写入文件失败: {err}")))?;
    temp.persist(path)
        .map_err(|err| error_json(format!("保存目标文件失败: {err}")))?;
    Ok(())
}

fn read_bounded_bytes(path: &Path) -> Result<Vec<u8>, Value> {
    let meta = fs::metadata(path).map_err(|err| error_json(format!("读取文件信息失败: {err}")))?;
    if meta.len() > MAX_USER_IMPORT_BYTES {
        return Err(error_json("文件过大（上限 64 MiB）"));
    }
    fs::read(path).map_err(|err| error_json(format!("读取文件失败: {err}")))
}

fn open_user_store(db_path: &Path) -> Result<LearningStore, Value> {
    LearningStore::open(db_path)
        .map_err(|err| error_json(format!("打开用户词典数据库失败（{err}）")))
}

fn run_with_large_stack<F, T>(name: &str, f: F) -> Result<T, String>
where
    F: FnOnce() -> T + Send + 'static,
    T: Send + 'static,
{
    let builder = std::thread::Builder::new()
        .name(name.to_owned())
        .stack_size(8 * 1024 * 1024);
    let handle = builder
        .spawn(f)
        .map_err(|e| format!("创建编译线程失败: {e}"))?;
    handle
        .join()
        .map_err(|_| "词库处理线程发生内部异常".to_owned())
}

fn map_file(path: &Path) -> Result<memmap2::Mmap, String> {
    let file = fs::File::open(path).map_err(|err| format!("打开文件失败: {err}"))?;
    // SAFETY: Caller keeps `path` stable for the lifetime of the mapping.
    unsafe { memmap2::MmapOptions::new().map(&file) }.map_err(|err| format!("映射文件失败: {err}"))
}

fn load_image_file(path: &Path) -> Result<MemoryDictionary, String> {
    MemoryDictionary::from_shared(Arc::new(map_file(path)?)).map_err(|err| err.to_string())
}

struct LoadedDictSource {
    file: String,
    bytes: Vec<u8>,
    modified_unix_nanos: u64,
}

fn load_dictionary_sources(src_dir: &Path) -> Result<Vec<LoadedDictSource>, Value> {
    let entries =
        fs::read_dir(src_dir).map_err(|err| error_json(format!("读取词库源目录失败: {err}")))?;
    let mut sources = Vec::new();
    for entry in entries {
        let entry = entry.map_err(|err| error_json(format!("读取词库文件项失败: {err}")))?;
        let file_name = entry.file_name();
        let Some((file, _stem)) = file_name.to_str().and_then(dictionary_source_parts) else {
            continue;
        };
        let path = entry.path();
        let metadata = fs::metadata(&path)
            .map_err(|err| error_json(format!("读取词库文件信息失败: {err}")))?;
        if !metadata.is_file() {
            continue;
        }
        let modified_unix_nanos = metadata
            .modified()
            .ok()
            .and_then(|modified| modified.duration_since(UNIX_EPOCH).ok())
            .map_or(0, |duration| {
                u64::try_from(duration.as_nanos()).unwrap_or(u64::MAX)
            });
        let bytes = fs::read(&path)
            .map_err(|err| error_json(format!("读取词库文件 {file} 失败: {err}")))?;
        sources.push(LoadedDictSource {
            file: file.to_owned(),
            bytes,
            modified_unix_nanos,
        });
    }
    sources.sort_by(|left, right| left.file.cmp(&right.file));
    Ok(sources)
}

fn compile_directory(src_dir: &Path, out_bin: &Path, out_manifest: &Path) -> Result<usize, Value> {
    let loaded = load_dictionary_sources(src_dir)?;
    let inputs: Vec<DictionarySourceInput<'_>> = loaded
        .iter()
        .map(|source| DictionarySourceInput {
            file: &source.file,
            bytes: &source.bytes,
            modified_unix_nanos: source.modified_unix_nanos,
        })
        .collect();
    let options = BuildOptions {
        max_warnings: 0,
        max_errors: 10,
    };
    let report = build_sources_to_bytes(inputs, options)
        .map_err(|err| error_json(format!("词库编译失败（{err}）")))?;

    if report.error_count != 0 {
        let errors: Vec<_> = report
            .diagnostics
            .iter()
            .filter(|d| d.severity == DiagnosticSeverity::Error)
            .map(|d| json!({"file": d.file, "line": d.line, "message": d.message}))
            .collect();
        return Err(json!({
            "ok": false,
            "error": "词库语法或格式存在错误",
            "diagnostics": errors,
        }));
    }

    let files_json: Vec<_> = report
        .manifest
        .files
        .iter()
        .map(|f| {
            json!({
                "file": f.file,
                "name": f.name,
                "rows": f.rows,
                "bytes": f.bytes,
            })
        })
        .collect();

    let summary_manifest = json!({
        "source_digest": &report.manifest.source_digest,
        "total_rows": report.manifest.total_rows,
        "warning_count": report.warning_count,
        "files": files_json,
    });
    let manifest_bytes = serde_json::to_vec_pretty(&summary_manifest)
        .map_err(|err| error_json(format!("序列化词库清单失败: {err}")))?;

    write_atomic_bytes(out_bin, &report.dictionary)?;
    write_atomic_bytes(out_manifest, &manifest_bytes)?;
    Ok(report.manifest.total_rows)
}

fn validate_bin(path: &Path) -> Result<Value, Value> {
    let dict = load_image_file(path).map_err(error_json)?;
    Ok(json!({"ok": true, "rows": dict.candidate_count() as u64}))
}

fn validate_octagram(path: &Path) -> Result<Value, Value> {
    let bytes = map_file(path).map_err(error_json)?;
    yivacy_lm::validate_octagram_bytes(&bytes)
        .map_err(|err| error_json(format!("无效的 Octagram 模型（{err}）")))?;
    Ok(json!({"ok": true}))
}

fn read_clamped_page(
    requested_page: u64,
    page_size: u8,
    mut read: impl FnMut(u64) -> Result<(u64, Value), Value>,
) -> Result<(u64, Value), Value> {
    let size = u64::from(page_size);
    let (mut total_count, mut entries) =
        read(requested_page.saturating_mul(size).min(i64::MAX as u64))?;
    let page_index = requested_page.min(total_count.saturating_sub(1) / size);
    if page_index != requested_page && total_count > 0 {
        (total_count, entries) = read(page_index * size)?;
    }
    Ok((
        total_count,
        json!({"total_count": total_count, "page_index": page_index, "entries": entries}),
    ))
}

fn user_dictionary_state_impl(
    db_path: &Path,
    category: UserDictionaryCategory,
    requested_page: u64,
    sort: UserDictionarySort,
    search: &str,
    page_size: u8,
) -> Result<Value, Value> {
    if page_size == 0 {
        return Err(error_json("分页大小必须大于零"));
    }
    if !db_path.is_file() {
        return Ok(json!({
            "ok": true,
            "permanent_count": 0,
            "frequency_count": 0,
            "bigram_count": 0,
            "override_count": 0,
            "page": {"total_count": 0, "page_index": 0, "entries": []},
        }));
    }

    let store = open_user_store(db_path)?;
    let search = search.trim();
    let (active_total, page) = match category {
        UserDictionaryCategory::Permanent | UserDictionaryCategory::Frequency => {
            let layer = if category == UserDictionaryCategory::Permanent {
                UserDictionaryLayer::Permanent
            } else {
                UserDictionaryLayer::Frequency
            };
            read_clamped_page(requested_page, page_size, |offset| {
                let page = store
                    .dictionary_page(layer, offset, page_size, sort, search.to_owned())
                    .map_err(|err| error_json(format!("读取用户词典分页失败（{err}）")))?;
                Ok((page.total_count, json!(page.entries)))
            })?
        }
        UserDictionaryCategory::Context => read_clamped_page(requested_page, page_size, |offset| {
            let page = store
                .bigram_page(offset, page_size, sort, search.to_owned())
                .map_err(|err| error_json(format!("读取上下文记录失败（{err}）")))?;
            Ok((page.total_count, json!(page.entries)))
        })?,
        UserDictionaryCategory::Candidates => {
            read_clamped_page(requested_page, page_size, |offset| {
                let page = store
                    .override_page(offset, page_size)
                    .map_err(|err| error_json(format!("读取候选覆盖分页失败（{err}）")))?;
                Ok((page.total_count, json!(page.entries)))
            })?
        }
    };

    let count_layer = |layer| -> Result<u64, Value> {
        store
            .dictionary_page(layer, 0, 0, UserDictionarySort::default(), String::new())
            .map(|page| page.total_count)
            .map_err(|err| error_json(format!("读取用户词典统计失败（{err}）")))
    };
    let permanent_count = if category == UserDictionaryCategory::Permanent && search.is_empty() {
        active_total
    } else {
        count_layer(UserDictionaryLayer::Permanent)?
    };
    let frequency_count = if category == UserDictionaryCategory::Frequency && search.is_empty() {
        active_total
    } else {
        count_layer(UserDictionaryLayer::Frequency)?
    };
    let bigram_count = if category == UserDictionaryCategory::Context && search.is_empty() {
        active_total
    } else {
        store
            .bigram_page(0, 0, UserDictionarySort::default(), String::new())
            .map(|page| page.total_count)
            .map_err(|err| error_json(format!("读取上下文统计失败（{err}）")))?
    };
    let override_count = if category == UserDictionaryCategory::Candidates {
        active_total
    } else {
        store
            .override_page(0, 0)
            .map(|page| page.total_count)
            .map_err(|err| error_json(format!("读取候选覆盖统计失败（{err}）")))?
    };

    Ok(json!({
        "ok": true,
        "permanent_count": permanent_count,
        "frequency_count": frequency_count,
        "bigram_count": bigram_count,
        "override_count": override_count,
        "page": page,
    }))
}

fn update_existing_store<T, E: std::fmt::Display>(
    db_path: &Path,
    failure: &str,
    update: impl FnOnce(&LearningStore) -> Result<T, E>,
) -> Result<Value, Value> {
    if !db_path.is_file() {
        return Ok(json!({"ok": true}));
    }
    let store = open_user_store(db_path)?;
    update(&store).map_err(|err| error_json(format!("{failure}（{err}）")))?;
    store
        .flush()
        .map_err(|err| error_json(format!("保存用户词典失败（{err}）")))?;
    Ok(json!({"ok": true}))
}

fn user_dict_export_json_impl(db_path: &Path, out_json_path: &Path) -> Result<Value, Value> {
    let bytes = if db_path.is_file() {
        let store = open_user_store(db_path)?;
        store
            .export_json()
            .map_err(|err| error_json(format!("导出用户数据失败（{err}）")))?
    } else {
        br#"{"entries":[],"context_bigrams":[],"overrides":[]}"#.to_vec()
    };
    write_atomic_bytes(out_json_path, &bytes)?;
    Ok(json!({"ok": true}))
}

fn user_dict_merge_json_impl(db_path: &Path, json_path: &Path) -> Result<Value, Value> {
    let bytes = read_bounded_bytes(json_path)?;
    let store = open_user_store(db_path)?;
    let report = store.merge_json(&bytes).map_err(|err| {
        error_json(format!(
            "导入用户数据备份失败（请确认 JSON 格式有效，{err}）"
        ))
    })?;
    store
        .flush()
        .map_err(|err| error_json(format!("保存用户词典失败（{err}）")))?;
    Ok(json!({"ok": true, "report": report}))
}

fn dispatch(request: Request) -> Result<Value, Value> {
    match request {
        Request::CompileDirectory {
            src_dir,
            out_bin,
            out_manifest,
        } => {
            let rows = run_with_large_stack("yivacy-dict-build", move || {
                compile_directory(&src_dir, &out_bin, &out_manifest)
            })
            .map_err(error_json)??;
            Ok(json!({"ok": true, "total_rows": rows}))
        }
        Request::ValidateBin { path } => validate_bin(&path),
        Request::ValidateOctagram { path } => validate_octagram(&path),
        Request::UserDictionaryState {
            db_path,
            category,
            page,
            sort,
            search,
            page_size,
        } => user_dictionary_state_impl(&db_path, category, page, sort, &search, page_size),
        Request::DeleteUserEntry {
            db_path,
            layer,
            code,
            text,
        } => update_existing_store(&db_path, "删除词条失败", |store| {
            store.delete_dictionary_entry(layer, code, text)
        }),
        Request::DeleteBigram {
            db_path,
            previous_word,
            next_word,
        } => update_existing_store(&db_path, "删除上下文搭配失败", |store| {
            store.delete_bigram(previous_word, next_word)
        }),
        Request::ClearUserDictionary { db_path, scope } => {
            update_existing_store(&db_path, "清空用户词典失败", |store| {
                store.clear_dictionary(scope)
            })
        }
        Request::ClearUserOverride {
            db_path,
            code,
            text,
        } => update_existing_store(&db_path, "删除候选覆盖失败", |store| {
            store.clear_override(code, text)
        }),
        Request::ClearAllUserOverrides { db_path } => update_existing_store(
            &db_path,
            "清空候选覆盖失败",
            LearningStore::clear_all_overrides,
        ),
        Request::ExportUserJson { db_path, out_json } => {
            user_dict_export_json_impl(&db_path, &out_json)
        }
        Request::MergeUserJson { db_path, json } => user_dict_merge_json_impl(&db_path, &json),
    }
}

/// Executes a UTF-8 JSON command and returns a newly allocated JSON response.
///
/// # Safety
///
/// When `req_len > 0`, `req` must point to `req_len` readable bytes for the duration of the call.
/// Release the returned string with [`yivacy_dict_string_free`].
#[no_mangle]
pub unsafe extern "C" fn yivacy_dict_exec(req: *const u8, req_len: usize) -> *mut c_char {
    let outcome = catch_unwind(|| {
        if req.is_null() {
            return Err(error_json("请求参数为空"));
        }
        // SAFETY: Caller supplies `req_len` readable bytes for this call.
        let bytes = unsafe { std::slice::from_raw_parts(req, req_len) };
        let text =
            std::str::from_utf8(bytes).map_err(|_| error_json("请求不是有效的 UTF-8 编码"))?;
        let request: Request = serde_json::from_str(text)
            .map_err(|err| error_json(format!("请求格式无效：{err}")))?;
        dispatch(request)
    });
    let value = match outcome {
        Ok(Ok(val)) => val,
        Ok(Err(err)) => err,
        Err(_) => error_json("词库操作发生内部异常"),
    };
    json_to_cstring(value)
}

/// Releases a JSON string allocated by [`yivacy_dict_exec`].
///
/// # Safety
///
/// `ptr` must be null or an unmodified, still-owned string returned by this library.
#[no_mangle]
pub unsafe extern "C" fn yivacy_dict_string_free(ptr: *mut c_char) {
    if !ptr.is_null() {
        // SAFETY: The caller transfers ownership of the original CString allocation.
        drop(unsafe { CString::from_raw(ptr) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CStr;

    fn exec_json(request: Value) -> Value {
        let raw = request.to_string();
        let ptr = unsafe { yivacy_dict_exec(raw.as_ptr(), raw.len()) };
        assert!(!ptr.is_null());
        let text = unsafe { CStr::from_ptr(ptr) }
            .to_str()
            .expect("FFI output must be valid UTF-8")
            .to_owned();
        unsafe { yivacy_dict_string_free(ptr) };
        serde_json::from_str(&text).unwrap()
    }

    #[test]
    fn rejects_null_invalid_utf8_and_invalid_json() {
        let null_ptr = unsafe { yivacy_dict_exec(std::ptr::null(), 0) };
        let null_val: Value =
            serde_json::from_str(unsafe { CStr::from_ptr(null_ptr) }.to_str().unwrap()).unwrap();
        unsafe { yivacy_dict_string_free(null_ptr) };
        assert_eq!(null_val["ok"], false);

        let bad_utf8 = [0xffu8, 0xfeu8];
        let utf8_ptr = unsafe { yivacy_dict_exec(bad_utf8.as_ptr(), bad_utf8.len()) };
        let utf8_val: Value =
            serde_json::from_str(unsafe { CStr::from_ptr(utf8_ptr) }.to_str().unwrap()).unwrap();
        unsafe { yivacy_dict_string_free(utf8_ptr) };
        assert_eq!(utf8_val["ok"], false);

        let bad_json = b"{";
        let json_ptr = unsafe { yivacy_dict_exec(bad_json.as_ptr(), bad_json.len()) };
        let json_val: Value =
            serde_json::from_str(unsafe { CStr::from_ptr(json_ptr) }.to_str().unwrap()).unwrap();
        unsafe { yivacy_dict_string_free(json_ptr) };
        assert_eq!(json_val["ok"], false);
    }

    #[test]
    fn validates_octagram_before_installation() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("model.gram");
        let check = |image: &[u8]| {
            fs::write(&path, image).unwrap();
            exec_json(json!({"op": "validate_octagram", "path": path}))["ok"] == true
        };
        let mut image = [0u8; 52];
        let header = b"Rime::Grammar/1.0";
        image[..header.len()].copy_from_slice(header);
        image[36..40].copy_from_slice(&2u32.to_le_bytes());
        image[40..44].copy_from_slice(&4u32.to_le_bytes());
        image[48..52].copy_from_slice(&1u32.to_le_bytes());
        assert!(check(&image));
        assert!(!check(&image[..40]));
        image[48] = 0;
        assert!(!check(&image));
        assert!(!check(b"not a grammar"));
    }

    #[test]
    fn compiles_multiple_dicts_and_validates_bin() {
        let root = tempfile::tempdir().unwrap();
        let src_dir = root.path().join("dicts");
        let out_dir = root.path().join("build");
        fs::create_dir_all(&src_dir).unwrap();

        fs::write(
            src_dir.join("base.dict.yaml"),
            "---\nname: base\ncolumns:\n  - text\n  - code\n  - weight\n...\n你好\tni hao\t100\n世界\tshi jie\t80\n",
        )
        .unwrap();
        fs::write(
            src_dir.join("extra.dict.yaml"),
            "---\nname: 0012\ncolumns: [text, code, weight, comment]\n...\n顯著\txian zhu\t90\t明显\n你好\tni hao\t200\t问候\n",
        )
        .unwrap();

        let bin_path = out_dir.join("dictionary.bin");
        let manifest_path = out_dir.join("manifest.json");
        assert_eq!(
            exec_json(json!({
                "op": "compile_directory",
                "src_dir": src_dir,
                "out_bin": bin_path,
                "out_manifest": manifest_path,
            })),
            json!({"ok": true, "total_rows": 3})
        );
        assert!(bin_path.is_file());
        assert!(manifest_path.is_file());

        assert_eq!(
            exec_json(json!({"op": "validate_bin", "path": bin_path})),
            json!({"ok": true, "rows": 3})
        );

        // The Android compiler must simplify 顯 while retaining 著 in the final image.
        let image = load_image_file(&bin_path).unwrap();
        let entry = image.lookup("xianzhu", 1).next().unwrap();
        assert_eq!(entry.text(), "显著");
        assert_eq!(entry.annotation(), Some("明显"));
        drop(image);

        let original_image = fs::read(&bin_path).unwrap();
        let original_manifest = fs::read(&manifest_path).unwrap();
        let invalid_source = src_dir.join("invalid.dict.yaml");
        let header = "---\nname: invalid\ncolumns:\n  - text\n  - code\n  - weight\n...\n";
        fs::write(invalid_source, format!("{header}{}", "单列\n".repeat(12))).unwrap();
        let error = exec_json(json!({
            "op": "compile_directory",
            "src_dir": src_dir,
            "out_bin": bin_path,
            "out_manifest": manifest_path,
        }));
        assert_eq!(error["ok"], false);
        let diagnostics = error["diagnostics"].as_array().unwrap();
        assert_eq!(diagnostics.len(), 10);
        assert_eq!(diagnostics[0]["file"], "invalid.dict.yaml");
        assert_eq!(fs::read(&bin_path).unwrap(), original_image);
        assert_eq!(fs::read(&manifest_path).unwrap(), original_manifest);

        let mut bad_magic = original_image.clone();
        bad_magic[0] ^= 0xff;
        fs::write(&bin_path, bad_magic).unwrap();
        let error = load_image_file(&bin_path).expect_err("invalid magic");
        assert!(error.contains("dict.bad_magic"), "{error}");
        assert_eq!(
            exec_json(json!({"op": "validate_bin", "path": bin_path}))["ok"],
            false
        );

        fs::write(&bin_path, &original_image[..original_image.len() - 1]).unwrap();
        let error = load_image_file(&bin_path).expect_err("truncated image");
        assert!(
            error.contains("dict.section_out_of_bounds") || error.contains("dict.truncated"),
            "{error}"
        );
        assert_eq!(
            exec_json(json!({"op": "validate_bin", "path": bin_path}))["ok"],
            false
        );
    }

    #[test]
    fn rejects_corrupt_dictionary_bin() {
        let root = tempfile::tempdir().unwrap();
        let bad_bin = root.path().join("bad.bin");
        fs::write(&bad_bin, b"not a valid yivacy dictionary image").unwrap();
        assert_eq!(
            exec_json(json!({"op": "validate_bin", "path": bad_bin}))["ok"],
            false
        );
    }

    #[test]
    fn ffi_writes_compact_manifest_and_handles_four_byte_utf8() {
        let root = tempfile::tempdir().unwrap();
        let src_dir = root.path().join("dicts");
        let out_dir = root.path().join("build");
        fs::create_dir_all(&src_dir).unwrap();

        fs::write(
            src_dir.join("emoji😀.dict.yaml"),
            "---\nname: 词库😀𠀀\ncolumns:\n  - text\n  - code\n  - weight\n...\n你好\tni hao\t100\n你好\tni hao\t200\n",
        )
        .unwrap();

        let bin_path = out_dir.join("dictionary.bin");
        let manifest_path = out_dir.join("manifest.json");
        let parsed = exec_json(json!({
            "op": "compile_directory",
            "src_dir": src_dir,
            "out_bin": bin_path,
            "out_manifest": manifest_path,
        }));
        assert_eq!(parsed, json!({"ok": true, "total_rows": 1}));

        let manifest_json: Value = serde_json::from_str(&fs::read_to_string(&manifest_path).unwrap()).unwrap();
        assert!(manifest_json.get("warnings").is_none());
        assert_eq!(manifest_json["warning_count"], 1);
        assert_eq!(manifest_json["total_rows"], 1);
        assert_eq!(manifest_json["files"][0]["name"], "词库😀𠀀");
        assert!(manifest_json["source_digest"]
            .as_str()
            .is_some_and(|s| !s.is_empty()));
        assert_eq!(manifest_json["files"].as_array().map(Vec::len), Some(1));
    }

    #[test]
    fn mutations_do_not_create_a_missing_user_database() {
        let root = tempfile::tempdir().unwrap();
        let db = root.path().join("user.db");
        let ok = json!({"ok": true});
        assert_eq!(
            exec_json(json!({
                "op": "delete_user_entry",
                "db_path": db,
                "layer": "permanent",
                "code": "ni",
                "text": "N",
            })),
            ok
        );
        assert_eq!(
            exec_json(json!({"op": "clear_user_dictionary", "db_path": db, "scope": "all"})),
            ok
        );
        assert_eq!(
            exec_json(json!({
                "op": "clear_user_override",
                "db_path": db,
                "code": "ni",
                "text": "N",
            })),
            ok
        );
        assert_eq!(
            exec_json(json!({"op": "clear_all_user_overrides", "db_path": db})),
            ok
        );
        let page = exec_json(json!({
            "op": "user_dictionary_state",
            "db_path": db,
            "category": "candidates",
            "page": 7,
            "page_size": 8,
        }));
        assert_eq!(
            page["page"],
            json!({"total_count": 0, "page_index": 0, "entries": []})
        );
        assert_eq!(page["override_count"], 0);
        assert!(!db.exists());
    }

    #[test]
    fn user_dictionary_json_page_export_merge_and_wal_copy() {
        let root = tempfile::tempdir().unwrap();
        let db_path = root.path().join("user").join("user.db");
        let backup = json!({
            "entries": [
                {"layer": "permanent", "code": "zizaoci", "text": "自造词",
                 "reading": ["zi", "zao", "ci"], "frequency": 1, "effective_frequency": 1},
                {"layer": "frequency", "code": "nihao", "text": "你好", "source": "dictionary",
                 "reading": ["ni", "hao"], "frequency": 5, "effective_frequency": 5}
            ],
            "context_bigrams": [
                {"previous_word":"今天", "next_word":"天气", "frequency":5, "effective_frequency":5},
                {"previous_word":"天气", "next_word":"很好", "frequency":2, "effective_frequency":2}
            ]
        });
        let input = root.path().join("input.json");
        fs::write(&input, backup.to_string()).unwrap();
        assert_eq!(
            exec_json(json!({"op": "merge_user_json", "db_path": db_path, "json": input}))["ok"],
            true
        );

        let query = |category: &str, page: u64, sort: &str, search: &str, page_size: u8| {
            exec_json(json!({
                "op": "user_dictionary_state",
                "db_path": db_path,
                "category": category,
                "page": page,
                "sort": sort,
                "search": search,
                "page_size": page_size,
            }))
        };

        let counts = query("permanent", 0, "alphabetical", "", 8);
        assert_eq!(counts["permanent_count"], 1);
        assert_eq!(counts["frequency_count"], 1);
        assert_eq!(counts["bigram_count"], 2);
        assert_eq!(counts["override_count"], 0);
        assert_eq!(counts["page"]["entries"][0]["text"], "自造词");
        assert_eq!(counts["page"]["entries"][0]["probation"], true);

        let freq = query("frequency", 0, "insertion", "ni", 1);
        assert_eq!(freq["page"]["total_count"], 1);
        assert_eq!(freq["page"]["entries"][0]["probation"], false);

        let contexts = query("context", 99, "frequency", "天气", 1);
        assert_eq!(contexts["bigram_count"], 2);
        assert_eq!(contexts["page"]["total_count"], 2);
        assert_eq!(contexts["page"]["page_index"], 1);
        assert_eq!(contexts["page"]["entries"][0]["previous_word"], "天气");
        assert_eq!(contexts["page"]["entries"][0]["next_word"], "很好");
        assert_eq!(contexts["page"]["entries"][0]["frequency"], 2);

        let clamped = query("permanent", u64::MAX, "frequency", "zao", 1);
        assert_eq!(clamped["permanent_count"], 1);
        assert_eq!(clamped["frequency_count"], 1);
        assert_eq!(clamped["bigram_count"], 2);
        assert_eq!(clamped["page"]["page_index"], 0);
        assert_eq!(clamped["page"]["entries"][0]["text"], "自造词");

        let unmatched = query("permanent", 0, "insertion", "meiyou", 8);
        assert_eq!(unmatched["permanent_count"], 1);
        assert_eq!(unmatched["page"]["total_count"], 0);
        assert_eq!(unmatched["page"]["entries"].as_array().map(Vec::len), Some(0));

        let backup_json = root.path().join("backup.json");
        assert_eq!(
            exec_json(json!({"op": "export_user_json", "db_path": db_path, "out_json": backup_json}))["ok"],
            true
        );

        assert_eq!(
            exec_json(json!({
                "op": "delete_user_entry",
                "db_path": db_path,
                "layer": "permanent",
                "code": "zizaoci",
                "text": "自造词",
            }))["ok"],
            true
        );
        assert_eq!(query("permanent", 0, "frequency", "", 8)["permanent_count"], 0);

        assert_eq!(
            exec_json(json!({"op": "clear_user_dictionary", "db_path": db_path, "scope": "all"}))["ok"],
            true
        );
        assert_eq!(query("frequency", 0, "frequency", "", 8)["frequency_count"], 0);

        let merge_res = exec_json(json!({"op": "merge_user_json", "db_path": db_path, "json": backup_json}));
        assert_eq!(merge_res["ok"], true);
        assert_eq!(merge_res["report"]["context_bigrams"]["added"], 2);

        exec_json(json!({
            "op": "delete_bigram",
            "db_path": db_path,
            "previous_word": "今天",
            "next_word": "天气",
        }));
        let remaining = query("context", 0, "frequency", "", 8);
        assert_eq!(remaining["bigram_count"], 1);
        assert_eq!(remaining["page"]["entries"][0]["next_word"], "很好");

        exec_json(json!({
            "op": "clear_user_dictionary",
            "db_path": db_path,
            "scope": "context_bigram",
        }));
        let cleared = query("context", 0, "frequency", "", 8);
        assert_eq!(cleared["bigram_count"], 0);
        assert_eq!(cleared["frequency_count"], 1);
        assert_eq!(cleared["permanent_count"], 1);

        {
            let store = open_user_store(&db_path).unwrap();
            store
                .set_override(
                    "zizaoci".to_owned(),
                    "自造词".to_owned(),
                    yivacy_user::CandidateOverrideKind::Pinned,
                )
                .unwrap();
            store.flush().unwrap();
        }
        let override_state = query("candidates", 0, "frequency", "", 8);
        assert_eq!(override_state["override_count"], 1);
        assert_eq!(override_state["page"]["total_count"], 1);
        assert_eq!(override_state["page"]["entries"][0]["code"], "zizaoci");
        assert_eq!(override_state["page"]["entries"][0]["text"], "自造词");
        assert_eq!(override_state["page"]["entries"][0]["kind"], "pinned");

        assert_eq!(
            exec_json(json!({
                "op": "clear_user_override",
                "db_path": db_path,
                "code": "zizaoci",
                "text": "自造词",
            }))["ok"],
            true
        );
        assert_eq!(query("candidates", 0, "frequency", "", 8)["override_count"], 0);

        // Verify WAL-mode live copy (user.db + user.db-wal without -shm) is readable.
        let live_db = root.path().join("live").join("user.db");
        {
            let store = LearningStore::open(&live_db).unwrap();
            store.merge_json(&fs::read(&backup_json).unwrap()).unwrap();
            store.flush().unwrap();

            let copied_dir = root.path().join("copied");
            fs::create_dir_all(&copied_dir).unwrap();
            let copied_db = copied_dir.join("user.db");
            fs::copy(&live_db, &copied_db).unwrap();
            let live_wal = live_db.with_file_name("user.db-wal");
            if live_wal.is_file() {
                fs::copy(&live_wal, copied_dir.join("user.db-wal")).unwrap();
            }
            let copied_counts = exec_json(json!({
                "op": "user_dictionary_state",
                "db_path": copied_db,
                "category": "permanent",
                "page_size": 8,
            }));
            assert_eq!(copied_counts["permanent_count"], 1);
        }
    }
}
