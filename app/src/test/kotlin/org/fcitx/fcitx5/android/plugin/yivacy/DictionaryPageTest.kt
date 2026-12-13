package org.fcitx.fcitx5.android.plugin.yivacy

import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryPageTest {
    @Test
    fun pageCountRoundsUpAndTreatsEmptyResultsAsZeroPages() {
        for (count in 0..97) {
            val expected = (0 until count).toList().chunked(USER_DICT_PAGE_SIZE)
            assertEquals(expected.size, Page<Int>(totalCount = count.toLong()).pageCount)
        }
    }
}
