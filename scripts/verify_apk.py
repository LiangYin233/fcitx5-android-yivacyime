#!/usr/bin/env python3
"""Verify built fcitx5-android plugin APK contents, descriptor.json hashes, and ELF symbols."""

from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path


def _assert_16kb_page_align(readelf: Path, so_file: Path, label: str) -> None:
    phdrs = subprocess.check_output([str(readelf), "-l", str(so_file)], text=True)
    load_aligns: list[int] = []
    for line in phdrs.splitlines():
        parts = line.split()
        if parts and parts[0] == "LOAD":
            align_val = int(parts[-1], 16)
            load_aligns.append(align_val)
            if align_val < 0x4000:
                raise AssertionError(
                    f"{label} has LOAD segment alignment 0x{align_val:x} (< 0x4000 / 16KB)"
                )
    if not load_aligns:
        raise AssertionError(f"{label} has no LOAD program headers")
    print(
        f"Verified 16KB LOAD alignment for {label}: "
        + ", ".join(f"0x{a:x}" for a in load_aligns)
    )


def _verify_native_libs(
    zf: zipfile.ZipFile, ndk_dir: Path, abi: str, libraries: dict[str, tuple[str, ...]]
) -> None:
    prebuilt = next((ndk_dir / "toolchains" / "llvm" / "prebuilt").glob("*"), None)
    if prebuilt is None:
        raise FileNotFoundError(f"NDK has no LLVM prebuilt toolchain: {ndk_dir}")
    suffix = ".exe" if sys.platform == "win32" else ""
    readelf = prebuilt / "bin" / f"llvm-readelf{suffix}"
    nm = prebuilt / "bin" / f"llvm-nm{suffix}"
    for tool in (readelf, nm):
        if not tool.is_file():
            raise FileNotFoundError(f"Required NDK tool not found: {tool}")

    with tempfile.TemporaryDirectory() as tmp:
        for name, symbols in libraries.items():
            entry = f"lib/{abi}/{name}"
            so_file = Path(tmp) / name
            so_file.write_bytes(zf.read(entry))
            if name != "libonnxruntime.so":
                needed = subprocess.check_output([str(readelf), "-d", str(so_file)], text=True)
                print(f"=== {entry} NEEDED ===")
                for line in needed.splitlines():
                    if "NEEDED" in line:
                        print(" ", line.strip())
                if name == "libyivacy.so":
                    for dep in (
                        "libFcitx5Core.so", "libFcitx5Config.so", "libFcitx5Utils.so", "libc++_shared.so"
                    ):
                        if dep not in needed:
                            raise AssertionError(f"{entry} missing DT_NEEDED {dep}")
                elif "libc++_shared.so" in needed or "libFcitx5" in needed:
                    raise AssertionError(f"{entry} must not depend on libc++_shared.so or libFcitx5")
            if abi in ("arm64-v8a", "x86_64"):
                _assert_16kb_page_align(readelf, so_file, entry)
            exports = subprocess.check_output(
                [str(nm), "-D", "--defined-only", str(so_file)], text=True
            )
            for symbol in symbols:
                if symbol not in exports:
                    raise AssertionError(f"{entry} missing exported symbol {symbol}")
            print(f"Verified exported symbols in {name}: {', '.join(symbols)}")


def verify_apk(
    apk_path: Path,
    abi: str,
    expect_reranker: bool,
    ndk_dir: Path | None,
) -> None:
    if not apk_path.is_file():
        raise FileNotFoundError(f"APK not found: {apk_path}")

    with zipfile.ZipFile(apk_path, "r") as zf:
        names = set(zf.namelist())

        libraries = {
            "libyivacy.so": ("fcitx_addon_factory_instance",),
            "libyivacy_dict_jni.so": (
                "Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeCompileDirectory",
                "Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeValidateBin",
                "Java_org_fcitx_fcitx5_android_plugin_yivacy_YivacyDictCompiler_nativeValidateOctagram",
            ),
        }
        if expect_reranker:
            libraries["libonnxruntime.so"] = ("OrtGetApiBase",)
        for name in libraries:
            entry = f"lib/{abi}/{name}"
            if entry not in names:
                raise AssertionError(f"Missing {entry} in APK")

        forbidden = [
            n
            for n in names
            if n.startswith("lib/")
            and (
                n.endswith("/libc++_shared.so")
                or "/libFcitx5" in n
            )
        ]
        if forbidden:
            raise AssertionError(f"Forbidden host-provided libraries in APK: {forbidden}")

        required_assets = [
            "assets/descriptor.json",
            "assets/usr/share/fcitx5/addon/yivacy.conf",
            "assets/usr/share/fcitx5/inputmethod/yivacy.conf",
        ]
        if expect_reranker:
            required_assets.extend(
                [
                    "assets/usr/share/fcitx5/yivacy/reranker/yivacyime_lm_v6.int8.onnx",
                    "assets/usr/share/fcitx5/yivacy/reranker/tokenizer.json",
                    "assets/usr/share/fcitx5/yivacy/reranker/reranker.json",
                    "assets/usr/share/fcitx5/yivacy/reranker/LICENSES",
                ]
            )
        for req in required_assets:
            if req not in names:
                raise AssertionError(f"Missing required asset in APK: {req}")

        forbidden_dict = "assets/usr/share/fcitx5/yivacy/dictionary.bin"
        if forbidden_dict in names:
            raise AssertionError(f"Built-in dictionary must not be bundled: {forbidden_dict}")

        descriptor = json.loads(zf.read("assets/descriptor.json").decode("utf-8"))
        files_map: dict[str, str] = descriptor["files"]
        if "usr/share/fcitx5/yivacy/dictionary.bin" in files_map:
            raise AssertionError("descriptor.json must not contain built-in dictionary.bin")
        for key, digest in files_map.items():
            if "\\" in key:
                raise AssertionError(f"Backslash found in descriptor.json key: {key}")
            asset_entry = f"assets/{key}"
            if digest:
                if asset_entry not in names:
                    raise AssertionError(f"Descriptor entry missing in APK: {asset_entry}")
                actual = hashlib.sha256(zf.read(asset_entry)).hexdigest()
                if actual != digest:
                    raise AssertionError(
                        f"SHA-256 mismatch for {asset_entry}: expected {digest}, got {actual}"
                    )

        top_input = ", ".join(f"{k}{v}" for k, v in files_map.items())
        expected_top = hashlib.sha256(top_input.encode("utf-8")).hexdigest()
        if descriptor["sha256"] != expected_top:
            raise AssertionError(
                f"Top-level descriptor sha256 mismatch: expected {expected_top}, got {descriptor['sha256']}"
            )

        if ndk_dir:
            _verify_native_libs(zf, ndk_dir, abi, libraries)

    print(
        f"APK verification PASSED: {apk_path.name} "
        f"(abi={abi}, reranker={expect_reranker}, entries={len(names)}, descriptor_files={len(files_map)})"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--abi", default="arm64-v8a")
    parser.add_argument("--expect-reranker", action="store_true")
    parser.add_argument("--ndk", type=Path, default=None)
    args = parser.parse_args()
    verify_apk(args.apk, args.abi, args.expect_reranker, args.ndk)
    return 0


if __name__ == "__main__":
    sys.exit(main())
