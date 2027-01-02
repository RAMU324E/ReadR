package io.readr.app.translate.store

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import io.readr.app.translate.engine.entries
import io.readr.app.translate.model.BookGlossaryFile
import io.readr.app.translate.model.GlossaryEntry
import io.readr.app.translate.model.SharedGlossaryFile
import splitties.init.appCtx
import java.io.File
import java.util.UUID

class GlossaryStore(
    val rootDir: File = File(appCtx.getExternalFilesDir(null) ?: appCtx.filesDir, "book_translate"),
) {
    private val gson = GsonBuilder().create()
    private val sharedDir get() = File(rootDir, "_glossaries")

    fun readBookGlossary(bookFolder: String): BookGlossaryFile = read(File(File(rootDir, bookFolder), "glossary.json"), BookGlossaryFile::class.java) ?: BookGlossaryFile()

    @Synchronized
    fun saveBookGlossary(bookFolder: String, glossary: BookGlossaryFile) = gson.writeAtomic(File(File(rootDir, bookFolder), "glossary.json"), glossary)

    @Synchronized
    fun setStyleDirective(bookFolder: String, directive: String, presetName: String = "") {
        saveBookGlossary(
            bookFolder,
            readBookGlossary(bookFolder).copy(styleDirective = directive, stylePresetName = presetName)
        )
    }

    fun readSharedGlossary(id: String): SharedGlossaryFile? = read(File(sharedDir, "$id.json"), SharedGlossaryFile::class.java)

    @Synchronized
    fun saveSharedGlossary(glossary: SharedGlossaryFile) = gson.writeAtomic(File(sharedDir, "${glossary.id}.json"), glossary)

    fun resolveEffectiveEntries(bookFolder: String): List<GlossaryEntry> {
        val book = readBookGlossary(bookFolder)
        val shared = book.linkedGlossaryIds.mapNotNull(::readSharedGlossary).flatMap { it.entries }
        return mergeDistinct(book.entries.filter { it.locked }, shared.filter { it.locked }, book.entries.filterNot { it.locked }, shared.filterNot { it.locked })
    }

    fun matchForText(bookFolder: String, text: String, maxEntries: Int = 40): List<GlossaryEntry> {
        return resolveEffectiveEntries(bookFolder).filter { entry ->
            listOf(entry.src).plus(entry.aliases).any { term -> containsTerm(text, term) }
        }.distinctBy { normalize(it.src) }.sortedWith(compareByDescending<GlossaryEntry> { it.locked }.thenByDescending { it.src.length }).take(maxEntries)
    }

    @Synchronized
    fun upsertFromAgent(bookFolder: String, candidates: List<GlossaryEntry>, sourceCorpus: String): Int {
        val book = readBookGlossary(bookFolder)
        val shared = book.writeTargetGlossaryId?.let { readSharedGlossary(it) ?: return 0 }
        val known = resolveEffectiveEntries(bookFolder).mapTo(HashSet()) { normalize(it.src) }
        shared?.entries?.mapTo(known) { normalize(it.src) }
        val additions = candidates.filter {
            validCandidate(it, sourceCorpus) && known.add(normalize(it.src))
        }
        if (additions.isEmpty()) return 0
        if (shared != null) {
            saveSharedGlossary(shared.copy(entries = shared.entries + additions))
        } else {
            saveBookGlossary(bookFolder, book.copy(entries = book.entries + additions))
        }
        return additions.size
    }

    @Synchronized
    fun upsertManual(bookFolder: String, entry: GlossaryEntry, toSharedId: String? = null) {
        val locked = entry.copy(locked = true, updatedAt = System.currentTimeMillis())
        if (toSharedId != null) {
            val shared = readSharedGlossary(toSharedId) ?: SharedGlossaryFile(toSharedId, toSharedId)
            val entries = shared.entries.filterNot { normalize(it.src) == normalize(entry.src) } + locked
            saveSharedGlossary(shared.copy(entries = entries, updatedAt = System.currentTimeMillis()))
        } else {
            val book = readBookGlossary(bookFolder)
            saveBookGlossary(bookFolder, book.copy(entries = book.entries.filterNot { normalize(it.src) == normalize(entry.src) } + locked))
        }
    }

    @Synchronized
    fun deleteEntry(bookFolder: String, src: String, fromSharedId: String? = null): Boolean {
        if (fromSharedId != null) {
            val shared = readSharedGlossary(fromSharedId) ?: return false
            val entries = shared.entries.filterNot { normalize(it.src) == normalize(src) }
            if (entries.size == shared.entries.size) return false
            saveSharedGlossary(shared.copy(entries = entries, updatedAt = System.currentTimeMillis()))
            return true
        }
        val book = readBookGlossary(bookFolder)
        val entries = book.entries.filterNot { normalize(it.src) == normalize(src) }
        if (entries.size == book.entries.size) return false
        saveBookGlossary(bookFolder, book.copy(entries = entries))
        return true
    }

    @Synchronized
    fun shareLiveBetweenBooks(sourceBookFolder: String, targetBookFolder: String, sharedName: String): String {
        val source = readBookGlossary(sourceBookFolder)
        val target = readBookGlossary(targetBookFolder)
        val id = source.writeTargetGlossaryId ?: target.writeTargetGlossaryId ?: UUID.randomUUID().toString()
        val old = readSharedGlossary(id)
        val all = old?.entries.orEmpty() + source.entries + target.entries
        val entries = mergeDistinct(all.filter { it.locked }, all)
        saveSharedGlossary(SharedGlossaryFile(id, old?.name ?: sharedName, entries))
        fun link(folder: String, book: BookGlossaryFile) {
            saveBookGlossary(folder, book.copy(
                entries = emptyList(),
                linkedGlossaryIds = (book.linkedGlossaryIds + id).distinct(),
                writeTargetGlossaryId = id
            ))
        }
        link(sourceBookFolder, source)
        link(targetBookFolder, target)
        return id
    }

    @Synchronized
    fun copyFromBook(sourceBookFolder: String, targetBookFolder: String, overwriteLocked: Boolean = false): Int {
        return mergeEntries(targetBookFolder, resolveEffectiveEntries(sourceBookFolder), overwriteLocked)
    }

    @Synchronized
    internal fun mergeEntries(targetBookFolder: String, entries: List<GlossaryEntry>, overwriteLocked: Boolean): Int {
        val target = readBookGlossary(targetBookFolder)
        val locked: Set<String> = if (overwriteLocked) emptySet() else resolveEffectiveEntries(targetBookFolder)
            .filter { it.locked }.mapTo(hashSetOf()) { normalize(it.src) }
        val existing = target.entries.associateBy { normalize(it.src) }.toMutableMap()
        var count = 0
        entries.forEach { entry ->
            val key = normalize(entry.src)
            if (key in locked) return@forEach
            existing[key] = entry
            count++
        }
        if (count > 0) saveBookGlossary(targetBookFolder, target.copy(entries = existing.values.toList()))
        return count
    }

    private fun escapeTsv(value: String) = value.replace("\\", "\\\\")
        .replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

    private val tsvEscape = Regex("""\\[\\tnr]""")
    private fun unescapeTsv(value: String) = tsvEscape.replace(value) {
        when (it.value) {
            "\\t" -> "\t"
            "\\n" -> "\n"
            "\\r" -> "\r"
            else -> "\\"
        }
    }

    fun exportStandalone(entries: List<GlossaryEntry>, format: String): String = when (format.lowercase()) {
        "tsv" -> entries.joinToString("\n") { listOf(it.src, it.dst, it.note).joinToString("\t", transform = ::escapeTsv) }
        "flat-json", "flat" -> gson.toJson(entries.associate { it.src to it.dst })
        else -> gson.toJson(entries)
    }

    fun importStandalone(raw: String): List<GlossaryEntry> {
        val clean = raw.trim()
        if (clean.startsWith("[")) return JsonParser.parseString(clean).asJsonArray.entries(preserveLocked = true)
        if (clean.startsWith("{")) {
            val json = JsonParser.parseString(clean).asJsonObject
            if (json["entries"]?.isJsonArray == true) return json.getAsJsonArray("entries").entries(preserveLocked = true)
            return json.entrySet().map { GlossaryEntry(it.key, dst = it.value.asString) }
        }
        return clean.lineSequence().mapNotNull { line ->
            val columns = line.split('\t').map(::unescapeTsv)
            if (columns.size >= 2 && columns[0].isNotBlank() && columns[1].isNotBlank()) GlossaryEntry(columns[0], dst = columns[1], note = columns.getOrElse(2) { "" }) else null
        }.toList()
    }

    fun findAffectedSegments(bookFolder: String, termSrc: String, chapters: Map<Int, List<String>>, translationStore: TranslationStore): List<Pair<Int, Int>> {
        val translated = translationStore.listTranslatedChapterIndices(bookFolder)
        val entry = resolveEffectiveEntries(bookFolder).firstOrNull { normalize(it.src) == normalize(termSrc) }
        val terms = if (entry != null) listOf(entry.src) + entry.aliases else listOf(termSrc)
        return chapters.filterKeys { it in translated }.flatMap { (chapter, paragraphs) ->
            paragraphs.mapIndexedNotNull { index, text ->
                if (terms.any { containsTerm(text, it) }) chapter to index else null
            }
        }
    }

    private fun validCandidate(entry: GlossaryEntry, corpus: String) = entry.src.length in 2..40 && entry.dst.isNotBlank() && corpus.contains(entry.src)
    private fun normalize(value: String) = value.trim().lowercase()
    private fun containsTerm(text: String, term: String): Boolean {
        if (term.isEmpty()) return false
        var at = text.indexOf(term)
        while (at >= 0) {
            if (term.length > 3 || !term.all { it.code < 128 && it.isLetter() }) return true
            val before = text.getOrNull(at - 1)
            val after = text.getOrNull(at + term.length)
            if ((before == null || !isAsciiWord(before)) && (after == null || !isAsciiWord(after))) return true
            at = text.indexOf(term, at + 1)
        }
        return false
    }
    private fun mergeDistinct(vararg groups: List<GlossaryEntry>): List<GlossaryEntry> {
        val seen = HashSet<String>(); val result = ArrayList<GlossaryEntry>()
        groups.forEach { group -> group.forEach { if (seen.add(normalize(it.src))) result += it } }
        return result
    }
    private fun isAsciiWord(char: Char) = char.isLetterOrDigit() || char == '_'
    private fun <T> read(file: File, type: Class<T>): T? = if (!file.isFile) null else runCatching { gson.fromJson(file.readText(), type) }.getOrNull()
}
