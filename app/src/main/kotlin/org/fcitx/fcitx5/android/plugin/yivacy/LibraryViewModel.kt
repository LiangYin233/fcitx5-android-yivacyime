package org.fcitx.fcitx5.android.plugin.yivacy

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class LibraryViewModel(application: Application) : ViewModel() {
    private val repository = LibraryRepository(application)

    var library by mutableStateOf<LibraryState?>(null)
        private set
    var progress by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set

    fun refresh() {
        if (progress != null) return
        viewModelScope.launch {
            try {
                library = withStorage(repository::readState)
            } catch (error: Throwable) {
                showFailure("读取词库与模型状态失败", error)
            }
        }
    }

    fun importDictionaries(uris: List<Uri>) = perform("正在导入并处理词库…", "导入词库失败") {
        repository.importDictionaries(uris)
    }

    fun importOctagram(uri: Uri) = perform("正在导入 Octagram 模型…", "导入模型失败") {
        repository.importOctagram(uri)
    }

    fun authorize(data: Intent) = perform("正在授权并同步到 Fcitx5…", "授权或同步失败") {
        repository.authorizeAndSync(data)
    }

    fun rebuild() = perform("正在编译词库…", "词库编译失败") {
        repository.compile("词库已重新生成")
    }

    fun removeDictionary(fileName: String) = perform("正在移除词库并重新生成…", "移除词库失败") {
        repository.removeDictionary(fileName)
    }

    fun clearDictionaries() = perform("正在清空词库…", "清空词库失败") {
        repository.clearDictionaries()
    }

    fun removeOctagram() = perform("正在移除模型…", "移除模型失败") {
        repository.removeOctagram()
    }

    fun export(uri: Uri, fileName: String) = perform("正在导出 $fileName…", "导出失败") {
        repository.export(uri, fileName)
    }

    fun dismissNotice() {
        notice = null
    }

    fun showError(title: String, detail: String) {
        notice = Notice.Error(title, detail)
    }

    fun showFailure(title: String, error: Throwable) {
        notice = failureNotice(title, error)
    }

    private fun perform(message: String, failureTitle: String, operation: suspend () -> Notice) {
        if (progress != null) return
        progress = message
        viewModelScope.launch {
            try {
                val (result, snapshot) = withStorage {
                    val result = try {
                        operation()
                    } catch (error: Throwable) {
                        failureNotice(failureTitle, error)
                    }
                    try {
                        result to repository.readState()
                    } catch (error: Throwable) {
                        val refreshError = failureNotice("读取词库与模型状态失败", error)
                        (if (result is Notice.Error) result else refreshError) to null
                    }
                }
                if (snapshot != null) library = snapshot
                notice = result
            } finally {
                progress = null
            }
        }
    }

    private suspend fun <T> withStorage(action: suspend () -> T): T = withContext(Dispatchers.IO) {
        storageMutex.withLock {
            ensureActive()
            // Hold the lock through compilation, SAF operations, and cleanup.
            action()
        }
    }

    private fun failureNotice(title: String, error: Throwable): Notice.Error {
        if (error is CancellationException) throw error
        Log.e("YivacyPlugin", title, error)
        val detail = buildString {
            append(error.javaClass.simpleName)
            error.message?.takeIf(String::isNotEmpty)?.let { append("：").append(it) }
            error.cause?.takeUnless { it === error }?.let { cause ->
                append("\n原因：").append(cause.javaClass.simpleName)
                cause.message?.takeIf(String::isNotEmpty)?.let { append("：").append(it) }
            }
        }
        return Notice.Error(title, detail)
    }

    private companion object {
        val storageMutex = Mutex()
    }
}
