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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryScreen(
    library: LibraryState?,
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
) {
    Scaffold(
        topBar = {
            TopAppBar(title = {
                Column {
                    Text("字在输入法", style = MaterialTheme.typography.titleLarge)
                    SupportingText("词库与模型管理")
                }
            })
        },
    ) { insets ->
        Box(
            modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                SyncCard(library, onAuthorize, onOpenFcitx)
                DictionaryCard(
                    library, onImportDictionary, onRebuild, onExportDictionary,
                    onClearDictionaries, onRemoveDictionary,
                )
                OctagramCard(library?.octagram, onImportOctagram, onExportOctagram, onRemoveOctagram)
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
                Button(onClick = onAuthorize) { Text("授权 Fcitx5 数据目录") }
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
        SupportingText(
            "可多选 .dict.yaml 文件自动合并编译，或单选预编译的 .bin 文件。合并时，同码同词取最大权重。",
        )
        Button(onClick = onImport) { Text("导入词库（支持多选）") }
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
        SupportingText("简繁转换、表情联想和符号联想可在 Fcitx5 键盘工具栏「⋯」中快捷调节。")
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
        SupportingText("导入 Rime::Grammar/1.0 格式的 .gram 模型后，可在 Fcitx5「字在输入法」设置中开启搭配上下文。")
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
