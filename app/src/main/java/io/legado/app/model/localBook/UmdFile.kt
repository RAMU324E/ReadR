package io.legado.app.model.localBook

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.ParcelFileDescriptor
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookHelp
import io.legado.app.utils.DebugLog
import io.legado.app.utils.FileUtils
import io.legado.app.utils.printOnDebug
import me.ag2s.umdlib.domain.UmdBook
import me.ag2s.umdlib.umd.UmdReader
import okio.buffer
import okio.source
import java.io.File
import java.io.InputStream

class UmdFile(var book: Book) {
    companion object : BaseLocalBookParse {
        private var uFile: UmdFile? = null

        @Synchronized
        private fun getUFile(book: Book): UmdFile {
            if (uFile == null || uFile?.book?.bookUrl != book.bookUrl) {
                uFile = UmdFile(book)
                return uFile!!
            }
            uFile?.book = book
            return uFile!!
        }

        @Synchronized
        override fun getChapterList(book: Book): ArrayList<BookChapter> {
            return getUFile(book).getChapterList()
        }

        @Synchronized
        override fun getContent(book: Book, chapter: BookChapter): String? {
            return getUFile(book).getContent(chapter)
        }

        @Synchronized
        override fun getImage(
            book: Book,
            href: String
        ): InputStream? {
            return getUFile(book).getImage(href)
        }


        @Synchronized
        override fun upBookInfo(book: Book) {
            return getUFile(book).upBookInfo()
        }

        // Skip chapter blocks instead of inflating the entire book in UmdReader.
        fun extractCover(book: Book): Bitmap? {
            val descriptor = BookHelp.getBookPFD(book) ?: return null
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).source().buffer().use { input ->
                if (input.readIntLe() != 0xde9a9b89.toInt()) return null
                var marker = input.readByte().toInt()
                while (marker == '#'.code) {
                    val type = input.readShortLe().toInt()
                    input.skip(1) // flags
                    val size = input.readByte().toInt() and 0xff
                    require(size >= 5)
                    input.skip(size - 5L)
                    marker = input.readByte().toInt()
                    while (marker == '$'.code) {
                        input.skip(4) // block identifier
                        val length = input.readIntLe() - 9L
                        require(length >= 0)
                        if (type == 130) {
                            if (length > 16L * 1024 * 1024) return null
                            val bytes = input.readByteArray(length)
                            return LocalBook.decodeCover { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }
                        }
                        input.skip(length)
                        marker = input.readByte().toInt()
                    }
                }
                return null
            }
        }
    }


    private var umdBook: UmdBook? = null
        get() {
            if (field != null) {
                return field
            }
            field = readUmd()
            return field
        }

    init {
        upBookCover(true)
    }

    private fun readUmd(): UmdBook? {
        return LocalBook.getBookInputStream(book).use { UmdReader().read(it) }
    }

    private fun upBookCover(fastCheck: Boolean = false) {
        try {
            umdBook?.let {
                if (book.coverUrl.isNullOrEmpty()) {
                    book.coverUrl = LocalBook.getCoverPath(book)
                }
                if (fastCheck && File(book.coverUrl!!).exists()) {
                    return
                }
                FileUtils.writeBytes(book.coverUrl!!, it.cover.coverData)
            }
        } catch (e: Exception) {
            e.printOnDebug()
        }
    }

    private fun upBookInfo() {
        if (umdBook == null) {
            uFile = null
            book.intro = "书籍导入异常"
        } else {
            upBookCover()
            val hd = umdBook!!.header
            book.name = hd.title
            book.author = hd.author
            book.kind = hd.bookType
        }
    }

    private fun getContent(chapter: BookChapter): String? {
        return umdBook?.chapters?.getContentString(chapter.index)
    }

    private fun getChapterList(): ArrayList<BookChapter> {
        val chapterList = ArrayList<BookChapter>()
        umdBook?.chapters?.titles?.forEachIndexed { index, _ ->
            val title = umdBook!!.chapters.getTitle(index)
            val chapter = BookChapter()
            chapter.title = title
            chapter.index = index
            chapter.bookUrl = book.bookUrl
            chapter.url = index.toString()
            DebugLog.d(javaClass.name, chapter.url)
            chapterList.add(chapter)
        }
        return chapterList
    }

    private fun getImage(@Suppress("UNUSED_PARAMETER") href: String): InputStream? {
        return null
    }

}
