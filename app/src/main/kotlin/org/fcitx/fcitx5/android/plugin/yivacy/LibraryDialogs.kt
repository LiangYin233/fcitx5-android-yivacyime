package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
) {
    if (progress != null) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
                Row(
                    Modifier.padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(28.dp))
                    Text(progress, style = MaterialTheme.typography.bodyLarge)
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
        NoticeDialog(notice, onDismissNotice, onAuthorize, onRetryTree)
    }
}

@Composable
private fun ClearUserScopeDialog(
    onDismiss: () -> Unit,
    onSelect: (UserDictionaryClearScope) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清空用户词典") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "请选择要清空的范围，此操作无法撤销。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                UserDictionaryClearScope.entries.forEach { scope ->
                    OutlinedButton(
                        onClick = { onSelect(scope) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(scope.label)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun NoticeDialog(
    notice: Notice,
    onDismiss: () -> Unit,
    onAuthorize: () -> Unit,
    onRetryTree: () -> Unit,
) {
    val context = LocalContext.current
    when (notice) {
        is Notice.Toast -> LaunchedEffect(notice) {
            Toast.makeText(context, notice.message, Toast.LENGTH_LONG).show()
            onDismiss()
        }
        is Notice.Error -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(notice.title) },
            text = { Text(notice.detail.ifEmpty { "未知错误" }, Modifier.verticalScroll(rememberScrollState())) },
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
