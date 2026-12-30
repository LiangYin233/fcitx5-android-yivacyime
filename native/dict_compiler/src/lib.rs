//! Android dictionary compilation and validation behind the C JNI bridge.

use serde_json::{json, Value};
use std::ffi::{c_char, CStr, CString};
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

fn error_json(message: impl AsRef<str>) -> Value {
    json!({"ok": false, "error": message.as_ref()})
}

unsafe fn read_required_path(ptr: *const c_char) -> Result<PathBuf, Value> {
    if ptr.is_null() {
        return Err(error_json("参数路径为空"));
    }
    // SAFETY: The caller supplies a readable NUL-terminated string.
    unsafe { CStr::from_ptr(ptr) }
        .to_str()
        .map(PathBuf::from)
        .map_err(|_| error_json("路径不是有效的 UTF-8 编码"))
}

unsafe fn read_required_str(ptr: *const c_char) -> Result<String, Value> {
    if ptr.is_null() {
        return Err(error_json("字符串参数为空"));
    }
    // SAFETY: The caller supplies a readable NUL-terminated string.
    unsafe { CStr::from_ptr(ptr) }
        .to_str()
        .map(str::to_owned)
        .map_err(|_| error_json("字符串不是有效的 UTF-8 编码"))
}

fn json_to_cstring(value: Value) -> *mut c_char {
    // JSON escaping guarantees that any NUL in a value is encoded as an escape sequence.
    CString::new(value.to_string()).map_or(std::ptr::null_mut(), CString::into_raw)
}

