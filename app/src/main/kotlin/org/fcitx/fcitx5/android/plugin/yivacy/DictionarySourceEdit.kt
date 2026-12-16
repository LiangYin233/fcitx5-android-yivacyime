package org.fcitx.fcitx5.android.plugin.yivacy

import java.io.File
import java.io.IOException
import java.util.UUID

internal fun listDictionarySources(directory: File): List<File> =
    directory.listFiles()?.filter { it.isFile && it.name.endsWith(".dict.yaml", ignoreCase = true) }
        ?.sortedBy(File::getName).orEmpty()

/** Keeps prior source files available until the new local dictionary has been published. */
internal class DictionarySourceEdit(
    private val directory: File,
    private val replace: (source: File, destination: File) -> Unit,
) {
    private val prior = linkedMapOf<File, File?>()
    private val staging = File(directory, ".sources-${UUID.randomUUID()}")
    private var committed = false

    fun stageImport(name: String, copy: (File) -> Unit) {
        ensureStaging()
        val incoming = File(staging, "incoming")
        copy(incoming)
        val destination = File(directory, name)
        backUp(destination)
        replace(incoming, destination)
    }

    fun stageRemoval(names: List<String>) {
        require(names.isNotEmpty())
        val available = listDictionarySources(directory).associateBy(File::getName)
        val selected = names.distinct().map { name ->
            available[name] ?: throw IOException("找不到词库文件「$name」，请刷新列表后重试")
        }
        ensureStaging()
        selected.forEach(::backUp)
    }

    private fun ensureStaging() {
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("无法创建词库暂存目录")
    }

    private fun backUp(destination: File) {
        if (destination in prior) return
        val backup = if (destination.exists()) File(staging, destination.name) else null
        if (backup != null) replace(destination, backup)
        prior[destination] = backup
    }

    fun commit() {
        committed = true
    }

    fun finish() {
        if (!committed) {
            var failure: IOException? = null
            for ((destination, backup) in prior) {
                try {
                    if (backup != null) {
                        replace(backup, destination)
                    } else if (!destination.delete() && destination.exists()) {
                        throw IOException("无法移除 ${destination.name}")
                    }
                } catch (error: Exception) {
                    val rollback = failure ?: IOException("未能完全撤销词库变更；尚未恢复的备份已保留")
                    rollback.addSuppressed(error)
                    failure = rollback
                }
            }
            failure?.let { throw it }
        }
        staging.deleteRecursively()
    }
}
