use std::fs;
use std::path::Path;

fn main() {
    println!("cargo:rerun-if-env-changed=YIVACY_BUILD_VERSION");
    if let Ok(version) = std::env::var("YIVACY_BUILD_VERSION") {
        println!("cargo:rustc-env=YIVACY_ENGINE_VERSION={version}");
        return;
    }
    let manifest_path = Path::new("../../third_party/yivacy-ime/engine/Cargo.toml");
    println!("cargo:rerun-if-changed={}", manifest_path.display());
    let version = fs::read_to_string(manifest_path)
        .ok()
        .and_then(|text| {
            let mut in_workspace_pkg = false;
            for line in text.lines() {
                let trimmed = line.trim();
                if trimmed.starts_with('[') {
                    in_workspace_pkg = trimmed == "[workspace.package]";
                    continue;
                }
                if in_workspace_pkg && trimmed.starts_with("version") {
                    if let Some((_, rhs)) = trimmed.split_once('=') {
                        let val = rhs.trim().trim_matches('"');
                        if !val.is_empty() {
                            return Some(val.to_owned());
                        }
                    }
                }
            }
            None
        })
        .unwrap_or_else(|| "unknown".to_owned());
    println!("cargo:rustc-env=YIVACY_ENGINE_VERSION={version}");
}
