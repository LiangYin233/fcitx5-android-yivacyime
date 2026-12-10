package org.fcitx.fcitx5.android.plugin.yivacy

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val GUIDE_SOURCES = listOf(
    GuideSource(
        name = "雾凇拼音（rime-ice）",
        hint = "默认全拼 · 解压选 cn_dicts/*.dict.yaml",
        url = "https://github.com/iDvel/rime-ice",
    ),
    GuideSource(
        name = "万象拼音（rime-wanxiang）",
        hint = "选纯全拼版 · 解压选 dicts/*.dict.yaml",
        url = "https://github.com/amzxyz/rime-wanxiang",
    ),
    GuideSource(
        name = "万象语法模型（rime-wanxiang-data）",
        hint = "下载适配的 .gram 搭配模型",
        url = "https://github.com/amzxyz/rime-wanxiang-data",
    ),
)

private data class GuideSource(val name: String, val hint: String, val url: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(
    library: LibraryState?,
    onRefresh: () -> Unit,
    onAuthorize: () -> Unit,
    onOpenFcitx: () -> Unit,
    onImportDictionary: () -> Unit,
    onRebuild: () -> Unit,
    onExportDictionary: () -> Unit,
    onClearDictionaries: () -> Unit,
    onRemoveDictionary: (DictionaryEntry) -> Unit,
    onImportOctagram: () -> Unit,
    onExportOctagram: () -> Unit,
    onRemoveOctagram: () -> Unit,
    onImportUserDictionary: () -> Unit,
    onExportUserDictionary: () -> Unit,
    onExportUserData: () -> Unit,
    onImportUserData: () -> Unit,
    onClearUserDictionary: () -> Unit,
    onDeleteUserEntry: (UserDictionaryLayer, UserDictionaryEntry) -> Unit,
    onDeleteUserOverride: (CandidateOverrideEntry) -> Unit,
    onClearUserOverrides: () -> Unit,
    onChangeUserPage: (UserDictionaryLayer, Int) -> Unit,
    onChangeOverridePage: (Int) -> Unit,
    userDictSort: UserDictionarySort,
    userDictSearch: String,
    onChangeUserDictSort: (UserDictionarySort) -> Unit,
    onChangeUserDictSearch: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val tabs = listOf("词库与模型", "用户词典", "状态与引导")
    val pagerState = rememberPagerState(pageCount = { tabs.size })
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text("字在输入法", style = MaterialTheme.typography.titleLarge)
                            SupportingText("词库、用户词典与模型管理")
                        }
                    },
                    actions = {
                        TextButton(onClick = onRefresh) {
                            Text("刷新")
                        }
                    },
                )
                PrimaryTabRow(selectedTabIndex = pagerState.currentPage) {
                    tabs.forEachIndexed { index, label ->
                        Tab(
                            selected = pagerState.currentPage == index,
                            onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                            text = { Text(label) },
                        )
                    }
                }
            }
        },
    ) { insets ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
        ) { page ->
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(
                    modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (page) {
                        0 -> {
                            SyncCard(library, onAuthorize, onOpenFcitx)
                            DictionaryCard(
                                library, onImportDictionary, onRebuild, onExportDictionary,
                                onClearDictionaries, onRemoveDictionary,
                            )
                            OctagramCard(library?.octagram, onImportOctagram, onExportOctagram, onRemoveOctagram)
                        }
                        1 -> {
                            UserDictionaryTab(
                                library = library,
                                onAuthorize = onAuthorize,
                                onImportUserDictionary = onImportUserDictionary,
                                onExportUserDictionary = onExportUserDictionary,
                                onExportUserData = onExportUserData,
                                onImportUserData = onImportUserData,
                                onClearUserDictionary = onClearUserDictionary,
                                onDeleteUserEntry = onDeleteUserEntry,
                                onDeleteUserOverride = onDeleteUserOverride,
                                onClearUserOverrides = onClearUserOverrides,
                                onChangeUserPage = onChangeUserPage,
                                onChangeOverridePage = onChangeOverridePage,
                                userDictSort = userDictSort,
                                userDictSearch = userDictSearch,
                                onChangeUserDictSort = onChangeUserDictSort,
                                onChangeUserDictSearch = onChangeUserDictSearch,
                            )
                        }
                        else -> {
                            StatusAndGuideTab(
                                library = library,
                                onAuthorize = onAuthorize,
                                onOpenFcitx = onOpenFcitx,
                                onRefresh = onRefresh,
                                onOpenUrl = onOpenUrl,
                                onGoToUserDict = { scope.launch { pagerState.animateScrollToPage(1) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncCard(library: LibraryState?, onAuthorize: () -> Unit, onOpenFcitx: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("当前状态与 Fcitx5 同步", style = MaterialTheme.typography.titleMedium)
            Text(dictionarySummary(library), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            Text(
                when (library?.authorized) {
                    true -> "已授权数据目录，导入或修改后会自动同步。"
                    false -> "尚未授权。请在目录选择器左上角菜单中选择「Fcitx 5 for Android」。"
                    null -> "正在读取授权状态…"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (library?.authorized != true) {
                    Button(onClick = onAuthorize) { Text("授权 Fcitx5 数据目录") }
                }
                OutlinedButton(onClick = onOpenFcitx) { Text("打开 Fcitx5") }
            }
        }
    }
}

private fun dictionarySummary(library: LibraryState?): String = when {
    library == null -> "正在读取词库状态…"
    library.dictionaries.isNotEmpty() && library.totalRows != null ->
        "已导入 ${library.dictionaries.size} 个词库文件 · 共 ${formatRows(library.totalRows)} 条词条"
    library.directBin != null ->
        "已导入预编译词库：${library.directBin.name} · 共 ${formatRows(library.directBin.rows)} 条词条"
    library.dictionaries.isNotEmpty() -> "已选择 ${library.dictionaries.size} 个词库文件（待重新生成）"
    else -> "尚未导入词库（当前词典为空）"
}

@Composable
private fun DictionaryCard(
    library: LibraryState?,
    onImport: () -> Unit,
    onRebuild: () -> Unit,
    onExport: () -> Unit,
    onClear: () -> Unit,
    onRemove: (DictionaryEntry) -> Unit,
) {
    val dictionaries = library?.dictionaries.orEmpty()
    val compiled = library?.hasCompiledBin == true
    SectionCard("词库文件") {
        Button(onClick = onImport) { Text("导入词库") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRebuild, enabled = dictionaries.isNotEmpty()) { Text("重新生成") }
            OutlinedButton(onClick = onExport, enabled = compiled) { Text("导出词库") }
            DangerButton("清空词库", onClear, enabled = dictionaries.isNotEmpty() || compiled)
        }
        HorizontalDivider()
        when {
            dictionaries.isNotEmpty() -> dictionaries.forEach { entry ->
                DictionaryRow(entry) { onRemove(entry) }
            }
            library?.directBin != null -> DictionaryRow(library.directBin)
            library != null -> SupportingText("暂无已导入词库。")
        }
        if (dictionaries.any { it.rows == 0L }) ZeroRowsWarning()
        SupportingText("简繁转换、模糊音、候选标签等输入设置可在 Fcitx5「字在输入法」设置或键盘工具栏「⋯」中调节。")
    }
}

@Composable
private fun DictionaryRow(entry: DictionaryEntry, onRemove: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleSmall)
            val rows = if (entry.rows < 0) "尚未生成" else "${formatRows(entry.rows)} 条"
            SupportingText("${entry.fileName} · $rows · ${formatFileSize(entry.bytes)}")
        }
        if (onRemove != null) DangerButton("移除", onRemove)
    }
}

@Composable
private fun ZeroRowsWarning() {
    val dark = isSystemInDarkTheme()
    val background = if (dark) Color(0xFF493400) else Color(0xFFFFE9AB)
    val foreground = if (dark) Color(0xFFFFE5A1) else Color(0xFF553900)

    Card(colors = CardDefaults.cardColors(containerColor = background, contentColor = foreground)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("部分词库尚未解析出词条（0 条）", style = MaterialTheme.typography.titleSmall)
            Text(
                "如果文件是包含 import_tables 的索引，或使用了带分号辅助码的格式，请改为导入 cn_dicts/ 或 dicts/ 等目录下的纯全拼 .dict.yaml 分表。",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun OctagramCard(model: OctagramModel?, onImport: () -> Unit, onExport: () -> Unit, onRemove: () -> Unit) {
    SectionCard("Octagram 搭配模型") {
        SupportingText("导入 Rime::Grammar/1.0 格式的 .gram 模型后，可在 Fcitx5「字在输入法」设置中开关 Octagram 模型与搭配上下文。")
        Text(
            if (model == null) "当前模型：未导入" else "当前模型：${model.name}（${formatFileSize(model.bytes)}）",
            style = MaterialTheme.typography.titleSmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onImport) { Text("导入 .gram 模型") }
            OutlinedButton(onClick = onExport, enabled = model != null) { Text("导出") }
            DangerButton("移除模型", onRemove, enabled = model != null)
        }
    }
}

@Composable
private fun UserDictionaryTab(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onImportUserDictionary: () -> Unit,
    onExportUserDictionary: () -> Unit,
    onExportUserData: () -> Unit,
    onImportUserData: () -> Unit,
    onClearUserDictionary: () -> Unit,
    onDeleteUserEntry: (UserDictionaryLayer, UserDictionaryEntry) -> Unit,
    onDeleteUserOverride: (CandidateOverrideEntry) -> Unit,
    onClearUserOverrides: () -> Unit,
    onChangeUserPage: (UserDictionaryLayer, Int) -> Unit,
    onChangeOverridePage: (Int) -> Unit,
    userDictSort: UserDictionarySort,
    userDictSearch: String,
    onChangeUserDictSort: (UserDictionarySort) -> Unit,
    onChangeUserDictSearch: (String) -> Unit,
) {
    val userState = library?.userDictionary
    if (library?.authorized == false) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("尚未授权 Fcitx5 数据目录", style = MaterialTheme.typography.titleSmall)
                Text(
                    "当前无法直接读取 Fcitx5 中打字积累的用户词典与调频数据。授权后可在此同步查看与管理。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = onAuthorize) { Text("授权 Fcitx5 数据目录") }
            }
        }
    }

    SectionCard("用户词典") {
        SupportingText(
            "支持导入 Rime .dict.yaml 词典为永久词条（已在主词库中的词条将计入智能调频），或导出词典与全量学习数据备份。",
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onImportUserDictionary, enabled = library != null) { Text("导入词典") }
            OutlinedButton(onClick = onExportUserDictionary, enabled = library != null) { Text("导出词典") }
            OutlinedButton(onClick = onExportUserData, enabled = library != null) { Text("备份用户数据") }
            OutlinedButton(onClick = onImportUserData, enabled = library != null) { Text("恢复备份") }
            DangerButton(
                "清空所有",
                onClearUserDictionary,
                enabled = userState != null && (
                    userState.permanentCount > 0 ||
                        userState.frequencyCount > 0 ||
                        userState.overrides.totalCount > 0
                    ),
            )
        }
    }

    SectionCard("查找与排序") {
        SupportingText("搜索会同时筛选下方两层词条，匹配拼音或文字；排序决定每层的展示顺序。")
        var query by rememberSaveable { mutableStateOf(userDictSearch) }
        LaunchedEffect(query) {
            if (query != userDictSearch) {
                delay(250)
                onChangeUserDictSearch(query)
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("搜索拼音或词条") },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    TextButton(onClick = { query = "" }) { Text("清除") }
                }
            },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UserDictionarySort.entries.forEach { option ->
                FilterChip(
                    selected = option == userDictSort,
                    onClick = { onChangeUserDictSort(option) },
                    label = { Text(option.label) },
                )
            }
        }
    }

    if (userState != null) {
        val trimmedSearch = userDictSearch.trim()
        val searchEmptyText =
            if (trimmedSearch.isEmpty()) null else "没有匹配「$trimmedSearch」的词条"
        UserDictionaryLayerCard(
            page = userState.permanentPage,
            emptyText = searchEmptyText ?: userState.permanentPage.layer.emptyText,
            onDeleteEntry = { entry -> onDeleteUserEntry(UserDictionaryLayer.Permanent, entry) },
            onChangePage = { page -> onChangeUserPage(UserDictionaryLayer.Permanent, page) },
        )
        UserDictionaryLayerCard(
            page = userState.frequencyPage,
            emptyText = searchEmptyText ?: userState.frequencyPage.layer.emptyText,
            onDeleteEntry = { entry -> onDeleteUserEntry(UserDictionaryLayer.Frequency, entry) },
            onChangePage = { page -> onChangeUserPage(UserDictionaryLayer.Frequency, page) },
        )
        CandidateOverrideCard(
            page = userState.overrides,
            onDeleteEntry = onDeleteUserOverride,
            onClearAll = onClearUserOverrides,
            onChangePage = onChangeOverridePage,
        )
    } else {
        SectionCard("用户词条") {
            SupportingText("正在读取用户词典…")
        }
    }
}

