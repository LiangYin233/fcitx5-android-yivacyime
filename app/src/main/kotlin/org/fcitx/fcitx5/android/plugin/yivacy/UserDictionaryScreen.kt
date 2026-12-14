package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private enum class DictionaryCategory(val label: String, val layer: UserDictionaryLayer?) {
    Permanent("永久词条", UserDictionaryLayer.Permanent),
    Frequency("智能调频", UserDictionaryLayer.Frequency),
    Candidates("候选管理", null),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UserDictionaryScreen(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onImportUserDictionary: () -> Unit,
    onExportUserDictionary: () -> Unit,
    onExportUserData: () -> Unit,
    onImportUserData: () -> Unit,
    onClearUserDictionary: () -> Unit,
    userDictSort: UserDictionarySort,
    userDictSearch: String,
    onChangeUserDictSort: (UserDictionarySort) -> Unit,
    onChangeUserDictSearch: (String) -> Unit,
    onDeleteUserEntry: (UserDictionaryLayer, UserDictionaryEntry) -> Unit,
    onDeleteUserOverride: (CandidateOverrideEntry) -> Unit,
    onClearUserOverrides: () -> Unit,
    onChangeUserPage: (UserDictionaryLayer, Int) -> Unit,
    onChangeOverridePage: (Int) -> Unit,
) {
    if (library == null) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Text("正在读取用户词典…")
        }
        return
    }

    val data = library.userDictionary
    var category by rememberSaveable { mutableStateOf(DictionaryCategory.Permanent) }
    var query by rememberSaveable { mutableStateOf(userDictSearch) }
    var showManagement by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val changeSearch by rememberUpdatedState(onChangeUserDictSearch)
    LaunchedEffect(query, userDictSearch) {
        if (query != userDictSearch) {
            delay(250)
            changeSearch(query)
        }
    }

    val layer = category.layer
    val words = when (layer) {
        UserDictionaryLayer.Permanent -> data.permanentPage
        UserDictionaryLayer.Frequency -> data.frequencyPage
        null -> null
    }
    val page = words ?: data.overrides
    // Each category keeps its position until its own page or filters change.
    val permanentScroll = rememberSaveable(
        data.permanentPage.pageIndex, userDictSearch, userDictSort, saver = LazyListState.Saver,
    ) { LazyListState() }
    val frequencyScroll = rememberSaveable(
        data.frequencyPage.pageIndex, userDictSearch, userDictSort, saver = LazyListState.Saver,
    ) { LazyListState() }
    val candidateScroll = rememberSaveable(data.overrides.pageIndex, saver = LazyListState.Saver) {
        LazyListState()
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            DictionaryCategory.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = category == option,
                    onClick = {
                        focus.clearFocus()
                        category = option
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, DictionaryCategory.entries.size),
                    icon = {},
                ) { Text(option.label) }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = when (category) {
                DictionaryCategory.Permanent -> permanentScroll
                DictionaryCategory.Frequency -> frequencyScroll
                DictionaryCategory.Candidates -> candidateScroll
            },
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (layer != null) {
                item("search") { DictionarySearch(query) { query = it } }
            }
            if (!library.authorized) {
                item("authorize") {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("尚未授权 Fcitx5 数据目录", style = MaterialTheme.typography.titleSmall)
                            Text("授权后可读取和管理在 Fcitx5 中积累的词条与调频记录。")
                            Button(onClick = onAuthorize) { Text("授权数据目录") }
                        }
                    }
                }
            }
            item("actions") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    val prefix = if (layer != null && userDictSearch.isNotBlank()) "匹配" else "共"
                    Text(
                        "$prefix ${formatRows(page.totalCount)} 条",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.weight(1f))
                    if (layer != null) {
                        SortMenu(userDictSort, onChangeUserDictSort)
                    }
                    if (layer == UserDictionaryLayer.Permanent && data.permanentCount > 0) {
                        IconButton(onClick = onImportUserDictionary) {
                            Icon(Icons.Default.Add, "导入用户词典")
                        }
                    }
                    IconButton(onClick = {
                        focus.clearFocus()
                        showManagement = true
                    }) {
                        Icon(Icons.Default.MoreVert, "数据管理")
                    }
                }
            }
            if (page.entries.isEmpty()) {
                item("empty") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            layer == null -> {
                                Text("暂无屏蔽或置顶的候选")
                                Text("输入时长按候选词即可屏蔽或置顶。", style = MaterialTheme.typography.bodyMedium)
                            }
                            userDictSearch.isNotBlank() -> {
                                Text("没有匹配「${userDictSearch.trim()}」的词条")
                                TextButton(onClick = { query = "" }) { Text("清除搜索") }
                            }
                            else -> {
                                Text(layer.emptyText)
                                if (layer == UserDictionaryLayer.Permanent) {
                                    Button(onClick = onImportUserDictionary) { Text("导入用户词典") }
                                }
                            }
                        }
                    }
                }
            } else if (words != null && layer != null) {
                items(words.entries) { entry ->
                    DictionaryRow(
                        entry.text, entry.code,
                        "${layer.frequencyHeader} ${entry.frequency?.let(::formatRows) ?: "—"}",
                        "删除词条",
                    ) { onDeleteUserEntry(layer, entry) }
                }
            } else {
                items(data.overrides.entries) { entry ->
                    DictionaryRow(entry.text, entry.code, entry.kind.label, "取消${entry.kind.label}") {
                        onDeleteUserOverride(entry)
                    }
                }
            }
            if (page.pageCount > 1) {
                item("pagination") {
                    DictionaryPagination(page) { next ->
                        if (layer == null) onChangeOverridePage(next) else onChangeUserPage(layer, next)
                    }
                }
            }
        }
    }

    if (showManagement) {
        fun runAction(action: () -> Unit) {
            showManagement = false
            action()
        }
        ModalBottomSheet(onDismissRequest = { showManagement = false }) {
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                item {
                    Text("数据管理", Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge)
                    ManagementAction("导入用户词典", "导入 Rime .dict.yaml，主词库已有的词条计入智能调频") {
                        runAction(onImportUserDictionary)
                    }
                    ManagementAction("导出用户词典", "导出为 Rime 词典文件") {
                        runAction(onExportUserDictionary)
                    }
                    HorizontalDivider()
                    ManagementAction("备份用户数据", "包含词条、调频、屏蔽与置顶记录") {
                        runAction(onExportUserData)
                    }
                    ManagementAction("恢复备份", "从备份文件恢复用户数据") {
                        runAction(onImportUserData)
                    }
                    HorizontalDivider()
                    if (layer == null && data.overrides.totalCount > 0) {
                        ManagementAction("清空候选设置", "取消全部屏蔽与置顶", destructive = true) {
                            runAction(onClearUserOverrides)
                        }
                    }
                    if (data.permanentCount > 0 || data.frequencyCount > 0 || data.overrides.totalCount > 0) {
                        ManagementAction("清空用户数据", "选择要清空的数据范围", destructive = true) {
                            runAction(onClearUserDictionary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DictionarySearch(query: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text("搜索词条或拼音") },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Close, "清除搜索") }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun SortMenu(sort: UserDictionarySort, onSelect: (UserDictionarySort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(sort.label)
            Icon(Icons.Default.ArrowDropDown, "排序")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            UserDictionarySort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon = { if (sort == option) Icon(Icons.Default.Check, "已选中") },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun DictionaryRow(text: String, code: String, detail: String, action: String, onAction: () -> Unit) {
    var expanded by remember(text, code, action) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    code, Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "$text 的操作") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(action, color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        expanded = false
                        onAction()
                    },
                )
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun DictionaryPagination(page: Page<*>, onChange: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { onChange(page.pageIndex - 1) }, enabled = page.pageIndex > 0) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上一页")
        }
        Text("${page.pageIndex + 1} / ${page.pageCount}", style = MaterialTheme.typography.labelLarge)
        IconButton(onClick = { onChange(page.pageIndex + 1) }, enabled = page.pageIndex + 1 < page.pageCount) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下一页")
        }
    }
}

@Composable
private fun ManagementAction(title: String, description: String, destructive: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), color = Color.Transparent) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