fn write_atomic_bytes(path: &Path, bytes: &[u8]) -> Result<(), Value> {
    let parent = output_parent(path);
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

fn parse_clear_scope(scope: u32) -> Result<UserDictionaryClearScope, Value> {
    match scope {
        0 => Ok(UserDictionaryClearScope::Frequency),
        1 => Ok(UserDictionaryClearScope::Permanent),
        2 => Ok(UserDictionaryClearScope::All),
        3 => Ok(UserDictionaryClearScope::ContextBigram),
        _ => Err(error_json("无效的清空范围")),
    }
}

const MAX_USER_IMPORT_BYTES: u64 = 64 * 1024 * 1024;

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

fn run_json_op<F>(panic_msg: &str, op: F) -> *mut c_char
where
    F: FnOnce() -> Result<Value, Value> + std::panic::UnwindSafe,
{
    let outcome = catch_unwind(op);
    let value = match outcome {
        Ok(Ok(val)) => val,
        Ok(Err(err)) => err,
        Err(_) => error_json(panic_msg),
    };
    json_to_cstring(value)
}

fn output_parent(path: &Path) -> &Path {
    path.parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."))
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

/// Compiles Rime sources and writes the Android dictionary image and manifest.
///
/// # Safety
///
/// Each path pointer must be null or point to a readable NUL-terminated string.
/// Release the returned string with [`yivacy_dict_string_free`].
#[no_mangle]
pub unsafe extern "C" fn yivacy_compile_dictionary_dir(
    src_dir: *const c_char,
    out_bin_path: *const c_char,
    out_manifest_path: *const c_char,
) -> *mut c_char {
    run_json_op("词库编译发生内部异常", || {
        // SAFETY: The JNI caller holds the three strings until this call returns.
        let (src, bin, manifest) = unsafe {
            (
                read_required_path(src_dir)?,
                read_required_path(out_bin_path)?,
                read_required_path(out_manifest_path)?,
            )
        };
        let rows = run_with_large_stack("yivacy-dict-build", move || {
            compile_directory(&src, &bin, &manifest)
        })
        .map_err(error_json)??;
        Ok(json!({"ok": true, "total_rows": rows}))
    })
}

/// Checks an Octagram image before replacing the installed model.
///
/// # Safety
/// The path must be a readable NUL-terminated string and the file must remain
/// unchanged until this function returns.
#[no_mangle]
pub unsafe extern "C" fn yivacy_validate_octagram(path: *const c_char) -> bool {
    catch_unwind(|| {
        // SAFETY: The caller holds the path string until this call returns.
        let Ok(path) = (unsafe { read_required_path(path) }) else {
            return false;
        };
        map_file(&path).is_ok_and(|bytes| yivacy_lm::validate_octagram_bytes(&bytes).is_ok())
    })
    .unwrap_or(false)
}

/// Validates a compiled dictionary image and returns its candidate count.
///
/// # Safety
///
/// `bin_path` must be null or point to a readable NUL-terminated string. Keep the
/// image file stable during the call. `out_rows` must be null or point to a
/// writable, non-aliasing slot.
#[no_mangle]
pub unsafe extern "C" fn yivacy_validate_dictionary_bin(
    bin_path: *const c_char,
    out_rows: *mut u64,
) -> i32 {
    let result = catch_unwind(|| {
        if !out_rows.is_null() {
            // SAFETY: The caller provides a writable slot.
            unsafe {
                *out_rows = 0;
            }
        }
        // SAFETY: The caller holds the path string until this call returns.
        let path = match unsafe { read_required_path(bin_path) } {
            Ok(path) => path,
            Err(_) => return 1,
        };
        match run_with_large_stack("yivacy-dict-val", move || {
            load_image_file(&path).map(|dict| dict.candidate_count() as u64)
        }) {
            Ok(Ok(rows)) => {
                if !out_rows.is_null() {
                    // SAFETY: The caller provides a writable slot.
                    unsafe {
                        *out_rows = rows;
                    }
                }
                0
            }
            Ok(Err(_)) => 2,
            Err(_) => 3,
        }
    });
    result.unwrap_or(99)
}

/// Releases a JSON string allocated by compiler or user-dictionary FFI calls.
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

/// Returns the bundled upstream engine version as a newly allocated JSON response.
#[no_mangle]
pub extern "C" fn yivacy_dict_engine_version() -> *mut c_char {
    json_to_cstring(json!({"ok": true, "version": env!("YIVACY_ENGINE_VERSION")}))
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

#[derive(serde::Deserialize, Default)]
struct PageQuery {
    page: u64,
    sort: UserDictionarySort,
    search: String,
}

#[derive(serde::Deserialize, Default)]
struct DictionaryQuery {
    permanent: PageQuery,
    frequency: PageQuery,
    bigrams: PageQuery,
    override_page: u64,
    page_size: u8,
}

fn read_filtered_page(
    requested_page: u64,
    page_size: u8,
    search: &str,
    mut read: impl FnMut(u64, u8, String) -> Result<(u64, Value), Value>,
) -> Result<(u64, Value), Value> {
    let search = search.trim();
    let (mut total, page) = read_clamped_page(requested_page, page_size, |offset| {
        read(offset, page_size, search.to_owned())
    })?;
    if !search.is_empty() {
        total = read(0, 0, String::new())?.0;
    }
    Ok((total, page))
}

fn user_dictionary_state_impl(db_path: &Path, query: DictionaryQuery) -> Result<Value, Value> {
    let page_size = query.page_size;
    if page_size == 0 {
        return Err(error_json("分页大小必须大于零"));
    }
    if !db_path.is_file() {
        let empty = json!({"total_count": 0, "page_index": 0, "entries": []});
        return Ok(json!({
            "ok": true,
            "permanent_count": 0,
            "frequency_count": 0,
            "bigram_count": 0,
            "permanent": empty,
            "frequency": empty,
            "overrides": empty,
            "context_bigrams": empty,
        }));
    }

    let store = open_user_store(db_path)?;
    let read_layer = |layer, filter: PageQuery| -> Result<_, Value> {
        read_filtered_page(
            filter.page,
            page_size,
            &filter.search,
            |offset, limit, search| {
                let page = store
                    .dictionary_page(layer, offset, limit, filter.sort, search)
                    .map_err(|err| error_json(format!("读取用户词典分页失败（{err}）")))?;
                Ok((page.total_count, json!(page.entries)))
            },
        )
    };
    let (permanent_count, permanent) = read_layer(UserDictionaryLayer::Permanent, query.permanent)?;
    let (frequency_count, frequency) = read_layer(UserDictionaryLayer::Frequency, query.frequency)?;
    let (_, overrides) = read_clamped_page(query.override_page, page_size, |offset| {
        let page = store
            .override_page(offset, page_size)
            .map_err(|err| error_json(format!("读取候选覆盖分页失败（{err}）")))?;
        Ok((page.total_count, json!(page.entries)))
    })?;

    let sort = query.bigrams.sort;
    let (bigram_count, bigrams) = read_filtered_page(
        query.bigrams.page,
        page_size,
        &query.bigrams.search,
        |offset, limit, search| {
            let page = store
                .bigram_page(offset, limit, sort, search)
                .map_err(|err| error_json(format!("读取上下文记录失败（{err}）")))?;
            Ok((page.total_count, json!(page.entries)))
        },
    )?;
    Ok(json!({
        "ok": true,
        "permanent_count": permanent_count,
        "frequency_count": frequency_count,
        "bigram_count": bigram_count,
        "permanent": permanent,
        "frequency": frequency,
        "overrides": overrides,
        "context_bigrams": bigrams,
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

fn user_dict_delete_impl(
    db_path: &Path,
    layer: UserDictionaryLayer,
    code: String,
    text: String,
) -> Result<Value, Value> {
    update_existing_store(db_path, "删除词条失败", |store| {
        store.delete_dictionary_entry(layer, code, text)
    })
}

fn delete_bigram(db_path: &Path, previous: String, next: String) -> Result<Value, Value> {
    update_existing_store(db_path, "删除上下文搭配失败", |store| {
        store.delete_bigram(previous, next)
    })
}

fn user_dict_clear_impl(db_path: &Path, scope: UserDictionaryClearScope) -> Result<Value, Value> {
    update_existing_store(db_path, "清空用户词典失败", |store| {
        store.clear_dictionary(scope)
    })
}

fn user_override_clear_impl(db_path: &Path, code: String, text: String) -> Result<Value, Value> {
    update_existing_store(db_path, "删除候选覆盖失败", |store| {
        store.clear_override(code, text)
    })
}

fn user_override_clear_all_impl(db_path: &Path) -> Result<Value, Value> {
    update_existing_store(
        db_path,
        "清空候选覆盖失败",
        LearningStore::clear_all_overrides,
    )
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

/// # Safety
/// `db_path` and `query` must be readable NUL-terminated UTF-8 strings.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_dictionary_state(
    db_path: *const c_char,
    query: *const c_char,
) -> *mut c_char {
    run_json_op("读取用户词典发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 strings.
        let path = unsafe { read_required_path(db_path) }?;
        let query = unsafe { read_required_str(query) }?;
        let query = serde_json::from_str(&query)
            .map_err(|err| error_json(format!("用户词典查询无效：{err}")))?;
        user_dictionary_state_impl(&path, query)
    })
}

/// # Safety
/// `db_path`, `code`, and `text` must be readable NUL-terminated UTF-8 strings.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_dict_delete_entry(
    db_path: *const c_char,
    layer: u32,
    code: *const c_char,
    text: *const c_char,
) -> *mut c_char {
    run_json_op("删除用户词条发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 strings.
        let (path, code, text) = unsafe {
            (
                read_required_path(db_path)?,
                read_required_str(code)?,
                read_required_str(text)?,
            )
        };
        match parse_clear_scope(layer)? {
            UserDictionaryClearScope::Frequency => {
                user_dict_delete_impl(&path, UserDictionaryLayer::Frequency, code, text)
            }
            UserDictionaryClearScope::Permanent => {
                user_dict_delete_impl(&path, UserDictionaryLayer::Permanent, code, text)
            }
            UserDictionaryClearScope::ContextBigram => delete_bigram(&path, code, text),
            UserDictionaryClearScope::All => Err(error_json("请选择要删除的记录类别")),
        }
    })
}

/// # Safety
/// `db_path` must be a readable NUL-terminated UTF-8 path.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_dict_clear(db_path: *const c_char, scope: u32) -> *mut c_char {
    run_json_op("清空用户词典发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 string.
        let path = unsafe { read_required_path(db_path) }?;
        let scope = parse_clear_scope(scope)?;
        user_dict_clear_impl(&path, scope)
    })
}

/// # Safety
/// `db_path`, `code`, and `text` must be readable NUL-terminated UTF-8 strings.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_override_clear(
    db_path: *const c_char,
    code: *const c_char,
    text: *const c_char,
) -> *mut c_char {
    run_json_op("删除候选覆盖发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 strings.
        let (path, code, text) = unsafe {
            (
                read_required_path(db_path)?,
                read_required_str(code)?,
                read_required_str(text)?,
            )
        };
        user_override_clear_impl(&path, code, text)
    })
}

