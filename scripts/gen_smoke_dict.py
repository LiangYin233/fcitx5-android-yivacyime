#!/usr/bin/env python3
"""Generate a minimal smoke dictionary.bin using yivacy-dict for CI/PR builds."""

from __future__ import annotations

import argparse
import pathlib
import subprocess
import sys
import tempfile


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=pathlib.Path)
    args = parser.parse_args()

    root = pathlib.Path(__file__).resolve().parent.parent
    yivacy_dict_dir = (
        root / "third_party" / "yivacy-ime" / "packages" / "engine" / "crates" / "yivacy-dict"
    ).resolve()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    out_abs = args.output.resolve()

    with tempfile.TemporaryDirectory() as td:
        tp = pathlib.Path(td)
        (tp / "Cargo.toml").write_text(
            '[package]\nname = "ci-dict-gen"\nversion = "0.1.0"\nedition = "2021"\n\n'
            f'[dependencies]\nyivacy-dict = {{ path = "{yivacy_dict_dir.as_posix()}" }}\n',
            encoding="utf-8",
        )
        (tp / "src").mkdir()
        (tp / "src" / "main.rs").write_text(
            'use yivacy_dict::{DictionaryEntry, MemoryDictionary};\n\n'
            'fn main() {\n'
            '    let dict = MemoryDictionary::new([\n'
            '        DictionaryEntry::from_syllables("你好", ["ni", "hao"], 50_000),\n'
            '        DictionaryEntry::from_syllables("世界", ["shi", "jie"], 40_000),\n'
            '        DictionaryEntry::from_syllables("你好世界", ["ni", "hao", "shi", "jie"], 80_000),\n'
            '        DictionaryEntry::from_syllables("知道", ["zhi", "dao"], 40_000),\n'
            '        DictionaryEntry::from_syllables("国家", ["guo", "jia"], 40_000),\n'
            '        DictionaryEntry::from_syllables("今天", ["jin", "tian"], 40_000),\n'
            '        DictionaryEntry::from_syllables("天气", ["tian", "qi"], 40_000),\n'
            '        DictionaryEntry::from_syllables("真", ["zhen"], 30_000),\n'
            '        DictionaryEntry::from_syllables("不错", ["bu", "cuo"], 40_000),\n'
            '        DictionaryEntry::from_syllables("今天天气真不错", ["jin", "tian", "tian", "qi", "zhen", "bu", "cuo"], 60_000),\n'
            '        DictionaryEntry::from_syllables("今天天奇真不错", ["jin", "tian", "tian", "qi", "zhen", "bu", "cuo"], 50_000),\n'
            '        DictionaryEntry::from_syllables("我们", ["wo", "men"], 40_000),\n'
            '        DictionaryEntry::from_syllables("一起", ["yi", "qi"], 40_000),\n'
            '        DictionaryEntry::from_syllables("去", ["qu"], 30_000),\n'
            '        DictionaryEntry::from_syllables("公园", ["gong", "yuan"], 40_000),\n'
            '        DictionaryEntry::from_syllables("吧", ["ba"], 30_000),\n'
            '        DictionaryEntry::from_syllables("我们一起去公园吧", ["wo", "men", "yi", "qi", "qu", "gong", "yuan", "ba"], 60_000),\n'
            '        DictionaryEntry::from_syllables("我们一起去公院吧", ["wo", "men", "yi", "qi", "qu", "gong", "yuan", "ba"], 50_000),\n'
            '    ]);\n'
            f'    std::fs::write(r#"{out_abs}"#, dict.to_image_bytes()).expect("write smoke dictionary.bin");\n'
            '}\n',
            encoding="utf-8",
        )
        subprocess.run(
            ["cargo", "+1.96.0", "run", "--manifest-path", str(tp / "Cargo.toml")],
            check=True,
        )
    print(f"Generated smoke dictionary at {out_abs} ({out_abs.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
