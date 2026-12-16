package org.fcitx.fcitx5.android.plugin.yivacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class DictionarySourceEditTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun sources(directory: File) = DictionarySourceEdit(directory, ::move)

    private fun move(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    @Test
    fun failedImportRestoresThePriorFileEvenAfterMultipleSameNameReplacements() {
        val directory = temporary.newFolder()
        val existing = File(directory, "existing.dict.yaml").apply { writeText("old") }
        val added = File(directory, "added.dict.yaml")
        val sources = sources(directory)
        try {
            sources.stageImport(existing.name) { it.writeText("new") }
            sources.stageImport(existing.name) { it.writeText("newer") }
            sources.stageImport(added.name) { it.writeText("added") }
            sources.stageImport("failed.dict.yaml") { throw IOException("copy failed") }
            error("copy should have failed")
        } catch (_: IOException) {
            sources.finish()
        }
        assertEquals("old", existing.readText())
        assertFalse(added.exists())
        assertEquals(listOf(existing.name), directory.list()?.toList())
    }

    @Test
    fun failedCompileResultRollsBackWhenPublicationWasNotMarked() {
        val directory = temporary.newFolder()
        val added = File(directory, "added.dict.yaml")
        val sources = sources(directory)
        sources.stageImport(added.name) { it.writeText("added") }
        sources.finish()
        assertFalse(added.exists())
        assertEquals(emptyList<String>(), directory.list()?.toList())
    }

    @Test
    fun subsequentSyncFailureKeepsPublishedSources() {
        val directory = temporary.newFolder()
        val existing = File(directory, "existing.dict.yaml").apply { writeText("old") }
        val sources = sources(directory)
        sources.stageImport(existing.name) { it.writeText("published") }
        sources.commit()
        sources.finish()
        assertEquals("published", existing.readText())
        assertEquals(listOf(existing.name), directory.list()?.toList())
    }

    @Test
    fun removalValidatesEveryNameBeforeStagingAnything() {
        val directory = temporary.newFolder()
        val kept = File(directory, "kept.dict.yaml").apply { writeText("词库") }
        val sources = sources(directory)
        try {
            assertThrows(IOException::class.java) {
                sources.stageRemoval(listOf(kept.name, "missing.dict.yaml"))
            }
            assertEquals(listOf(kept.name), directory.list()?.toList())
        } finally {
            sources.finish()
        }
        assertEquals("词库", kept.readText())
    }

    @Test
    fun partialRemovalRollsBackIfCompilationOrPublicationDoesNotComplete() {
        val directory = temporary.newFolder()
        val first = File(directory, "first.dict.yaml").apply { writeText("第一") }
        val second = File(directory, "second.dict.yaml").apply { writeText("第二") }
        val kept = File(directory, "kept.dict.yaml").apply { writeText("保留") }
        val sources = sources(directory)
        try {
            sources.stageRemoval(listOf(first.name, second.name))
            assertEquals(listOf(kept), listDictionarySources(directory))
        } finally {
            sources.finish()
        }
        assertEquals(listOf(first, kept, second), listDictionarySources(directory))
        assertEquals("第一", first.readText())
        assertEquals("第二", second.readText())
    }

    @Test
    fun partialStagingFailureRollsBackCompletedRenames() {
        val directory = temporary.newFolder()
        val first = File(directory, "first.dict.yaml").apply { writeText("第一") }
        val second = File(directory, "second.dict.yaml").apply { writeText("第二") }
        val sources = DictionarySourceEdit(directory) { from, to ->
            if (from == second) throw IOException("rename failed")
            move(from, to)
        }
        try {
            assertThrows(IOException::class.java) { sources.stageRemoval(listOf(first.name, second.name)) }
        } finally {
            sources.finish()
        }
        assertEquals(listOf(first, second), listDictionarySources(directory))
        assertEquals("第一", first.readText())
        assertEquals("第二", second.readText())
    }

    @Test
    fun committingOnlySelectedSourcesPreservesTheRest() {
        val directory = temporary.newFolder()
        val removed = File(directory, "removed.dict.yaml").apply { writeText("移除") }
        val kept = File(directory, "kept.dict.yaml").apply { writeText("保留") }
        val sources = sources(directory)
        try {
            sources.stageRemoval(listOf(removed.name))
            sources.commit()
        } finally {
            sources.finish()
        }
        assertEquals(listOf(kept.name), directory.list()?.toList())
        assertEquals("保留", kept.readText())
    }

    @Test
    fun committedRemovalDoesNotRollBackEvenWithoutSync() {
        val directory = temporary.newFolder()
        val first = File(directory, "first.dict.yaml").apply { writeText("第一") }
        val second = File(directory, "second.dict.yaml").apply { writeText("第二") }
        val userDb = File(directory, "user.db").apply { writeText("学习记录") }
        val sources = sources(directory)
        try {
            sources.stageRemoval(listOf(first.name, second.name))
            assertEquals(emptyList<File>(), listDictionarySources(directory))
            sources.commit()
        } finally {
            sources.finish()
        }
        assertEquals(listOf(userDb.name), directory.list()?.toList())
        assertEquals("学习记录", userDb.readText())
    }
}
