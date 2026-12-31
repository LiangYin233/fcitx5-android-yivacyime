package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
    var lastSelectedCount by remember { mutableStateOf(0) }
    if (selection.isNotEmpty()) lastSelectedCount = selection.size
    BackHandler(enabled = active && selection.isNotEmpty()) { selection = emptySet() }

    Box(Modifier.fillMaxSize()) {
        ScrollableList(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
            fabBottomPadding = if (selection.isNotEmpty()) 88.dp else 8.dp,
        ) {
            item(key = "summary") {
                LibrarySummary(library, sources.isNotEmpty(), model, host)
            }
            if (library == null) return@ScrollableList

            if (names.isEmpty()) {
                item(key = "empty") { EmptyLibrary(host) }
            } else {
                item(key = "header") {
                    ExpressiveSectionHeader("主词库") {
                        if (names.size > 1 && selection.size < names.size) {
                            TextButton(onClick = { selection = names.toSet() }) { Text("全选") }
                        }
                    }
                }
                itemsIndexed(names, key = { _, name -> "file:$name" }) { index, name ->
                    DictionaryFile(
                        entry = if (sources.isEmpty()) library.directBin else sources[index],
                        index = index,
                        count = names.size,
                        checked = name in selection,
                        onToggle = { checked ->
                            selection = if (checked) selection + name else selection - name
                        },
                    )
                }
            }
            item(key = "model") {
                ModelSection(library.octagram, model, host)
            }
        }

        AnimatedVisibility(
            visible = selection.isNotEmpty(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) { it } +
                fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { it } +
                fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shadowElevation = 6.dp,
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 64.dp)
                        .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "已选 $lastSelectedCount 项",
                        style = tabularStyle(MaterialTheme.typography.titleSmallEmphasized),
                        maxLines = 1,
                    )
                    IconButton(
                        onClick = { selection = emptySet() },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "取消选择")
                    }
                    Button(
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
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_delete),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text("移除所选", maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LibrarySummary(
    library: LibraryState?,
    hasSources: Boolean,
    model: LibraryViewModel,
    host: HostActions,
) {
    val colors = MaterialTheme.colorScheme
    val status = library?.syncStatus
    val synced = library != null && library.authorized && status == ResourceSync.Synced
    val failed = status == ResourceSync.Failed
    val containerColor = if (failed) colors.errorContainer else colors.surfaceContainerLowest
    val contentColor = if (failed) colors.onErrorContainer else colors.onSurface
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (library == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LoadingIndicator(Modifier.size(28.dp))
                    Text("正在读取词库状态…", style = MaterialTheme.typography.titleMediumEmphasized)
                }
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = when {
                        synced -> Icons.Default.CheckCircle
                        failed -> Icons.Default.Warning
                        else -> Icons.Default.Info
                    },
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = when {
                        synced -> colors.primary
                        failed -> colors.error
                        else -> colors.primary
                    },
                )
                Text(
                    when {
                        !library.authorized -> "尚未连接 Fcitx5"
                        status == ResourceSync.Empty -> "已连接 Fcitx5，等待导入词库"
                        else -> "词库与模型 · ${status?.label.orEmpty()}"
                    },
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (synced) {
                    StatusPill(
                        "已同步",
                        colors.primaryContainer,
                        colors.onPrimaryContainer,
                    )
                }
            }
            val count = library.dictionaries.size
            val rows = if (count > 0) library.totalRows else library.directBin?.rows
            if (rows != null) {
                Text(
                    formatRows(rows),
                    style = tabularStyle(MaterialTheme.typography.displaySmallEmphasized),
                    color = if (synced) colors.primary else contentColor,
                )
                Text(
                    if (count > 0) "词条 · $count 个词库文件" else "词条 · 预编译词库",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (failed) contentColor.copy(alpha = 0.85f) else colors.onSurfaceVariant,
                )
            } else if (count > 0) {
                Text("$count 个词库文件待重新生成", style = MaterialTheme.typography.titleMediumEmphasized)
            }
            if (!library.authorized) {
                Text(
                    if (status == ResourceSync.Empty) "授权后自动同步词库和模型。" else "本地文件已保存，授权后同步至 Fcitx5。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            val hasPrimaryCta = !library.authorized || (status != ResourceSync.Empty && !synced)
            val hasLibrary = count > 0 || library.hasCompiledBin
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!library.authorized) {
                    Button(onClick = host.authorize, shapes = ButtonDefaults.shapes()) {
                        Text("授权数据目录")
                    }
                } else if (status != ResourceSync.Empty && !synced) {
                    Button(
                        onClick = model::retrySync,
                        shapes = ButtonDefaults.shapes(),
                        colors = if (failed) {
                            ButtonDefaults.buttonColors(
                                containerColor = colors.error,
                                contentColor = colors.onError,
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        },
                    ) {
                        Text(if (failed) "重试同步" else "立即同步")
                    }
                }
                if (hasLibrary) {
                    val hasMoreActions = hasSources || library.hasCompiledBin
                    if (hasMoreActions) {
                        var menuExpanded by remember { mutableStateOf(false) }
                        Box {
                            SplitButtonLayout(
                                leadingButton = {
                                    SplitButtonDefaults.TonalLeadingButton(onClick = host.pickDictionaries) {
                                        Icon(
                                            Icons.Default.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(SplitButtonDefaults.LeadingIconSize),
                                        )
                                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                                        Text("导入词库")
                                    }
                                },
                                trailingButton = {
                                    SplitButtonDefaults.TonalTrailingButton(
                                        checked = menuExpanded,
                                        onCheckedChange = { menuExpanded = it },
                                    ) {
                                        Icon(
                                            Icons.Default.KeyboardArrowDown,
                                            contentDescription = "更多词库操作",
                                            modifier = Modifier.size(SplitButtonDefaults.TrailingIconSize),
                                        )
                                    }
                                },
                            )
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                            ) {
                                if (hasSources) {
                                    DropdownMenuItem(
                                        text = { Text("重新生成词库") },
                                        onClick = {
                                            menuExpanded = false
                                            host.confirm(
                                                Confirmation(
                                                    "重新生成词库",
                                                    "将合并当前全部 .dict.yaml 文件并重新编译为 dictionary.bin。",
                                                    "重新生成",
                                                    model::rebuild,
                                                ),
                                            )
                                        },
                                    )
                                }
                                if (library.hasCompiledBin) {
                                    DropdownMenuItem(
                                        text = { Text("导出词库") },
                                        onClick = {
                                            menuExpanded = false
                                            host.exportDictionary()
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        FilledTonalButton(onClick = host.pickDictionaries, shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Default.Add, null, Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                            Text("导入词库")
                        }
                    }
                }
                if (hasPrimaryCta && hasLibrary) {
                    TextButton(onClick = host.openFcitx) { Text("打开 Fcitx5") }
                } else {
                    FilledTonalButton(onClick = host.openFcitx, shapes = ButtonDefaults.shapes()) {
                        Text("打开 Fcitx5")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun EmptyLibrary(host: HostActions) {
    Column(
        Modifier.fillMaxWidth().padding(top = 36.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(MaterialShapes.Cookie9Sided.toShape())
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_library_filled),
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text("添加你的第一个词库", style = MaterialTheme.typography.titleLargeEmphasized)
        Text(
            "支持 Rime 全拼 .dict.yaml 分表和预编译 .bin 文件",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = host.pickDictionaries,
                shapes = ButtonDefaults.shapes(),
            ) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text("导入词库")
            }
            FilledTonalButton(
                onClick = host.openResourceGuide,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text("如何获取词库？")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DictionaryFile(
    entry: DictionaryEntry?,
    index: Int,
    count: Int,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    var expanded by rememberSaveable(entry?.fileName) { mutableStateOf(false) }
    SegmentedListItem(
        checked = checked,
        onCheckedChange = onToggle,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        modifier = Modifier.padding(top = if (index > 0) ListItemDefaults.SegmentedGap else 0.dp),
        trailingContent = {
            Checkbox(checked = checked, onCheckedChange = null)
        },
        supportingContent = if (entry != null) {
            {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (entry.fileName != DICTIONARY_NAME && entry.fileName != entry.name) {
                        FileMetadata(entry.fileName)
                    }
                    val rows = entry.rows?.let { "${formatRows(it)} 条" } ?: "尚未生成"
                    FileMetadata("$rows · ${formatFileSize(entry.bytes)}")
                    if (entry.rows == 0L && entry.fileName != DICTIONARY_NAME) {
                        TextButton(onClick = { expanded = !expanded }) {
                            Icon(Icons.Default.Warning, null, Modifier.size(18.dp))
                            Text(
                                if (expanded) "收起说明" else "未解析出词条，查看原因",
                                Modifier.padding(start = 6.dp),
                            )
                        }
                        if (expanded) {
                            FileMetadata(
                                "若文件是含 import_tables 的索引，或使用分号辅助码，请改为导入 cn_dicts/ 或 dicts/ 下的纯全拼 .dict.yaml 分表。",
                            )
                        }
                    }
                }
            }
        } else {
            null
        },
    ) {
        Text(entry?.name ?: DICTIONARY_NAME, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun FileMetadata(text: String) {
    Text(text, style = tabularStyle(MaterialTheme.typography.bodyMedium), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ModelSection(
    octagram: OctagramModel?,
    model: LibraryViewModel,
    host: HostActions,
) {
    ExpressiveSectionHeader("Octagram 搭配模型") {
        FilledTonalIconButton(onClick = host.pickOctagram, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Default.Add, contentDescription = "导入 .gram 模型")
        }
    }
    SegmentedCardItem(index = 0, count = 1) {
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
