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

internal class HostActions(
    val pickDictionaries: () -> Unit,
    val pickOctagram: () -> Unit,
    val exportDictionary: () -> Unit,
    val exportOctagram: () -> Unit,
    val exportUserData: () -> Unit,
    val importUserData: () -> Unit,
    val authorize: () -> Unit,
    val launchTreePicker: () -> Unit,
    val openFcitx: () -> Unit,
    val openUrl: (String) -> Unit,
    val confirm: (Confirmation) -> Unit,
    val openClearUserScope: () -> Unit,
    val openResourceGuide: () -> Unit,
)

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
        val pickUserData = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it != null) confirmation = Confirmation(
                "合并用户数据备份？",
                "将备份中的词条、调频、上下文和候选设置合并到当前用户词典。已有记录可能更新，合并后无法一键撤销。",
                "确认合并",
            ) { model.importUserData(it) }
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

        val host = remember {
            HostActions(
                pickDictionaries = { handleFailure("无法打开词库选择器") { pickDictionaries.launch(arrayOf("*/*")) } },
                pickOctagram = { handleFailure("无法打开模型选择器") { pickOctagram.launch(arrayOf("*/*")) } },
                exportDictionary = { handleFailure("无法打开文件保存选择器") { exportDictionary.launch(DICTIONARY_NAME) } },
                exportOctagram = { handleFailure("无法打开文件保存选择器") { exportOctagram.launch(OCTAGRAM_NAME) } },
                exportUserData = { handleFailure("无法打开文件保存选择器") { exportUserData.launch("yivacy-user-data.json") } },
                importUserData = { handleFailure("无法打开备份文件选择器") { pickUserData.launch(arrayOf("*/*")) } },
                authorize = ::showAuthorizationGuide,
                launchTreePicker = ::launchTreePicker,
                openFcitx = ::openFcitx,
                openUrl = ::openUrl,
                confirm = { confirmation = it },
                openClearUserScope = { clearUserScopeDialog = true },
                openResourceGuide = { showGuide = true },
            )
        }

        LibraryScreen(model = model, host = host, snackbarHostState = snackbarHostState)
        LibraryDialogs(
            model = model,
            host = host,
            snackbarHostState = snackbarHostState,
            confirmation = confirmation,
            onDismissConfirmation = { confirmation = null },
            clearUserScopeDialog = clearUserScopeDialog,
            onDismissClearUserScope = { clearUserScopeDialog = false },
            showGuide = showGuide,
            onDismissGuide = { showGuide = false },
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
