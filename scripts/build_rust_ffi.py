#!/usr/bin/env python3
"""Build yivacy-ffi static libraries for Android ABIs (via cargo-ndk) and/or host."""

from __future__ import annotations

import argparse
import os
import platform
import shutil
import subprocess
import sys
from pathlib import Path

ABI_TO_TRIPLE = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7-linux-androideabi",
    "x86_64": "x86_64-linux-android",
}

FEATURES_MAP = {
    "minimal": ["--no-default-features"],
    "user-learning": ["--no-default-features", "--features", "user-learning"],
    "full": [],
}

RUST_TOOLCHAIN = "1.96.0"


def find_ndk(explicit: str | None, root: Path) -> str:
    if explicit:
        return explicit
    for env_var in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "NDK_HOME"):
        val = os.environ.get(env_var)
        if val and Path(val).exists():
            return val
    sdk_candidates: list[Path] = []
    for sdk_env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        sdk = os.environ.get(sdk_env)
        if sdk:
            sdk_candidates.append(Path(sdk))
    local_props = root / "local.properties"
    if local_props.is_file():
        for line in local_props.read_text(encoding="utf-8").splitlines():
            if line.startswith("sdk.dir="):
                raw_sdk = line.split("=", 1)[1].strip().replace("\\:", ":").replace("\\\\", "\\")
                sdk_candidates.append(Path(raw_sdk))
    for sdk_dir in sdk_candidates:
        ndk_root = sdk_dir / "ndk"
        if ndk_root.is_dir():
            ndks = sorted(ndk_root.iterdir())
            if ndks:
                return str(ndks[-1])
    raise RuntimeError("Could not locate Android NDK; pass --ndk or set ANDROID_NDK_HOME")


def run(cmd: list[str], env: dict[str, str], cwd: Path) -> None:
    print(f"+ {' '.join(cmd)}", flush=True)
    subprocess.run(cmd, env=env, cwd=cwd, check=True)


def build_android(
    root: Path,
    abis: list[str],
    feature_mode: str,
    ndk_path: str,
    platform_level: int,
) -> None:
    manifest = root / "third_party" / "yivacy-ime" / "packages" / "engine" / "Cargo.toml"
    target_root = root / "third_party" / "yivacy-ime" / "packages" / "engine" / "target"
    out_root = root / "build" / "rust-ffi"
    out_root.mkdir(parents=True, exist_ok=True)

    env = os.environ.copy()
    env["ANDROID_NDK_HOME"] = ndk_path
    env["ANDROID_NDK_ROOT"] = ndk_path

    feature_flags = FEATURES_MAP[feature_mode]
    for abi in abis:
        if abi not in ABI_TO_TRIPLE:
            raise ValueError(f"Unsupported ABI: {abi}")
        triple = ABI_TO_TRIPLE[abi]
        engine_dir = manifest.parent
        cmd = [
            "cargo",
            f"+{RUST_TOOLCHAIN}",
            "ndk",
            "-t",
            abi,
            "--platform",
            str(platform_level),
            "build",
            "-p",
            "yivacy-ffi",
            "--release",
            *feature_flags,
        ]
        run(cmd, env=env, cwd=engine_dir)

        built_lib = target_root / triple / "release" / "libyivacy_ffi.a"
        if not built_lib.exists():
            raise FileNotFoundError(f"Expected staticlib not found: {built_lib}")
        dest_dir = out_root / abi
        dest_dir.mkdir(parents=True, exist_ok=True)
        dest_lib = dest_dir / "libyivacy_ffi.a"
        shutil.copy2(built_lib, dest_lib)
        print(f"Staged {dest_lib} ({dest_lib.stat().st_size} bytes)")

        dict_compiler_dir = root / "native" / "dict_compiler"
        dict_cmd = [
            "cargo",
            f"+{RUST_TOOLCHAIN}",
            "ndk",
            "-t",
            abi,
            "--platform",
            str(platform_level),
            "build",
            "--release",
        ]
        run(dict_cmd, env=env, cwd=dict_compiler_dir)

        built_dict_lib = (
            dict_compiler_dir / "target" / triple / "release" / "libyivacy_dict_compiler.a"
        )
        if not built_dict_lib.exists():
            raise FileNotFoundError(f"Expected staticlib not found: {built_dict_lib}")
        dest_dict_lib = dest_dir / "libyivacy_dict_compiler.a"
        shutil.copy2(built_dict_lib, dest_dict_lib)
        print(f"Staged {dest_dict_lib} ({dest_dict_lib.stat().st_size} bytes)")


def build_host(root: Path, feature_mode: str) -> None:
    manifest = root / "third_party" / "yivacy-ime" / "packages" / "engine" / "Cargo.toml"
    target_root = root / "third_party" / "yivacy-ime" / "packages" / "engine" / "target"
    out_dir = root / "build" / "rust-ffi" / "host"
    out_dir.mkdir(parents=True, exist_ok=True)

    feature_flags = FEATURES_MAP[feature_mode]
    cmd = [
        "cargo",
        f"+{RUST_TOOLCHAIN}",
        "build",
        "--manifest-path",
        str(manifest),
        "-p",
        "yivacy-ffi",
        "--release",
        *feature_flags,
    ]
    run(cmd, env=os.environ.copy(), cwd=root)

    lib_name = "yivacy_ffi.lib" if platform.system() == "Windows" else "libyivacy_ffi.a"
    built_lib = target_root / "release" / lib_name
    if not built_lib.exists():
        raise FileNotFoundError(f"Expected host staticlib not found: {built_lib}")
    dest_lib = out_dir / lib_name
    shutil.copy2(built_lib, dest_lib)
    print(f"Staged {dest_lib} ({dest_lib.stat().st_size} bytes)")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
    )
    parser.add_argument(
        "--abis",
        default="arm64-v8a",
        help="Comma-separated Android ABIs (or empty to skip Android build)",
    )
    parser.add_argument(
        "--features-mode",
        choices=sorted(FEATURES_MAP.keys()),
        default="full",
    )
    parser.add_argument("--ndk", default=None)
    parser.add_argument("--platform", type=int, default=23)
    parser.add_argument("--host", action="store_true", help="Also build host staticlib")
    parser.add_argument(
        "--host-only", action="store_true", help="Only build host staticlib"
    )
    args = parser.parse_args()
    root = args.root.resolve()

    if not args.host_only and args.abis.strip():
        abis = [a.strip() for a in args.abis.split(",") if a.strip()]
        ndk_path = find_ndk(args.ndk, root)
        build_android(root, abis, args.features_mode, ndk_path, args.platform)

    if args.host or args.host_only:
        build_host(root, args.features_mode)

    return 0


if __name__ == "__main__":
    sys.exit(main())
