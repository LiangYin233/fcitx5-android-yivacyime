use serde_json::json;
use std::ffi::{c_char, CStr, CString};
use std::fs;
use std::io::Write;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use yivacy_dict::load_image_file;
use yivacy_rime_import::{build_directory, DiagnosticSeverity};

fn error_json(msg: &str) -> String {
    json!({"ok": false, "error": msg}).to_string()
}

unsafe fn write_out_json(out_json: *mut *mut c_char, s: &str) {
    if !out_json.is_null() {
        unsafe {
            *out_json = to_c_string(s);
        }
    }
}

fn to_c_string(s: &str) -> *mut c_char {
    let sanitized = s.replace('\0', " ");
    CString::new(sanitized)
        .unwrap_or_else(|_| CString::new("{\"ok\":false,\"error\":\"内部编码错误\"}").unwrap())
        .into_raw()
}

unsafe fn read_required_str<'a>(ptr: *const c_char) -> Result<&'a str, &'static str> {
    if ptr.is_null() {
        return Err("参数路径为空");
    }
    unsafe { CStr::from_ptr(ptr) }
        .to_str()
        .map_err(|_| "路径不是有效的 UTF-8 编码")
}

fn write_atomic_bytes(dest: &Path, bytes: &[u8]) -> Result<(), String> {
    let parent = dest
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    fs::create_dir_all(parent).map_err(|e| format!("创建目录失败: {e}"))?;
    let file_name = dest
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("output");
    let tmp_path: PathBuf = parent.join(format!(".{file_name}.tmp"));
    {
        let mut f = fs::File::create(&tmp_path).map_err(|e| format!("创建临时文件失败: {e}"))?;
        f.write_all(bytes)
            .map_err(|e| format!("写入临时文件失败: {e}"))?;
        f.sync_all().map_err(|e| format!("同步磁盘失败: {e}"))?;
    }
    fs::rename(&tmp_path, dest).map_err(|e| {
        let _ = fs::remove_file(&tmp_path);
        format!("替换目标文件失败: {e}")
    })?;
    Ok(())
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
    handle.join().map_err(|_| "词库处理线程发生内部异常".to_owned())
}

fn compile_directory_impl(
    src_dir: &str,
    out_bin_path: &str,
    out_manifest_path: &str,
) -> (i32, String) {
    let report = match build_directory(Path::new(src_dir)) {
        Ok(report) => report,
        Err(err) => return (1, error_json(&format!("词库解析失败（错误码 {:?}）", err.code()))),
    };

    let errors: Vec<_> = report
        .diagnostics
        .iter()
        .filter(|d| d.severity == DiagnosticSeverity::Error)
        .take(10)
        .map(|d| json!({"file": d.file, "line": d.line, "message": d.message}))
        .collect();

    if !errors.is_empty() {
        let payload = json!({
            "ok": false,
            "error": "词库语法或格式存在错误",
            "diagnostics": errors,
        });
        return (2, payload.to_string());
    }

    let image_bytes = report.dictionary.to_image_bytes();
    if let Err(msg) = write_atomic_bytes(Path::new(out_bin_path), image_bytes) {
        return (4, error_json(&msg));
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
        "warning_count": report.manifest.warnings.len(),
        "files": files_json,
    });
    let manifest_bytes = match serde_json::to_vec_pretty(&summary_manifest) {
        Ok(bytes) => bytes,
        Err(err) => return (5, error_json(&format!("序列化词库清单失败: {err}"))),
    };
    if let Err(msg) = write_atomic_bytes(Path::new(out_manifest_path), &manifest_bytes) {
        return (6, error_json(&msg));
    }

    let payload = json!({
        "ok": true,
        "total_rows": report.manifest.total_rows,
        "file_count": report.manifest.files.len(),
        "warning_count": report.manifest.warnings.len(),
        "files": files_json,
    });
    (0, payload.to_string())
}

