package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun DictionaryManagementScreen(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onOpenFcitx: () -> Unit,
    onSync: () -> Unit,
    active: Boolean,
    onImport: () -> Unit,
    onRebuild: () -> Unit,
    onExport: () -> Unit,
    onClear: () -> Unit,
    onRemove: (List<DictionaryEntry>) -> Unit,
    onImportModel: () -> Unit,
    onExportModel: () -> Unit,
    onRemoveModel: () -> Unit,
    onShowGuide: () -> Unit,
) {
    val files = library?.dictionaries.orEmpty()
    var selectedFiles by remember(files) { mutableStateOf<Set<String>?>(null) }
    val selection = selectedFiles
    BackHandler(enabled = active && selection != null) { selectedFiles = null }
    Column(Modifier.fillMaxSize()) {
        if (selection != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text("已选 ${selection.size} 项", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { selectedFiles = null }) { Text("取消多选") }
                TextButton(
                    enabled = selection.isNotEmpty(),
                    onClick = { onRemove(files.filter { it.fileName in selection }) },
                    colors = androidx.compose.material3.ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) { Text("移除所选") }
            }
            HorizontalDivider()
        }
        ScrollableList(
            state = rememberLazyListState(),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 72.dp),
        ) {
            item(key = "summary") {
                if (selection == null) LibrarySummary(library, onAuthorize, onOpenFcitx, onImport, onSync)
            }
            if (library == null) return@ScrollableList

            // A generated zero-row cache is kept for pending sync, not shown as a precompiled import.
            val hasStandaloneBin = library.hasCompiledBin && (library.directBin != null || library.totalRows != 0L)
            if (files.isEmpty() && !hasStandaloneBin) {
                item(key = "empty") { EmptyLibrary(onImport, onShowGuide) }
            } else {
                item(key = "header") {
                    if (selection == null) SectionHeading("主词库") {
                        FileActions("主词库操作", "清空词库", {
                            if (files.isEmpty()) onClear() else onRemove(files)
                        }) { dismiss ->
                            if (files.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("多选移除") },
                                    onClick = {
                                        dismiss()
                                        selectedFiles = emptySet()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("重新生成") },
                                    onClick = {
                                        dismiss()
                                        onRebuild()
                                    },
                                )
                            }
                            if (library.hasCompiledBin) {
                                DropdownMenuItem(
                                    text = { Text("导出词库") },
                                    onClick = {
                                        dismiss()
                                        onExport()
                                    },
                                )
                            }
                        }
                    }
                }
                itemsIndexed(files, key = { _, file -> "file:${file.fileName}" }) { index, file ->
                    val top = if (index == 0) 20.dp else 0.dp
                    val bottom = if (index == files.lastIndex) 20.dp else 0.dp
                    Surface(
                        shape = RoundedCornerShape(top, top, bottom, bottom),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column {
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            val checked = selection?.contains(file.fileName) == true
                            DictionaryFile(
                                file,
                                onRemove = { onRemove(listOf(file)) },
                                checked = checked,
                                onToggle = selection?.let {
                                    {
                                        selectedFiles = selectedFiles?.let { current ->
                                            if (file.fileName in current) current - file.fileName else current + file.fileName
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                if (files.isEmpty()) {
                    item(key = "compiled") {
                        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                            val bin = library.directBin
                            if (bin != null) {
                                DictionaryFile(bin)
                            } else {
                                Text(DICTIONARY_NAME, Modifier.fillMaxWidth().padding(16.dp))
                            }
                        }
                    }
                }
            }
            if (selection == null) item(key = "model") {
                ModelSection(library.octagram, onImportModel, onExportModel, onRemoveModel)
            }
        }
    }
}

@Composable
private fun LibrarySummary(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onOpenFcitx: () -> Unit,
    onImport: () -> Unit,
    onSync: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                library?.syncStatus == ResourceSync.Failed -> colors.errorContainer
                else -> colors.surfaceContainerLow
            },
        ),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (library == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("正在读取词库状态…")
                }
                return@Column
            }
            val status = library.syncStatus
            val synced = library.authorized && status == ResourceSync.Synced
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(if (synced) Icons.Default.CheckCircle else Icons.Default.Info, null)
                Text(
                    when {
                        !library.authorized -> "尚未连接 Fcitx5"
                        status == ResourceSync.Empty -> "已连接 Fcitx5，等待导入词库"
                        else -> "词库与模型 · ${status.label}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            val count = library.dictionaries.size
            val rows = if (count > 0) library.totalRows else library.directBin?.rows
            if (rows != null) {
                Text(formatRows(rows), style = MaterialTheme.typography.headlineLarge)
                Text(
                    if (count > 0) "词条 · $count 个词库文件" else "词条 · 预编译词库",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else if (count > 0) {
                Text("$count 个词库文件待重新生成", style = MaterialTheme.typography.titleMedium)
            }
            if (!library.authorized) {
                Text(
                    if (status == ResourceSync.Empty) "授权后自动同步词库和模型。" else "本地文件已保存，授权后同步至 Fcitx5。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!library.authorized) {
                    Button(onClick = onAuthorize) { Text("授权数据目录") }
                }
                if (library.authorized && status != ResourceSync.Empty && !synced) {
                    Button(onClick = onSync) {
                        Text(if (status == ResourceSync.Failed) "重试同步" else "立即同步")
                    }
                }
                if (count > 0 || library.directBin != null || (library.hasCompiledBin && library.totalRows != 0L)) {
                    TextButton(onClick = onImport) { Text("导入词库") }
                }
                TextButton(onClick = onOpenFcitx) { Text("打开 Fcitx5") }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(onImport: () -> Unit, onShowGuide: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.List, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        Text("添加你的第一个词库", style = MaterialTheme.typography.titleMedium)
        Text(
            "支持 Rime 全拼 .dict.yaml 分表和预编译 .bin 文件",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button(onClick = onImport) {
            Icon(Icons.Default.Add, null)
            Text("导入词库", Modifier.padding(start = 8.dp))
        }
        TextButton(onClick = onShowGuide) { Text("如何获取词库？") }
    }
}

@Composable
private fun SectionHeading(title: String, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        actions()
    }
}

@Composable
private fun DictionaryFile(
    entry: DictionaryEntry,
    onRemove: (() -> Unit)? = null,
    checked: Boolean = false,
    onToggle: (() -> Unit)? = null,
) {
    val row = Modifier.fillMaxWidth()
    Row(
        (if (onToggle == null) row else row.toggleable(checked, role = Role.Checkbox) { onToggle() })
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
            if (onRemove != null && entry.fileName != entry.name) {
                FileMetadata(entry.fileName)
            }
            val rows = entry.rows?.let { "${formatRows(it)} 条" } ?: "尚未生成"
            FileMetadata("$rows · ${formatFileSize(entry.bytes)}")
            if (entry.rows == 0L && onRemove != null) {
                var expanded by rememberSaveable { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }) {
                    Icon(Icons.Default.Warning, null, Modifier.size(18.dp))
                    Text(if (expanded) "收起说明" else "未解析出词条，查看原因", Modifier.padding(start = 6.dp))
                }
                if (expanded) {
                    FileMetadata(
                        "若文件是含 import_tables 的索引，或使用分号辅助码，请改为导入 cn_dicts/ 或 dicts/ 下的纯全拼 .dict.yaml 分表。",
                    )
                }
            }
        }
        if (onToggle != null) {
            Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
        } else if (onRemove != null) {
            FileActions("${entry.fileName} 的操作", "移除词库文件", onRemove)
        }
    }
}

@Composable
private fun FileMetadata(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ModelSection(
    model: OctagramModel?,
    onImport: () -> Unit,
    onExport: () -> Unit,
    onRemove: () -> Unit,
) {
    SectionHeading("Octagram 搭配模型") {
        IconButton(onClick = onImport) {
            Icon(Icons.Default.Add, contentDescription = "导入 .gram 模型")
        }
    }
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (model == null) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                FileMetadata("可选，支持 Rime::Grammar/1.0 格式的 .gram 模型。")
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(model.name, style = MaterialTheme.typography.bodyLarge)
                    FileMetadata(formatFileSize(model.bytes))
                }
                FileActions("搭配模型操作", "移除模型", onRemove) { dismiss ->
                    DropdownMenuItem(
                        text = { Text("导出模型") },
                        onClick = {
                            dismiss()
                            onExport()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun FileActions(
    description: String,
    removeLabel: String,
    onRemove: () -> Unit,
    rememberKey: Any? = Unit,
    actions: @Composable (dismiss: () -> Unit) -> Unit = {},
) {
    var expanded by remember(rememberKey) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = description)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            actions { expanded = false }
            DropdownMenuItem(
                text = { Text(removeLabel, color = MaterialTheme.colorScheme.error) },
                onClick = {
                    expanded = false
                    onRemove()
                },
            )
        }
    }
}
