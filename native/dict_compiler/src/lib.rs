//! Android dictionary compilation and validation behind the C JNI bridge.

use serde_json::{json, Value};
use std::ffi::{c_char, CStr, CString};
use std::fs;
use std::io::Write;
use std::panic::catch_unwind;
use std::path::{Path, PathBuf};
use yivacy_dict::load_image_file;
use yivacy_rime_import::{build_directory_to_file, BuildOptions, DiagnosticSeverity};

// Large Rime dictionaries allocate millions of small objects during compilation.
#[cfg(target_os = "android")]
#[global_allocator]
static ALLOCATOR: mimalloc::MiMalloc = mimalloc::MiMalloc;

fn error_json(message: impl AsRef<str>) -> Value {
    json!({"ok": false, "error": message.as_ref()})
}

unsafe fn read_required_path(ptr: *const c_char) -> Result<PathBuf, &'static str> {
    if ptr.is_null() {
        return Err("参数路径为空");
    }
    // SAFETY: The caller supplies a readable NUL-terminated string.
    unsafe { CStr::from_ptr(ptr) }
        .to_str()
        .map(PathBuf::from)
        .map_err(|_| "路径不是有效的 UTF-8 编码")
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

fn compile_directory(src_dir: &Path, out_bin: &Path, out_manifest: &Path) -> Result<usize, Value> {
    let bin_parent = output_parent(out_bin);
    fs::create_dir_all(bin_parent).map_err(|err| error_json(format!("创建目录失败: {err}")))?;
    let staging_dir = tempfile::Builder::new()
        .prefix(".dictionary-")
        .suffix(".tmp")
        .tempdir_in(bin_parent)
        .map_err(|err| error_json(format!("创建词库暂存目录失败: {err}")))?;
    let staging_image = staging_dir.path().join("dictionary.bin");
    let options = BuildOptions {
        max_warnings: 0,
        max_errors: 10,
    };
    let report = build_directory_to_file(src_dir, options, &staging_image)
        .map_err(|err| error_json(format!("词库编译失败（错误码 {:?}）", err.code())))?;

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
    let manifest_parent = output_parent(out_manifest);
    fs::create_dir_all(manifest_parent)
        .map_err(|err| error_json(format!("创建目录失败: {err}")))?;
    let mut staging_manifest = tempfile::Builder::new()
        .prefix(".manifest-")
        .suffix(".tmp")
        .tempfile_in(manifest_parent)
        .map_err(|err| error_json(format!("创建词库清单暂存文件失败: {err}")))?;
    let manifest_bytes = serde_json::to_vec_pretty(&summary_manifest)
        .map_err(|err| error_json(format!("序列化词库清单失败: {err}")))?;
    staging_manifest
        .write_all(&manifest_bytes)
        .and_then(|()| staging_manifest.as_file().sync_all())
        .map_err(|err| error_json(format!("写入词库清单失败: {err}")))?;

    fs::rename(&staging_image, out_bin)
        .map_err(|err| error_json(format!("替换目标词库失败: {err}")))?;
    staging_manifest
        .persist(out_manifest)
        .map_err(|err| error_json(format!("替换词库清单失败: {err}")))?;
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
    let outcome = catch_unwind(|| {
        // SAFETY: The JNI caller holds the three strings until this call returns.
        let (src, bin, manifest) = unsafe {
            (
                read_required_path(src_dir).map_err(error_json)?,
                read_required_path(out_bin_path).map_err(error_json)?,
                read_required_path(out_manifest_path).map_err(error_json)?,
            )
        };
        run_with_large_stack("yivacy-dict-build", move || {
            compile_directory(&src, &bin, &manifest)
        })
        .map_err(error_json)?
    });
    let result = match outcome {
        Ok(Ok(rows)) => json!({"ok": true, "total_rows": rows}),
        Ok(Err(error)) => error,
        Err(_) => error_json("词库编译发生内部异常"),
    };
    // JSON escaping guarantees that any NUL in a value is encoded as an escape sequence.
    CString::new(result.to_string()).map_or(std::ptr::null_mut(), CString::into_raw)
}

/// Fully validates a compiled dictionary and returns its candidate count.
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
            load_image_file(&path).and_then(|dict| {
                dict.validate()?;
                Ok(dict.candidate_count() as u64)
            })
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

/// Releases a JSON string allocated by [`yivacy_compile_dictionary_dir`].
///
/// # Safety
///
/// `ptr` must be null or an unmodified, still-owned string returned by the compiler.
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
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_temp_dir(label: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("yivacy-dict-compiler-{label}-{nanos}"))
    }

    #[test]
    fn compiles_multiple_dicts_and_validates_bin() {
        let root = unique_temp_dir("merge");
        let src_dir = root.join("dicts");
        let out_dir = root.join("build");
        fs::create_dir_all(&src_dir).unwrap();

        fs::write(
            src_dir.join("base.dict.yaml"),
            "---\nname: base\ncolumns:\n  - text\n  - code\n  - weight\n...\n你好\tni hao\t100\n世界\tshi jie\t80\n",
        )
        .unwrap();
        fs::write(
            src_dir.join("extra.dict.yaml"),
            "---\nname: extra\ncolumns:\n  - text\n  - code\n  - weight\n...\n字在\tzi zai\t90\n你好\tni hao\t200\n",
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

        let mut corrupt_image = original_image;
        let text_offset = corrupt_image
            .windows("你好".len())
            .position(|bytes| bytes == "你好".as_bytes())
            .expect("compiled image contains candidate text");
        corrupt_image[text_offset] = 0xff;
        fs::write(&bin_path, corrupt_image).unwrap();
        assert!(load_image_file(&bin_path).is_ok());
        assert_eq!(
            unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) },
            2
        );
        assert_eq!(rows, 0);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn rejects_corrupt_dictionary_bin() {
        let root = unique_temp_dir("corrupt");
        fs::create_dir_all(&root).unwrap();
        let bad_bin = root.join("bad.bin");
        fs::write(&bad_bin, b"not a valid yivacy dictionary image").unwrap();

        let c_bin = CString::new(bad_bin.to_str().unwrap()).unwrap();
        let mut rows: u64 = 123;
        let vcode = unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) };
        assert_ne!(vcode, 0);
        assert_eq!(rows, 0);

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn ffi_writes_compact_manifest_and_handles_four_byte_utf8() {
        let root = unique_temp_dir("ffi-utf8");
        let src_dir = root.join("dicts");
        let out_dir = root.join("build");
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

        let _ = fs::remove_dir_all(&root);
    }
}
