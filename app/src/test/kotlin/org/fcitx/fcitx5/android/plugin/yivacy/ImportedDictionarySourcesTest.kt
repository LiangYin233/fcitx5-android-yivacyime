package org.fcitx.fcitx5.android.plugin.yivacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class ImportedDictionarySourcesTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun sources(directory: File) = ImportedDictionarySources(directory) { source, target ->
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    @Test
    fun failedImportRestoresThePriorFileEvenAfterMultipleSameNameReplacements() {
        val directory = temporary.newFolder()
        val existing = File(directory, "existing.dict.yaml").apply { writeText("old") }
        val added = File(directory, "added.dict.yaml")
        val sources = sources(directory)
        try {
            sources.stage(existing.name) { it.writeText("new") }
            sources.stage(existing.name) { it.writeText("newer") }
            sources.stage(added.name) { it.writeText("added") }
            sources.stage("failed.dict.yaml") { throw IOException("copy failed") }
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
        sources.stage(added.name) { it.writeText("added") }
        sources.finish()
        assertFalse(added.exists())
        assertEquals(emptyList<String>(), directory.list()?.toList())
    }

    @Test
    fun subsequentSyncFailureKeepsPublishedSources() {
        val directory = temporary.newFolder()
        val existing = File(directory, "existing.dict.yaml").apply { writeText("old") }
        val sources = sources(directory)
        sources.stage(existing.name) { it.writeText("published") }
        sources.commit()
        sources.finish()
        assertEquals("published", existing.readText())
        assertEquals(listOf(existing.name), directory.list()?.toList())
    }
}
