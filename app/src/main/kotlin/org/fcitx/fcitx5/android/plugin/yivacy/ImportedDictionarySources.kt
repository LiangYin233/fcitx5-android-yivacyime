package org.fcitx.fcitx5.android.plugin.yivacy

import java.io.File
import java.io.IOException
import java.util.UUID

/** Keeps prior source files available until the new local dictionary has been published. */
internal class ImportedDictionarySources(
    private val directory: File,
    private val replace: (source: File, destination: File) -> Unit,
) {
    private val prior = linkedMapOf<File, File?>()
    private val staging = File(directory, ".import-${UUID.randomUUID()}")
    private var committed = false

    fun stage(name: String, copy: (File) -> Unit) {
        if (!staging.isDirectory && !staging.mkdirs()) throw IOException("无法创建词库导入暂存目录")
        val incoming = File(staging, "incoming")
        copy(incoming)
        val destination = File(directory, name)
        if (destination !in prior) {
            val backup = if (destination.exists()) File(staging, "source-${prior.size}") else null
            if (backup != null) replace(destination, backup)
            prior[destination] = backup
        }
        replace(incoming, destination)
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
                    val rollback = failure ?: IOException("未能完全撤销词库导入；尚未恢复的备份已保留")
                    rollback.addSuppressed(error)
                    failure = rollback
                }
            }
            failure?.let { throw it }
        }
        staging.deleteRecursively()
    }
}
