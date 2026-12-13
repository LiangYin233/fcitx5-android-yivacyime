package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal const val USER_DB_NAME = "user.db"
internal const val USER_DB_WAL_NAME = "user.db-wal"
internal const val USER_DB_SHM_NAME = "user.db-shm"
internal const val USER_DB_PENDING_NAME = "user.db.pending"

internal enum class UserDictionaryLayer(val wireId: Int, val title: String, val frequencyHeader: String, val emptyText: String) {
    Permanent(1, "用户词典记忆", "频次", "暂无永久词条"),
    Frequency(0, "智能调频记忆", "使用次数", "暂无调频记录"),
}

internal enum class UserDictionaryClearScope(val wireId: Int, val label: String) {
    All(2, "全部用户词条、调频与候选屏蔽/置顶"),
    Permanent(1, "仅用户词典记忆"),
    Frequency(0, "仅智能调频记忆"),
}

internal enum class CandidateOverrideKind(val wireName: String, val label: String) {
    Blocked("blocked", "屏蔽"),
    Pinned("pinned", "置顶"),
    ;

    companion object {
        fun fromWire(name: String): CandidateOverrideKind? = entries.firstOrNull { it.wireName == name }
    }
}

internal enum class UserDictionarySort(val wireId: Int, val label: String) {
    Frequency(0, "按使用次数"),
    Insertion(1, "按录入顺序"),
    Alphabetical(2, "按拼音排序"),
}

internal data class UserDictionaryQuery(
    val sort: UserDictionarySort = UserDictionarySort.Alphabetical,
    val search: String = "",
    val permanentPage: Int = 0,
    val frequencyPage: Int = 0,
    val overridePage: Int = 0,
)

internal data class UserDictionaryEntry(
    val code: String,
    val text: String,
    val frequency: Long?,
)

internal data class CandidateOverrideEntry(
    val code: String,
    val text: String,
    val kind: CandidateOverrideKind,
)

internal data class UserDictionaryState(
    val permanentCount: Long,
    val frequencyCount: Long,
    val permanentPage: Page<UserDictionaryEntry>,
    val frequencyPage: Page<UserDictionaryEntry>,
    val overrides: Page<CandidateOverrideEntry>,
)

internal class UserDictionaryStore(private val context: Context, private val dictBin: File) {
    private val userCacheDir = File(context.filesDir, "user_cache")
    private val userCacheDb = File(userCacheDir, USER_DB_NAME)
    private val userLocalDir = File(context.filesDir, "user")
    private val userLocalDb = File(userLocalDir, USER_DB_NAME)
    private val resolver = context.contentResolver

    fun refresh(treeUri: Uri? = FcitxSyncHelper.getAuthorizedTreeUri(context)) {
        pullUserDbIntoDir(treeUri?.let { FcitxSyncHelper.dataFiles(context, it) }, userCacheDir)
    }

    private fun pullUserDbIntoDir(remote: FcitxSyncHelper.DataFiles?, targetDir: File) {
        if (!pullRemoteUserDbIntoDir(remote, targetDir) && userLocalDb.isFile) {
            userLocalDb.copyTo(File(targetDir, USER_DB_NAME), overwrite = true)
        }
    }

    private fun pullRemoteUserDbIntoDir(remote: FcitxSyncHelper.DataFiles?, targetDir: File): Boolean {
        clearDirUserDb(targetDir)
        targetDir.mkdirs()
        return remote?.copyUserDatabase(targetDir) ?: false
    }

    private fun clearDirUserDb(dir: File) {
        File(dir, USER_DB_NAME).delete()
        File(dir, USER_DB_WAL_NAME).delete()
        File(dir, USER_DB_SHM_NAME).delete()
    }

    fun read(query: UserDictionaryQuery): UserDictionaryState =
        parseUserDictionaryState(
            requireOkJson(YivacyDictCompiler.userDictionaryState(userCacheDb, query), "读取用户词典失败"),
        )

