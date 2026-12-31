package org.fcitx.fcitx5.android.plugin.yivacy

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UserDictionaryScreen(
    model: LibraryViewModel,
    host: HostActions,
) {
    val library = model.library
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
    val query = model.userDictQuery
    val category = query.category
    val page = data.page
    val isFilterable = category != UserDictionaryCategory.Candidates
    val isContext = category == UserDictionaryCategory.Context
    var showManagement by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val listState = rememberSaveable(
        category, page.pageIndex, query.search, query.sort, saver = LazyListState.Saver,
    ) { LazyListState() }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        PrimaryScrollableTabRow(selectedTabIndex = category.ordinal, edgePadding = 0.dp) {
            UserDictionaryCategory.entries.forEach { option ->
                Tab(
                    selected = category == option,
                    onClick = {
                        focus.clearFocus()
                        model.updateUserDictionary(UserDictionaryQuery(category = option))
                    },
                    modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 8.dp),
                ) {
                    Text(option.label, style = MaterialTheme.typography.labelLarge)
                    Text(formatRows(data.countFor(option)), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        ScrollableList(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(bottom = 72.dp),
        ) {
            if (isFilterable) {
                item("search") {
                    DictionarySearch(query.search, isContext) {
                        model.updateUserDictionary(query.copy(search = it, page = 0))
                    }
                }
            }
            if (!library.authorized) {
                item("authorize") {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("尚未授权 Fcitx5 数据目录", style = MaterialTheme.typography.titleSmall)
                            Text("授权后可管理 Fcitx5 中的词条与调频记录。")
                            Button(onClick = host.authorize) { Text("授权数据目录") }
                        }
                    }
                }
            }
            if (model.readingPage || model.pageFailed || data.category != category) {
                item("queryStatus") {
                    if (model.readingPage || data.category != category) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在查询…", Modifier.padding(12.dp))
                    } else {
                        TextButton(onClick = { model.refresh(showToastOnDone = true) }) { Text("查询失败，点击重试") }
                    }
                }
                return@ScrollableList
            }
            item("actions") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    val prefix = if (isFilterable && query.search.isNotBlank()) "匹配" else "共"
                    Text("$prefix ${formatRows(page.totalCount)} 条", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.weight(1f))
                    if (isFilterable) {
                        SortMenu(query.sort, isContext) {
                            model.updateUserDictionary(query.copy(sort = it, page = 0))
                        }
                    }
                    TextButton(onClick = {
                        focus.clearFocus()
                        showManagement = true
                    }) { Text("数据管理") }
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
                            category == UserDictionaryCategory.Candidates -> {
                                Text("暂无屏蔽或置顶的候选")
                                Text("输入时长按候选词即可屏蔽或置顶。", style = MaterialTheme.typography.bodyMedium)
                            }
                            query.search.isNotBlank() -> {
                                Text("没有匹配「${query.search.trim()}」的记录")
                                TextButton(onClick = {
                                    model.updateUserDictionary(query.copy(search = "", page = 0))
                                }) { Text("清除搜索") }
                            }
                            category.layer != null -> Text(category.layer.emptyText)
                            else -> Text("暂无上下文联想记录")
                        }
                    }
                }
            } else {
                items(page.entries) { item ->
                    when (item) {
                        is UserDictionaryItem.Entry -> {
                            val layer = checkNotNull(category.layer)
                            DictionaryRow(
                                text = item.text,
                                code = item.code,
                                detail = "${layer.frequencyHeader} ${item.frequency?.let(::formatRows) ?: "—"}",
                                action = "删除词条",
                                probation = item.probation,
                            ) {
                                host.confirm(
                                    Confirmation(
                                        "删除用户词条",
                                        "确定从${layer.title}中删除「${item.text}」（${item.code}）吗？",
                                        "删除",
                                    ) { model.deleteUserEntry(layer, item.code, item.text) },
                                )
                            }
                        }
                        is UserDictionaryItem.Bigram -> DictionaryRow(
                            text = "${item.previousWord} → ${item.nextWord}",
                            code = null,
                            detail = "${formatRows(item.frequency)} 次",
                            action = "删除上下文搭配",
                        ) {
                            host.confirm(
                                Confirmation(
                                    "删除上下文搭配",
                                    "确定删除「${item.previousWord} → ${item.nextWord}」吗？",
                                    "删除",
                                ) { model.deleteBigram(item) },
                            )
                        }
                        is UserDictionaryItem.Override -> DictionaryRow(
                            text = item.text,
                            code = item.code,
                            detail = item.kind.label,
                            action = "取消${item.kind.label}",
                        ) {
                            host.confirm(
                                Confirmation(
                                    "取消${item.kind.label}",
                                    "确定取消「${item.text}」（${item.code}）的${item.kind.label}吗？",
                                    "确认取消",
                                ) { model.deleteUserOverride(item) },
                            )
                        }
                    }
                }
            }
            if (page.pageCount > 1) {
                item("pagination") {
                    DictionaryPagination(page) { next ->
                        model.updateUserDictionary(query.copy(page = next))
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
                    ManagementAction("备份用户数据", "包含词条、调频、上下文、屏蔽与置顶记录") {
                        runAction(host.exportUserData)
                    }
                    ManagementAction("合并备份", "导入备份并更新现有记录") {
                        runAction(host.importUserData)
                    }
                    HorizontalDivider()
                    if (category == UserDictionaryCategory.Candidates && data.overrideCount > 0) {
                        ManagementAction("清空候选设置", "取消全部屏蔽与置顶", destructive = true) {
                            runAction {
                                host.confirm(
                                    Confirmation(
                                        "清空候选屏蔽与置顶",
                                        "确定清空全部候选屏蔽与置顶记录吗？此操作无法撤销。",
                                        "清空",
                                        model::clearUserOverrides,
                                    ),
                                )
                            }
                        }
                    }
                    if (data.totalEntries > 0) {
                        ManagementAction("清空用户数据", "选择要清空的数据范围", destructive = true) {
                            runAction(host.openClearUserScope)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DictionarySearch(query: String, isContext: Boolean, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text(if (isContext) "搜索前词或后词" else "搜索词条或拼音") },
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
private fun SortMenu(sort: UserDictionarySort, isContext: Boolean, onSelect: (UserDictionarySort) -> Unit) {
    fun UserDictionarySort.displayLabel() =
        if (isContext && this == UserDictionarySort.Alphabetical) "按前词排序" else label

    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(sort.displayLabel())
            Icon(Icons.Default.ArrowDropDown, "排序")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            UserDictionarySort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.displayLabel()) },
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
private fun DictionaryRow(
    text: String,
    code: String?,
    detail: String,
    action: String,
    probation: Boolean = false,
    onAction: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                if (probation) {
                    Text("试用", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (code != null) Text(
                    code, Modifier.weight(1f), fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        FileActions("$text 的操作", action, onAction, rememberKey = Triple(text, code, action))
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
