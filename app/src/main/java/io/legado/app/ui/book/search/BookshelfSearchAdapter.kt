package io.legado.app.ui.book.search

import android.content.Context
import android.view.ViewGroup
import io.legado.app.base.adapter.ItemViewHolder
import io.legado.app.base.adapter.RecyclerAdapter
import io.legado.app.data.entities.Book
import io.legado.app.databinding.ItemSearchBookshelfBinding
import io.legado.app.help.book.isLocal
import io.legado.app.lib.theme.UiStyleHelper
import io.legado.app.lib.theme.backgroundColor
import splitties.views.onLongClick

class BookshelfSearchAdapter(
    context: Context,
    private val callBack: CallBack
) : RecyclerAdapter<Book, ItemSearchBookshelfBinding>(context) {

    private val tonalSurfaceColor: Int by lazy {
        UiStyleHelper.tonalSurfaceColor(context.backgroundColor)
    }

    override fun getViewBinding(parent: ViewGroup): ItemSearchBookshelfBinding {
        return ItemSearchBookshelfBinding.inflate(inflater, parent, false)
    }

    override fun convert(
        holder: ItemViewHolder,
        binding: ItemSearchBookshelfBinding,
        item: Book,
        payloads: MutableList<Any>
    ) = binding.run {
        ivCover.load(item.getDisplayCover(), item.name, item.author, false, item.origin)
        tvName.text = item.name
        tvAuthor.text = item.author.ifBlank { "未知作者" }
        tvOriginTag.text = if (item.isLocal) "本地" else "网文"

        val total = item.totalChapterNum
        val progressText = if (total > 0) {
            val pct = ((item.durChapterIndex + 1) * 100 / total).coerceIn(0, 100)
            val title = item.durChapterTitle?.trim().orEmpty()
            if (title.isNotEmpty()) "已读 $pct% · $title" else "已读 $pct% · 第${item.durChapterIndex + 1}章"
        } else {
            item.durChapterTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "尚未开始阅读"
        }
        tvProgress.text = progressText
    }

    override fun registerListener(holder: ItemViewHolder, binding: ItemSearchBookshelfBinding) {
        binding.tvOriginTag.background = UiStyleHelper.createRoundedCardDrawable(
            tonalSurfaceColor,
            6f,
            withStroke = io.legado.app.help.config.AppConfig.isEInkMode
        )
        holder.itemView.setOnClickListener {
            getItem(holder.layoutPosition)?.let {
                callBack.openBook(it)
            }
        }
        holder.itemView.onLongClick {
            getItem(holder.layoutPosition)?.let {
                callBack.showBookInfo(it)
            }
        }
    }

    interface CallBack {
        fun openBook(book: Book)
        fun showBookInfo(book: Book)
    }
}
