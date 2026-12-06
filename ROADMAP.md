# Roadmap

面向 `fcitx5-android` 场景的 Fcitx5 核心接口接入规划：

## 1. 光标前文感知（`SurroundingText` + `InputContextSurroundingTextUpdated`）

- **Fcitx5 接口**：`fcitx::SurroundingText`（`ic->surroundingText()`）、`EventType::InputContextSurroundingTextUpdated`、`CapabilityFlag::SurroundingText`
- **目标**：在支持读取光标周围文本的输入框中（避开 `CapabilityFlag::Password` / `CapabilityFlag::Sensitive`），将光标前的真实文本同步给引擎作为 `left_context`，替代仅依赖会话内已上屏缓存的上下文策略，提升切窗、中途补字与改字场景下神经重排和 Octagram 的上下文准确率。
- **前置依赖**：上游 `yivacy-ffi` 暴露设置 `left_context` 的会话接口。

## 2. 候选词长按操作（`ActionableCandidateList` + `CandidateAction`）

- **Fcitx5 接口**：`fcitx::ActionableCandidateList`（`candidateActions`、`triggerAction`）、`fcitx::CandidateAction`
- **目标**：在 `fcitx5-android` 候选栏长按候选词时提供上下文动作，支持对带有 `YIVACY_CANDIDATE_ATTR_USER` 标记的候选词执行单条删除/遗忘用户词操作。
- **前置依赖**：上游 `yivacy-ffi` 提供按词条删除或降权用户学习记录的接口（当前仅支持 `yivacy_learning_store_clear` 整库清理）。

## 3. 输入框类型感知（`CapabilityFlag` 场景适配）

- **Fcitx5 接口**：`fcitx::CapabilityFlags`（`Password`、`Sensitive`、`Url`、`Email`、`Number`、`Digit`、`Dialable` 等）
- **目标**：根据 `fcitx5-android` 从 `EditorInfo.inputType` 映射的标志调整插件行为，例如在密码与敏感输入框禁用词频学习，在纯数字、邮箱或网址输入场景减少不必要的拼音组词干扰。

## 4. 引擎子模式与预编辑交互（`InputMethodEngineV2` / `InputMethodEngineV3`）

- **Fcitx5 接口**：`InputMethodEngineV2::subModeLabelImpl` / `subModeIconImpl`、`InputMethodEngineV3::invokeActionImpl`（`InvokeActionEvent`）
- **目标**：向宿主反馈当前输入子模式状态（如简繁状态），并在客户端支持预编辑文本点击时响应 `InvokeActionEvent` 以调整拼音编辑光标位置。
