package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private enum class MorePanel { Resources, Instructions, Privacy }

@Composable
internal fun MoreScreen(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onOpenFcitx: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onSync: () -> Unit,
    onExport: () -> Unit,
    onMerge: () -> Unit,
    onClear: () -> Unit,
    onGoToUserDict: () -> Unit,
) {
    var panel by rememberSaveable { mutableStateOf<MorePanel?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item {
            SettingsGroup("连接与同步") {
                val authorized = library?.authorized == true
                StatusLine("Fcitx5 数据目录", when (library?.authorized) {
                    true -> "已授权"
                    false -> "未授权"
                    null -> "读取中"
                })
                StatusLine("词库与模型", library?.syncStatus?.label ?: "读取中")
                SettingsAction(if (authorized) "重新授权数据目录" else "授权 Fcitx5 数据目录", Icons.Default.Lock, onClick = onAuthorize)
                if (authorized && library.syncStatus != ResourceSync.Empty && library.syncStatus != ResourceSync.Synced) {
                    SettingsAction("同步本地词库与模型", Icons.Default.Settings, onClick = onSync)
                }
                SettingsAction("打开 Fcitx5", Icons.Default.Settings, onClick = onOpenFcitx)
            }
        }
        if (library != null) item {
            SettingsGroup("数据管理") {
                SettingsAction("查看用户词典", Icons.Default.Info, onClick = onGoToUserDict)
                SettingsAction("备份用户数据", Icons.Default.Settings, onClick = onExport)
                SettingsAction("合并备份", Icons.Default.AddCircle, onClick = onMerge)
                with(library.userDictionary) {
                    if (permanentCount + frequencyCount + bigramCount + overrides.totalCount > 0) {
                        SettingsAction("清空用户数据", Icons.Default.Lock, destructive = true, onClick = onClear)
                    }
                }
            }
        }
        item {
            SettingsGroup("使用帮助") {
                SettingsAction("获取词库与搭配模型", Icons.Default.AddCircle) { panel = MorePanel.Resources }
                SettingsAction("使用说明与输入法设置", Icons.Default.Info) { panel = MorePanel.Instructions }
            }
        }
        item {
            SettingsGroup("关于") {
                SettingsAction("隐私与离线运行", Icons.Default.Lock) { panel = MorePanel.Privacy }
                StatusLine("插件版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                StatusLine("引擎版本", library?.engineVersion ?: "—")
            }
        }
    }

    val dismiss = { panel = null }
    when (panel) {
        MorePanel.Resources -> ResourceGuideSheet(onOpenUrl, dismiss)
        MorePanel.Instructions -> GuideSheet("使用说明与输入法设置", dismiss) {
            GuideParagraph("授权与同步", "点击「授权 Fcitx5 数据目录」，在目录选择器左上角菜单中选择「Fcitx 5 for Android」。授权后，导入或修改词库和模型会自动同步，也可以查看和管理打字积累的用户词典与调频数据。")
            GuideParagraph("导入词库", "在词库管理页导入纯全拼 .dict.yaml 分表，可多选合并。单独导入 .bin 会替换主词库，并移除插件内已有的源文件。")
            GuideParagraph("输入偏好", "在 Fcitx5 的「字在输入法」设置或键盘工具栏「⋯」中调节简繁转换、模糊音和候选标签等选项。")
            GuideParagraph("Octagram 搭配模型", "导入 .gram 模型后，可在 Fcitx5 的「字在输入法」设置中开关 Octagram 模型与搭配上下文。")
            TextButton(onClick = {
                dismiss()
                onOpenFcitx()
            }) { Text("打开 Fcitx5") }
        }
        MorePanel.Privacy -> GuideSheet("隐私与离线运行", dismiss) {
            GuideParagraph("完全离线", "所有输入解码与词频学习均在本机完成，绝不上传任何键入内容。")
            GuideParagraph("零联网通信", "不包含联网或遥测模块，仅通过本地进程与标准 Android 文件接口运行。")
            GuideParagraph("学习与数据管理", "个性化学习会在本地记录词频、自造词和上下文搭配。可在 Fcitx5 设置中关闭学习，在「用户词典」中查看、备份或清空记录。")
            TextButton(onClick = {
                dismiss()
                onGoToUserDict()
            }) { Text("查看与管理用户词典") }
        }
        null -> Unit
    }
}

@Composable
internal fun ResourceGuideSheet(onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    GuideSheet("获取词库与搭配模型", onDismiss) {
        GuideParagraph(
            "Rime 全拼词库",
            "下载并解压后，选择纯全拼 .dict.yaml 分表。只含 import_tables 的索引总表或带分号辅助码的词库可能解析出 0 条词条。",
        )
        DownloadRow("雾凇拼音（rime-ice）", "默认全拼 · 解压选 cn_dicts/*.dict.yaml") {
            onOpenUrl("https://github.com/iDvel/rime-ice")
        }
        DownloadRow("万象拼音（rime-wanxiang）", "选纯全拼版 · 解压选 dicts/*.dict.yaml") {
            onOpenUrl("https://github.com/amzxyz/rime-wanxiang")
        }
        GuideParagraph("Octagram 搭配模型", "仅支持 Rime::Grammar/1.0 格式的 .gram 语法模型。")
        DownloadRow("万象语法模型（rime-wanxiang-data）", "下载适配的 .gram 搭配模型") {
            onOpenUrl("https://github.com/amzxyz/rime-wanxiang-data")
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) { content() }
        }
    }
}

@Composable
private fun SettingsAction(label: String, icon: ImageVector, destructive: Boolean = false, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        headlineContent = { Text(label, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GuideSheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            content()
        }
    }
}

@Composable
private fun GuideParagraph(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DownloadRow(name: String, hint: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("前往下载", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}
