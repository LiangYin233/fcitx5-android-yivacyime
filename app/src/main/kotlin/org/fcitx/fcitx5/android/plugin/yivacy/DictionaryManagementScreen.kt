package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
    model: LibraryViewModel,
    host: HostActions,
    active: Boolean,
) {
    val library = model.library
    val sources = library?.dictionaries.orEmpty()
    val names = when {
        sources.isNotEmpty() -> sources.map(DictionaryEntry::fileName)
        library?.hasCompiledBin == true -> listOf(DICTIONARY_NAME)
        else -> emptyList()
    }
    var selection by remember(sources, library?.directBin, names) { mutableStateOf(emptySet<String>()) }
    BackHandler(enabled = active && selection.isNotEmpty()) { selection = emptySet() }

    Column(Modifier.fillMaxSize()) {
        ScrollableList(
            state = rememberLazyListState(),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 72.dp),
        ) {
            item(key = "summary") {
                LibrarySummary(library, model, host)
            }
            if (library == null) return@ScrollableList

            if (names.isEmpty()) {
                item(key = "empty") { EmptyLibrary(host) }
            } else {
                item(key = "header") {
                    SectionHeading("主词库") {
                        if (names.size > 1 && selection.size < names.size) {
                            TextButton(onClick = { selection = names.toSet() }) { Text("全选") }
                        }
                        if (sources.isNotEmpty()) {
                            TextButton(onClick = {
                                host.confirm(
                                    Confirmation(
                                        "重新生成词库",
                                        "将合并当前全部 .dict.yaml 文件并重新编译为 dictionary.bin。",
                                        "重新生成",
                                        model::rebuild,
                                    ),
                                )
                            }) { Text("重新生成") }
                        }
                        if (library.hasCompiledBin) {
                            TextButton(onClick = host.exportDictionary) { Text("导出") }
                        }
                    }
                }
                itemsIndexed(names, key = { _, name -> "file:$name" }) { index, name ->
                    val top = if (index == 0) 20.dp else 0.dp
                    val bottom = if (index == names.lastIndex) 20.dp else 0.dp
                    Surface(
                        shape = RoundedCornerShape(top, top, bottom, bottom),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column {
                            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            DictionaryFile(
                                entry = if (sources.isEmpty()) library.directBin else sources[index],
                                checked = name in selection,
                                onToggle = { checked ->
                                    selection = if (checked) selection + name else selection - name
                                },
                            )
                        }
                    }
                }
            }
            item(key = "model") {
                ModelSection(library.octagram, model, host)
            }
        }
        if (selection.isNotEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 6.dp,
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("已选 ${selection.size} 项", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { selection = emptySet() }) { Text("取消选择") }
                    TextButton(
                        onClick = {
                            if (sources.isEmpty()) {
                                host.confirm(
                                    Confirmation(
                                        "清空预编译词库",
                                        "确定删除已导入的预编译词库和 Fcitx5 中的 dictionary.bin 吗？",
                                        "清空",
                                        model::clearCompiledDictionary,
                                    ),
                                )
                            } else {
                                val selected = names.filter { it in selection }
                                val message = buildString {
                                    appendLine("确定从插件中移除以下 ${selected.size} 个词库文件吗？")
                                    if (selected.size == sources.size) appendLine("移除后主词库将为空。")
                                    appendLine("将重新生成词库缓存并同步到 Fcitx5，不影响用户词典和动态调频。")
                                    appendLine()
                                    append(selected.joinToString("\n"))
                                }
                                host.confirm(
                                    Confirmation("移除词库文件", message, "移除") {
                                        model.removeDictionaries(selected)
                                    },
                                )
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("移除所选") }
                }
            }
        }
    }
}

@Composable
private fun LibrarySummary(
    library: LibraryState?,
    model: LibraryViewModel,
    host: HostActions,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (library?.syncStatus == ResourceSync.Failed) colors.errorContainer
            else colors.surfaceContainerLow,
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
                    Button(onClick = host.authorize) { Text("授权数据目录") }
                }
                if (library.authorized && status != ResourceSync.Empty && !synced) {
                    Button(onClick = model::retrySync) {
                        Text(if (status == ResourceSync.Failed) "重试同步" else "立即同步")
                    }
                }
                if (count > 0 || library.hasCompiledBin) {
                    TextButton(onClick = host.pickDictionaries) { Text("导入词库") }
                }
                TextButton(onClick = host.openFcitx) { Text("打开 Fcitx5") }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(host: HostActions) {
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
        Button(onClick = host.pickDictionaries) {
            Icon(Icons.Default.Add, null)
            Text("导入词库", Modifier.padding(start = 8.dp))
        }
        TextButton(onClick = host.openResourceGuide) { Text("如何获取词库？") }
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
    entry: DictionaryEntry?,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (entry == null) {
                Text(DICTIONARY_NAME)
                return@Column
            }
            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
            if (entry.fileName != DICTIONARY_NAME && entry.fileName != entry.name) {
                FileMetadata(entry.fileName)
            }
            val rows = entry.rows?.let { "${formatRows(it)} 条" } ?: "尚未生成"
            FileMetadata("$rows · ${formatFileSize(entry.bytes)}")
            if (entry.rows == 0L && entry.fileName != DICTIONARY_NAME) {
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
        Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp))
    }
}

@Composable
private fun FileMetadata(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ModelSection(
    octagram: OctagramModel?,
    model: LibraryViewModel,
    host: HostActions,
) {
    SectionHeading("Octagram 搭配模型") {
        IconButton(onClick = host.pickOctagram) {
            Icon(Icons.Default.Add, contentDescription = "导入 .gram 模型")
        }
    }
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (octagram == null) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                FileMetadata("可选，支持 Rime::Grammar/1.0 格式的 .gram 模型。")
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(octagram.name, style = MaterialTheme.typography.bodyLarge)
                    FileMetadata(formatFileSize(octagram.bytes))
                }
                FileActions(
                    description = "搭配模型操作",
                    removeLabel = "移除模型",
                    onRemove = {
                        host.confirm(
                            Confirmation("移除 Octagram 模型", "确定删除已导入的 .gram 搭配模型吗？", "移除", model::removeOctagram),
                        )
                    },
                ) { dismiss ->
                    DropdownMenuItem(
                        text = { Text("导出模型") },
                        onClick = {
                            dismiss()
                            host.exportOctagram()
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
