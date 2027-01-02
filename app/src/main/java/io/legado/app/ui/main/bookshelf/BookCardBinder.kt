package io.legado.app.ui.main.bookshelf

import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ItemBookshelfGridBinding
import io.legado.app.databinding.ItemBookshelfListBinding
import io.legado.app.help.book.isLocal
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.anima.RotateLoading
import io.legado.app.ui.widget.image.CoverImageView
import io.legado.app.ui.widget.text.BadgeView
import io.legado.app.utils.invisible
import io.legado.app.utils.toTimeAgo

internal class BookCardBinder(private val isUpdate: (String) -> Boolean) {

    fun bindGrid(binding: ItemBookshelfGridBinding, book: Book, payloads: List<Any>) = with(binding) {
        if (payloads.isEmpty()) {
            tvName.text = book.name
            ivCover.bindCover(book)
            bindProgress(book)
        } else {
            payloads.forEachKey { key ->
                when (key) {
                    "name" -> tvName.text = book.name
                    "cover" -> ivCover.bindCover(book)
                    "refresh" -> bindProgress(book)
                }
            }
        }
    }

    fun bindList(
        binding: ItemBookshelfListBinding,
        book: Book,
        payloads: List<Any>,
        fragment: Fragment? = null,
        lifecycle: Lifecycle? = null,
        bindUpdateTime: Boolean = false
    ): Unit = with(binding) {
        if (payloads.isEmpty()) {
            tvName.text = book.name
            tvAuthor.text = book.author
            tvRead.text = book.durChapterTitle
            tvLast.text = book.latestChapterTitle
            ivCover.bindCover(book)
            bindRefresh(book, bvUnread, rlLoading, grid = false)
            if (bindUpdateTime) bindLastUpdateTime(book)
        } else {
            payloads.forEachKey { key ->
                when (key) {
                    "name" -> tvName.text = book.name
                    "author" -> tvAuthor.text = book.author
                    "dur" -> tvRead.text = book.durChapterTitle
                    "last" -> tvLast.text = book.latestChapterTitle
                    "cover" -> ivCover.bindCover(book, fragment, lifecycle)
                    "refresh" -> bindRefresh(book, bvUnread, rlLoading, grid = false)
                    "lastUpdateTime" -> if (bindUpdateTime) bindLastUpdateTime(book)
                }
            }
        }
    }

    private inline fun List<Any>.forEachKey(bind: (String) -> Unit) {
        for (payload in this) {
            for (key in (payload as Bundle).keySet()) bind(key)
        }
    }

    private fun CoverImageView.bindCover(book: Book, fragment: Fragment? = null, lifecycle: Lifecycle? = null) {
        load(book.getDisplayCover(), book.name, book.author, false, book.origin, fragment, lifecycle)
    }

    private fun ItemBookshelfGridBinding.bindProgress(book: Book) {
        val total = book.totalChapterNum
        val pct = if (total > 0) {
            ((book.durChapterIndex + 1) * 100 / total).coerceIn(0, 100)
        } else {
            0
        }
        pbReadProgress.progress = pct
        tvProgress.text = "$pct%"
        bindRefresh(book, bvUnread, rlLoading, grid = true)
    }

    private fun bindRefresh(book: Book, badge: BadgeView, loading: RotateLoading, grid: Boolean) {
        if (!book.isLocal && isUpdate(book.bookUrl)) {
            badge.invisible()
            loading.visible()
        } else {
            if (grid) loading.inVisible() else loading.gone()
            if (AppConfig.showUnread) {
                badge.setHighlight(book.lastCheckCount > 0)
                badge.setBadgeCount(book.getUnreadChapterNum())
            } else {
                badge.invisible()
            }
        }
    }

    private fun ItemBookshelfListBinding.bindLastUpdateTime(book: Book) {
        if (AppConfig.showLastUpdateTime && !book.isLocal) {
            val time = book.latestChapterTime.toTimeAgo()
            if (tvLastUpdateTime.text != time) {
                tvLastUpdateTime.text = time
            }
        } else {
            tvLastUpdateTime.text = ""
        }
    }
}
