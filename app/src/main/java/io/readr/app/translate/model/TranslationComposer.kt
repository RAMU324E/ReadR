package io.readr.app.translate.model

import io.legado.app.constant.AppPattern
import io.legado.app.help.book.BookContent
import io.legado.app.help.book.FootnoteSpan
import io.legado.app.help.book.RubySpan
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import kotlin.math.abs

data class ComposedChapter(
    val displayTitle: String,
    val content: BookContent,
)

object TranslationComposer {
    private const val MIN_RAW_SPLIT_LEN = 180
    private const val MIN_DST_SPLIT_LEN = 120
    private const val BEAT_FLUSH_LEN = 105
    private const val MIN_TAIL_LEN = 55
    private const val END_PUNCT = "。！？!?"
    private const val TRAILING_AFTER_END = "。！？!?…—―」』”’）)】〉》"

    private fun Char.isInlineSpace(): Boolean = this == ' ' || this == '　' || this == '\t'

    private fun displayLength(line: String, inlineImages: Boolean): Int {
        if ("<img" !in line) return line.length
        if (inlineImages) return AppPattern.imgPattern.matcher(line).replaceAll("▩").length
        val matcher = AppPattern.imgPattern.matcher(line)
        var start = 0
        var count = 0
        while (matcher.find()) {
            val prefix = line.substring(start, matcher.start())
            if (prefix.isNotBlank()) count += prefix.length
            count += 1
            start = matcher.end()
        }
        val tail = line.substring(start)
        if (tail.isNotBlank()) count += tail.length
        return if (start == 0) line.length else count
    }

    private data class SplitBeat(
        val origText: String,
        val origRubies: List<RubySpan>,
        val origQuotes: ByteArray?,
        val dstText: String,
        val dstQuotes: ByteArray?,
    )

    fun compose(
        sourceTitle: String,
        source: BookContent,
        translation: ChapterTranslation?,
        mode: Int,
        indent: String = "",
        inlineImages: Boolean = false,
        splitLongBilingual: Boolean = false,
        quoteInnerDistinct: Boolean = false,
    ): ComposedChapter {
        if (mode == TranslationModes.MODE_OFF || translation == null) {
            return ComposedChapter(sourceTitle, source)
        }
        val currentHash = SegmentCodec.chapterHash(source.textList)
        val changed = translation.sourceContentHash.isNotEmpty() &&
            translation.sourceContentHash != currentHash &&
            translation.sourceContentHash != source.toString().hashCode().toString()
        val translations = translation.paragraphs.associateBy { it.index }
        val text = ArrayList<String>()
        val rubies = ArrayList<List<RubySpan>>()
        val footnotes = ArrayList<List<FootnoteSpan>>()
        val roles = ArrayList<Byte>()
        val speak = ArrayList<Byte>()
        val precomputedQuotes = ArrayList<ByteArray?>()
        var anySplit = false
        val displayStarts = IntArray(source.textList.size + 1)
        var cursor = 0
        val bilingual = mode == TranslationModes.MODE_BILINGUAL
        for ((i, raw) in source.textList.withIndex()) {
            if (i > 0) cursor++
            displayStarts[i] = cursor
            val sourceFootnotes = source.footnoteList.getOrNull(i).orEmpty()
            val sourceRubies = source.rubyList.getOrNull(i).orEmpty()
            val translated = translations[i]?.takeIf {
                (!changed || it.srcHash == SegmentCodec.contentHash(raw) || it.srcHash == raw.hashCode()) &&
                    SegmentCodec.isTranslatableParagraph(raw)
            }
            if (translated == null) {
                text += raw
                cursor += displayLength(raw, inlineImages)
                rubies += sourceRubies
                footnotes += sourceFootnotes
                roles += TranslationModes.ROLE_NORMAL
                speak += TranslationModes.SPEAK_ORIGINAL
                precomputedQuotes += null
                continue
            }
            val (decoded, spans) = SegmentCodec.decodeTranslatedParagraph(
                translated.dst,
                sourceFootnotes,
                translated.footnotes.mapIndexed { index, fn -> index to fn.content }.toMap(),
                bilingualFootnote = bilingual,
            )
            val rawIndent = raw.takeWhile { it == '　' || it.isWhitespace() }
            val effectiveIndent = rawIndent.ifEmpty { indent }

            val splitBeats = if (
                bilingual && splitLongBilingual &&
                sourceFootnotes.isEmpty() && spans.isEmpty() &&
                "<img" !in raw && "<img" !in decoded
            ) {
                splitBilingualParagraph(raw, rawIndent, sourceRubies, decoded, effectiveIndent, quoteInnerDistinct)
            } else null

            if (splitBeats != null) {
                anySplit = true
                for ((b, beat) in splitBeats.withIndex()) {
                    if (b > 0) cursor++
                    text += beat.origText
                    cursor += displayLength(beat.origText, inlineImages)
                    rubies += beat.origRubies
                    footnotes.add(emptyList())
                    roles += TranslationModes.ROLE_SECONDARY
                    speak += TranslationModes.SPEAK_ORIGINAL
                    precomputedQuotes += beat.origQuotes

                    cursor++
                    text += beat.dstText
                    cursor += displayLength(beat.dstText, inlineImages)
                    rubies.add(emptyList())
                    footnotes.add(emptyList())
                    roles += TranslationModes.ROLE_PRIMARY
                    speak += TranslationModes.SPEAK_TRANSLATED
                    precomputedQuotes += beat.dstQuotes
                }
                continue
            }

            if (bilingual) {
                text += raw
                cursor += displayLength(raw, inlineImages)
                rubies += sourceRubies
                footnotes += sourceFootnotes
                roles += TranslationModes.ROLE_SECONDARY
                speak += TranslationModes.SPEAK_ORIGINAL
                precomputedQuotes += null
                cursor++
            }
            val dst = reapplyIndent(decoded, effectiveIndent)
            val delta = dst.length - decoded.length
            text += dst
            cursor += displayLength(dst, inlineImages)
            rubies.add(emptyList())
            footnotes += spans.map { FootnoteSpan(it.start + delta, it.end + delta, it.label, it.content) }
            roles += if (bilingual) TranslationModes.ROLE_PRIMARY else TranslationModes.ROLE_NORMAL
            speak += TranslationModes.SPEAK_TRANSLATED
            precomputedQuotes += null
        }
        displayStarts[source.textList.size] = cursor
        val content = BookContent(
            source.sameTitleRemoved, text, source.effectiveReplaceRules, rubies, footnotes,
            roles.toByteArray(), speak.toByteArray(), PositionMapper(starts(source.textList, inlineImages), displayStarts),
            if (anySplit) precomputedQuotes else emptyList()
        )
        return ComposedChapter(
            translation.translatedTitle.ifBlank { sourceTitle },
            content,
        )
    }

