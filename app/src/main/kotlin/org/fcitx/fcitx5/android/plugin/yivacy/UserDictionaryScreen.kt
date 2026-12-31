package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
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
            ContainedLoadingIndicator()
            Text("正在读取用户词典…", style = MaterialTheme.typography.titleMediumEmphasized)
        }
        return
    }

    val data = library.userDictionary
    val query = model.userDictQuery
    val category = query.category
    val page = data.page
    val isFilterable = category != UserDictionaryCategory.Candidates
    val isContext = category == UserDictionaryCategory.Context
    val isLoading = model.readingPage || (!model.pageFailed && data.category != category)
    var showLoadingIndicator by remember { mutableStateOf(false) }
    LaunchedEffect(isLoading) {
        if (isLoading) {
            delay(180)
            showLoadingIndicator = true
        } else {
            showLoadingIndicator = false
        }
    }
    val contentAlpha by animateFloatAsState(
        targetValue = if (showLoadingIndicator) 0.5f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "userDictLoadingAlpha",
    )
    var showManagement by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val listState = rememberSaveable(
        category, page.pageIndex, query.search, query.sort, saver = LazyListState.Saver,
    ) { LazyListState() }

    Column(Modifier.fillMaxSize()) {
        val categories = UserDictionaryCategory.entries
        FullWidthOrScrollableRow(
            spacing = ButtonGroupDefaults.ConnectedSpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            categories.forEachIndexed { index, option ->
                val selected = category == option
                FilledTonalToggleButton(
                    checked = selected,
                    onCheckedChange = { checked ->
                        if (checked) {
                            focus.clearFocus()
                            model.updateUserDictionary(UserDictionaryQuery(category = option))
                        }
                    },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        categories.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.semantics { role = Role.RadioButton },
                ) {
                    Text(
                        "${option.label} ${formatRows(data.countFor(option))}",
                        style = tabularStyle(MaterialTheme.typography.labelLarge),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            ScrollableList(
                modifier = Modifier.fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 88.dp),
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
                        shape = MaterialTheme.shapes.large,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    "尚未授权 Fcitx5 数据目录",
                                    style = MaterialTheme.typography.titleMediumEmphasized,
                                )
                            }
                            Text(
                                "授权后可管理 Fcitx5 中的词条与调频记录。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Button(onClick = host.authorize, shapes = ButtonDefaults.shapes()) {
                                Text("授权数据目录")
                            }
                        }
                    }
                }
            }
            if (model.pageFailed && !model.readingPage) {
                item("queryStatus") {
                    TextButton(onClick = { model.refresh(showToastOnDone = true) }) { Text("查询失败，点击重试") }
                }
                return@ScrollableList
            }
            item("actions") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).alpha(contentAlpha),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    val prefix = if (data.category != UserDictionaryCategory.Candidates && query.search.isNotBlank()) "匹配" else "共"
                    Text(
                        "$prefix ${formatRows(page.totalCount)} 条",
                        style = tabularStyle(MaterialTheme.typography.labelLargeEmphasized),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    if (isFilterable) {
                        SortMenu(query.sort, isContext) {
                            model.updateUserDictionary(query.copy(sort = it, page = 0))
                        }
                    }
                    FilledTonalButton(
                        onClick = {
                            focus.clearFocus()
                            showManagement = true
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text("数据管理")
                    }
                }
            }
            if (page.entries.isEmpty()) {
                item("empty") {
                    val displayCategory = data.category
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 32.dp).alpha(contentAlpha),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when {
                            displayCategory == UserDictionaryCategory.Candidates -> {
                                Text("暂无屏蔽或置顶的候选", style = MaterialTheme.typography.titleMediumEmphasized)
                                Text(
                                    "输入时长按候选词即可屏蔽或置顶。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            query.search.isNotBlank() -> {
                                Text("没有匹配「${query.search.trim()}」的记录", style = MaterialTheme.typography.titleMediumEmphasized)
                                FilledTonalButton(
                                    onClick = { model.updateUserDictionary(query.copy(search = "", page = 0)) },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text("清除搜索")
                                }
                            }
                            displayCategory.layer != null -> Text(displayCategory.layer.emptyText, style = MaterialTheme.typography.titleMediumEmphasized)
                            else -> Text("暂无上下文联想记录", style = MaterialTheme.typography.titleMediumEmphasized)
                        }
                    }
                }
            } else {
                itemsIndexed(page.entries) { index, item ->
                    SegmentedCardItem(
                        index = index,
                        count = page.entries.size,
                        modifier = Modifier
                            .padding(top = if (index > 0) ListItemDefaults.SegmentedGap else 0.dp)
                            .alpha(contentAlpha),
                    ) {
                        when (item) {
                            is UserDictionaryItem.Entry -> {
                                val layer = data.category.layer ?: UserDictionaryLayer.Permanent
                                DictionaryRow(
                                    text = item.text,
                                    code = item.code,
                                    detail = "${layer.frequencyHeader} ${item.frequency?.let(::formatRows) ?: "—"}",
                                    action = "删除词条",
                                    badge = if (item.probation) {
                                        {
                                            StatusPill(
                                                "试用",
                                                MaterialTheme.colorScheme.secondaryContainer,
                                                MaterialTheme.colorScheme.onSecondaryContainer,
                                            )
                                        }
                                    } else {
                                        null
                                    },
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
                                detail = "",
                                action = "取消${item.kind.label}",
                                badge = {
                                    val blocked = item.kind == CandidateOverrideKind.Blocked
                                    StatusPill(
                                        item.kind.label,
                                        if (blocked) MaterialTheme.colorScheme.errorContainer
                                        else MaterialTheme.colorScheme.primaryContainer,
                                        if (blocked) MaterialTheme.colorScheme.onErrorContainer
                                        else MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                },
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
            }
            if (page.pageCount > 1) {
                item("pagination") {
                    DictionaryPagination(page) { next ->
                        model.updateUserDictionary(query.copy(page = next))
                    }
                }
            }
        }
            androidx.compose.animation.AnimatedVisibility(
                visible = showLoadingIndicator,
                modifier = Modifier.align(Alignment.TopCenter),
                enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            ) {
                LinearWavyProgressIndicator(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
        }
    }

    if (showManagement) {
        fun runAction(action: () -> Unit) {
            showManagement = false
            action()
        }
        val regularActions = listOf(
            Triple("备份用户数据", "包含词条、调频、上下文、屏蔽与置顶记录", host.exportUserData),
            Triple("合并备份", "导入备份并更新现有记录", host.importUserData),
        )
        val destructiveActions = buildList {
            if (category == UserDictionaryCategory.Candidates && data.overrideCount > 0) {
                add(
                    Triple("清空候选设置", "取消全部屏蔽与置顶") {
                        host.confirm(
                            Confirmation(
                                "清空候选屏蔽与置顶",
                                "确定清空全部候选屏蔽与置顶记录吗？此操作无法撤销。",
                                "清空",
                                model::clearUserOverrides,
                            ),
                        )
                    },
                )
            }
            if (data.totalEntries > 0) {
                add(Triple("清空用户数据", "选择要清空的数据范围", host.openClearUserScope))
            }
        }
        ModalBottomSheet(onDismissRequest = { showManagement = false }) {
            LazyColumn(contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp)) {
                item {
                    Text(
                        "数据管理",
                        Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                    regularActions.forEachIndexed { index, (title, description, action) ->
                        SegmentedCardItem(
                            index = index,
                            count = regularActions.size,
                            modifier = Modifier.padding(top = if (index > 0) ListItemDefaults.SegmentedGap else 0.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            onClick = { runAction(action) },
                        ) {
                            ManagementActionContent(title, description, destructive = false)
                        }
                    }
                    if (destructiveActions.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        destructiveActions.forEachIndexed { index, (title, description, action) ->
                            SegmentedCardItem(
                                index = index,
                                count = destructiveActions.size,
                                modifier = Modifier.padding(top = if (index > 0) ListItemDefaults.SegmentedGap else 0.dp),
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                onClick = { runAction(action) },
                            ) {
                                ManagementActionContent(title, description, destructive = true)
                            }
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
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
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
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SortMenu(sort: UserDictionarySort, isContext: Boolean, onSelect: (UserDictionarySort) -> Unit) {
    fun UserDictionarySort.displayLabel() =
        if (isContext && this == UserDictionarySort.Alphabetical) "按前词排序" else label

    var expanded by remember { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { expanded = true }, shapes = ButtonDefaults.shapes()) {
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
    badge: (@Composable () -> Unit)? = null,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge)
                badge?.invoke()
            }
            if (code != null || detail.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (code != null) Text(
                        code,
                        Modifier.weight(1f),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (detail.isNotEmpty()) Text(
                        detail,
                        style = tabularStyle(MaterialTheme.typography.bodySmall),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        FileActions("$text 的操作", action, onAction, rememberKey = Triple(text, code, action))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DictionaryPagination(page: Page<*>, onChange: (Int) -> Unit) {
    val leadingShapes = ButtonGroupDefaults.connectedLeadingButtonShapes()
    val middleShape = ButtonGroupDefaults.connectedMiddleButtonShapes().shape
    val trailingShapes = ButtonGroupDefaults.connectedTrailingButtonShapes()
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(
            onClick = { onChange(page.pageIndex - 1) },
            enabled = page.pageIndex > 0,
            shapes = ButtonDefaults.shapes(shape = leadingShapes.shape, pressedShape = leadingShapes.pressedShape),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "上一页")
        }
        Surface(
            shape = middleShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            Text(
                "${page.pageIndex + 1} / ${page.pageCount}",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                style = tabularStyle(MaterialTheme.typography.labelLargeEmphasized),
            )
        }
        FilledTonalButton(
            onClick = { onChange(page.pageIndex + 1) },
            enabled = page.pageIndex + 1 < page.pageCount,
            shapes = ButtonDefaults.shapes(shape = trailingShapes.shape, pressedShape = trailingShapes.pressedShape),
        ) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "下一页")
        }
    }
}

@Composable
private fun FullWidthOrScrollableRow(
    spacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val horizontalPadding = 16.dp
    BoxWithConstraints(modifier = modifier) {
        val density = LocalDensity.current
        val viewportWidthPx = with(density) { (maxWidth - horizontalPadding * 2).roundToPx().coerceAtLeast(0) }
        val spacingPx = with(density) { spacing.roundToPx() }
        Layout(
            content = content,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = horizontalPadding, vertical = 6.dp),
        ) { measurables, constraints ->
            if (measurables.isEmpty()) return@Layout layout(0, 0) {}
            val count = measurables.size
            val totalSpacing = spacingPx * (count - 1)
            val intrinsicWidths = measurables.map { it.maxIntrinsicWidth(constraints.maxHeight) }
            val totalIntrinsic = intrinsicWidths.sum() + totalSpacing
            val placeables = if (totalIntrinsic < viewportWidthPx) {
                val extra = viewportWidthPx - totalIntrinsic
                val perItem = extra / count
                val remainder = extra % count
                measurables.mapIndexed { index, measurable ->
                    val width = intrinsicWidths[index] + perItem + if (index < remainder) 1 else 0
                    measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                }
            } else {
                val naturalConstraints = constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
                measurables.map { it.measure(naturalConstraints) }
            }
            val totalWidth = placeables.sumOf { it.width } + totalSpacing
            val maxHeight = placeables.maxOf { it.height }
            layout(totalWidth, maxHeight) {
                var x = 0
                placeables.forEach { placeable ->
                    placeable.placeRelative(x, (maxHeight - placeable.height) / 2)
                    x += placeable.width + spacingPx
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ManagementActionContent(title: String, description: String, destructive: Boolean) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        Text(
            description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
