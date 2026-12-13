package org.fcitx.fcitx5.android.plugin.yivacy

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal fun writeFileToUri(resolver: ContentResolver, source: File, target: Uri) {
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

internal fun copyUriToFile(resolver: ContentResolver, uri: Uri, destination: File) {
    val input = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")
    input.use { source ->
        destination.outputStream().use { sink -> source.copyTo(sink, IO_BUFFER_SIZE) }
    }
}

internal fun queryDisplayName(resolver: ContentResolver, uri: Uri): String {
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

internal fun sanitizeFileName(raw: String): String =
    raw.replace('\\', '/').substringAfterLast('/')
        .takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "imported.dict.yaml"

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal class DictionaryOperationException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal fun requireOkJson(raw: String?, failureMessage: String): JSONObject {
    if (raw == null) throw DictionaryOperationException("$failureMessage：未返回结果")
    val result = try {
        JSONObject(raw)
    } catch (error: JSONException) {
        throw DictionaryOperationException("$failureMessage：无法解析结果", error)
    }
    if (!result.optBoolean("ok")) {
        val detail = buildString {
            append(result.optString("error", failureMessage))
            result.optJSONArray("diagnostics").objects().forEach {
                append("\n• ${it.optString("file")} 第 ${it.optInt("line")} 行：${it.optString("message")}")
            }
        }
        throw DictionaryOperationException(detail)
    }
    return result
}
