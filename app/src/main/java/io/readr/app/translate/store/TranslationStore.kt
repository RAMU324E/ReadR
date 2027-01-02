package io.readr.app.translate.store

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import io.readr.app.translate.model.ChapterTranslation
import splitties.init.appCtx
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ImportSummary(val chaptersImported: Int)

class TranslationStore(
    val rootDir: File = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "book_translate"),
) {
    private val gson = GsonBuilder().create()

    fun getChapter(bookFolder: String, chapterIndex: Int): ChapterTranslation? = read(currentFile(bookFolder, chapterIndex), ChapterTranslation::class.java)

    fun listTranslatedChapterIndices(bookFolder: String): Set<Int> {
        val dir = File(bookDir(bookFolder), "chapters")
        return dir.listFiles()?.mapNotNull { file ->
            Regex("(\\d+)\\.current\\.json").matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull()
        }?.toSet() ?: emptySet()
    }

    fun getHistoryCount(bookFolder: String, chapterIndex: Int): Int = readHistory(bookFolder, chapterIndex).size

    @Synchronized
    fun saveChapter(bookFolder: String, incoming: ChapterTranslation, preserveManualEdits: Boolean = true) {
        val old = getChapter(bookFolder, incoming.chapterIndex)
        val merged = if (old != null && preserveManualEdits) {
            val oldByIndex = old.paragraphs.associateBy { it.index }
            incoming.copy(paragraphs = incoming.paragraphs.map { p ->
                val oldParagraph = oldByIndex[p.index]
                if (oldParagraph?.manualEdited == true && oldParagraph.srcHash == p.srcHash) oldParagraph else p
            })
        } else incoming
        if (old != null) pushHistory(bookFolder, incoming.chapterIndex, old)
        gson.writeAtomic(currentFile(bookFolder, incoming.chapterIndex), merged)
    }

    @Synchronized
    fun rollbackChapter(bookFolder: String, chapterIndex: Int): ChapterTranslation? {
        val history = readHistory(bookFolder, chapterIndex)
        if (history.isEmpty()) return getChapter(bookFolder, chapterIndex)
        val restored = history.first()
        writeHistory(bookFolder, chapterIndex, history.drop(1))
        gson.writeAtomic(currentFile(bookFolder, chapterIndex), restored)
        return restored
    }

    @Synchronized
    fun editParagraphManually(bookFolder: String, chapterIndex: Int, paragraphIndex: Int, newDst: String): ChapterTranslation? {
        val current = getChapter(bookFolder, chapterIndex) ?: return null
        current.paragraphs.firstOrNull { it.index == paragraphIndex } ?: return null
        pushHistory(bookFolder, chapterIndex, current)
        val updated = current.copy(paragraphs = current.paragraphs.map {
            if (it.index == paragraphIndex) it.copy(dst = newDst, manualEdited = true) else it
        })
        gson.writeAtomic(currentFile(bookFolder, chapterIndex), updated)
        return updated
    }

    @Synchronized
    fun deleteChapter(bookFolder: String, chapterIndex: Int) {
        currentFile(bookFolder, chapterIndex).delete()
        historyFile(bookFolder, chapterIndex).delete()
    }

    @Synchronized
    fun deleteBookTranslations(bookFolder: String, keepGlossary: Boolean = true) {
        val dir = bookDir(bookFolder)
        if (keepGlossary) File(dir, "chapters").deleteRecursively() else dir.deleteRecursively()
    }

    @Synchronized
    fun renameBookFolder(oldFolder: String, newFolder: String) {
        val old = bookDir(oldFolder)
        if (!old.exists() || oldFolder == newFolder) return
        val target = bookDir(newFolder)
        if (target.exists()) return
        target.parentFile?.mkdirs()
        if (!old.renameTo(target)) {
            old.copyRecursively(target, overwrite = false)
            old.deleteRecursively()
        }
    }

    fun exportArchive(bookFolder: String, bookName: String, author: String, glossaryStore: GlossaryStore, outStream: OutputStream) {
        ZipOutputStream(outStream).use { zip ->
            putText(zip, "manifest.json", gson.toJson(mapOf("version" to 1, "bookName" to bookName, "author" to author, "bookFolder" to bookFolder)))
            putText(zip, "glossary.json", gson.toJson(glossaryStore.resolveEffectiveEntries(bookFolder)))
            listTranslatedChapterIndices(bookFolder).sorted().forEach { index ->
                val file = currentFile(bookFolder, index)
                if (file.isFile) {
                    zip.putNextEntry(ZipEntry("chapters/${file.name}"))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    @Synchronized
    fun importArchive(
        bookFolder: String,
        glossaryStore: GlossaryStore,
        inStream: InputStream,
        overwriteManual: Boolean = false,
    ): ImportSummary {
        var chapters = 0
        ZipInputStream(inStream).use { zip ->
            while (true) {
                val name = zip.nextEntry?.name ?: break
                when {
                    name.startsWith("chapters/") && name.endsWith(".current.json") -> {
                        val incoming = runCatching {
                            gson.fromJson(zip.readBytes().toString(Charsets.UTF_8), ChapterTranslation::class.java)
                        }.getOrNull() ?: continue
                        @Suppress("SENSELESS_COMPARISON")
                        if (incoming.paragraphs == null) continue
                        saveChapter(bookFolder, incoming, preserveManualEdits = !overwriteManual)
                        chapters++
                    }
                    name == "glossary.json" -> {
                        val entries = runCatching {
                            glossaryStore.importStandalone(zip.readBytes().toString(Charsets.UTF_8))
                        }.getOrNull() ?: continue
                        glossaryStore.mergeEntries(bookFolder, entries, overwriteManual)
                    }
                }
            }
        }
        return ImportSummary(chapters)
    }

    private fun bookDir(name: String) = File(rootDir, name)
    private fun currentFile(book: String, index: Int) = File(File(bookDir(book), "chapters"), "%05d.current.json".format(index))
    private fun historyFile(book: String, index: Int) = File(File(bookDir(book), "chapters"), "%05d.history.json".format(index))
    private fun readHistory(book: String, index: Int): List<ChapterTranslation> = read(historyFile(book, index), Array<ChapterTranslation>::class.java)?.toList() ?: emptyList()
    private fun pushHistory(book: String, index: Int, chapter: ChapterTranslation) = writeHistory(book, index, (listOf(chapter) + readHistory(book, index)).take(MAX_HISTORY))
    private fun writeHistory(book: String, index: Int, history: List<ChapterTranslation>) = gson.writeAtomic(historyFile(book, index), history)
    private fun <T> read(file: File, type: Class<T>): T? = if (!file.isFile) null else runCatching { gson.fromJson(file.readText(), type) }.getOrNull()
    private fun putText(zip: ZipOutputStream, name: String, text: String) {
        zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
    }

    companion object {
        const val MAX_HISTORY = 3
    }
}

internal fun Gson.writeAtomic(file: File, value: Any) {
    file.parentFile?.mkdirs()
    val tmp = File.createTempFile(file.name, ".tmp", file.parentFile)
    try {
        tmp.writeText(toJson(value))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            if (!tmp.renameTo(file)) throw e
        }
    } finally {
        tmp.delete()
    }
}
