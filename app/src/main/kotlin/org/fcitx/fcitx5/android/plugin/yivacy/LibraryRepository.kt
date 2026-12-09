package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal const val DICTIONARY_NAME = "dictionary.bin"
internal const val OCTAGRAM_NAME = "octagram.gram"
internal const val USER_DB_NAME = "user.db"
internal const val USER_DB_WAL_NAME = "user.db-wal"
internal const val USER_DB_SHM_NAME = "user.db-shm"
internal const val USER_DB_PENDING_NAME = "user.db.pending"
internal const val USER_DICT_PAGE_SIZE = 8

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

internal data class DictionaryEntry(val fileName: String, val name: String, val rows: Long, val bytes: Long)
internal data class OctagramModel(val name: String, val bytes: Long)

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

internal data class UserDictionaryPageData(
    val layer: UserDictionaryLayer,
    val pageIndex: Int,
    val totalCount: Long,
    val entries: List<UserDictionaryEntry>,
)

internal data class CandidateOverrideEntry(
    val code: String,
    val text: String,
    val kind: CandidateOverrideKind,
)

internal data class CandidateOverridePageData(
    val pageIndex: Int,
    val totalCount: Long,
    val entries: List<CandidateOverrideEntry>,
)

internal data class UserDictionaryState(
    val permanentCount: Long,
    val frequencyCount: Long,
    val permanentPage: UserDictionaryPageData,
    val frequencyPage: UserDictionaryPageData,
    val overrides: CandidateOverridePageData,
)

internal data class LibraryState(
    val dictionaries: List<DictionaryEntry>,
    val directBin: DictionaryEntry?,
    val totalRows: Long?,
    val hasCompiledBin: Boolean,
    val octagram: OctagramModel?,
    val authorized: Boolean,
    val engineVersion: String,
    val userDictionary: UserDictionaryState,
)

internal sealed interface Notice {
    data class Toast(val message: String) : Notice
    data class Error(val title: String, val detail: String) : Notice
    data class NeedsAuthorization(val message: String) : Notice
    data class Exported(val fileName: String, val target: String) : Notice
    data object WrongDirectory : Notice
}

internal class LibraryRepository(private val context: Context) {
    private val dictsDir = File(context.filesDir, "dicts")
    private val buildDir = File(context.filesDir, "build")
    private val dictBin = File(buildDir, DICTIONARY_NAME)
    private val manifestFile = File(buildDir, "manifest.json")
    private val octagramFile = File(context.filesDir, OCTAGRAM_NAME)
    private val userCacheDir = File(context.filesDir, "user_cache")
    private val userCacheDb = File(userCacheDir, USER_DB_NAME)
    private val userLocalDir = File(context.filesDir, "user")
    private val userLocalDb = File(userLocalDir, USER_DB_NAME)
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var cachedEngineVersion: String? = null

    fun readState(pullRemoteUserDb: Boolean, query: UserDictionaryQuery): LibraryState {
        val manifest = readManifest()
        val entries = manifest?.optJSONArray("files").objects().associateBy { it.optString("file") }
        val dictionaries = listDictionaries().map { file ->
            val entry = entries[file.name]
            DictionaryEntry(
                file.name,
                entry?.optString("name")?.takeIf(String::isNotEmpty) ?: file.name,
                entry?.optLong("rows", -1) ?: -1,
                file.length(),
            )
        }
        val hasCompiledBin = dictBin.isFile
        val directBin = prefs.getString("direct_bin_name", null)?.takeIf { hasCompiledBin }?.let {
            DictionaryEntry(DICTIONARY_NAME, it, prefs.getLong("direct_bin_rows", 0), dictBin.length())
        }
        val octagram = if (octagramFile.isFile) {
            OctagramModel(prefs.getString("octagram_name", null) ?: OCTAGRAM_NAME, octagramFile.length())
        } else {
            null
        }
        val authorized = FcitxSyncHelper.getAuthorizedTreeUri(context) != null
        if (pullRemoteUserDb) {
            refreshUserCacheFromSource()
        }
        val userDictionary = queryUserCacheState(query)
        return LibraryState(
            dictionaries = dictionaries,
            directBin = directBin,
            totalRows = manifest?.optLong("total_rows"),
            hasCompiledBin = hasCompiledBin,
            octagram = octagram,
            authorized = authorized,
            engineVersion = readEngineVersion(),
            userDictionary = userDictionary,
        )
    }