/// # Safety
/// `db_path` must be a readable NUL-terminated UTF-8 path.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_override_clear_all(db_path: *const c_char) -> *mut c_char {
    run_json_op("清空候选覆盖发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 string.
        let path = unsafe { read_required_path(db_path) }?;
        user_override_clear_all_impl(&path)
    })
}

/// # Safety
/// `db_path` and `out_json_path` must be readable NUL-terminated UTF-8 paths.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_dict_export_json(
    db_path: *const c_char,
    out_json_path: *const c_char,
) -> *mut c_char {
    run_json_op("导出用户数据备份发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 strings.
        let (db, out) = unsafe {
            (
                read_required_path(db_path)?,
                read_required_path(out_json_path)?,
            )
        };
        user_dict_export_json_impl(&db, &out)
    })
}

/// # Safety
/// `db_path` and `json_path` must be readable NUL-terminated UTF-8 paths.
#[no_mangle]
pub unsafe extern "C" fn yivacy_user_dict_merge_json(
    db_path: *const c_char,
    json_path: *const c_char,
) -> *mut c_char {
    run_json_op("合并用户数据备份发生异常", || {
        // SAFETY: Caller supplies NUL-terminated UTF-8 strings.
        let (db, json) = unsafe { (read_required_path(db_path)?, read_required_path(json_path)?) };
        user_dict_merge_json_impl(&db, &json)
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_octagram_before_installation() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("model.gram");
        let name = CString::new(path.to_str().unwrap()).unwrap();
        let check = |image: &[u8]| {
            fs::write(&path, image).unwrap();
            // SAFETY: The string and file remain stable throughout validation.
            unsafe { yivacy_validate_octagram(name.as_ptr()) }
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
            compile_directory(&src_dir, &bin_path, &manifest_path),
            Ok(3)
        );
        assert!(bin_path.is_file());
        assert!(manifest_path.is_file());

        let c_bin = CString::new(bin_path.to_str().unwrap()).unwrap();
        let mut rows: u64 = 0;
        let vcode = unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) };
        assert_eq!(vcode, 0);
        assert_eq!(rows, 3);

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
        let error = compile_directory(&src_dir, &bin_path, &manifest_path).unwrap_err();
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
            unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) },
            2
        );
        assert_eq!(rows, 0);

        fs::write(&bin_path, &original_image[..original_image.len() - 1]).unwrap();
        let error = load_image_file(&bin_path).expect_err("truncated image");
        assert!(
            error.contains("dict.section_out_of_bounds") || error.contains("dict.truncated"),
            "{error}"
        );
        assert_eq!(
            unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) },
            2
        );
        assert_eq!(rows, 0);
    }

    #[test]
    fn replacing_the_last_source_produces_a_valid_empty_dictionary() {
        let root = tempfile::tempdir().unwrap();
        let src_dir = root.path().join("dicts");
        let staged_removals = src_dir.join(".sources");
        fs::create_dir_all(&staged_removals).unwrap();
        let source = src_dir.join("sample.dict.yaml");
        fs::write(&source, "---\nname: sample\n...\n你好\tni hao\t10\n").unwrap();
        let bin_path = root.path().join("dictionary.bin");
        let manifest_path = root.path().join("manifest.json");

        assert_eq!(
            compile_directory(&src_dir, &bin_path, &manifest_path).unwrap(),
            1
        );
        fs::rename(&source, staged_removals.join(source.file_name().unwrap())).unwrap();
        assert_eq!(
            compile_directory(&src_dir, &bin_path, &manifest_path).unwrap(),
            0
        );

        let c_bin = CString::new(bin_path.to_str().unwrap()).unwrap();
        let mut rows = 99;
        assert_eq!(
            unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) },
            0
        );
        assert_eq!(rows, 0);
        let manifest: Value = serde_json::from_slice(&fs::read(manifest_path).unwrap()).unwrap();
        assert_eq!(manifest["files"], json!([]));
        assert_eq!(manifest["total_rows"], 0);
    }

    #[test]
    fn rejects_corrupt_dictionary_bin() {
        let root = tempfile::tempdir().unwrap();
        let bad_bin = root.path().join("bad.bin");
        fs::write(&bad_bin, b"not a valid yivacy dictionary image").unwrap();

        let c_bin = CString::new(bad_bin.to_str().unwrap()).unwrap();
        let mut rows: u64 = 123;
        let vcode = unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) };
        assert_ne!(vcode, 0);
        assert_eq!(rows, 0);
    }

    #[test]
    fn ffi_writes_compact_manifest_and_handles_four_byte_utf8() {
        let root = tempfile::tempdir().unwrap();
        let src_dir = root.path().join("dicts");
        let out_dir = root.path().join("build");
        fs::create_dir_all(&src_dir).unwrap();

        // Duplicate entries trigger warnings; 4-byte UTF-8 emoji/CJK verifies raw UTF-8 JSON handling.
        fs::write(
            src_dir.join("emoji😀.dict.yaml"),
            "---\nname: 词库😀𠀀\ncolumns:\n  - text\n  - code\n  - weight\n...\n你好\tni hao\t100\n你好\tni hao\t200\n",
        )
        .unwrap();

        let bin_path = out_dir.join("dictionary.bin");
        let manifest_path = out_dir.join("manifest.json");
        let c_src = CString::new(src_dir.to_str().unwrap()).unwrap();
        let c_bin = CString::new(bin_path.to_str().unwrap()).unwrap();
        let c_manifest = CString::new(manifest_path.to_str().unwrap()).unwrap();

        let out_ptr = unsafe {
            yivacy_compile_dictionary_dir(c_src.as_ptr(), c_bin.as_ptr(), c_manifest.as_ptr())
        };
        assert!(!out_ptr.is_null());

        let json_str = unsafe { CStr::from_ptr(out_ptr) }
            .to_str()
            .expect("FFI output must be valid UTF-8")
            .to_owned();
        unsafe { yivacy_dict_string_free(out_ptr) };

        let parsed: serde_json::Value = serde_json::from_str(&json_str).unwrap();
        assert_eq!(parsed, json!({"ok": true, "total_rows": 1}));

        let manifest_raw = fs::read_to_string(&manifest_path).unwrap();
        let manifest_json: serde_json::Value = serde_json::from_str(&manifest_raw).unwrap();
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
            user_dict_delete_impl(&db, UserDictionaryLayer::Permanent, "ni".into(), "N".into())
                .unwrap(),
            ok
        );
        assert_eq!(
            user_dict_clear_impl(&db, UserDictionaryClearScope::All).unwrap(),
            ok
        );
        assert_eq!(
            user_override_clear_impl(&db, "ni".into(), "N".into()).unwrap(),
            ok
        );
        assert_eq!(user_override_clear_all_impl(&db).unwrap(), ok);
        let page = user_dictionary_state_impl(
            &db,
            DictionaryQuery {
                page_size: 8,
                override_page: 7,
                ..Default::default()
            },
        )
        .unwrap();
        assert_eq!(
            page["permanent"],
            json!({"total_count": 0, "page_index": 0, "entries": []})
        );
        assert_eq!(page["overrides"], page["permanent"]);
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
        user_dict_merge_json_impl(&db_path, &input).unwrap();

        let state = |path: &Path| {
            user_dictionary_state_impl(
                path,
                DictionaryQuery {
                    page_size: 8,
                    ..Default::default()
                },
            )
        };
        let counts = state(&db_path).unwrap();
        assert_eq!(counts["permanent_count"], 1);
        assert_eq!(counts["frequency_count"], 1);

        let query = serde_json::from_value(json!({
            "permanent": {"page": 0, "sort": "alphabetical", "search": "zao"},
            "frequency": {"page": 0, "sort": "insertion", "search": "ni"},
            "bigrams": {"page": 99, "sort": "frequency", "search": "天气"},
            "override_page": 0, "page_size": 1
        }))
        .unwrap();
        let contexts = user_dictionary_state_impl(&db_path, query).unwrap();
        assert_eq!(contexts["permanent"]["total_count"], 1);
        assert_eq!(contexts["frequency"]["total_count"], 1);
        let records = &contexts["context_bigrams"];
        assert_eq!(records["total_count"], 2);
        assert_eq!(records["page_index"], 1);
        assert_eq!(records["entries"][0]["previous_word"], "天气");
        assert_eq!(records["entries"][0]["next_word"], "很好");
        assert_eq!(records["entries"][0]["frequency"], 2);

        let page = |sort: UserDictionarySort, search: &str| {
            user_dictionary_state_impl(
                &db_path,
                DictionaryQuery {
                    permanent: PageQuery {
                        page: 0,
                        sort,
                        search: search.to_owned(),
                    },
                    page_size: 8,
                    ..Default::default()
                },
            )
            .unwrap()["permanent"]
                .clone()
        };
        let perm_page = page(UserDictionarySort::Alphabetical, "");
        assert_eq!(perm_page["total_count"], 1);
        assert_eq!(perm_page["entries"][0]["text"], "自造词");
        assert_eq!(perm_page["entries"][0]["code"], "zizaoci");
        assert_eq!(perm_page["entries"][0]["probation"], true);
        assert_eq!(counts["frequency"]["entries"][0]["probation"], false);

        let filtered = page(UserDictionarySort::Frequency, "zao");
        assert_eq!(filtered["total_count"], 1);
        assert_eq!(filtered["entries"][0]["text"], "自造词");

        let clamped = user_dictionary_state_impl(
            &db_path,
            DictionaryQuery {
                permanent: PageQuery {
                    page: u64::MAX,
                    search: "zao".into(),
                    ..Default::default()
                },
                frequency: PageQuery {
                    page: 99,
                    search: "zao".into(),
                    ..Default::default()
                },
                bigrams: PageQuery {
                    page: 99,
                    search: "zao".into(),
                    ..Default::default()
                },
                override_page: 99,
                page_size: 1,
            },
        )
        .unwrap();
        assert_eq!(clamped["permanent_count"], 1);
        assert_eq!(clamped["frequency_count"], 1);
        assert_eq!(clamped["permanent"]["page_index"], 0);
        assert_eq!(clamped["permanent"]["entries"][0]["text"], "自造词");
        assert_eq!(clamped["frequency"]["total_count"], 0);
        assert_eq!(clamped["frequency"]["page_index"], 0);
        assert_eq!(clamped["overrides"]["page_index"], 0);
        assert_eq!(clamped["context_bigrams"]["total_count"], 0);
        assert_eq!(clamped["bigram_count"], 2);

        let unmatched = page(UserDictionarySort::Insertion, "meiyou");
        assert_eq!(unmatched["total_count"], 0);
        assert_eq!(unmatched["entries"].as_array().map(Vec::len), Some(0));

        let backup_json = root.path().join("backup.json");
        assert_eq!(
            user_dict_export_json_impl(&db_path, &backup_json).unwrap()["ok"],
            true
        );

        assert_eq!(
            user_dict_delete_impl(
                &db_path,
                UserDictionaryLayer::Permanent,
                "zizaoci".to_owned(),
                "自造词".to_owned(),
            )
            .unwrap()["ok"],
            true
        );
        assert_eq!(state(&db_path).unwrap()["permanent_count"], 0);

        assert_eq!(
            user_dict_clear_impl(&db_path, UserDictionaryClearScope::All).unwrap()["ok"],
            true
        );
        assert_eq!(state(&db_path).unwrap()["frequency_count"], 0);

        let merge_res = user_dict_merge_json_impl(&db_path, &backup_json).unwrap();
        assert_eq!(merge_res["ok"], true);
        assert_eq!(state(&db_path).unwrap()["permanent_count"], 1);
        assert_eq!(state(&db_path).unwrap()["frequency_count"], 1);

        assert_eq!(merge_res["report"]["context_bigrams"]["added"], 2);
        delete_bigram(&db_path, "今天".into(), "天气".into()).unwrap();
        let remaining = state(&db_path).unwrap();
        assert_eq!(remaining["bigram_count"], 1);
        assert_eq!(
            remaining["context_bigrams"]["entries"][0]["next_word"],
            "很好"
        );
        user_dict_clear_impl(&db_path, parse_clear_scope(3).unwrap()).unwrap();
        let cleared = state(&db_path).unwrap();
        assert_eq!(cleared["bigram_count"], 0);
        assert_eq!(cleared["frequency_count"], 1);
        assert_eq!(cleared["permanent_count"], 1);

        // Candidate overrides are listed and cleared through the same store.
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
        let override_page = state(&db_path)
            .map(|response| response["overrides"].clone())
            .unwrap();
        assert_eq!(override_page["total_count"], 1);
        assert_eq!(override_page["entries"][0]["code"], "zizaoci");
        assert_eq!(override_page["entries"][0]["text"], "自造词");
        assert_eq!(override_page["entries"][0]["kind"], "pinned");
        let cleared =
            user_override_clear_impl(&db_path, "zizaoci".to_owned(), "自造词".to_owned()).unwrap();
        assert_eq!(cleared["ok"], true);
        assert_eq!(
            state(&db_path)
                .map(|response| response["overrides"].clone())
                .unwrap()["total_count"],
            0
        );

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
            let copied_counts = state(&copied_db).unwrap();
            assert_eq!(copied_counts["permanent_count"], 1);
        }
    }
}
