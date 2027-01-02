package io.readr.app.translate.model

import io.legado.app.help.book.FootnoteSpan
import io.legado.app.help.book.RubySpan
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper

data class FootnoteInput(val fnId: Int, val label: String, val content: String)

data class EncodedParagraph(
    val text: String,
    val footnotes: List<FootnoteInput> = emptyList(),
)

object SegmentCodec {
    private const val FN_OPEN = "⟦FN"
    private const val FN_CLOSE = "⟧"

    fun contentHash(rawLine: String): Int =
        rawLine.trimStart { it == '　' || it.isWhitespace() }.hashCode()

    fun chapterHash(lines: List<String>): String =
        lines.fold(1) { acc, line -> 31 * acc + contentHash(line) }.toString()

    fun isTranslatableParagraph(rawLine: String): Boolean {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("<img", ignoreCase = true)) return false
        return !TypographyStyleHelper.isSceneDividerLine(line)
    }

    fun encodeParagraphForLlm(
        text: String,
        rubies: List<RubySpan>,
        footnotes: List<FootnoteSpan>,
    ): EncodedParagraph {
        var delta = 0
        while (delta < text.length && (text[delta] == '　' || text[delta].isWhitespace())) delta++
        val body = text.substring(delta)
        val fnOrdered = footnotes.filter { it.start >= delta && it.end <= text.length }.sortedBy { it.start }
        val replacements = ArrayList<Triple<Int, Int, String>>()
        rubies.filter { it.start >= delta && it.end <= text.length && it.end > it.start }.forEach { ruby ->
            val base = body.substring(ruby.start - delta, ruby.end - delta)
            if (ruby.ruby.any { it in '\u30A0'..'\u30FF' || it in 'A'..'Z' || it in 'a'..'z' }) {
                replacements += Triple(ruby.start - delta, ruby.end - delta, "$base(${ruby.ruby})")
            }
        }
        fnOrdered.forEachIndexed { id, fn ->
            replacements += Triple(fn.start - delta, fn.end - delta, "$FN_OPEN$id$FN_CLOSE")
        }
        val sb = StringBuilder(body)
        replacements.sortByDescending { it.first }
        replacements.forEach { (start, end, value) ->
            if (start in 0..sb.length && end in (start + 1)..sb.length) sb.replace(start, end, value)
        }
        val encodedFootnotes = fnOrdered.mapIndexed { index, fn -> FootnoteInput(index, fn.label, fn.content) }
        return EncodedParagraph(sb.toString(), encodedFootnotes)
    }

    fun decodeTranslatedParagraph(
        translatedDst: String,
        originalFootnotes: List<FootnoteSpan>,
        translatedFootnoteTexts: Map<Int, String>,
        bilingualFootnote: Boolean = false,
    ): Pair<String, List<FootnoteSpan>> {
        val out = StringBuilder()
        val spans = ArrayList<FootnoteSpan>()
        val seen = HashSet<Int>()
        fun appendFootnote(id: Int, fn: FootnoteSpan) {
            val start = out.length
            out.append(fn.label)
            val content = translatedFootnoteTexts[id]?.let {
                if (bilingualFootnote) "${fn.content}\n$it" else it
            } ?: fn.content
            spans += FootnoteSpan(start, out.length, fn.label, content)
        }
        var pos = 0
        while (pos < translatedDst.length) {
            if (translatedDst.startsWith(FN_OPEN, pos)) {
                val close = translatedDst.indexOf(FN_CLOSE, pos + FN_OPEN.length)
                val id = if (close > pos) translatedDst.substring(pos + FN_OPEN.length, close).toIntOrNull() else null
                if (id != null && id in originalFootnotes.indices) {
                    appendFootnote(id, originalFootnotes[id])
                    seen += id
                    pos = close + FN_CLOSE.length
                    continue
                }
            }
            out.append(translatedDst[pos++])
        }
        originalFootnotes.forEachIndexed { id, fn ->
            if (id !in seen) appendFootnote(id, fn)
        }
        return out.toString() to spans
    }
}