    private fun splitBilingualParagraph(
        raw: String,
        rawIndent: String,
        sourceRubies: List<RubySpan>,
        decoded: String,
        effectiveIndent: String,
        quoteInnerDistinct: Boolean,
    ): List<SplitBeat>? {
        val rawBodyStart = rawIndent.length
        val rawBody = raw.substring(rawBodyStart)
        val dstBody = decoded.trimStart { it == '　' || it.isWhitespace() }
        if (rawBody.length < MIN_RAW_SPLIT_LEN || dstBody.length < MIN_DST_SPLIT_LEN) return null

        val rawSentences = sentenceRanges(rawBody)
        val dstSentences = sentenceRanges(dstBody)
        if (rawSentences.size < 2 || dstSentences.size < 2) return null

        val initialRawGroups = groupRawSentences(rawSentences)
        if (initialRawGroups.size < 2) return null

        val beatCount = minOf(initialRawGroups.size, dstSentences.size)
        if (beatCount < 2) return null

        val rawGroups = if (beatCount < initialRawGroups.size) {
            val equalRatios = DoubleArray(beatCount) { (it + 1).toDouble() / beatCount }
            partitionByRatios(rawSentences, equalRatios)
        } else {
            initialRawGroups
        }

        val rawTotal = rawGroups.sumOf { group -> group.sumOf { it.last - it.first + 1 } }.coerceAtLeast(1)
        var accRaw = 0
        val rawRatios = DoubleArray(beatCount) { idx ->
            accRaw += rawGroups[idx].sumOf { it.last - it.first + 1 }
            if (idx == beatCount - 1) 1.0 else accRaw.toDouble() / rawTotal
        }
        val dstGroups = partitionByRatios(dstSentences, rawRatios)

        val fullRawQuotes = TypographyStyleHelper.computeParagraphQuoteKinds(raw, quoteInnerDistinct)
        val fullDst = effectiveIndent + dstBody
        val fullDstQuotes = TypographyStyleHelper.computeParagraphQuoteKinds(fullDst, quoteInnerDistinct)

        val beats = ArrayList<SplitBeat>(beatCount)
        for (b in 0 until beatCount) {
            var rs = rawGroups[b].first().first
            var re = rawGroups[b].last().last + 1
            while (rs < re && rawBody[rs].isInlineSpace()) rs++
            while (re > rs && rawBody[re - 1].isInlineSpace()) re--

            var ds = dstGroups[b].first().first
            var de = dstGroups[b].last().last + 1
            while (ds < de && dstBody[ds].isInlineSpace()) ds++
            while (de > ds && dstBody[de - 1].isInlineSpace()) de--

            if (rs >= re || ds >= de) return null

            val origText = rawIndent + rawBody.substring(rs, re)
            val rawStartInFull = rawBodyStart + rs
            val rawEndInFull = rawBodyStart + re
            val beatRubies = if (sourceRubies.isEmpty()) emptyList() else {
                sourceRubies.mapNotNull { span ->
                    if (span.start >= rawStartInFull && span.end <= rawEndInFull) {
                        RubySpan(span.start - rs, span.end - rs, span.ruby)
                    } else null
                }
            }
            val origQuotes = if (fullRawQuotes.size == raw.length) {
                ByteArray(origText.length).also { out ->
                    System.arraycopy(fullRawQuotes, rawStartInFull, out, rawIndent.length, re - rs)
                }
            } else null

            val dstText = effectiveIndent + dstBody.substring(ds, de)
            val dstQuotes = if (fullDstQuotes.size == fullDst.length) {
                ByteArray(dstText.length).also { out ->
                    System.arraycopy(fullDstQuotes, effectiveIndent.length + ds, out, effectiveIndent.length, de - ds)
                }
            } else null

            beats += SplitBeat(origText, beatRubies, origQuotes, dstText, dstQuotes)
        }
        return beats
    }

