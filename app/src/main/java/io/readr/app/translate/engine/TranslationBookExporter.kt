package io.readr.app.translate.engine

import io.legado.app.constant.AppPattern
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookContent
import io.legado.app.help.book.isEpub
import io.legado.app.help.book.isMobi
import io.legado.app.help.book.isPdf
import io.legado.app.help.book.isUmd
import io.legado.app.model.ImageProvider
import io.legado.app.model.localBook.EpubFile
import io.legado.app.model.localBook.MobiFile
import io.legado.app.model.localBook.PdfFile
import io.legado.app.model.localBook.UmdFile
import io.legado.app.utils.FileDoc
import io.legado.app.utils.createFileIfNotExist
import io.legado.app.utils.openOutputStream
import io.readr.app.translate.TranslateExportOptions
import io.readr.app.translate.model.ComposedChapter
import io.readr.app.translate.model.TranslationComposer
import io.readr.app.translate.model.TranslationModes
import io.readr.app.translate.store.TranslationStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.ag2s.epublib.domain.Author
import me.ag2s.epublib.domain.Date
import me.ag2s.epublib.domain.EpubBook
import me.ag2s.epublib.domain.Resource
import me.ag2s.epublib.epub.EpubWriter
import java.io.File
import java.io.OutputStream

