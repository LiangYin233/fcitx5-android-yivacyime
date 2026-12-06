#!/usr/bin/env python3
"""Prepare fcitx5 core source and fcitx5-android prebuilt deps (libuv, libintl-lite)."""

from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

FCITX5_COMMIT = "1e00551899f9d0fa5418d899f468b6e421401adf"
FCITX5_REPO = "https://github.com/fcitx/fcitx5.git"
PREBUILT_REPO = "https://github.com/fcitx5-android/prebuilt.git"
FCITX5_ANDROID_RAW = (
    "https://raw.githubusercontent.com/fcitx5-android/fcitx5-android/master/"
    "lib/fcitx5/src/main/cpp/cmake"
)

CMAKE_HELPERS = [
    "Fcitx5AndroidInstallDirs.cmake",
]


def run(cmd: list[str], cwd: Path | None = None) -> None:
    print(f"+ {' '.join(cmd)}", flush=True)
    subprocess.run(cmd, cwd=cwd, check=True)


def ensure_fcitx5(deps_dir: Path) -> Path:
    fcitx5_dir = deps_dir / "fcitx5"
    marker = fcitx5_dir / "CMakeLists.txt"
    if marker.exists():
        res = subprocess.run(
            ["git", "-C", str(fcitx5_dir), "rev-parse", "HEAD"],
            capture_output=True,
            text=True,
            check=False,
        )
        if res.returncode == 0 and res.stdout.strip() == FCITX5_COMMIT:
            print(f"fcitx5 already at {FCITX5_COMMIT}")
            return fcitx5_dir

    if fcitx5_dir.exists():
        shutil.rmtree(fcitx5_dir)
    fcitx5_dir.mkdir(parents=True, exist_ok=True)
    run(["git", "init"], cwd=fcitx5_dir)
    run(["git", "remote", "add", "origin", FCITX5_REPO], cwd=fcitx5_dir)
    run(["git", "fetch", "--depth", "1", "origin", FCITX5_COMMIT], cwd=fcitx5_dir)
    run(["git", "checkout", "FETCH_HEAD"], cwd=fcitx5_dir)
    return fcitx5_dir


def resolve_git_symlinks(root: Path) -> None:
    """Resolve text-stub symlinks that Git on Windows without Developer Mode may create."""
    for path in list(root.rglob("*")):
        if not path.is_file() or path.is_symlink():
            continue
        try:
            size = path.stat().st_size
            if size == 0 or size > 256:
                continue
            raw = path.read_bytes()
            if b"\x00" in raw or b"\n" in raw or b"\r" in raw:
                continue
            rel_target = raw.decode("utf-8", errors="strict").strip()
        except Exception:
            continue
        if not rel_target or rel_target.startswith("/") or " " in rel_target:
            continue
        target = (path.parent / rel_target).resolve()
        if target.exists() and target.is_file():
            print(f"Dereferencing git symlink stub: {path} -> {target}")
            path.unlink()
            shutil.copy2(target, path)


def ensure_prebuilt(deps_dir: Path) -> Path:
    prebuilt_dir = deps_dir / "prebuilt"
    if (prebuilt_dir / "libuv").exists() and (prebuilt_dir / "libintl-lite").exists():
        print("prebuilt (libuv, libintl-lite) already present")
        resolve_git_symlinks(prebuilt_dir)
        return prebuilt_dir

    if prebuilt_dir.exists():
        shutil.rmtree(prebuilt_dir)
    prebuilt_dir.mkdir(parents=True, exist_ok=True)
    run(["git", "init"], cwd=prebuilt_dir)
    run(["git", "remote", "add", "origin", PREBUILT_REPO], cwd=prebuilt_dir)
    run(["git", "config", "core.sparseCheckout", "true"], cwd=prebuilt_dir)
    sparse_file = prebuilt_dir / ".git" / "info" / "sparse-checkout"
    sparse_file.write_text("libuv/\nlibintl-lite/\n", encoding="utf-8")
    run(["git", "fetch", "--depth", "1", "origin", "master"], cwd=prebuilt_dir)
    run(["git", "checkout", "FETCH_HEAD"], cwd=prebuilt_dir)
    resolve_git_symlinks(prebuilt_dir)
    return prebuilt_dir


def ensure_cmake_helpers(cmake_dir: Path) -> None:
    cmake_dir.mkdir(parents=True, exist_ok=True)
    for name in CMAKE_HELPERS:
        dest = cmake_dir / name
        if dest.exists():
            continue
        url = f"{FCITX5_ANDROID_RAW}/{name}"
        print(f"Downloading {url} -> {dest}", flush=True)
        with urllib.request.urlopen(url, timeout=30) as resp:
            dest.write_bytes(resp.read())


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parent.parent,
        help="Repository root directory",
    )
    args = parser.parse_args()
    root: Path = args.root.resolve()
    deps_dir = root / ".deps"
    deps_dir.mkdir(parents=True, exist_ok=True)

    ensure_fcitx5(deps_dir)
    ensure_prebuilt(deps_dir)
    ensure_cmake_helpers(root / "native" / "cmake")
    print("All fcitx5 dependencies prepared successfully.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