@Composable
private fun UserDictionaryLayerCard(
    page: UserDictionaryPageData,
    emptyText: String,
    onDeleteEntry: (UserDictionaryEntry) -> Unit,
    onChangePage: (Int) -> Unit,
) {
    val pageCount = if (page.totalCount <= 0) 0 else ((page.totalCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
    SectionCard(page.layer.title) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    "${formatRows(page.totalCount)} 条",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        HorizontalDivider()
        if (page.entries.isEmpty()) {
            SupportingText(emptyText)
        } else {
            page.entries.forEachIndexed { idx, entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(entry.text, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                entry.code,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "${page.layer.frequencyHeader}：${entry.frequency?.let(::formatRows) ?: "—"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    DangerButton("删除", { onDeleteEntry(entry) })
                }
                if (idx < page.entries.lastIndex) {
                    HorizontalDivider()
                }
            }
        }
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SupportingText("第 ${if (pageCount > 0) page.pageIndex + 1 else 0} / $pageCount 页")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onChangePage(page.pageIndex - 1) },
                    enabled = page.pageIndex > 0,
                ) { Text("上一页") }
                OutlinedButton(
                    onClick = { onChangePage(page.pageIndex + 1) },
                    enabled = page.pageIndex + 1 < pageCount,
                ) { Text("下一页") }
            }
        }
    }
}