    fun importUserDictionary(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(resolver, uri))
        if (!name.endsWith(".dict.yaml", true)) {
            return Notice.Error("不支持的词典文件", "请选择 .dict.yaml 格式的 Rime 词典文件。")
        }
        return withUserStagingFile(".import-", ".dict.yaml") { stagingYaml ->
            copyUriToFile(resolver, uri, stagingYaml)
            mutateUserDb("用户词典导入失败") { workDb ->
                val result = requireOkJson(
                    YivacyDictCompiler.userDictImportYaml(
                        workDb,
                        dictBin.takeIf(File::isFile),
                        stagingYaml,
                    ),
                    "导入用户词典失败",
                )
                val added = result.optLong("added")
                val freqUpdates = result.optLong("frequency_updates")
                val duplicates = result.optLong("duplicates")
                val unsupported = result.optLong("unsupported")
                "新增 $added 条，计入调频 $freqUpdates 条，跳过重复 $duplicates 条、不支持 $unsupported 条"
            }
        }
    }

    fun deleteUserEntry(layer: UserDictionaryLayer, code: String, text: String): Notice =
        mutateUserDb("删除词条失败") { workDb ->
            requireOkJson(
                YivacyDictCompiler.userDictDeleteEntry(workDb, layer.wireId, code, text),
                "删除词条失败",
            )
            "词条已删除"
        }

    fun clearUserDictionary(scope: UserDictionaryClearScope): Notice =
        mutateUserDb("清空用户词典失败") { workDb ->
            requireOkJson(
                YivacyDictCompiler.userDictClear(workDb, scope.wireId),
                "清空用户词典失败",
            )
            "用户词典已清空"
        }

    fun deleteUserOverride(code: String, text: String): Notice =
        mutateUserDb("删除候选屏蔽或置顶失败") { workDb ->
            requireOkJson(
                YivacyDictCompiler.userOverrideClear(workDb, code, text),
                "删除候选屏蔽或置顶失败",
            )
            "已取消「$text」的屏蔽或置顶"
        }

    fun clearUserOverrides(): Notice =
        mutateUserDb("清空候选屏蔽与置顶失败") { workDb ->
            requireOkJson(
                YivacyDictCompiler.userOverrideClearAll(workDb),
                "清空候选屏蔽与置顶失败",
            )
            "候选屏蔽与置顶已清空"
        }

    fun exportUserDictionary(target: Uri): Notice {
        refresh()
        return withUserStagingFile(".export-", ".dict.yaml") { stagingYaml ->
            val result = requireOkJson(
                YivacyDictCompiler.userDictExportYaml(userCacheDb, stagingYaml),
                "导出用户词典失败",
            )
            writeFileToUri(resolver, stagingYaml, target)
            val skipped = result.optLong("skipped")
            Notice.Toast(
                if (skipped > 0) "用户词典已导出，跳过不支持的词条 $skipped 条" else "用户词典已导出",
            )
        }
    }

    fun exportUserData(target: Uri): Notice {
        refresh()
        return withUserStagingFile(".export-", ".json") { stagingJson ->
            requireOkJson(
                YivacyDictCompiler.userDictExportJson(userCacheDb, stagingJson),
                "导出用户数据失败",
            )
            writeFileToUri(resolver, stagingJson, target)
            Notice.Toast("用户数据备份已导出")
        }
    }

    fun importUserData(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(resolver, uri))
        if (!name.endsWith(".json", true)) {
            return Notice.Error("不支持的备份文件", "请选择由字在输入法导出的 .json 用户数据备份文件。")
        }
        return withUserStagingFile(".merge-", ".json") { stagingJson ->
            copyUriToFile(resolver, uri, stagingJson)
            mutateUserDb("恢复用户数据失败") { workDb ->
                val result = requireOkJson(
                    YivacyDictCompiler.userDictMergeJson(workDb, stagingJson),
                    "合并用户数据备份失败",
                )
                val report = result.optJSONObject("report")
                val perm = report?.optJSONObject("permanent")
                val freq = report?.optJSONObject("frequency")
                val overrides = report?.optJSONObject("overrides")
                val added = (perm?.optLong("added") ?: 0L) + (freq?.optLong("added") ?: 0L)
                val updated = (perm?.optLong("updated") ?: 0L) + (freq?.optLong("updated") ?: 0L)
                val overrideAdded = overrides?.optLong("added") ?: 0L
                "已合并用户数据备份（新增词条 $added 条，更新 $updated 条，候选屏蔽/置顶 $overrideAdded 条）"
            }
        }
    }

    private inline fun <T> withUserStagingFile(prefix: String, suffix: String, block: (File) -> T): T {
        userCacheDir.mkdirs()
        val staging = File(userCacheDir, "$prefix${UUID.randomUUID()}$suffix")
        return try {
            block(staging)
        } finally {
            staging.delete()
        }
    }

    private inline fun <T> withUserWorkDb(prefix: String, block: (File) -> T): T {
        val directory = File(userCacheDir, "$prefix${UUID.randomUUID()}")
        if (!directory.mkdirs()) throw IOException("无法创建用户词典暂存目录")
        return try {
            block(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun mutateUserDb(failureTitle: String, action: (workDb: File) -> String): Notice =
        try {
            withUserWorkDb(".work-") { workDir ->
                val remote = FcitxSyncHelper.getAuthorizedTreeUri(context)?.let { FcitxSyncHelper.dataFiles(context, it) }
                pullUserDbIntoDir(remote, workDir)
                val workDb = File(workDir, USER_DB_NAME)
                val message = action(workDb)
                publishUpdatedUserDb(workDb, remote, message)
            }
        } catch (error: DictionaryOperationException) {
            Notice.Error(failureTitle, error.message ?: failureTitle)
        }

    private fun publishUpdatedUserDb(workDb: File, remote: FcitxSyncHelper.DataFiles?, message: String): Notice {
        clearDirUserDb(userCacheDir)
        userCacheDir.mkdirs()
        if (workDb.isFile) {
            workDb.copyTo(userCacheDb, overwrite = true)
        }
        if (remote == null) {
            clearDirUserDb(userLocalDir)
            if (userCacheDb.isFile) {
                userLocalDir.mkdirs()
                userCacheDb.copyTo(userLocalDb, overwrite = true)
            }
            return Notice.NeedsAuthorization(message)
        }
        return try {
            if (userCacheDb.isFile) {
                remote.sync(userCacheDb, USER_DB_PENDING_NAME)
            }
            clearDirUserDb(userLocalDir)
            Notice.Toast("$message，已同步到 Fcitx5（切回输入框即可生效）")
        } catch (error: Exception) {
            Log.e("YivacyPlugin", "同步用户词典到 Fcitx5 失败", error)
            Notice.Error(
                "同步用户词典到 Fcitx5 失败",
                "$message，但写入 Fcitx5 目录时出错，请重新授权 Fcitx5 数据目录后重试。\n\n${error.message}",
            )
        }
    }

    fun syncLocalUserDbOnAuthorize(remote: FcitxSyncHelper.DataFiles): Boolean {
        if (!userLocalDb.isFile) return false
        return withUserWorkDb(".auth-merge-") { workDir ->
            val remoteDb = File(workDir, USER_DB_NAME)
            if (pullRemoteUserDbIntoDir(remote, workDir)) {
                val exportJson = File(workDir, "local.json")
                requireOkJson(
                    YivacyDictCompiler.userDictExportJson(userLocalDb, exportJson),
                    "导出本地用户数据失败",
                )
                requireOkJson(
                    YivacyDictCompiler.userDictMergeJson(remoteDb, exportJson),
                    "合并本地与 Fcitx5 用户词典失败",
                )
                remote.sync(remoteDb, USER_DB_PENDING_NAME)
            } else {
                remote.sync(userLocalDb, USER_DB_PENDING_NAME)
            }
            clearDirUserDb(userLocalDir)
            true
        }
    }
}

internal fun parseUserDictionaryState(json: JSONObject): UserDictionaryState = UserDictionaryState(
    permanentCount = json.getLong("permanent_count"),
    frequencyCount = json.getLong("frequency_count"),
    permanentPage = readEntryPage(json.getJSONObject("permanent")),
    frequencyPage = readEntryPage(json.getJSONObject("frequency")),
    overrides = json.getJSONObject("overrides").toPage { entry ->
        CandidateOverrideKind.fromWire(entry.getString("kind"))?.let { kind ->
            CandidateOverrideEntry(entry.getString("code"), entry.getString("text"), kind)
        }
    },
)

private fun readEntryPage(json: JSONObject): Page<UserDictionaryEntry> = json.toPage { entry ->
    UserDictionaryEntry(
        code = entry.getString("code"),
        text = entry.getString("text"),
        frequency = if (entry.isNull("frequency")) null else entry.getLong("frequency"),
    )
}

private inline fun <T : Any> JSONObject.toPage(transform: (JSONObject) -> T?): Page<T> = Page(
    pageIndex = getInt("page_index"),
    totalCount = getLong("total_count"),
    entries = getJSONArray("entries").objects().mapNotNull { transform(it) },
)
