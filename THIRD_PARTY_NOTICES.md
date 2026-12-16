# Third-Party Notices

本项目自有代码使用 MIT 许可证（见 `LICENSE`）。下列第三方组件保留各自的许可证。

| 组件 | 用途 | 许可证 | 来源 |
| --- | --- | --- | --- |
| YivacyIME（`third_party/yivacy-ime`：engine、`yivacy-ffi`、`yivacy-dict`、`yivacy-rules`、`yivacy-user`、`yivacy-rime-import`） | 输入法引擎、词典编译 | MIT | https://github.com/LiangYin233/YivacyIME |
| YivacyIME 重排模型 `yivacyime_lm_v3.int8.onnx` 与分词器 | 候选重排 | 见 `third_party/yivacy-ime/assets/reranker/LICENSES` | 同上 |
| YivacyIME 表情与符号数据（`emoji.json`、`symbol.json`） | 扩展候选 | MIT、Unicode License V3，见 `third_party/yivacy-ime/assets/extensions/LICENSES` | 同上 |
| ferrous-opencc 0.4.0 | 简繁转换与词典编译 | Apache-2.0 | https://github.com/apoint123/ferrous-opencc |
| ONNX Runtime（`com.microsoft.onnxruntime:onnxruntime-android`） | 模型推理 | MIT | https://github.com/microsoft/onnxruntime |
| Fcitx 5 core（`Fcitx5::Core`，构建时来自 `.deps/fcitx5`） | 输入法框架接口 | LGPL-2.1-or-later | https://github.com/fcitx/fcitx5 |
| `native/cmake/Fcitx5AndroidInstallDirs.cmake` | Android 安装目录配置 | LGPL-2.1-or-later（保留上游许可证） | https://github.com/fcitx5-android/fcitx5-android |
| libuv（fcitx5-android prebuilt） | Fcitx5 事件循环依赖 | MIT | https://github.com/libuv/libuv |
| libintl-lite（fcitx5-android prebuilt） | Fcitx5 本地化依赖 | 以 prebuilt 包随附的许可证为准 | https://github.com/fcitx5-android/prebuilt |
| AndroidX Activity / Compose / Material3 / Foundation | 应用界面 | Apache-2.0 | https://developer.android.com/jetpack |
| kotlinx-coroutines | 异步 | Apache-2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| Rust crates（`memmap2`、`serde_json`、`tempfile`、`mimalloc` 等） | 词典编译器 | 各 crate 的 MIT 或 Apache-2.0 | https://crates.io |

## Fcitx 5（LGPL-2.1-or-later）

`libyivacy.so` 动态链接 Fcitx 5 core，运行时使用宿主 fcitx5-android 提供的 `libFcitx5Core.so`、`libFcitx5Config.so`、`libFcitx5Utils.so`，本插件 APK 不包含这些库。用户可替换宿主中的这些库。许可证全文见 Fcitx 5 源码仓库的 `LICENSES/LGPL-2.1-or-later.txt`。

## Fcitx5AndroidInstallDirs.cmake

该文件由 `scripts/prepare_fcitx5_deps.py` 从 fcitx5-android 仓库获取，内容与上游一致，适用上游的 LGPL-2.1-or-later 许可证。
