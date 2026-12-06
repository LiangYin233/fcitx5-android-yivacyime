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

internal data class DictionaryEntry(val fileName: String, val name: String, val rows: Long, val bytes: Long)
internal data class OctagramModel(val name: String, val bytes: Long)

internal data class LibraryState(
    val dictionaries: List<DictionaryEntry>,
    val directBin: DictionaryEntry?,
    val totalRows: Long?,
    val hasCompiledBin: Boolean,
    val octagram: OctagramModel?,
    val authorized: Boolean,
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
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun readState(): LibraryState {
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
        return LibraryState(
            dictionaries, directBin, manifest?.optLong("total_rows"), hasCompiledBin, octagram,
            FcitxSyncHelper.getAuthorizedTreeUri(context) != null,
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

    fun authorizeAndSync(data: Intent): Notice {
        val treeUri = data.data ?: return Notice.Error("授权失败", "未返回所选目录的 URI")
        if (!FcitxSyncHelper.isFcitxTree(context, treeUri)) return Notice.WrongDirectory

        try {
            FcitxSyncHelper.takePersistablePermission(context, treeUri)
        } catch (error: Exception) {
            return Notice.Error("授权失败", "无法保存目录访问权限：${error.message}")
        }
        val pending = listOf(dictBin, octagramFile).filter(File::isFile)
        if (pending.isEmpty()) return Notice.Toast("已授权 Fcitx5 数据目录")
        pending.forEach { FcitxSyncHelper.syncFileToFcitx(context, treeUri, it) }
        return Notice.Toast("已同步到 Fcitx5，切回输入框即可生效")
    }

    fun export(target: Uri, fileName: String): Notice {
        val source = if (fileName == DICTIONARY_NAME) dictBin else octagramFile
        if (!source.isFile) return Notice.Error("无法导出", "尚未生成可导出的文件：$fileName")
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
        return Notice.Exported(fileName, target.path?.removePrefix("/document/") ?: target.toString())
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
            manifestFile.inputStream().use { input ->
                val bytes = ByteArray(length.toInt())
                var offset = 0
                while (offset < bytes.size) {
                    val read = input.read(bytes, offset, bytes.size - offset)
                    if (read < 0) break
                    offset += read
                }
                JSONObject(String(bytes, 0, offset, Charsets.UTF_8))
            }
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
            val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
            input.use { source -> temporary.outputStream().use { source.copyTo(it, IO_BUFFER_SIZE) } }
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