    private fun readEngineVersion(): String {
        cachedEngineVersion?.let { return it }
        return try {
            val json = JSONObject(YivacyDictCompiler.engineVersion())
            json.optString("version", "—").takeIf(String::isNotEmpty) ?: "—"
        } catch (_: Throwable) {
            "—"
        }.also { cachedEngineVersion = it }
    }

    private fun refreshUserCacheFromSource() {
        val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context)
        if (treeUri != null) {
            pullUserDbIntoDir(treeUri, userCacheDir, userCacheDb)
            return
        }
        clearDirUserDb(userCacheDir)
        if (userLocalDb.isFile) {
            userCacheDir.mkdirs()
            userLocalDb.copyTo(userCacheDb, overwrite = true)
        }
    }

    private fun pullUserDbIntoDir(treeUri: Uri, targetDir: File, targetDb: File) {
        if (!pullRemoteUserDbIntoDir(treeUri, targetDir, targetDb) && userLocalDb.isFile) {
            userLocalDb.copyTo(targetDb, overwrite = true)
        }
    }

    private fun pullRemoteUserDbIntoDir(treeUri: Uri, targetDir: File, targetDb: File): Boolean {
        clearDirUserDb(targetDir)
        targetDir.mkdirs()
        if (FcitxSyncHelper.copyFileFromFcitx(context, treeUri, USER_DB_PENDING_NAME, targetDb)) {
            return true
        }
        if (FcitxSyncHelper.copyFileFromFcitx(context, treeUri, USER_DB_NAME, targetDb)) {
            FcitxSyncHelper.copyFileFromFcitx(
                context,
                treeUri,
                USER_DB_WAL_NAME,
                File(targetDir, USER_DB_WAL_NAME),
            )
            return true
        }
        return false
    }

    private fun clearDirUserDb(dir: File) {
        File(dir, USER_DB_NAME).delete()
        File(dir, USER_DB_WAL_NAME).delete()
        File(dir, USER_DB_SHM_NAME).delete()
    }

    private fun queryUserCacheState(query: UserDictionaryQuery): UserDictionaryState {
        if (!userCacheDb.isFile) {
            return UserDictionaryState(
                permanentCount = 0,
                frequencyCount = 0,
                permanentPage = UserDictionaryPageData(UserDictionaryLayer.Permanent, 0, 0, emptyList()),
                frequencyPage = UserDictionaryPageData(UserDictionaryLayer.Frequency, 0, 0, emptyList()),
                overrides = CandidateOverridePageData(0, 0, emptyList()),
            )
        }
        val counts = requireOkJson(YivacyDictCompiler.userDictCounts(userCacheDb), "读取用户词典计数失败")
        val permanentCount = counts.optLong("permanent_count", 0L)
        val frequencyCount = counts.optLong("frequency_count", 0L)
        val permanentPage = readLayerPage(
            UserDictionaryLayer.Permanent,
            query.permanentPage,
            permanentCount,
            query,
        )
        val frequencyPage = readLayerPage(
            UserDictionaryLayer.Frequency,
            query.frequencyPage,
            frequencyCount,
            query,
        )
        return UserDictionaryState(
            permanentCount = permanentCount,
            frequencyCount = frequencyCount,
            permanentPage = permanentPage,
            frequencyPage = frequencyPage,
            overrides = readOverridePage(query.overridePage),
        )
    }

    private fun readOverridePage(requestedPage: Int): CandidateOverridePageData {
        val first = readOverridePageAt(0)
        val pageCount = if (first.totalCount <= 0) 0 else ((first.totalCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
        val effectivePage = if (pageCount == 0) 0 else requestedPage.coerceIn(0, pageCount - 1)
        if (effectivePage == 0) return first
        return readOverridePageAt(effectivePage)
    }

    private fun readOverridePageAt(pageIndex: Int): CandidateOverridePageData {
        val offset = pageIndex.toLong() * USER_DICT_PAGE_SIZE
        val json = requireOkJson(
            YivacyDictCompiler.userOverridePage(userCacheDb, offset, USER_DICT_PAGE_SIZE),
            "读取候选屏蔽与置顶失败",
        )
        val entries = json.optJSONArray("entries").objects().mapNotNull { obj ->
            val kind = CandidateOverrideKind.fromWire(obj.optString("kind")) ?: return@mapNotNull null
            CandidateOverrideEntry(
                code = obj.optString("code"),
                text = obj.optString("text"),
                kind = kind,
            )
        }
        return CandidateOverridePageData(
            pageIndex = pageIndex,
            totalCount = json.optLong("total_count", 0L),
            entries = entries,
        )
    }

    private fun readLayerPage(
        layer: UserDictionaryLayer,
        requestedPage: Int,
        knownCount: Long,
        query: UserDictionaryQuery,
    ): UserDictionaryPageData {
        val pageCount = if (knownCount <= 0) 0 else ((knownCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
        val effectivePage = if (pageCount == 0) 0 else requestedPage.coerceIn(0, pageCount - 1)
        val offset = effectivePage.toLong() * USER_DICT_PAGE_SIZE
        val json = requireOkJson(
            YivacyDictCompiler.userDictPage(
                userCacheDb,
                layer.wireId,
                offset,
                USER_DICT_PAGE_SIZE,
                query.sort.wireId,
                query.search,
            ),
            "读取${layer.title}失败",
        )
        val entries = json.optJSONArray("entries").objects().map { obj ->
            UserDictionaryEntry(
                code = obj.optString("code"),
                text = obj.optString("text"),
                frequency = if (obj.isNull("frequency")) null else obj.optLong("frequency"),
            )
        }
        return UserDictionaryPageData(
            layer = layer,
            pageIndex = effectivePage,
            totalCount = json.optLong("total_count", knownCount),
            entries = entries,
        )
    }

    suspend fun importDictionaries(uris: List<Uri>): Notice {
        val names = uris.map { sanitizeFileName(queryDisplayName(it)) }
        val unsupported = names.firstOrNull { !it.endsWith(".dict.yaml", true) && !it.endsWith(".bin", true) }
        if (unsupported != null) {
            return Notice.Error("不支持的文件格式", "文件「$unsupported」不是 .dict.yaml 词典或 .bin 二进制词库文件。")
        }
        if (names.any { it.endsWith(".bin", true) }) {
            if (uris.size != 1) {
                return Notice.Error(
                    "选择方式无效",
                    "预编译的 .bin 词库一次只能导入单个文件。多选合并时，请全部选择 .dict.yaml 文件。",
                )
            }
            return importDirectBin(uris.single(), names.single())
        }

        val copied = mutableListOf<File>()
        try {
            uris.zip(names).forEach { (uri, name) ->
                val destination = File(dictsDir, name)
                withImportedFile(uri, destination) { replaceFile(it, destination) }
                copied.add(destination)
            }
            return compile("词库已导入并编译完成")
        } catch (error: Throwable) {
            if (!dictBin.exists()) copied.forEach { it.delete() }
            throw error
        }
    }

    private fun importDirectBin(uri: Uri, name: String): Notice =
        withImportedFile(uri, dictBin) { temporary ->
            val rows = YivacyDictCompiler.validateBin(temporary)
            if (rows < 0) {
                return@withImportedFile Notice.Error("词库校验失败", "「$name」不是有效的字在 dictionary.bin 词库文件。")
            }
            replaceFile(temporary, dictBin)
            listDictionaries().forEach { it.delete() }
            manifestFile.delete()
            prefs.edit().putString("direct_bin_name", name).putLong("direct_bin_rows", rows).apply()
            sync(dictBin, "已导入词库（${formatRows(rows)} 条）")
        }

    fun importOctagram(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(uri))
        if (!name.endsWith(".gram", true)) {
            return Notice.Error("不支持的模型文件", "请选择 .gram 格式的 Octagram 搭配模型。")
        }
        return withImportedFile(uri, octagramFile) { temporary ->
            if (temporary.length() == 0L) {
                return@withImportedFile Notice.Error("导入失败", "选择的模型文件为空。")
            }
            replaceFile(temporary, octagramFile)
            prefs.edit().putString("octagram_name", name).apply()
            sync(octagramFile, "Octagram 模型已导入")
        }
    }

    suspend fun compile(successMessage: String): Notice = withContext(NonCancellable) {
        // Keep the operation serialized even if the activity closes while the compiler is running.
        val staging = File(buildDir, ".compile-${UUID.randomUUID()}.tmp")
        buildDir.mkdirs()
        if (!staging.mkdir()) throw IOException("无法创建词库编译暂存目录")
        try {
            val stagedBin = File(staging, DICTIONARY_NAME)
            val stagedManifest = File(staging, manifestFile.name)
            // The worker can be terminated by the native allocator before returning a result.
            val raw = compileDictionaryInService(context, dictsDir, stagedBin, stagedManifest)
            val result = try {
                JSONObject(raw)
            } catch (error: Exception) {
                return@withContext Notice.Error("词库编译失败", "解析编译结果失败：${error.message}")
            }
            if (!result.optBoolean("ok")) {
                val detail = buildString {
                    append(result.optString("error", "词库编译失败"))
                    result.optJSONArray("diagnostics").objects().forEach {
                        append("\n• ${it.optString("file")} 第 ${it.optInt("line")} 行：${it.optString("message")}")
                    }
                }
                return@withContext Notice.Error("词库编译失败", detail)
            }
            replaceFile(stagedBin, dictBin)
            replaceFile(stagedManifest, manifestFile)
            clearDirectBinMeta()
            sync(dictBin, "$successMessage（共 ${formatRows(result.optLong("total_rows"))} 条）")
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun removeDictionary(fileName: String): Notice {
        val remaining = listDictionaries().any { it.name != fileName }
        if (!remaining) deleteRemote(DICTIONARY_NAME)
        deleteLocal(File(dictsDir, fileName))
        if (remaining) return compile("词库已移除并重新生成")
        deleteCompiledDictionary()
        return Notice.Toast("已移除词库并清空缓存")
    }

    fun clearDictionaries(): Notice {
        deleteRemote(DICTIONARY_NAME)
        listDictionaries().forEach(::deleteLocal)
        deleteCompiledDictionary()
        return Notice.Toast("词库已清空")
    }

    private fun deleteCompiledDictionary() {
        deleteLocal(dictBin)
        deleteLocal(manifestFile)
        clearDirectBinMeta()
    }

    fun removeOctagram(): Notice {
        deleteRemote(OCTAGRAM_NAME)
        deleteLocal(octagramFile)
        prefs.edit().remove("octagram_name").apply()
        return Notice.Toast("Octagram 模型已移除")
    }

    fun importUserDictionary(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(uri))
        if (!name.endsWith(".dict.yaml", true)) {
            return Notice.Error("不支持的词典文件", "请选择 .dict.yaml 格式的 Rime 词典文件。")
        }
        return withUserStagingFile(".import-", ".dict.yaml") { stagingYaml ->
            copyUriToFile(uri, stagingYaml)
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
        refreshUserCacheFromSource()
        return withUserStagingFile(".export-", ".dict.yaml") { stagingYaml ->
            val result = requireOkJson(
                YivacyDictCompiler.userDictExportYaml(userCacheDb, stagingYaml),
                "导出用户词典失败",
            )
            writeFileToUri(stagingYaml, target)
            val skipped = result.optLong("skipped")
            Notice.Toast(
                if (skipped > 0) "用户词典已导出，跳过不支持的词条 $skipped 条" else "用户词典已导出",
            )
        }
    }

    fun exportUserData(target: Uri): Notice {
        refreshUserCacheFromSource()
        return withUserStagingFile(".export-", ".json") { stagingJson ->
            requireOkJson(
                YivacyDictCompiler.userDictExportJson(userCacheDb, stagingJson),
                "导出用户数据失败",
            )
            writeFileToUri(stagingJson, target)
            Notice.Toast("用户数据备份已导出")
        }
    }

    fun importUserData(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(uri))
        if (!name.endsWith(".json", true)) {
            return Notice.Error("不支持的备份文件", "请选择由字在输入法导出的 .json 用户数据备份文件。")
        }
        return withUserStagingFile(".merge-", ".json") { stagingJson ->
            copyUriToFile(uri, stagingJson)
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

    private fun mutateUserDb(failureTitle: String, action: (workDb: File) -> String): Notice {
        val workDir = File(userCacheDir, ".work-${UUID.randomUUID()}")
        workDir.mkdirs()
        val workDb = File(workDir, USER_DB_NAME)
        return try {
            val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context)
            if (treeUri != null) {
                pullUserDbIntoDir(treeUri, workDir, workDb)
            } else if (userLocalDb.isFile) {
                userLocalDb.copyTo(workDb, overwrite = true)
            }
            val message = action(workDb)
            publishUpdatedUserDb(workDb, treeUri, message)
        } catch (error: UserOperationException) {
            Notice.Error(failureTitle, error.message ?: failureTitle)
        } finally {
            workDir.deleteRecursively()
        }
    }

    private fun publishUpdatedUserDb(workDb: File, treeUri: Uri?, message: String): Notice {
        clearDirUserDb(userCacheDir)
        userCacheDir.mkdirs()
        if (workDb.isFile) {
            workDb.copyTo(userCacheDb, overwrite = true)
        }
        if (treeUri == null) {
            clearDirUserDb(userLocalDir)
            if (userCacheDb.isFile) {
                userLocalDir.mkdirs()
                userCacheDb.copyTo(userLocalDb, overwrite = true)
            }
            return Notice.NeedsAuthorization(message)
        }
        return try {
            if (userCacheDb.isFile) {
                FcitxSyncHelper.syncFileToFcitx(context, treeUri, userCacheDb, USER_DB_PENDING_NAME)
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

    fun authorizeAndSync(data: Intent): Notice {
        val treeUri = data.data ?: return Notice.Error("授权失败", "未返回所选目录的 URI")
        if (!FcitxSyncHelper.isFcitxTree(context, treeUri)) return Notice.WrongDirectory

        try {
            FcitxSyncHelper.takePersistablePermission(context, treeUri)
        } catch (error: Exception) {
            return Notice.Error("授权失败", "无法保存目录访问权限：${error.message}")
        }
        val pending = listOf(dictBin, octagramFile).filter(File::isFile)
        pending.forEach { FcitxSyncHelper.syncFileToFcitx(context, treeUri, it) }
        var syncedUserDb = false
        if (userLocalDb.isFile) {
            syncLocalUserDbOnAuthorize(treeUri)
            syncedUserDb = true
        }
        if (pending.isEmpty() && !syncedUserDb) return Notice.Toast("已授权 Fcitx5 数据目录")
        return Notice.Toast("已同步到 Fcitx5，切回输入框即可生效")
    }

    private fun syncLocalUserDbOnAuthorize(treeUri: Uri) {
        val workDir = File(userCacheDir, ".auth-merge-${UUID.randomUUID()}")
        workDir.mkdirs()
        try {
            val remoteDb = File(workDir, USER_DB_NAME)
            if (pullRemoteUserDbIntoDir(treeUri, workDir, remoteDb)) {
                val exportJson = File(workDir, "local.json")
                requireOkJson(
                    YivacyDictCompiler.userDictExportJson(userLocalDb, exportJson),
                    "导出本地用户数据失败",
                )
                requireOkJson(
                    YivacyDictCompiler.userDictMergeJson(remoteDb, exportJson),
                    "合并本地与 Fcitx5 用户词典失败",
                )
                FcitxSyncHelper.syncFileToFcitx(context, treeUri, remoteDb, USER_DB_PENDING_NAME)
            } else {
                FcitxSyncHelper.syncFileToFcitx(context, treeUri, userLocalDb, USER_DB_PENDING_NAME)
            }
            clearDirUserDb(userLocalDir)
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun export(target: Uri, fileName: String): Notice {
        val source = if (fileName == DICTIONARY_NAME) dictBin else octagramFile
        if (!source.isFile) return Notice.Error("无法导出", "尚未生成可导出的文件：$fileName")
        writeFileToUri(source, target)
        return Notice.Exported(fileName, target.path?.removePrefix("/document/") ?: target.toString())
    }

    private fun writeFileToUri(source: File, target: Uri) {
        source.inputStream().use { input ->
            val truncated = try {
                resolver.openOutputStream(target, "wt")
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            }
            val output = truncated ?: resolver.openOutputStream(target)
                ?: throw IOException("无法打开导出文件输出流")
            output.use { input.copyTo(it, IO_BUFFER_SIZE) }
        }
    }

    private fun copyUriToFile(uri: Uri, destination: File) {
        val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
        input.use { source ->
            destination.outputStream().use { sink -> source.copyTo(sink, IO_BUFFER_SIZE) }
        }
    }

    private fun requireOkJson(raw: String, fallbackMessage: String): JSONObject {
        val obj = try {
            JSONObject(raw)
        } catch (error: Exception) {
            throw UserOperationException("$fallbackMessage：${error.message}")
        }
        if (!obj.optBoolean("ok")) {
            throw UserOperationException(obj.optString("error", fallbackMessage))
        }
        return obj
    }

    private fun sync(localFile: File, message: String): Notice {
        val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context)
            ?: return Notice.NeedsAuthorization(message)
        return try {
            FcitxSyncHelper.syncFileToFcitx(context, treeUri, localFile)
            Notice.Toast("$message，已同步到 Fcitx5（切回输入框即可生效）")
        } catch (error: Exception) {
            Log.e("YivacyPlugin", "写入 Fcitx5 目录失败", error)
            Notice.Error(
                "同步到 Fcitx5 失败",
                "$message，但写入 Fcitx5 目录时出错，请重新授权 Fcitx5 数据目录后重试。\n\n${error.message}",
            )
        }
    }

    private fun deleteRemote(fileName: String) {
        val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context) ?: return
        FcitxSyncHelper.deleteFileInFcitx(context, treeUri, fileName)
    }

    private fun deleteLocal(file: File) {
        if (!file.delete() && file.exists()) {
            throw IOException("无法删除本地文件：${file.name}")
        }
    }

    private fun listDictionaries(): List<File> =
        dictsDir.listFiles { _, name -> name.endsWith(".dict.yaml", ignoreCase = true) }
            ?.sortedBy(File::getName).orEmpty()

    private fun clearDirectBinMeta() {
        prefs.edit().remove("direct_bin_name").remove("direct_bin_rows").apply()
    }

    private fun readManifest(): JSONObject? {
        val length = manifestFile.length()
        if (length !in 1..MAX_MANIFEST_BYTES) return null
        return try {
            JSONObject(manifestFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf(String::isNotEmpty)?.let { return it }
            }
        } catch (_: Exception) {
            // Some providers expose the file name only in the URI.
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf(String::isNotEmpty)
            ?: "dictionary.dict.yaml"
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace('\\', '/').substringAfterLast('/')
            .takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "imported.dict.yaml"

    private fun <T> withImportedFile(uri: Uri, destination: File, consume: (File) -> T): T {
        val parent = checkNotNull(destination.parentFile)
        parent.mkdirs()
        val temporary = File(parent, ".${destination.name}.tmp")
        try {
            copyUriToFile(uri, temporary)
            return consume(temporary)
        } finally {
            temporary.delete()
        }
    }

    private fun replaceFile(source: File, destination: File) {
        // Both paths live in app-private storage. Rename atomically replaces the previous file.
        Os.rename(source.absolutePath, destination.absolutePath)
    }

    private class UserOperationException(message: String) : Exception(message)

    private companion object {
        const val MAX_MANIFEST_BYTES = 2L * 1024 * 1024
    }
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun formatRows(rows: Long): String = String.format(Locale.CHINA, "%,d", rows)

internal fun formatFileSize(bytes: Long): String {
    val (divisor, unit) = when {
        bytes >= 1L shl 30 -> (1L shl 30) to "GB"
        bytes >= 1L shl 20 -> (1L shl 20) to "MB"
        bytes >= 1L shl 10 -> (1L shl 10) to "KB"
        else -> return "$bytes B"
    }
    return String.format(Locale.CHINA, "%.1f %s", bytes.toDouble() / divisor, unit)
}
