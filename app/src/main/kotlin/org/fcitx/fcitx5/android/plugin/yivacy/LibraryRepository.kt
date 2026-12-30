package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.system.Os
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

internal const val DICTIONARY_NAME = "dictionary.bin"
internal const val OCTAGRAM_NAME = "octagram.gram"

internal data class DictionaryEntry(val fileName: String, val name: String, val rows: Long?, val bytes: Long)
internal data class OctagramModel(val name: String, val bytes: Long)

internal data class LibraryState(
    val dictionaries: List<DictionaryEntry>,
    val directBin: DictionaryEntry?,
    val totalRows: Long?,
    val hasCompiledBin: Boolean,
    val octagram: OctagramModel?,
    val authorized: Boolean,
    val syncStatus: ResourceSync,
    val engineVersion: String,
    val userDictionary: UserDictionaryState,
)

internal enum class ResourceSync(val label: String) {
    Empty("尚未导入词库或模型"),
    Unknown("同步状态未确认"),
    Pending("本地已保存，等待同步"),
    Failed("同步失败，本地文件已保存"),
    Synced("上次同步成功"),
}

internal fun Collection<ResourceSync>.overallSync(): ResourceSync = when {
    isEmpty() -> ResourceSync.Empty
    ResourceSync.Failed in this -> ResourceSync.Failed
    ResourceSync.Pending in this -> ResourceSync.Pending
    ResourceSync.Unknown in this -> ResourceSync.Unknown
    else -> ResourceSync.Synced
}

internal fun replacementWarning(
    names: List<String>,
    sources: List<String>,
    hasDirectBin: Boolean,
): String? {
    if (names.singleOrNull()?.endsWith(".bin", true) == true) {
        if (sources.isEmpty() && !hasDirectBin) return null
        val removal = if (sources.isEmpty()) "" else "并删除插件内的 ${sources.size} 个词库源文件"
        return "导入「${names.single()}」将替换主词库$removal。用户词典和智能调频数据将保留。"
    }
    val conflicts = names.intersect(sources.toSet())
    if (conflicts.isNotEmpty()) {
        return "以下同名源文件将被替换，并重新生成主词库。\n\n" + conflicts.joinToString("\n")
    }
    if (sources.isEmpty() && hasDirectBin) {
        return "将使用所选源文件生成主词库，替换当前预编译词库。用户词典将保留。"
    }
    return null
}

internal sealed interface Notice {
    data class Replace(val uris: List<Uri>, val message: String) : Notice
    data class SyncFailed(val message: String, val detail: String, val retry: (() -> Notice)? = null) : Notice
    data class Toast(val message: String) : Notice
    data class Error(val title: String, val detail: String, val summary: String? = null) : Notice
    data class NeedsAuthorization(val message: String) : Notice
    data class Exported(val fileName: String, val target: String) : Notice
    data object WrongDirectory : Notice
}

internal class LibraryRepository(private val context: Context, private val report: (String) -> Unit) {
    private val dictsDir = File(context.filesDir, "dicts")
    private val buildDir = File(context.filesDir, "build")
    private val dictBin = File(buildDir, DICTIONARY_NAME)
    private val manifestFile = File(buildDir, "manifest.json")
    private val octagramFile = File(context.filesDir, OCTAGRAM_NAME)
    val userDictionary = UserDictionaryStore(context)
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var cachedEngineVersion: String? = null

    private val resources get() = listOf(dictBin, octagramFile).filter(File::isFile)

    private fun status(file: File) = ResourceSync.valueOf(
        prefs.getString("sync.${file.name}", ResourceSync.Unknown.name)!!
    )

    private fun mark(file: File, state: ResourceSync) {
        prefs.edit { putString("sync.${file.name}", state.name) }
    }

