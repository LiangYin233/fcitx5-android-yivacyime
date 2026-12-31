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
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal data class Confirmation(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val onConfirm: () -> Unit,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LibraryDialogs(
    model: LibraryViewModel,
    host: HostActions,
    snackbarHostState: SnackbarHostState,
    confirmation: Confirmation?,
    onDismissConfirmation: () -> Unit,
    clearUserScopeDialog: Boolean,
    onDismissClearUserScope: () -> Unit,
    showGuide: Boolean,
    onDismissGuide: () -> Unit,
) {
    if (showGuide) {
        ResourceGuideSheet(onOpenUrl = host.openUrl, onDismiss = onDismissGuide)
    }
    val progress = model.progress
    val notice = model.notice
    if (progress != null) {
        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        ) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ContainedLoadingIndicator(Modifier.size(40.dp))
                        Text(progress, style = MaterialTheme.typography.titleMediumEmphasized)
                    }
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    } else if (clearUserScopeDialog) {
        ClearUserScopeDialog(
            onDismiss = onDismissClearUserScope,
            onSelect = { scope ->
                onDismissClearUserScope()
                model.clearUserDictionary(scope)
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
        NoticeDialog(snackbarHostState, notice, model, host)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ClearUserScopeDialog(
    onDismiss: () -> Unit,
    onSelect: (UserDictionaryClearScope) -> Unit,
) {
    var selection by rememberSaveable { mutableStateOf<UserDictionaryClearScope?>(null) }
    val scopes = UserDictionaryClearScope.entries
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清空用户数据", style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
            ) {
                Text(
                    "请选择要清空的范围，此操作无法撤销。",
                    modifier = Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                scopes.forEachIndexed { index, scope ->
                    val selected = selection == scope
                    SegmentedListItem(
                        selected = selected,
                        onClick = { selection = scope },
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = scopes.size),
                        colors = ListItemDefaults.segmentedColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        ),
                        leadingContent = {
                            RadioButton(selected = selected, onClick = null)
                        },
                    ) {
                        Text(scope.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { selection?.let(onSelect) },
                enabled = selection != null,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text("确认清空") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NoticeDialog(
    snackbarHostState: SnackbarHostState,
    notice: Notice,
    model: LibraryViewModel,
    host: HostActions,
) {
    val context = LocalContext.current
    val onDismiss = model::dismissNotice
    when (notice) {
        is Notice.Replace -> MessageDialog(
            "替换当前词库？", notice.message, onDismiss, "确认替换", "取消",
        ) {
            onDismiss()
            model.importDictionaries(notice.uris, confirmed = true)
        }
        is Notice.SyncFailed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("同步到 Fcitx5 失败", style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ErrorDetails(notice.message, notice.detail)
                    TextButton(onClick = { onDismiss(); host.authorize() }) { Text("重新授权数据目录") }
                }
            },
            confirmButton = {
                Button(onClick = model::retrySync, shapes = ButtonDefaults.shapes()) { Text("重试同步") }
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
            title = { Text(notice.title, style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ErrorDetails(notice.summary, notice.detail)
                }
            },
            confirmButton = {
                FilledTonalButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text("确定") }
            },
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
            host.authorize()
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
            host.launchTreePicker()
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
        title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            FilledTonalButton(onClick = onConfirm, shapes = ButtonDefaults.shapes()) { Text(confirmLabel) }
        },
        dismissButton = cancelLabel?.let { label ->
            { TextButton(onClick = onDismiss) { Text(label) } }
        },
    )
}
