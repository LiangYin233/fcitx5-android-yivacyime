package org.fcitx.fcitx5.android.plugin.yivacy

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

class MainActivity : ComponentActivity() {
    private val model: LibraryViewModel by viewModels {
        viewModelFactory { initializer { LibraryViewModel(application) } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { YivacyTheme { LibraryRoute() } }
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    @Composable
    private fun LibraryRoute() {
        var confirmation by remember { mutableStateOf<Confirmation?>(null) }
        var clearUserScopeDialog by rememberSaveable { mutableStateOf(false) }
        var showGuide by rememberSaveable { mutableStateOf(false) }
        val snackbarHostState = remember { SnackbarHostState() }

        val pickDictionaries = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
            if (it.isNotEmpty()) model.importDictionaries(it)
        }
        val pickOctagram = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) model.importOctagram(it)
        }
        val pickUserDictionary = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) model.importUserDictionary(it)
        }
        val pickUserData = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) model.importUserData(it)
        }
        val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == Activity.RESULT_OK) it.data?.let(model::authorize)
        }
        val exportDictionary = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { it?.let { uri -> model.export(uri, DICTIONARY_NAME) } }
        val exportOctagram = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { it?.let { uri -> model.export(uri, OCTAGRAM_NAME) } }
        val exportUserDictionary = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/x-yaml"),
        ) { it?.let(model::exportUserDictionary) }
        val exportUserData = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { it?.let(model::exportUserData) }

        fun launchTreePicker() = handleFailure("无法打开目录选择器") {
            val intent = FcitxSyncHelper.buildTreePickerIntent(this)
            try {
                pickTree.launch(intent)
            } catch (error: Exception) {
                if (intent.getPackage() == null) throw error
                if (error !is ActivityNotFoundException && error !is SecurityException) throw error
                pickTree.launch(Intent(intent).setPackage(null))
            }
        }

        fun showAuthorizationGuide() {
            val authority = FcitxSyncHelper.discoverFcitxDocumentsAuthority(this)
            confirmation = if (authority != null) {
                Confirmation(
                    "如何授权 Fcitx5 数据目录",
                    "请在系统目录选择器中点击左上角菜单「☰」，选择「小企鹅输入法 5 / Fcitx 5 for Android」，再点击底部「使用此文件夹」。若已自动定位，可直接授权。Android 系统限制直接授权内部存储下的 Android/data 目录。",
                    "打开目录选择器",
                    ::launchTreePicker,
                )
            } else {
                Confirmation(
                    "未检测到 Fcitx5 文档提供器",
                    "当前未检测到「小企鹅输入法 5 / Fcitx 5 for Android」（${BuildConfig.MAIN_APPLICATION_ID}）的目录入口。请安装或更新匹配版本后重试。\n\n也可以先导出 dictionary.bin，再手动复制到：\n${fcitxDestination(DICTIONARY_NAME)}",
                    "仍要尝试选择",
                    ::launchTreePicker,
                )
            }
        }

        val library = model.library
        fun refresh() = model.refresh(showToastOnDone = true)

        LibraryScreen(
            snackbarHostState = snackbarHostState,
            onRefresh = ::refresh,
            dictionaries = {
                DictionaryManagementScreen(
                    onAuthorize = ::showAuthorizationGuide,
                    onOpenFcitx = ::openFcitx,
                    onShowGuide = { showGuide = true },
                    library = library,
                    onImport = {
                        handleFailure("无法打开词库选择器") { pickDictionaries.launch(arrayOf("*/*")) }
                    },
                    onRebuild = {
                        confirmation = Confirmation(
                            "重新生成词库", "将合并当前全部 .dict.yaml 文件并重新编译为 dictionary.bin。",
                            "重新生成", model::rebuild,
                        )
                    },
                    onExport = {
                        handleFailure("无法打开文件保存选择器") { exportDictionary.launch(DICTIONARY_NAME) }
                    },
                    onClear = {
                        confirmation = Confirmation(
                            "清空词库", "确定删除全部已导入的词库并移除 Fcitx5 中的 dictionary.bin 吗？",
                            "清空", model::clearDictionaries,
                        )
                    },
                    onRemove = { entry ->
                        confirmation = Confirmation(
                            "移除词库", "确定移除「${entry.name}」吗？剩余词库将自动重新编译并同步到 Fcitx5。",
                            "移除", { model.removeDictionary(entry.fileName) },
                        )
                    },
                    onImportModel = {
                        handleFailure("无法打开模型选择器") { pickOctagram.launch(arrayOf("*/*")) }
                    },
                    onExportModel = {
                        handleFailure("无法打开文件保存选择器") { exportOctagram.launch(OCTAGRAM_NAME) }
                    },
                    onRemoveModel = {
                        confirmation = Confirmation(
                            "移除 Octagram 模型", "确定删除已导入的 .gram 搭配模型吗？",
                            "移除", model::removeOctagram,
                        )
                    },
                )
            },
            userDictionary = {
                val search = model.userDictSearch
                UserDictionaryScreen(
                    library = library,
                    onAuthorize = ::showAuthorizationGuide,
                    onImportUserDictionary = {
                        handleFailure("无法打开用户词典选择器") { pickUserDictionary.launch(arrayOf("*/*")) }
                    },
                    onExportUserDictionary = {
                        handleFailure("无法打开文件保存选择器") { exportUserDictionary.launch("yivacy-user.dict.yaml") }
                    },
                    onExportUserData = {
                        handleFailure("无法打开文件保存选择器") { exportUserData.launch("yivacy-user-data.json") }
                    },
                    onImportUserData = {
                        handleFailure("无法打开备份文件选择器") { pickUserData.launch(arrayOf("*/*")) }
                    },
                    onClearUserDictionary = { clearUserScopeDialog = true },
                    userDictSort = model.userDictSort,
                    userDictSearch = search,
                    onChangeUserDictSort = model::setUserDictionarySort,
                    onChangeUserDictSearch = model::setUserDictionarySearch,
                    onDeleteUserEntry = { layer, entry ->
                        confirmation = Confirmation(
                            "删除用户词条",
                            "确定从${layer.title}中删除「${entry.text}」（${entry.code}）吗？",
                            "删除",
                        ) { model.deleteUserEntry(layer, entry.code, entry.text) }
                    },
                    onDeleteUserOverride = { entry ->
                        confirmation = Confirmation(
                            "取消${entry.kind.label}",
                            "确定取消「${entry.text}」（${entry.code}）的${entry.kind.label}吗？",
                            "确认取消",
                        ) { model.deleteUserOverride(entry) }
                    },
                    onClearUserOverrides = {
                        confirmation = Confirmation(
                            "清空候选屏蔽与置顶",
                            "确定清空全部候选屏蔽与置顶记录吗？此操作无法撤销。",
                            "清空",
                            model::clearUserOverrides,
                        )
                    },
                    onChangeUserPage = model::setUserDictionaryPage,
                    onChangeOverridePage = model::setUserOverridePage,
                )
            },
            more = { goToUserDictionary ->
                MoreScreen(
                    library = library,
                    onAuthorize = ::showAuthorizationGuide,
                    onOpenFcitx = ::openFcitx,
                    onOpenUrl = ::openUrl,
                    onGoToUserDict = goToUserDictionary,
                )
            },
        )
        if (showGuide) {
            ResourceGuideSheet(onOpenUrl = ::openUrl, onDismiss = { showGuide = false })
        }
        LibraryDialogs(
            snackbarHostState = snackbarHostState,
            progress = model.progress,
            confirmation = confirmation,
            onDismissConfirmation = { confirmation = null },
            clearUserScopeDialog = clearUserScopeDialog,
            onDismissClearUserScope = { clearUserScopeDialog = false },
            onConfirmClearUserScope = { scope -> model.clearUserDictionary(scope) },
            notice = model.notice,
            onDismissNotice = model::dismissNotice,
            onAuthorize = ::showAuthorizationGuide,
            onRetryTree = ::launchTreePicker,
        )
    }

    private fun openFcitx() = handleFailure("无法打开 Fcitx5") {
        val launch = packageManager.getLaunchIntentForPackage(BuildConfig.MAIN_APPLICATION_ID)
        if (launch == null) {
            model.showError(
                "未找到 Fcitx5 主程序",
                "请先安装匹配版本的 Fcitx5 for Android（包名：${BuildConfig.MAIN_APPLICATION_ID}）。",
            )
        } else {
            startActivity(launch)
        }
    }

    private fun openUrl(url: String) = handleFailure("无法打开链接") {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    private inline fun handleFailure(title: String, action: () -> Unit) {
        try {
            action()
        } catch (error: Throwable) {
            model.showFailure(title, error)
        }
    }
}

internal fun fcitxDestination(fileName: String): String =
    "Android/data/${BuildConfig.MAIN_APPLICATION_ID}/files/data/yivacy/$fileName"