@Composable
private fun CandidateOverrideCard(
    page: CandidateOverridePageData,
    onDeleteEntry: (CandidateOverrideEntry) -> Unit,
    onClearAll: () -> Unit,
    onChangePage: (Int) -> Unit,
) {
    val pageCount = if (page.totalCount <= 0) 0 else ((page.totalCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
    SectionCard("候选屏蔽与置顶") {
        SupportingText("在输入法候选词上长按可选择屏蔽、置顶或提高/降低词频；屏蔽的候选不再出现，置顶的候选排在最前。")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    "${formatRows(page.totalCount)} 条",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            DangerButton("清空全部", onClearAll, enabled = page.totalCount > 0)
        }
        HorizontalDivider()
        if (page.entries.isEmpty()) {
            SupportingText("暂无屏蔽或置顶的候选")
        } else {
            page.entries.forEachIndexed { idx, entry ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(entry.text, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                entry.code,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                entry.kind.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    DangerButton("取消", { onDeleteEntry(entry) })
                }
                if (idx < page.entries.lastIndex) {
                    HorizontalDivider()
                }
            }
        }
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SupportingText("第 ${if (pageCount > 0) page.pageIndex + 1 else 0} / $pageCount 页")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onChangePage(page.pageIndex - 1) },
                    enabled = page.pageIndex > 0,
                ) { Text("上一页") }
                OutlinedButton(
                    onClick = { onChangePage(page.pageIndex + 1) },
                    enabled = page.pageIndex + 1 < pageCount,
                ) { Text("下一页") }
            }
        }
    }
}