internal suspend fun loadExportImage(book: Book, src: String): ByteArray? = try {
    when {
        book.isEpub -> EpubFile.getImage(book, src)?.use { it.readBytes() }
        book.isPdf -> PdfFile.getImage(book, src)?.use { it.readBytes() }
        book.isMobi -> MobiFile.getImage(book, src)?.use { it.readBytes() }
        book.isUmd -> UmdFile.getImage(book, src)?.use { it.readBytes() }
        else -> ImageProvider.cacheImage(book, src, appDb.bookSourceDao.getBookSource(book.origin))
            .takeIf { it.isFile && it.length() > 0L }?.readBytes()
    }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

class TranslationBookExporter(
    private val store: TranslationStore,
    private val source: suspend (Book, BookChapter) -> BookContent = ::loadSource,
    private val imageLoader: suspend (Book, String) -> ByteArray? = ::loadExportImage,
) {
    private data class ImgSpan(val start: Int, val end: Int, val src: String)

    suspend fun export(book: Book, exportDirPath: String, options: TranslateExportOptions): String {
        val format = options.format.lowercase()
        require(format == "txt" || format == "epub") { "Expected txt or epub" }
        val suffix = if (options.bilingual) "bilingual" else "translated"
        val name = book.name.replace(AppPattern.fileNameRegex2, "").take(65)
        val file = FileDoc.fromDir(exportDirPath).createFileIfNotExist("$name-$suffix.$format")
        file.openOutputStream().getOrThrow().buffered().use {
            write(book, appDb.bookChapterDao.getChapterList(book.bookUrl), options, it)
        }
        return file.toString()
    }

    internal suspend fun write(
        book: Book, chapters: List<BookChapter>, options: TranslateExportOptions, out: OutputStream,
    ) {
        val folder = book.getFolderName()
        val included = if (options.onlyTranslatedChapters) {
            val translated = store.listTranslatedChapterIndices(folder)
            chapters.filter { it.index in translated }
        } else chapters
        require(included.isNotEmpty()) { "No chapters to export" }
        val mode = if (options.bilingual) TranslationModes.MODE_BILINGUAL else TranslationModes.MODE_REPLACE
        suspend fun compose(chapter: BookChapter): ComposedChapter {
            currentCoroutineContext().ensureActive()
            return TranslationComposer.compose(chapter.title, source(book, chapter),
                store.getChapter(folder, chapter.index), mode)
        }
        if (options.format.equals("txt", true)) {
            val writer = out.bufferedWriter(Charsets.UTF_8)
            writer.appendLine(book.name).appendLine(book.getRealAuthor())
            for (chapter in included) {
                val result = compose(chapter)
                writer.appendLine().appendLine(result.displayTitle).appendLine()
                for (line in result.content.textList) {
                    val matcher = AppPattern.imgPattern.matcher(line)
                    if (matcher.find()) {
                        val stripped = matcher.replaceAll("")
                        if (stripped.isNotBlank()) writer.appendLine(stripped)
                    } else {
                        writer.appendLine(line)
                    }
                }
                for (note in result.content.footnoteList.flatten()) writer.appendLine("[${note.label}] ${note.content}")
            }
            writer.flush()
            return
        }
        val epub = EpubBook()
        epub.version = "3.0"
        with(epub.metadata) {
            titles.add(book.name)
            authors.add(Author(book.getRealAuthor()))
            book.getDisplayIntro()?.let { descriptions.add(it) }
            book.kind?.let { subjects.add(it) }
            dates.add(Date())
            publishers.add("ReadR")
            language = "und"
        }
        book.getDisplayCover()?.let { path ->
            val cover = File(path.removePrefix("file://"))
            if (cover.isFile) epub.coverImage = Resource(cover.readBytes(), "cover.${cover.extension.ifEmpty { "jpg" }}")
        }
        val css = """
            p { line-height: 1.6; white-space: pre-wrap; }
            img { max-width: 100%; height: auto; }
            .illust { text-align: center; text-indent: 0; white-space: normal; }
            .orig { color: #777; font-size: 0.88em; }
            .trans { color: inherit; }
            .fn-note { font-size: 0.85em; margin-top: 1em; white-space: pre-wrap; }
        """.trimIndent()
        epub.resources.add(Resource(css.toByteArray(), "css/style.css"))
        val imageHrefs = LinkedHashMap<String, String>()
        suspend fun resolveImageHref(src: String): String {
            imageHrefs[src]?.let { return it }
            currentCoroutineContext().ensureActive()
            val bytes = imageLoader(book, src)?.takeIf { it.isNotEmpty() }
            val href = if (bytes == null) "" else {
                val path = "images/img-${imageHrefs.count { it.value.isNotEmpty() } + 1}.${detectImageExt(src, bytes)}"
                epub.resources.add(Resource(bytes, path))
                path
            }
            imageHrefs[src] = href
            return href
        }
        for (chapter in included) {
            val result = compose(chapter)
            epub.addSection(result.displayTitle, Resource(xhtml(result, ::resolveImageHref).toByteArray(), "chapter-${chapter.index}.xhtml"))
        }
        EpubWriter().write(epub, out)
    }

    private fun detectImageExt(src: String, bytes: ByteArray): String {
        if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()) return "png"
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "jpg"
        if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) == "GIF8") return "gif"
        if (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") return "webp"
        if (String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8).contains("<svg", ignoreCase = true)) return "svg"
        return when (val ext = src.substringBefore('?').substringBefore('#').substringAfterLast('.', "").lowercase()) {
            "jpeg" -> "jpg"
            "png", "jpg", "gif", "webp", "svg" -> ext
            else -> "jpg"
        }
    }

    private fun String.xml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private suspend fun xhtml(chapter: ComposedChapter, resolveImageHref: suspend (String) -> String) = buildString {
        val title = chapter.displayTitle.xml()
        append("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">""")
        append("""<head><title>$title</title><link rel="stylesheet" href="css/style.css"/></head><body><h1>$title</h1>""")
        val notes = StringBuilder()
        var k = 0
        val content = chapter.content
        for ((i, line) in content.textList.withIndex()) {
            val imgs = LinkedHashMap<Int, Pair<ImgSpan, String>>()
            val matcher = AppPattern.imgPattern.matcher(line)
            while (matcher.find()) {
                val src = matcher.group(1)?.trim().orEmpty()
                imgs[matcher.start()] = ImgSpan(matcher.start(), matcher.end(), src) to resolveImageHref(src)
            }
            val pureImageLine = imgs.isNotEmpty() && AppPattern.imgPattern.matcher(line).replaceAll("").isBlank()
            if (pureImageLine) {
                val resolved = imgs.values.map { it.second }.filter { it.isNotEmpty() }
                if (resolved.isNotEmpty()) {
                    append("""<p class="illust">""")
                    for (href in resolved) append("""<img src="${href.xml()}" alt=""/>""")
                    appendLine("</p>")
                }
                continue
            }
            val role = if (content.paragraphRoles.getOrNull(i) == TranslationModes.ROLE_SECONDARY) "orig" else "trans"
            append("""<p class="$role">""")
            val rubies = content.rubyList.getOrNull(i).orEmpty().associateBy { it.start }
            val refs = content.footnoteList.getOrNull(i).orEmpty().associateBy { it.start }
            var cursor = 0
            for (start in (rubies.keys + refs.keys + imgs.keys).sorted()) {
                if (start < cursor) continue
                append(line.substring(cursor, start).xml())
                val img = imgs[start]
                val note = refs[start]
                if (img != null) {
                    if (img.second.isNotEmpty()) append("""<img src="${img.second.xml()}" alt=""/>""")
                    cursor = img.first.end
                } else if (note != null) {
                    val label = note.label.xml()
                    k++
                    append("""<a href="#fn-$k" epub:type="noteref">[$label]</a>""")
                    notes.append("""<aside id="fn-$k" epub:type="footnote" class="fn-note">[$label] ${note.content.xml()}</aside>""")
                    cursor = note.end
                } else {
                    val ruby = rubies.getValue(start)
                    append("<ruby>${line.substring(start, ruby.end).xml()}<rt>${ruby.ruby.xml()}</rt></ruby>")
                    cursor = ruby.end
                }
            }
            append(line.substring(cursor).xml()).appendLine("</p>")
        }
        append(notes).append("</body></html>")
    }
}
