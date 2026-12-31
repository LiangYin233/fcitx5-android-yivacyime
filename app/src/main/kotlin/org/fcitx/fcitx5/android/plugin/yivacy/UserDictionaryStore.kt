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
internal const val USER_DICT_PAGE_SIZE = 8

internal data class Page<T>(
    val pageIndex: Int = 0,
    val totalCount: Long = 0,
    val entries: List<T> = emptyList(),
) {
    val pageCount: Int
        get() = if (totalCount == 0L) 0 else ((totalCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
}

internal enum class UserDictionaryLayer(
    val wireName: String,
    val title: String,
    val frequencyHeader: String,
    val emptyText: String,
) {
    Permanent("permanent", "用户词典记忆", "频次", "暂无永久词条"),
    Frequency("frequency", "智能调频记忆", "使用次数", "暂无调频记录"),
}

internal enum class UserDictionaryClearScope(val wireName: String, val label: String) {
    All("all", "全部用户词条、调频、上下文与候选屏蔽/置顶"),
    Permanent("permanent", "仅用户词典记忆"),
    Frequency("frequency", "仅智能调频记忆"),
    Context("context_bigram", "仅上下文搭配"),
}

internal enum class UserDictionaryCategory(
    val wireName: String,
    val label: String,
    val layer: UserDictionaryLayer? = null,
) {
    Permanent("permanent", "永久词条", UserDictionaryLayer.Permanent),
    Frequency("frequency", "智能调频", UserDictionaryLayer.Frequency),
    Context("context", "上下文"),
    Candidates("candidates", "候选管理"),
}

internal enum class CandidateOverrideKind(val wireName: String, val label: String) {
    Blocked("blocked", "屏蔽"),
    Pinned("pinned", "置顶"),
    ;

    companion object {
        fun fromWire(name: String): CandidateOverrideKind? = entries.firstOrNull { it.wireName == name }
    }
}

internal enum class UserDictionarySort(val wireName: String, val label: String) {
    Frequency("frequency", "按使用次数"),
    Insertion("insertion", "按录入顺序"),
    Alphabetical("alphabetical", "按拼音排序"),
}

internal data class UserDictionaryQuery(
    val category: UserDictionaryCategory = UserDictionaryCategory.Permanent,
    val sort: UserDictionarySort = UserDictionarySort.Frequency,
    val search: String = "",
    val page: Int = 0,
) {
    fun toJson(dbFile: File): JSONObject = JSONObject()
        .put("op", "user_dictionary_state")
        .put("db_path", dbFile.absolutePath)
        .put("category", category.wireName)
        .put("sort", sort.wireName)
        .put("search", search)
        .put("page", page)
        .put("page_size", USER_DICT_PAGE_SIZE)
}

internal sealed interface UserDictionaryItem {
    data class Entry(
        val code: String,
        val text: String,
        val frequency: Long?,
        val probation: Boolean,
    ) : UserDictionaryItem

    data class Bigram(
        val previousWord: String,
        val nextWord: String,
        val frequency: Long,
    ) : UserDictionaryItem

    data class Override(
        val code: String,
        val text: String,
        val kind: CandidateOverrideKind,
    ) : UserDictionaryItem
}

internal data class UserDictionaryState(
    val permanentCount: Long,
    val frequencyCount: Long,
    val bigramCount: Long,
    val overrideCount: Long,
    val category: UserDictionaryCategory,
    val page: Page<UserDictionaryItem>,
) {
    val totalEntries: Long
        get() = permanentCount + frequencyCount + bigramCount + overrideCount

    fun countFor(target: UserDictionaryCategory): Long = when (target) {
        UserDictionaryCategory.Permanent -> permanentCount
        UserDictionaryCategory.Frequency -> frequencyCount
        UserDictionaryCategory.Context -> bigramCount
        UserDictionaryCategory.Candidates -> overrideCount
    }
}

internal class UserDictionaryStore(private val context: Context) {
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
            query.category,
            YivacyDictCompiler.execOk(query.toJson(userCacheDb), "读取用户词典失败"),
        )

    fun deleteUserEntry(layer: UserDictionaryLayer, code: String, text: String): Notice =
        mutateUserDbChecked("删除词条失败", "词条已删除") { workDb ->
            JSONObject()
                .put("op", "delete_user_entry")
                .put("db_path", workDb.absolutePath)
                .put("layer", layer.wireName)
                .put("code", code)
                .put("text", text)
        }

    fun deleteBigram(entry: UserDictionaryItem.Bigram): Notice =
        mutateUserDbChecked("删除上下文搭配失败", "上下文搭配已删除") { workDb ->
            JSONObject()
                .put("op", "delete_bigram")
                .put("db_path", workDb.absolutePath)
                .put("previous_word", entry.previousWord)
                .put("next_word", entry.nextWord)
        }

    fun clearUserDictionary(scope: UserDictionaryClearScope): Notice =
        mutateUserDbChecked(
            "清空用户词典失败",
            if (scope == UserDictionaryClearScope.Context) "上下文搭配已清空" else "用户词典已清空",
        ) { workDb ->
            JSONObject()
                .put("op", "clear_user_dictionary")
                .put("db_path", workDb.absolutePath)
                .put("scope", scope.wireName)
        }

    fun deleteUserOverride(code: String, text: String): Notice =
        mutateUserDbChecked("删除候选屏蔽或置顶失败", "已取消「$text」的屏蔽或置顶") { workDb ->
            JSONObject()
                .put("op", "clear_user_override")
                .put("db_path", workDb.absolutePath)
                .put("code", code)
                .put("text", text)
        }

    fun clearUserOverrides(): Notice =
        mutateUserDbChecked("清空候选屏蔽与置顶失败", "候选屏蔽与置顶已清空") { workDb ->
            JSONObject()
                .put("op", "clear_all_user_overrides")
                .put("db_path", workDb.absolutePath)
        }

    fun exportUserData(target: Uri): Notice {
        refresh()
        return withUserStagingFile(".export-", ".json") { stagingJson ->
            YivacyDictCompiler.execOk(
                JSONObject()
                    .put("op", "export_user_json")
                    .put("db_path", userCacheDb.absolutePath)
                    .put("out_json", stagingJson.absolutePath),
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
            mutateUserDb("合并用户数据失败") { workDb ->
                val result = YivacyDictCompiler.execOk(
                    JSONObject()
                        .put("op", "merge_user_json")
                        .put("db_path", workDb.absolutePath)
                        .put("json", stagingJson.absolutePath),
                    "合并用户数据备份失败",
                )
                val report = result.getJSONObject("report")
                val groups = listOf("permanent", "frequency", "context_bigrams", "overrides").map(report::getJSONObject)
                val added = groups.sumOf { it.getLong("added") }
                val updated = groups.sumOf { it.getLong("updated") }
                val conflicts = report.getLong("reading_conflicts")
                buildString {
                    append("已合并用户数据备份，新增 $added 条，更新 $updated 条")
                    if (conflicts > 0) append("，读音冲突 $conflicts 条")
                }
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

    private fun mutateUserDbChecked(
        failureTitle: String,
        successMessage: String,
        buildRequest: (workDb: File) -> JSONObject,
    ): Notice = mutateUserDb(failureTitle) { workDb ->
        YivacyDictCompiler.execOk(buildRequest(workDb), failureTitle)
        successMessage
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
            Notice.SyncFailed(
                "用户词典未能写入 Fcitx5。重试会重新读取词典并再次执行此次操作。若重新授权，请随后重新执行操作。",
                error.toString(),
            )
        }
    }

    fun syncLocalUserDbOnAuthorize(remote: FcitxSyncHelper.DataFiles): Boolean {
        if (!userLocalDb.isFile) return false
        return withUserWorkDb(".auth-merge-") { workDir ->
            val remoteDb = File(workDir, USER_DB_NAME)
            if (pullRemoteUserDbIntoDir(remote, workDir)) {
                val exportJson = File(workDir, "local.json")
                YivacyDictCompiler.execOk(
                    JSONObject()
                        .put("op", "export_user_json")
                        .put("db_path", userLocalDb.absolutePath)
                        .put("out_json", exportJson.absolutePath),
                    "导出本地用户数据失败",
                )
                YivacyDictCompiler.execOk(
                    JSONObject()
                        .put("op", "merge_user_json")
                        .put("db_path", remoteDb.absolutePath)
                        .put("json", exportJson.absolutePath),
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

private fun parseUserDictionaryState(
    category: UserDictionaryCategory,
    json: JSONObject,
): UserDictionaryState {
    val pageJson = json.getJSONObject("page")
    val entries = pageJson.getJSONArray("entries").objects().mapNotNull { entry ->
        when (category) {
            UserDictionaryCategory.Permanent, UserDictionaryCategory.Frequency ->
                UserDictionaryItem.Entry(
                    code = entry.getString("code"),
                    text = entry.getString("text"),
                    probation = entry.getBoolean("probation"),
                    frequency = if (entry.isNull("frequency")) null else entry.getLong("frequency"),
                )
            UserDictionaryCategory.Context ->
                UserDictionaryItem.Bigram(
                    previousWord = entry.getString("previous_word"),
                    nextWord = entry.getString("next_word"),
                    frequency = entry.getLong("frequency"),
                )
            UserDictionaryCategory.Candidates ->
                CandidateOverrideKind.fromWire(entry.getString("kind"))?.let { kind ->
                    UserDictionaryItem.Override(entry.getString("code"), entry.getString("text"), kind)
                }
        }
    }
    return UserDictionaryState(
        permanentCount = json.getLong("permanent_count"),
        frequencyCount = json.getLong("frequency_count"),
        bigramCount = json.getLong("bigram_count"),
        overrideCount = json.getLong("override_count"),
        category = category,
        page = Page(
            pageIndex = pageJson.getInt("page_index"),
            totalCount = pageJson.getLong("total_count"),
            entries = entries,
        ),
    )
}
