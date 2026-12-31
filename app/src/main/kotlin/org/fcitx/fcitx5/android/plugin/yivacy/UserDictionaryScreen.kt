package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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

private enum class DictionaryCategory(val label: String, val layer: UserDictionaryLayer?) {
    Permanent("永久词条", UserDictionaryLayer.Permanent),
    Frequency("智能调频", UserDictionaryLayer.Frequency),
    Context("上下文", null),
    Candidates("候选管理", null),
}

private fun UserDictionaryQuery.filterFor(category: DictionaryCategory): PageQuery? = when (category) {
    DictionaryCategory.Permanent -> permanent
    DictionaryCategory.Frequency -> frequency
    DictionaryCategory.Context -> bigrams
    DictionaryCategory.Candidates -> null
}

private fun UserDictionaryQuery.withFilter(category: DictionaryCategory, next: PageQuery): UserDictionaryQuery =
    when (category) {
        DictionaryCategory.Permanent -> copy(permanent = next)
        DictionaryCategory.Frequency -> copy(frequency = next)
        DictionaryCategory.Context -> copy(bigrams = next)
        DictionaryCategory.Candidates -> this
    }

private fun UserDictionaryState.countFor(category: DictionaryCategory): Long = when (category) {
    DictionaryCategory.Permanent -> permanentCount
    DictionaryCategory.Frequency -> frequencyCount
    DictionaryCategory.Context -> bigramCount
    DictionaryCategory.Candidates -> overrides.totalCount
}