@Composable
private fun StatusAndGuideTab(
    library: LibraryState?,
    onAuthorize: () -> Unit,
    onOpenFcitx: () -> Unit,
    onRefresh: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onGoToUserDict: () -> Unit,
) {
    SectionCard("引擎与词库状态") {
        StatusLine("插件版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        StatusLine("引擎版本", library?.engineVersion ?: "—")
        StatusLine("主词库", dictionarySummary(library))
        StatusLine(
            "用户词典",
            library?.userDictionary?.let {
                "永久记忆 ${formatRows(it.permanentCount)} 条 · 智能调频 ${formatRows(it.frequencyCount)} 条"
            } ?: "—",
        )
        StatusLine(
            "候选屏蔽与置顶",
            library?.userDictionary?.let { "${formatRows(it.overrides.totalCount)} 条" } ?: "—",
        )
        StatusLine(
            "Fcitx5 同步",
            when (library?.authorized) {
                true -> "已授权"
                false -> "未授权"
                null -> "读取中"
            },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRefresh) { Text("刷新状态") }
            if (library?.authorized != true) {
                OutlinedButton(onClick = onAuthorize) { Text("目录授权") }
            }
            OutlinedButton(onClick = onOpenFcitx) { Text("打开 Fcitx5") }
        }
    }

    SectionCard("隐私边界 · 完全离线") {
        SupportingText("所有输入解码与词频学习均在本机完成，绝不上传任何键入内容。")
        Text("• 零联网通信：不包含联网或遥测模块，仅通过本地进程与标准 Android 文件接口运行。", style = MaterialTheme.typography.bodyMedium)
        Text("• 学习与数据完全可控：仅记录本地词频与自造词，可随时在 Fcitx5 设置关闭学习，或导出、清空用户词典。", style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onGoToUserDict) { Text("查看 / 管理用户词典 →") }
    }

    SectionCard("词库与模型获取引导") {
        SupportingText("仅支持纯全拼 .dict.yaml 词库与 Rime::Grammar/1.0 格式的 .gram 语法模型，请勿选择只含 import_tables 的索引总表或带分号辅助码的词库。")
        GUIDE_SOURCES.forEach { source ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(source.name, style = MaterialTheme.typography.titleSmall)
                    SupportingText(source.hint)
                }
                TextButton(onClick = { onOpenUrl(source.url) }) { Text("前往下载") }
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 16.dp),
        )
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun SupportingText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DangerButton(label: String, onClick: () -> Unit, enabled: Boolean = true) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { Text(label) }
}
