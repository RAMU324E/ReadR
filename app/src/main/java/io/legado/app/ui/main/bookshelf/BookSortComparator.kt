package io.legado.app.ui.main.bookshelf

import io.legado.app.data.entities.Book
import io.legado.app.utils.cnCompare
import kotlin.math.max

internal fun bookSortComparator(mode: Int): Comparator<Book> = when (mode) {
    1 -> compareByDescending { it.latestChapterTime }
    2 -> Comparator { a, b -> a.name.cnCompare(b.name) }
    3 -> compareBy { it.order }
    // 综合排序 issue #3192
    4 -> compareByDescending { max(it.latestChapterTime, it.durChapterTime) }
    5 -> Comparator { a, b -> a.author.cnCompare(b.author) }
    else -> compareByDescending { it.durChapterTime }
}
