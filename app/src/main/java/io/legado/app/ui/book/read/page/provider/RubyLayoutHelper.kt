package io.legado.app.ui.book.read.page.provider

import io.legado.app.help.book.RubySpan
import kotlin.math.max
import kotlin.math.min

/**
 * Pure layout helpers for slicing [RubySpan] ranges across inline-image segments and wrapped lines.
 */
object RubyLayoutHelper {

    /**
     * Shifts and clips paragraph [rubySpans] to a substring slice `[sliceStart, sliceEnd)`.
     */
    fun sliceParagraphSpans(
        rubySpans: List<RubySpan>,
        sliceStart: Int,
        sliceEnd: Int,
    ): List<RubySpan> {
        if (rubySpans.isEmpty() || sliceEnd <= sliceStart) {
            return emptyList()
        }
        val result = ArrayList<RubySpan>()
        for (span in rubySpans) {
            if (span.end <= sliceStart || span.start >= sliceEnd) {
                continue
            }
            val baseLen = span.end - span.start
            if (baseLen <= 0 || span.ruby.isBlank()) {
                continue
            }
            val clippedStart = max(span.start, sliceStart)
            val clippedEnd = min(span.end, sliceEnd)
            val rubySlice = sliceRubyText(span, clippedStart, clippedEnd)
            if (rubySlice.isNotBlank()) {
                result.add(
                    RubySpan(
                        start = clippedStart - sliceStart,
                        end = clippedEnd - sliceStart,
                        ruby = rubySlice
                    )
                )
            }
        }
        return result
    }

    /**
     * Maps paragraph [rubySpans] after `<img ...>` tags are replaced with single-character placeholders.
     */
    fun remapSpansAfterReplacements(
        rubySpans: List<RubySpan>,
        replacements: List<Triple<Int, Int, Int>>, // (origStart, origEnd, newLength)
    ): List<RubySpan> {
        if (rubySpans.isEmpty() || replacements.isEmpty()) {
            return rubySpans
        }
        fun mapPos(origPos: Int): Int {
            var delta = 0
            for ((rStart, rEnd, newLen) in replacements) {
                if (origPos >= rEnd) {
                    delta += newLen - (rEnd - rStart)
                } else if (origPos > rStart) {
                    delta += (rStart - origPos) + newLen
                    break
                } else {
                    break
                }
            }
            return origPos + delta
        }

        val result = ArrayList<RubySpan>(rubySpans.size)
        for (span in rubySpans) {
            val newStart = mapPos(span.start)
            val newEnd = mapPos(span.end)
            if (newEnd > newStart) {
                result.add(RubySpan(newStart, newEnd, span.ruby))
            }
        }
        return result
    }

    /**
     * Returns all [RubySpan] slices overlapping `[lineStart, lineEnd)` in text coordinates.
     *
     * Because floor(k * R / B) is monotonic with f(0) = 0 and f(B) = R, slicing a cross-line span
     * across consecutive wrapped lines partitions `span.ruby` with zero dropped or duplicated chars.
     */
    fun sliceLineSpans(
        rubySpans: List<RubySpan>,
        lineStart: Int,
        lineEnd: Int,
    ): List<RubySpan> {
        if (rubySpans.isEmpty() || lineEnd <= lineStart) {
            return emptyList()
        }
        val result = ArrayList<RubySpan>()
        for (span in rubySpans) {
            if (span.end <= lineStart || span.start >= lineEnd) {
                continue
            }
            val baseLen = span.end - span.start
            if (baseLen <= 0 || span.ruby.isBlank()) {
                continue
            }
            if (span.start >= lineStart && span.end <= lineEnd) {
                result.add(span)
                continue
            }
            val clippedStart = max(span.start, lineStart)
            val clippedEnd = min(span.end, lineEnd)
            val rubySlice = sliceRubyText(span, clippedStart, clippedEnd)
            if (rubySlice.isNotBlank()) {
                result.add(RubySpan(clippedStart, clippedEnd, rubySlice))
            }
        }
        return result
    }

    private fun sliceRubyText(span: RubySpan, clippedStart: Int, clippedEnd: Int): String {
        val baseLen = span.end - span.start
        if (baseLen <= 0) return ""
        val rubyLen = span.ruby.length
        val rubyStart = (((clippedStart - span.start) * rubyLen) / baseLen).coerceIn(0, rubyLen)
        val rubyEnd = (((clippedEnd - span.start) * rubyLen) / baseLen).coerceIn(rubyStart, rubyLen)
        return span.ruby.substring(rubyStart, rubyEnd)
    }
}
