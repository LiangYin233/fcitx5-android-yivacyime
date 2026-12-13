package org.fcitx.fcitx5.android.plugin.yivacy

internal const val USER_DICT_PAGE_SIZE = 8

internal data class Page<T>(
    val pageIndex: Int = 0,
    val totalCount: Long = 0,
    val entries: List<T> = emptyList(),
) {
    val pageCount: Int
        get() = if (totalCount == 0L) 0 else ((totalCount - 1) / USER_DICT_PAGE_SIZE + 1).toInt()
}