    fun readState(pullRemoteUserDb: Boolean, query: UserDictionaryQuery): LibraryState {
        val manifest = readManifest()
        val entries = manifest?.optJSONArray("files").objects().associateBy { it.optString("file") }
        val dictionaries = listDictionarySources(dictsDir).map { file ->
            val entry = entries[file.name]
            DictionaryEntry(
                file.name,
                entry?.optString("name")?.takeIf(String::isNotEmpty) ?: file.name,
                entry?.optLong("rows", -1)?.takeIf { it >= 0 },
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
        val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context)
        if (pullRemoteUserDb) {
            userDictionary.refresh(treeUri)
        }
        return LibraryState(
            dictionaries = dictionaries,
            directBin = directBin,
            totalRows = manifest?.optLong("total_rows"),
            hasCompiledBin = hasCompiledBin,
            octagram = octagram,
            authorized = treeUri != null,
            syncStatus = resources.map(::status).overallSync(),
            engineVersion = readEngineVersion(),
            userDictionary = userDictionary.read(query),
        )
    }

    private fun readEngineVersion(): String {
        cachedEngineVersion?.let { return it }
        return try {
            val json = requireOkJson(YivacyDictCompiler.engineVersion(), "读取引擎版本失败")
            json.optString("version", "—").takeIf(String::isNotEmpty) ?: "—"
        } catch (_: Throwable) {
            "—"
        }.also { cachedEngineVersion = it }
    }

    suspend fun importDictionaries(uris: List<Uri>, confirmed: Boolean): Notice {
        val names = uris.map { sanitizeFileName(queryDisplayName(resolver, it)) }
        val unsupported = names.firstOrNull { !it.endsWith(".dict.yaml", true) && !it.endsWith(".bin", true) }
        if (unsupported != null) {
            return Notice.Error("不支持的文件格式", "文件「$unsupported」不是 .dict.yaml 词典或 .bin 二进制词库文件。")
        }
        val binary = names.any { it.endsWith(".bin", true) }
        if (binary && uris.size != 1) {
            return Notice.Error("选择方式无效", "预编译的 .bin 词库一次只能导入单个文件。多选合并时，请全部选择 .dict.yaml 文件。")
        }
        if (names.distinct().size != names.size) {
            return Notice.Error("存在同名文件", "请将同名词库改为不同文件名后重新选择。")
        }
        if (!confirmed) {
            val sources = listDictionarySources(dictsDir).map(File::getName)
            val warning = replacementWarning(names, sources, dictBin.isFile && prefs.contains("direct_bin_name"))
            if (warning != null) return Notice.Replace(uris, warning)
        }
        if (binary) {
            report("正在校验预编译词库…")
            return importDirectBin(uris.single(), names.single())
        }

        return withSourceEdit { sources ->
            uris.zip(names).forEachIndexed { index, (uri, name) ->
                report("正在读取词库文件 ${index + 1} / ${names.size}…")
                sources.stageImport(name) { temporary -> copyUriToFile(resolver, uri, temporary) }
            }
            compile("词库已导入并编译完成", sources::commit)
        }
    }

    private suspend fun withSourceEdit(action: suspend (DictionarySourceEdit) -> Notice): Notice {
        val sources = DictionarySourceEdit(dictsDir, ::replaceFile)
        var failure: Throwable? = null
        try {
            return action(sources)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try {
                sources.finish()
            } catch (cleanupError: Exception) {
                failure?.let(cleanupError::addSuppressed)
                throw cleanupError
            }
        }
    }

    private fun importDirectBin(uri: Uri, name: String): Notice =
        withImportedFile(uri, dictBin) { temporary ->
            val rows = YivacyDictCompiler.validateBin(temporary)
            if (rows < 0) {
                return@withImportedFile Notice.Error("词库校验失败", "「$name」不是有效的字在 dictionary.bin 词库文件。")
            }
            replaceFile(temporary, dictBin)
            listDictionarySources(dictsDir).forEach { it.delete() }
            manifestFile.delete()
            prefs.edit().putString("direct_bin_name", name).putLong("direct_bin_rows", rows).apply()
            sync(dictBin, "已导入词库（${formatRows(rows)} 条）")
        }

    fun importOctagram(uri: Uri): Notice {
        val name = sanitizeFileName(queryDisplayName(resolver, uri))
        if (!name.endsWith(".gram", true)) {
            return Notice.Error("不支持的模型文件", "请选择 .gram 格式的 Octagram 搭配模型。")
        }
        return withImportedFile(uri, octagramFile) { temporary ->
            if (temporary.length() == 0L) {
                return@withImportedFile Notice.Error("导入失败", "选择的模型文件为空。")
            }
            if (!YivacyDictCompiler.validateOctagram(temporary)) {
                return@withImportedFile Notice.Error("导入失败", "无法读取 Octagram 模型，请检查文件是否完整且符合 Rime::Grammar/1.0 格式。")
            }
            replaceFile(temporary, octagramFile)
            prefs.edit().putString("octagram_name", name).apply()
            sync(octagramFile, "Octagram 模型已导入")
        }
    }

    suspend fun compile(successMessage: String, onLocalPublish: () -> Unit = {}): Notice = withContext(NonCancellable) {
        // Keep the operation serialized even if the activity closes while the compiler is running.
        val staging = File(buildDir, ".compile-${UUID.randomUUID()}.tmp")
        buildDir.mkdirs()
        if (!staging.mkdir()) throw IOException("无法创建词库编译暂存目录")
        try {
            val stagedBin = File(staging, DICTIONARY_NAME)
            val stagedManifest = File(staging, manifestFile.name)
            // The worker can be terminated by the native allocator before returning a result.
            report("正在解析词条并编译词库…")
            val raw = compileDictionaryInService(context, dictsDir, stagedBin, stagedManifest)
            val result = try {
                requireOkJson(raw, "词库编译失败")
            } catch (error: DictionaryOperationException) {
                return@withContext Notice.Error("词库编译失败", error.message ?: "词库编译失败")
            }
            report("正在保存词库和清单…")
            replaceFile(stagedBin, dictBin)
            mark(dictBin, ResourceSync.Pending)
            // The local bin now contains these sources; SAF failure must not roll them back.
            onLocalPublish()
            clearDirectBinMeta()
            try {
                replaceFile(stagedManifest, manifestFile)
            } catch (error: Exception) {
                Log.e("YivacyPlugin", "词库清单发布失败", error)
                return@withContext Notice.Error(
                    "词库清单发布失败",
                    "$successMessage，但本地清单未能更新，尚未同步到 Fcitx5。\n\n${error.message}",
                )
            }
            sync(dictBin, "$successMessage（共 ${formatRows(result.optLong("total_rows"))} 条）")
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun removeDictionaries(fileNames: List<String>): Notice = withSourceEdit { sources ->
        sources.stageRemoval(fileNames)
        // An empty image also replaces the Fcitx5 cache if authorization is granted later.
        compile("词库已移除并重新生成", sources::commit)
    }

    fun clearCompiledDictionary(): Notice {
        deleteRemote(DICTIONARY_NAME)
        deleteLocal(dictBin)
        deleteLocal(manifestFile)
        clearDirectBinMeta()
        return Notice.Toast("预编译词库已清空")
    }

    fun removeOctagram(): Notice {
        deleteRemote(OCTAGRAM_NAME)
        deleteLocal(octagramFile)
        prefs.edit().remove("octagram_name").apply()
        return Notice.Toast("Octagram 模型已移除")
    }

    fun authorizeAndSync(data: Intent): Notice {
        val treeUri = data.data ?: return Notice.Error("授权失败", "未返回所选目录的 URI")
        if (!FcitxSyncHelper.isFcitxTree(context, treeUri)) return Notice.WrongDirectory

        try {
            FcitxSyncHelper.takePersistablePermission(context, treeUri)
        } catch (error: Exception) {
            return Notice.Error("授权失败", "无法保存目录访问权限：${error.message}")
        }
        return syncResources(treeUri, resources, true)
    }

    fun retrySync(): Notice {
        val tree = FcitxSyncHelper.getAuthorizedTreeUri(context)
            ?: return Notice.NeedsAuthorization("请先授权，再同步本地文件")
        val files = resources
        val waiting = files.filter { status(it) == ResourceSync.Failed || status(it) == ResourceSync.Pending }
        return syncResources(tree, waiting.ifEmpty { files.filter { status(it) == ResourceSync.Unknown } }, true)
    }

    private fun syncResources(tree: Uri, files: List<File>, includeUserData: Boolean): Notice {
        files.forEach { mark(it, ResourceSync.Pending) }
        try {
            val remote = FcitxSyncHelper.dataFiles(context, tree)
            for (file in files) {
                report("正在同步 ${file.name}…")
                remote.sync(file)
                mark(file, ResourceSync.Synced)
            }
            if (includeUserData) {
                report("正在检查本地用户词典…")
                val merged = userDictionary.syncLocalUserDbOnAuthorize(remote)
                if (files.isEmpty() && !merged) return Notice.Toast("已连接 Fcitx5 数据目录")
            }
            return Notice.Toast("已同步到 Fcitx5，切回输入框即可生效")
        } catch (error: Exception) {
            val failed = files.firstOrNull { status(it) == ResourceSync.Pending }
            if (failed != null) mark(failed, ResourceSync.Failed)
            Log.e("YivacyPlugin", "同步失败", error)
            return Notice.SyncFailed("${failed?.name ?: "本地用户词典"} 未能同步，本地数据已保留。请重试或重新授权。", error.toString())
        }
    }

    fun export(target: Uri, fileName: String): Notice {
        val source = if (fileName == DICTIONARY_NAME) dictBin else octagramFile
        if (!source.isFile) return Notice.Error("无法导出", "尚未生成可导出的文件：$fileName")
        writeFileToUri(resolver, source, target)
        return Notice.Exported(fileName, target.path?.removePrefix("/document/") ?: target.toString())
    }

    private fun sync(localFile: File, message: String): Notice {
        mark(localFile, ResourceSync.Pending)
        val tree = FcitxSyncHelper.getAuthorizedTreeUri(context) ?: return Notice.NeedsAuthorization(message)
        val result = syncResources(tree, listOf(localFile), false)
        return if (result is Notice.Toast) Notice.Toast("$message，${result.message}") else result
    }

    private fun deleteRemote(fileName: String) {
        val treeUri = FcitxSyncHelper.getAuthorizedTreeUri(context) ?: return
        FcitxSyncHelper.dataFiles(context, treeUri).delete(fileName)
    }

    private fun deleteLocal(file: File) {
        if (!file.delete() && file.exists()) {
            throw IOException("无法删除本地文件：${file.name}")
        }
    }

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

    private fun withImportedFile(uri: Uri, destination: File, consume: (File) -> Notice): Notice {
        val parent = checkNotNull(destination.parentFile)
        parent.mkdirs()
        val temporary = File(parent, ".${destination.name}.tmp")
        try {
            copyUriToFile(resolver, uri, temporary)
            return consume(temporary)
        } finally {
            temporary.delete()
        }
    }

    private fun replaceFile(source: File, destination: File) {
        // Both paths live in app-private storage. Rename atomically replaces the previous file.
        Os.rename(source.absolutePath, destination.absolutePath)
    }

    private companion object {
        const val MAX_MANIFEST_BYTES = 2L * 1024 * 1024
    }
}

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
