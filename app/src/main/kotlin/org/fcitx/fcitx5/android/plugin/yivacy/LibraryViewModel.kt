package org.fcitx.fcitx5.android.plugin.yivacy

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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

    private var permanentPageIndex by mutableIntStateOf(0)
    private var frequencyPageIndex by mutableIntStateOf(0)

    var userDictSort by mutableStateOf(UserDictionarySort.Alphabetical)
        private set
    var userDictSearch by mutableStateOf("")
        private set

    fun refresh(showToastOnDone: Boolean = false) {
        if (progress != null) return
        viewModelScope.launch {
            try {
                val state = withStorage {
                    repository.readState(
                        pullRemoteUserDb = true,
                        permanentPageIndex = permanentPageIndex,
                        frequencyPageIndex = frequencyPageIndex,
                        userDictSort = userDictSort,
                        userDictSearch = userDictSearch,
                    )
                }
                applySnapshot(state)
                if (showToastOnDone) {
                    notice = Notice.Toast("已从本地与 Fcitx5 刷新状态")
                }
            } catch (error: Throwable) {
                showFailure("读取词库与模型状态失败", error)
            }
        }
    }

    fun setUserDictionaryPage(layer: UserDictionaryLayer, nextPage: Int) {
        if (progress != null) return
        val clamped = nextPage.coerceAtLeast(0)
        when (layer) {
            UserDictionaryLayer.Permanent -> permanentPageIndex = clamped
            UserDictionaryLayer.Frequency -> frequencyPageIndex = clamped
        }
        reloadUserDictionary("切换${layer.title}分页失败")
    }

    fun setUserDictionarySort(sort: UserDictionarySort) {
        if (progress != null || sort == userDictSort) return
        userDictSort = sort
        resetUserDictionaryPages()
        reloadUserDictionary("筛选用户词典失败")
    }

    fun setUserDictionarySearch(search: String) {
        if (progress != null || search == userDictSearch) return
        userDictSearch = search
        resetUserDictionaryPages()
        reloadUserDictionary("筛选用户词典失败")
    }

    private fun resetUserDictionaryPages() {
        permanentPageIndex = 0
        frequencyPageIndex = 0
    }

    private fun reloadUserDictionary(failureTitle: String) {
        viewModelScope.launch {
            try {
                val state = withStorage {
                    repository.readState(
                        pullRemoteUserDb = false,
                        permanentPageIndex = permanentPageIndex,
                        frequencyPageIndex = frequencyPageIndex,
                        userDictSort = userDictSort,
                        userDictSearch = userDictSearch,
                    )
                }
                applySnapshot(state)
            } catch (error: Throwable) {
                showFailure(failureTitle, error)
            }
        }
    }

    fun importDictionaries(uris: List<Uri>) = perform("正在导入并处理词库…", "导入词库失败", pullRemoteUserDb = false) {
        repository.importDictionaries(uris)
    }

    fun importOctagram(uri: Uri) = perform("正在导入 Octagram 模型…", "导入模型失败", pullRemoteUserDb = false) {
        repository.importOctagram(uri)
    }

    fun authorize(data: Intent) = perform("正在授权并同步到 Fcitx5…", "授权或同步失败", pullRemoteUserDb = true) {
        repository.authorizeAndSync(data)
    }

    fun rebuild() = perform("正在编译词库…", "词库编译失败", pullRemoteUserDb = false) {
        repository.compile("词库已重新生成")
    }

    fun removeDictionary(fileName: String) = perform("正在移除词库并重新生成…", "移除词库失败", pullRemoteUserDb = false) {
        repository.removeDictionary(fileName)
    }

    fun clearDictionaries() = perform("正在清空词库…", "清空词库失败", pullRemoteUserDb = false) {
        repository.clearDictionaries()
    }

    fun removeOctagram() = perform("正在移除模型…", "移除模型失败", pullRemoteUserDb = false) {
        repository.removeOctagram()
    }

    fun export(uri: Uri, fileName: String) = perform("正在导出 $fileName…", "导出失败", pullRemoteUserDb = false) {
        repository.export(uri, fileName)
    }

    fun importUserDictionary(uri: Uri) = perform("正在导入用户词典…", "导入用户词典失败", pullRemoteUserDb = false) {
        repository.importUserDictionary(uri)
    }

    fun exportUserDictionary(uri: Uri) = perform("正在导出用户词典…", "导出用户词典失败", pullRemoteUserDb = false) {
        repository.exportUserDictionary(uri)
    }

    fun exportUserData(uri: Uri) = perform("正在导出用户数据备份…", "导出用户数据失败", pullRemoteUserDb = false) {
        repository.exportUserData(uri)
    }

    fun importUserData(uri: Uri) = perform("正在合并用户数据备份…", "恢复用户数据失败", pullRemoteUserDb = false) {
        repository.importUserData(uri)
    }

    fun deleteUserEntry(layer: UserDictionaryLayer, code: String, text: String) =
        perform("正在删除词条…", "删除词条失败", pullRemoteUserDb = false) {
            repository.deleteUserEntry(layer, code, text)
        }

    fun clearUserDictionary(scope: UserDictionaryClearScope) =
        perform("正在清空用户词典…", "清空用户词典失败", pullRemoteUserDb = false) {
            repository.clearUserDictionary(scope)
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

    private fun applySnapshot(state: LibraryState) {
        library = state
        permanentPageIndex = state.userDictionary.permanentPage.pageIndex
        frequencyPageIndex = state.userDictionary.frequencyPage.pageIndex
    }

    private fun perform(
        message: String,
        failureTitle: String,
        pullRemoteUserDb: Boolean,
        operation: suspend () -> Notice,
    ) {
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
                        result to repository.readState(
                            pullRemoteUserDb = pullRemoteUserDb,
                            permanentPageIndex = permanentPageIndex,
                            frequencyPageIndex = frequencyPageIndex,
                            userDictSort = userDictSort,
                            userDictSearch = userDictSearch,
                        )
                    } catch (error: Throwable) {
                        val refreshError = failureNotice("读取词库与模型状态失败", error)
                        (if (result is Notice.Error) result else refreshError) to null
                    }
                }
                if (snapshot != null) applySnapshot(snapshot)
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