private fun LazyListScope.dictionaryItems(
    category: DictionaryCategory,
    data: UserDictionaryState,
    filter: PageQuery?,
    page: Page<*>,
    onClearSearch: () -> Unit,
    onDeleteBigram: (ContextBigram) -> Unit,
    onDeleteUserEntry: (UserDictionaryLayer, UserDictionaryEntry) -> Unit,
    onDeleteUserOverride: (CandidateOverrideEntry) -> Unit,
) {
    val layer = category.layer
    if (page.entries.isEmpty()) {
        item("empty") {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    category == DictionaryCategory.Candidates -> {
                        Text("暂无屏蔽或置顶的候选")
                        Text("输入时长按候选词即可屏蔽或置顶。", style = MaterialTheme.typography.bodyMedium)
                    }
                    filter != null && filter.search.isNotBlank() -> {
                        Text("没有匹配「${filter.search.trim()}」的记录")
                        TextButton(onClick = onClearSearch) { Text("清除搜索") }
                    }
                    layer != null -> Text(layer.emptyText)
                    else -> Text("暂无上下文联想记录")
                }
            }
        }
        return
    }
    when (category) {
        DictionaryCategory.Context -> items(data.bigrams.entries) { entry ->
            DictionaryRow(
                "${entry.previousWord} → ${entry.nextWord}", null,
                "${formatRows(entry.frequency)} 次", "删除上下文搭配",
            ) { onDeleteBigram(entry) }
        }
        DictionaryCategory.Permanent, DictionaryCategory.Frequency -> {
            val wordLayer = checkNotNull(layer)
            val entries = if (wordLayer == UserDictionaryLayer.Permanent) {
                data.permanentPage.entries
            } else {
                data.frequencyPage.entries
            }
            items(entries) { entry ->
                DictionaryRow(
                    entry.text, entry.code,
                    "${wordLayer.frequencyHeader} ${entry.frequency?.let(::formatRows) ?: "—"}",
                    "删除词条", probation = entry.probation,
                ) { onDeleteUserEntry(wordLayer, entry) }
            }
        }
        DictionaryCategory.Candidates -> items(data.overrides.entries) { entry ->
            DictionaryRow(entry.text, entry.code, entry.kind.label, "取消${entry.kind.label}") {
                onDeleteUserOverride(entry)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UserDictionaryScreen(
    library: LibraryState?,
    readingPage: Boolean,
    pageFailed: Boolean,
    onRetry: () -> Unit,
    onAuthorize: () -> Unit,
    onExportUserData: () -> Unit,
    onImportUserData: () -> Unit,
    onClearUserDictionary: () -> Unit,
    query: UserDictionaryQuery,
    onChangeQuery: (UserDictionaryQuery) -> Unit,
    onDeleteBigram: (ContextBigram) -> Unit,
    onDeleteUserEntry: (UserDictionaryLayer, UserDictionaryEntry) -> Unit,
    onDeleteUserOverride: (CandidateOverrideEntry) -> Unit,
    onClearUserOverrides: () -> Unit,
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
    var showManagement by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val filter = query.filterFor(category)
    fun changeFilter(next: PageQuery) {
        if (filter != null) {
            onChangeQuery(query.withFilter(category, next))
        }
    }

    val isContext = category == DictionaryCategory.Context
    val page = when (category) {
        DictionaryCategory.Permanent -> data.permanentPage
        DictionaryCategory.Frequency -> data.frequencyPage
        DictionaryCategory.Context -> data.bigrams
        DictionaryCategory.Candidates -> data.overrides
    }
    // Each category keeps its position until its own page or filters change.
    val permanentScroll = rememberSaveable(
        data.permanentPage.pageIndex, query.permanent.search, query.permanent.sort, saver = LazyListState.Saver,
    ) { LazyListState() }
    val frequencyScroll = rememberSaveable(
        data.frequencyPage.pageIndex, query.frequency.search, query.frequency.sort, saver = LazyListState.Saver,
    ) { LazyListState() }
    val contextScroll = rememberSaveable(
        data.bigrams.pageIndex, query.bigrams.search, query.bigrams.sort, saver = LazyListState.Saver,
    ) { LazyListState() }
    val candidateScroll = rememberSaveable(data.overrides.pageIndex, saver = LazyListState.Saver) {
        LazyListState()
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 16.dp),
    ) {
        PrimaryScrollableTabRow(selectedTabIndex = category.ordinal, edgePadding = 0.dp) {
            DictionaryCategory.entries.forEach { option ->
                Tab(
                    selected = category == option,
                    onClick = {
                        focus.clearFocus()
                        category = option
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
            state = when (category) {
                DictionaryCategory.Permanent -> permanentScroll
                DictionaryCategory.Frequency -> frequencyScroll
                DictionaryCategory.Context -> contextScroll
                DictionaryCategory.Candidates -> candidateScroll
            },
            contentPadding = PaddingValues(bottom = 72.dp),
        ) {
            if (filter != null) {
                item("search") {
                    DictionarySearch(filter.search, isContext) { changeFilter(filter.copy(search = it, page = 0)) }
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
                            Button(onClick = onAuthorize) { Text("授权数据目录") }
                        }
                    }
                }
            }
            if (readingPage || pageFailed) {
                item("queryStatus") {
                    if (readingPage) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在查询…", Modifier.padding(12.dp))
                    } else {
                        TextButton(onClick = onRetry) { Text("查询失败，点击重试") }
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
                    val prefix = if (!filter?.search.isNullOrBlank()) "匹配" else "共"
                    Text(
                        "$prefix ${formatRows(page.totalCount)} 条",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.weight(1f))
                    if (filter != null) {
                        SortMenu(filter.sort, isContext) { changeFilter(filter.copy(sort = it, page = 0)) }
                    }
                    TextButton(onClick = {
                        focus.clearFocus()
                        showManagement = true
                    }) {
                        Text("数据管理")
                    }
                }
            }
            dictionaryItems(
                category = category,
                data = data,
                filter = filter,
                page = page,
                onClearSearch = { if (filter != null) changeFilter(filter.copy(search = "", page = 0)) },
                onDeleteBigram = onDeleteBigram,
                onDeleteUserEntry = onDeleteUserEntry,
                onDeleteUserOverride = onDeleteUserOverride,
            )
            if (page.pageCount > 1) {
                item("pagination") {
                    DictionaryPagination(page) { next ->
                        if (filter == null) onChangeQuery(query.copy(overridePage = next))
                        else changeFilter(filter.copy(page = next))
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
                        runAction(onExportUserData)
                    }
                    ManagementAction("合并备份", "导入备份并更新现有记录") {
                        runAction(onImportUserData)
                    }
                    HorizontalDivider()
                    if (category == DictionaryCategory.Candidates && data.overrides.totalCount > 0) {
                        ManagementAction("清空候选设置", "取消全部屏蔽与置顶", destructive = true) {
                            runAction(onClearUserOverrides)
                        }
                    }
                    if (data.permanentCount > 0 || data.frequencyCount > 0 ||
                        data.bigramCount > 0 || data.overrides.totalCount > 0) {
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
    text: String, code: String?, detail: String, action: String,
    probation: Boolean = false, onAction: () -> Unit,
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
