package org.fcitx.fcitx5.android.plugin.yivacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryWorkflowTest {
    private val sources = listOf("a.dict.yaml", "b.dict.yaml")

    @Test
    fun firstImportAndAddingNewSourcesDoNotPrompt() {
        assertNull(replacementWarning(listOf("main.bin"), emptyList(), false))
        assertNull(replacementWarning(listOf("new.dict.yaml"), sources, true))
    }

    @Test
    fun replacingBinaryOrRemovingSourcesRequiresConfirmation() {
        val binary = listOf("main.BIN")
        assertTrue(replacementWarning(binary, sources, false)!!.contains("2 个词库源文件"))
        assertTrue(replacementWarning(binary, emptyList(), true)!!.contains("替换主词库"))
        assertTrue(replacementWarning(sources, emptyList(), true)!!.contains("预编译词库"))
    }

    @Test
    fun onlyOverlappingNamesAreListed() {
        val message = replacementWarning(listOf("new.dict.yaml", "b.dict.yaml"), sources, true)!!
        assertEquals("b.dict.yaml", message.substringAfterLast('\n'))
    }

    @Test
    fun partialSyncNeverReportsSuccess() {
        assertEquals(ResourceSync.Empty, emptyList<ResourceSync>().overallSync())
        for (status in listOf(ResourceSync.Unknown, ResourceSync.Pending, ResourceSync.Failed, ResourceSync.Synced)) {
            assertEquals(status, listOf(ResourceSync.Synced, status).overallSync())
        }
        assertEquals(ResourceSync.Failed, listOf(ResourceSync.Pending, ResourceSync.Failed).overallSync())
    }
}
