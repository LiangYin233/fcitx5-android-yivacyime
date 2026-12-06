# Roadmap

面向 `fcitx5-android` 场景的 Fcitx5 核心接口接入规划：

### 1. 输入框类型感知（`CapabilityFlag` 场景适配）

- **Fcitx5 接口**：`fcitx::CapabilityFlags`（`Password`、`Sensitive`、`Url`、`Email`、`Number`、`Digit`、`Dialable` 等）
- **目标**：根据 `fcitx5-android` 从 `EditorInfo.inputType` 映射的标志调整插件行为，例如在密码与敏感输入框禁用词频学习，在纯数字、邮箱或网址输入场景减少不必要的拼音组词干扰。

### 2. 引擎子模式与预编辑交互（`InputMethodEngineV2` / `InputMethodEngineV3`）

- **Fcitx5 接口**：`InputMethodEngineV2::subModeLabelImpl` / `subModeIconImpl`、`InputMethodEngineV3::invokeActionImpl`（`InvokeActionEvent`）
- **目标**：向宿主反馈当前输入子模式状态（如简繁状态），并在客户端支持预编辑文本点击时响应 `InvokeActionEvent` 以调整拼音编辑光标位置。