    private fun sentenceRanges(body: String): List<IntRange> {
        val result = ArrayList<IntRange>()
        var segStart = 0
        var i = 0
        while (i < body.length) {
            if (body[i] in END_PUNCT) {
                var end = i + 1
                while (end < body.length && body[end] in TRAILING_AFTER_END) end++
                while (end < body.length && body[end].isInlineSpace()) end++
                if (hasNonBlank(body, segStart, end)) {
                    result += segStart until end
                }
                segStart = end
                i = end
            } else {
                i++
            }
        }
        if (segStart < body.length && hasNonBlank(body, segStart, body.length)) {
            result += segStart until body.length
        }
        return result
    }

    private fun hasNonBlank(text: String, start: Int, endExclusive: Int): Boolean {
        for (i in start until endExclusive) {
            if (!text[i].isWhitespace() && text[i] != '　') return true
        }
        return false
    }

    private fun groupRawSentences(sentences: List<IntRange>): List<List<IntRange>> {
        val groups = ArrayList<MutableList<IntRange>>()
        var current = ArrayList<IntRange>()
        var currentLen = 0
        for (range in sentences) {
            current += range
            currentLen += range.last - range.first + 1
            if (currentLen >= BEAT_FLUSH_LEN) {
                groups += current
                current = ArrayList()
                currentLen = 0
            }
        }
        if (current.isNotEmpty()) {
            if (groups.isNotEmpty() && currentLen < MIN_TAIL_LEN) {
                groups.last().addAll(current)
            } else {
                groups += current
            }
        }
        return groups
    }

    private fun partitionByRatios(sentences: List<IntRange>, ratios: DoubleArray): List<List<IntRange>> {
        val beatCount = ratios.size
        val cum = IntArray(sentences.size + 1)
        for (i in sentences.indices) {
            cum[i + 1] = cum[i] + (sentences[i].last - sentences[i].first + 1)
        }
        val total = cum[sentences.size].coerceAtLeast(1)
        val result = ArrayList<List<IntRange>>(beatCount)
        var prevEnd = 0
        for (g in 0 until beatCount) {
            val end = if (g == beatCount - 1) {
                sentences.size
            } else {
                val target = ratios[g] * total
                val minEnd = prevEnd + 1
                val maxEnd = sentences.size - (beatCount - 1 - g)
                var best = minEnd
                var bestDiff = abs(cum[minEnd] - target)
                for (candidate in (minEnd + 1)..maxEnd) {
                    val diff = abs(cum[candidate] - target)
                    if (diff < bestDiff) {
                        bestDiff = diff
                        best = candidate
                    }
                }
                best
            }
            result += sentences.subList(prevEnd, end)
            prevEnd = end
        }
        return result
    }

    private fun starts(lines: List<String>, inlineImages: Boolean): IntArray {
        val result = IntArray(lines.size + 1)
        var cursor = 0
        lines.forEachIndexed { i, line ->
            result[i] = cursor
            cursor += displayLength(line, inlineImages) + if (i < lines.lastIndex) 1 else 0
        }
        result[lines.size] = cursor
        return result
    }

    private fun reapplyIndent(text: String, indent: String): String {
        val stripped = text.trimStart { it == '　' || it.isWhitespace() }
        return indent + stripped
    }
}
