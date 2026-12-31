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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class LibraryViewModel(application: Application) : ViewModel() {
    private val repository = LibraryRepository(application) { stage ->
        viewModelScope.launch { progress = stage }
    }

    var loadFailed by mutableStateOf(false)
        private set
    var readingPage by mutableStateOf(false)
        private set
    var pageFailed by mutableStateOf(false)
        private set

    var library by mutableStateOf<LibraryState?>(null)
        private set
    var progress by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<Notice?>(null)
        private set

    var userDictQuery by mutableStateOf(UserDictionaryQuery())
        private set
    private var pageRead: Job? = null
    private var requestId = 0L
    private var retryAction: (() -> Unit)? = null

    fun refresh(showToastOnDone: Boolean = false) {
        if (progress != null) return
        loadFailed = false
        val query = beginRequest()
        val id = requestId
        viewModelScope.launch {
            try {
                val state = withStorage { repository.readState(pullRemoteUserDb = true, query = query) }
                if (id != requestId) {
                    // Keep refreshed metadata, but leave the newer dictionary request in charge of its pages.
                    library = state.copy(userDictionary = library?.userDictionary ?: state.userDictionary)
                    return@launch
                }
                applySnapshot(state)
                if (showToastOnDone) {
                    notice = Notice.Toast(if (state.authorized) "已刷新本地与 Fcitx5 状态" else "已刷新本地状态")
                }
            } catch (error: Throwable) {
                loadFailed = library == null
                if (readingPage) pageFailed = true
                readingPage = false
                showFailure("读取词库与模型状态失败", error)
            }
        }
    }

    fun updateUserDictionary(query: UserDictionaryQuery) {
        if (progress != null || query == userDictQuery) return
        val searchChanged = query.category == userDictQuery.category && query.search != userDictQuery.search
        userDictQuery = query
        beginRequest()
        readingPage = true
        pageFailed = false
        pageRead = viewModelScope.launch {
            try {
                if (searchChanged) delay(250)
                val dictionary = withStorage { repository.userDictionary.read(query) }
                val state = library ?: return@launch
                applySnapshot(state.copy(userDictionary = dictionary))
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                readingPage = false
                pageFailed = true
                showFailure("读取用户词典失败", error)
            }
        }
    }

    private fun beginRequest(): UserDictionaryQuery {
        pageRead?.cancel()
        requestId++
        return userDictQuery
    }

    fun retrySync() {
        val pending = retryAction
        retryAction = null
        notice = null
        if (pending != null) {
            pending()
        } else {
            perform("正在重试同步…", "重试同步失败", pullRemoteUserDb = true) { repository.retrySync() }
        }
    }

    fun importDictionaries(uris: List<Uri>, confirmed: Boolean = false) =
        perform("正在导入并处理词库…", "导入词库失败") { repository.importDictionaries(uris, confirmed) }

    fun importOctagram(uri: Uri) =
        perform("正在导入 Octagram 模型…", "导入模型失败") { repository.importOctagram(uri) }

    fun authorize(data: Intent) =
        perform("正在授权并同步到 Fcitx5…", "授权或同步失败", pullRemoteUserDb = true) { repository.authorizeAndSync(data) }

    fun rebuild() =
        perform("正在编译词库…", "词库编译失败") { repository.compile("词库已重新生成") }

    fun removeDictionaries(fileNames: List<String>) =
        perform("正在移除词库并重新生成…", "移除词库失败") { repository.removeDictionaries(fileNames) }

    fun clearCompiledDictionary() =
        perform("正在清空预编译词库…", "清空预编译词库失败") { repository.clearCompiledDictionary() }

    fun removeOctagram() =
        perform("正在移除模型…", "移除模型失败") { repository.removeOctagram() }

    fun export(uri: Uri, fileName: String) =
        perform("正在导出 $fileName…", "导出失败") { repository.export(uri, fileName) }

    fun exportUserData(uri: Uri) =
        perform("正在导出用户数据备份…", "导出用户数据失败") { repository.userDictionary.exportUserData(uri) }

    fun importUserData(uri: Uri) =
        perform("正在合并用户数据备份…", "合并用户数据失败", retryOperation = true) { repository.userDictionary.importUserData(uri) }

    fun deleteUserEntry(layer: UserDictionaryLayer, code: String, text: String) =
        perform("正在删除词条…", "删除词条失败", retryOperation = true) {
            repository.userDictionary.deleteUserEntry(layer, code, text)
        }

    fun deleteBigram(entry: UserDictionaryItem.Bigram) =
        perform("正在删除上下文搭配…", "删除上下文搭配失败", retryOperation = true) {
            repository.userDictionary.deleteBigram(entry)
        }

    fun clearUserDictionary(scope: UserDictionaryClearScope) =
        perform("正在清空用户词典…", "清空用户词典失败", retryOperation = true) {
            repository.userDictionary.clearUserDictionary(scope)
        }

    fun deleteUserOverride(entry: UserDictionaryItem.Override) =
        perform("正在取消候选屏蔽或置顶…", "删除候选屏蔽或置顶失败", retryOperation = true) {
            repository.userDictionary.deleteUserOverride(entry.code, entry.text)
        }

    fun clearUserOverrides() =
        perform("正在清空候选屏蔽与置顶…", "清空候选屏蔽与置顶失败", retryOperation = true) {
            repository.userDictionary.clearUserOverrides()
        }

    fun dismissNotice() {
        notice = null
        retryAction = null
    }

    fun showError(title: String, detail: String) {
        notice = Notice.Error(title, detail)
    }

    fun showFailure(title: String, error: Throwable) {
        notice = failureNotice(title, error)
    }

    private fun applySnapshot(state: LibraryState) {
        readingPage = false
        pageFailed = false
        loadFailed = false
        library = state
        userDictQuery = userDictQuery.copy(page = state.userDictionary.page.pageIndex)
    }

    private fun perform(
        message: String,
        failureTitle: String,
        pullRemoteUserDb: Boolean = false,
        retryOperation: Boolean = false,
        operation: suspend () -> Notice,
    ) {
        if (progress != null) return
        progress = message
        val query = beginRequest()
        viewModelScope.launch {
            try {
                val (result, snapshot) = withStorage {
                    val result = try {
                        operation()
                    } catch (error: Throwable) {
                        failureNotice(failureTitle, error)
                    }
                    try {
                        result to repository.readState(pullRemoteUserDb || result is Notice.SyncFailed, query)
                    } catch (error: Throwable) {
                        val refreshError = failureNotice("读取词库与模型状态失败", error)
                        (if (result is Notice.Error || result is Notice.SyncFailed) result else refreshError) to null
                    }
                }
                if (snapshot != null) applySnapshot(snapshot)
                else {
                    loadFailed = library == null
                    pageFailed = true
                    readingPage = false
                }
                retryAction = if (result is Notice.SyncFailed && retryOperation) {
                    { perform(message, failureTitle, pullRemoteUserDb, retryOperation = true, operation = operation) }
                } else {
                    null
                }
                notice = result
            } finally {
                progress = null
            }
        }
    }

    // Queue on the main thread in request order, then do the work on IO under the lock.
    private suspend fun <T> withStorage(action: suspend () -> T): T =
        storageMutex.withLock { withContext(Dispatchers.IO) { action() } }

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
        return Notice.Error(title, detail, when (error) {
            is SecurityException -> "无法访问所选文件或目录，请重新选择并授予访问权限。"
            is java.io.IOException -> "无法读写数据，请检查文件是否可用以及设备剩余空间。"
            else -> "操作未完成，请重试。若问题持续，可复制错误详情反馈。"
        })
    }

    private companion object {
        val storageMutex = Mutex()
    }
}