#[no_mangle]
pub unsafe extern "C" fn yivacy_compile_dictionary_dir(
    src_dir: *const c_char,
    out_bin_path: *const c_char,
    out_manifest_path: *const c_char,
    out_json: *mut *mut c_char,
) -> i32 {
    let result = catch_unwind(AssertUnwindSafe(|| -> i32 {
        if !out_json.is_null() {
            unsafe {
                *out_json = std::ptr::null_mut();
            }
        }
        let outcome = (|| -> Result<(i32, String), String> {
            let src = unsafe { read_required_str(src_dir) }
                .map_err(str::to_owned)?
                .to_owned();
            let bin = unsafe { read_required_str(out_bin_path) }
                .map_err(str::to_owned)?
                .to_owned();
            let manifest = unsafe { read_required_str(out_manifest_path) }
                .map_err(str::to_owned)?
                .to_owned();
            run_with_large_stack("yivacy-dict-build", move || {
                compile_directory_impl(&src, &bin, &manifest)
            })
        })();
        match outcome {
            Ok((code, json_str)) => {
                unsafe { write_out_json(out_json, &json_str) };
                code
            }
            Err(msg) => {
                unsafe { write_out_json(out_json, &error_json(&msg)) };
                1
            }
        }
    }));

    result.unwrap_or_else(|_| {
        unsafe { write_out_json(out_json, &error_json("词库编译发生内部异常")) };
        99
    })
}

#[no_mangle]
pub unsafe extern "C" fn yivacy_validate_dictionary_bin(
    bin_path: *const c_char,
    out_rows: *mut u64,
) -> i32 {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if !out_rows.is_null() {
            unsafe {
                *out_rows = 0;
            }
        }
        let path = match unsafe { read_required_str(bin_path) } {
            Ok(v) => v.to_owned(),
            Err(_) => return 1,
        };
        match run_with_large_stack("yivacy-dict-val", move || {
            load_image_file(Path::new(&path)).map(|dict| dict.candidate_count() as u64)
        }) {
            Ok(Ok(rows)) => {
                if !out_rows.is_null() {
                    unsafe {
                        *out_rows = rows;
                    }
                }
                0
            }
            Ok(Err(_)) => 2,
            Err(_) => 3,
        }
    }));
    result.unwrap_or(99)
}

#[no_mangle]
pub unsafe extern "C" fn yivacy_dict_string_free(ptr: *mut c_char) {
    if !ptr.is_null() {
        let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
            drop(CString::from_raw(ptr));
        }));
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
        let (code, json_str) = compile_directory_impl(
            src_dir.to_str().unwrap(),
            bin_path.to_str().unwrap(),
            manifest_path.to_str().unwrap(),
        );
        assert_eq!(code, 0, "json={json_str}");
        let parsed: serde_json::Value = serde_json::from_str(&json_str).unwrap();
        assert_eq!(parsed["ok"], true);
        assert_eq!(parsed["file_count"], 2);
        assert_eq!(parsed["total_rows"], 3);
        assert!(bin_path.is_file());
        assert!(manifest_path.is_file());

        let c_bin = CString::new(bin_path.to_str().unwrap()).unwrap();
        let mut rows: u64 = 0;
        let vcode = unsafe { yivacy_validate_dictionary_bin(c_bin.as_ptr(), &mut rows) };
        assert_eq!(vcode, 0);
        assert_eq!(rows, 3);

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

        let mut out_ptr: *mut c_char = std::ptr::null_mut();
        let rc = unsafe {
            yivacy_compile_dictionary_dir(
                c_src.as_ptr(),
                c_bin.as_ptr(),
                c_manifest.as_ptr(),
                &mut out_ptr,
            )
        };
        assert_eq!(rc, 0);
        assert!(!out_ptr.is_null());

        let json_str = unsafe { CStr::from_ptr(out_ptr) }
            .to_str()
            .expect("FFI output must be valid UTF-8")
            .to_owned();
        unsafe { yivacy_dict_string_free(out_ptr) };

        let parsed: serde_json::Value = serde_json::from_str(&json_str).unwrap();
        assert_eq!(parsed["ok"], true);
        assert_eq!(parsed["total_rows"], 1);
        assert_eq!(parsed["warning_count"], 1);
        assert_eq!(parsed["files"][0]["name"], "词库😀𠀀");

        let manifest_raw = fs::read_to_string(&manifest_path).unwrap();
        let manifest_json: serde_json::Value = serde_json::from_str(&manifest_raw).unwrap();
        assert!(manifest_json.get("warnings").is_none());
        assert_eq!(manifest_json["warning_count"], 1);
        assert_eq!(manifest_json["total_rows"], 1);
        assert!(manifest_json["source_digest"].as_str().is_some_and(|s| !s.is_empty()));
        assert_eq!(manifest_json["files"].as_array().map(Vec::len), Some(1));

        let _ = fs::remove_dir_all(&root);
    }
}
