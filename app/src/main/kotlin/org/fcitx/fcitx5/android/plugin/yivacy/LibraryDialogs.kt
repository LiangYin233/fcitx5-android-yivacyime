package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class Confirmation(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val onConfirm: () -> Unit,
)

@Composable
internal fun LibraryDialogs(
    snackbarHostState: SnackbarHostState,
    progress: String?,
    confirmation: Confirmation?,
    onDismissConfirmation: () -> Unit,
    clearUserScopeDialog: Boolean,
    onDismissClearUserScope: () -> Unit,
    onConfirmClearUserScope: (UserDictionaryClearScope) -> Unit,
    notice: Notice?,
    onDismissNotice: () -> Unit,
    onAuthorize: () -> Unit,
    onRetryTree: () -> Unit,
    onRetrySync: ((() -> Notice)?) -> Unit,
    onReplace: (List<Uri>) -> Unit,
) {
    if (progress != null) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(progress, style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    } else if (clearUserScopeDialog) {
        ClearUserScopeDialog(
            onDismiss = onDismissClearUserScope,
            onSelect = { scope ->
                onDismissClearUserScope()
                onConfirmClearUserScope(scope)
            },
        )
    } else if (confirmation != null) {
        MessageDialog(
            confirmation.title, confirmation.message, onDismissConfirmation,
            confirmation.confirmLabel, "取消",
        ) {
            onDismissConfirmation()
            confirmation.onConfirm()
        }
    } else if (notice != null) {
        NoticeDialog(snackbarHostState, notice, onDismissNotice, onAuthorize, onRetryTree, onRetrySync, onReplace)
    }
}

@Composable
private fun ClearUserScopeDialog(
    onDismiss: () -> Unit,
    onSelect: (UserDictionaryClearScope) -> Unit,
) {
    var selection by rememberSaveable { mutableStateOf<UserDictionaryClearScope?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清空用户数据") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(
                    "请选择要清空的范围，此操作无法撤销。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                UserDictionaryClearScope.entries.forEach { scope ->
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = selection == scope,
                            role = Role.RadioButton,
                            onClick = { selection = scope },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selection == scope, onClick = null)
                        Text(scope.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selection?.let(onSelect) },
                enabled = selection != null,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) { Text("确认清空") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun NoticeDialog(
    snackbarHostState: SnackbarHostState,
    notice: Notice,
    onDismiss: () -> Unit,
    onAuthorize: () -> Unit,
    onRetryTree: () -> Unit,
    onRetrySync: ((() -> Notice)?) -> Unit,
    onReplace: (List<Uri>) -> Unit,
) {
    val context = LocalContext.current
    when (notice) {
        is Notice.Replace -> MessageDialog(
            "替换当前词库？", notice.message, onDismiss, "确认替换", "取消",
        ) {
            onDismiss()
            onReplace(notice.uris)
        }
        is Notice.SyncFailed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("同步到 Fcitx5 失败") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ErrorDetails(notice.message, notice.detail)
                    TextButton(onClick = { onDismiss(); onAuthorize() }) { Text("重新授权数据目录") }
                }
            },
            confirmButton = {
                TextButton(onClick = { onDismiss(); onRetrySync(notice.retry) }) { Text("重试同步") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        )
        is Notice.Toast -> LaunchedEffect(notice) {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(notice.message)
            onDismiss()
        }
        is Notice.Error -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(notice.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ErrorDetails(notice.summary, notice.detail)
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("确定") } },
            dismissButton = {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText(notice.title, "${notice.title}\n${notice.detail}"))
                    if (Build.VERSION.SDK_INT < 33) {
                        Toast.makeText(context, "已复制错误信息", Toast.LENGTH_SHORT).show()
                    }
                    onDismiss()
                }) { Text("复制详情") }
            },
        )
        is Notice.NeedsAuthorization -> MessageDialog(
            "需要授权 Fcitx5 数据目录",
            "${notice.message}。\n\n授权后会将文件同步到 Fcitx 5 for Android。",
            onDismiss, "立即授权同步", "稍后",
        ) {
            onDismiss()
            onAuthorize()
        }
        is Notice.Exported -> MessageDialog(
            "导出成功",
            "已保存「${notice.fileName}」至：\n${notice.target}\n\n如需手动同步，可复制到：\n${fcitxDestination(notice.fileName)}",
            onDismiss,
        )
        Notice.WrongDirectory -> MessageDialog(
            "所选目录不是 Fcitx5 数据目录",
            "同步需要匹配当前插件版本的 Fcitx5 数据目录。\n\n请在系统文件选择器左上角菜单「☰」中选择「小企鹅输入法 5 / Fcitx 5 for Android」，再点击「使用此文件夹」。",
            onDismiss, "重新选择", "取消",
        ) {
            onDismiss()
            onRetryTree()
        }
    }
}

@Composable
private fun ErrorDetails(summary: String?, detail: String) {
    if (summary == null) {
        Text(detail)
        return
    }
    var expanded by rememberSaveable(detail) { mutableStateOf(false) }
    Text(summary)
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起详情" else "查看错误详情")
    }
    if (expanded) Text(detail, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun MessageDialog(
    title: String,
    message: String,
    onDismiss: () -> Unit,
    confirmLabel: String = "确定",
    cancelLabel: String? = null,
    onConfirm: () -> Unit = onDismiss,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = cancelLabel?.let { label ->
            { TextButton(onClick = onDismiss) { Text(label) } }
        },
    )
}
