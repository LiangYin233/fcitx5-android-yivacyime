package org.fcitx.fcitx5.android.plugin.yivacy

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private enum class MorePanel { Instructions, Privacy }

private sealed interface SettingsRow {
    data class Status(val label: String, val value: String, val tabular: Boolean = false) : SettingsRow
    data class Action(
        val label: String,
        val vector: ImageVector? = null,
        val painter: Painter? = null,
        val onClick: () -> Unit,
    ) : SettingsRow
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun MoreScreen(
    model: LibraryViewModel,
    host: HostActions,
    onGoToUserDict: () -> Unit,
) {
    val library = model.library
    val authorized = library?.authorized == true
    val syncPainter = painterResource(R.drawable.ic_sync)
    var panel by rememberSaveable { mutableStateOf<MorePanel?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            SettingsGroup(
                title = "连接与同步",
                rows = buildList {
                    add(
                        SettingsRow.Status(
                            "Fcitx5 数据目录",
                            when (library?.authorized) {
                                true -> "已授权"
                                false -> "未授权"
                                null -> "读取中"
                            },
                        ),
                    )
                    add(SettingsRow.Status("词库与模型", library?.syncStatus?.label ?: "读取中"))
                    add(
                        SettingsRow.Action(
                            if (authorized) "重新授权数据目录" else "授权 Fcitx5 数据目录",
                            vector = Icons.Default.Lock,
                            onClick = host.authorize,
                        ),
                    )
                    if (authorized && library.syncStatus != ResourceSync.Empty && library.syncStatus != ResourceSync.Synced) {
                        add(
                            SettingsRow.Action(
                                "同步本地词库与模型",
                                painter = syncPainter,
                                onClick = model::retrySync,
                            ),
                        )
                    }
                    add(SettingsRow.Action("打开 Fcitx5", vector = Icons.Default.Settings, onClick = host.openFcitx))
                },
            )
        }
        item {
            SettingsGroup(
                title = "使用帮助",
                rows = listOf(
                    SettingsRow.Action("获取词库与搭配模型", vector = Icons.Default.AddCircle, onClick = host.openResourceGuide),
                    SettingsRow.Action("使用说明与输入法设置", vector = Icons.Default.Info) { panel = MorePanel.Instructions },
                ),
            )
        }
        item {
            SettingsGroup(
                title = "关于",
                rows = listOf(
                    SettingsRow.Action("隐私与离线运行", vector = Icons.Default.Lock) { panel = MorePanel.Privacy },
                    SettingsRow.Status("插件版本", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", tabular = true),
                    SettingsRow.Status("引擎版本", BuildConfig.ENGINE_VERSION, tabular = true),
                ),
            )
        }
    }

    val dismiss = { panel = null }
    when (panel) {
        MorePanel.Instructions -> GuideSheet("使用说明与输入法设置", dismiss) {
            GuideParagraph("授权与同步", "点击「授权 Fcitx5 数据目录」，在目录选择器左上角菜单中选择「Fcitx 5 for Android」。授权后，导入或修改词库和模型会自动同步，也可以查看和管理打字积累的用户词典与调频数据。")
            GuideParagraph("导入词库", "在词库管理页导入纯全拼 .dict.yaml 分表，可多选合并。单独导入 .bin 会替换主词库，并移除插件内已有的源文件。")
            GuideParagraph("输入偏好", "在 Fcitx5 的「字在输入法」设置中可调节简繁转换、模糊音和候选标签。开启「显示首选分词路径（拼音）」后，词与词之间用单引号分隔。")
            GuideParagraph("Octagram 搭配模型", "导入 .gram 模型后，可在 Fcitx5 的「字在输入法」设置中开关 Octagram 模型与搭配上下文。")
            FilledTonalButton(
                onClick = {
                    dismiss()
                    host.openFcitx()
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text("打开 Fcitx5") }
        }
        MorePanel.Privacy -> GuideSheet("隐私与离线运行", dismiss) {
            GuideParagraph("完全离线", "所有输入解码与词频学习均在本机完成，绝不上传任何键入内容。")
            GuideParagraph("零联网通信", "不包含联网或遥测模块，仅通过本地进程与标准 Android 文件接口运行。")
            GuideParagraph("学习与数据管理", "个性化学习会在本地记录词频、自造词和上下文搭配。可在 Fcitx5 设置中关闭学习，在「用户词典」中查看、备份或清空记录。")
            FilledTonalButton(
                onClick = {
                    dismiss()
                    onGoToUserDict()
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text("查看与管理用户词典") }
        }
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ResourceGuideSheet(onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    val dictLinks = listOf(
        Triple("雾凇拼音（rime-ice）", "默认全拼 · 解压选 cn_dicts/*.dict.yaml", "https://github.com/iDvel/rime-ice"),
        Triple("万象拼音（rime-wanxiang）", "选纯全拼版 · 解压选 dicts/*.dict.yaml", "https://github.com/amzxyz/rime-wanxiang"),
    )
    GuideSheet("获取词库与搭配模型", onDismiss) {
        GuideParagraph(
            "Rime 全拼词库",
            "下载并解压后，选择纯全拼 .dict.yaml 分表。只含 import_tables 的索引总表或带分号辅助码的词库可能解析出 0 条词条。",
        )
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            dictLinks.forEachIndexed { index, (name, hint, url) ->
                DownloadRow(name, hint, index = index, count = dictLinks.size) { onOpenUrl(url) }
            }
        }
        GuideParagraph("Octagram 搭配模型", "仅支持 Rime::Grammar/1.0 格式的 .gram 语法模型。")
        DownloadRow("万象语法模型（rime-wanxiang-data）", "下载适配的 .gram 搭配模型", index = 0, count = 1) {
            onOpenUrl("https://github.com/amzxyz/rime-wanxiang-data")
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsGroup(title: String, rows: List<SettingsRow>) {
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
        ExpressiveSectionHeader(title, accent = true)
        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            rows.forEachIndexed { index, row ->
                when (row) {
                    is SettingsRow.Status -> SegmentedCardItem(index = index, count = rows.size) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                row.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                row.value,
                                Modifier.weight(1f),
                                style = if (row.tabular) tabularStyle(MaterialTheme.typography.bodyMedium)
                                else MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                    is SettingsRow.Action -> SegmentedListItem(
                        onClick = row.onClick,
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = rows.size),
                        colors = ListItemDefaults.segmentedColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ),
                        leadingContent = {
                            if (row.vector != null) {
                                Icon(row.vector, null, tint = MaterialTheme.colorScheme.primary)
                            } else if (row.painter != null) {
                                Icon(row.painter, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                        trailingContent = {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        },
                    ) {
                        Text(row.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun GuideSheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun GuideParagraph(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmallEmphasized, color = MaterialTheme.colorScheme.primary)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DownloadRow(name: String, hint: String, index: Int, count: Int, onClick: () -> Unit) {
    SegmentedCardItem(
        index = index,
        count = count,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusPill(
                "前往下载",
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}
