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
        includeSilent: Boolean = false,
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
            if (includeSilent || rubySlice.isNotBlank()) {
                result.add(RubySpan(clippedStart, clippedEnd, rubySlice))
            }
        }
        return result
    }

    data class RubyDrawSlot(
        val baseStart: Float,
        val baseEnd: Float,
        val rubyWidth: Float,
    )

    data class ResolvedRubySlot(
        val centerX: Float,
        val scaleX: Float,
    )

    /**
     * Resolves horizontal centers and scale factors for all ruby annotations on a single line so
     * adjacent overflowing furigana never overlap while staying within `[leftBound, rightBound]`.
     */
    fun resolveLineRubyPositions(
        slots: List<RubyDrawSlot>,
        leftBound: Float,
        rightBound: Float,
        minScaleX: Float = 0.72f,
        minTightScaleX: Float = 0.55f,
        minGap: Float = 2f,
    ): List<ResolvedRubySlot> {
        val n = slots.size
        if (n == 0) return emptyList()

        // Sort indices left-to-right while mapping results back to original slot order
        val order = (0 until n).sortedBy { slots[it].baseStart }
        val baseStarts = FloatArray(n) { slots[order[it]].baseStart }
        val baseEnds = FloatArray(n) { slots[order[it]].baseEnd }
        val rubyWidths = FloatArray(n) { slots[order[it]].rubyWidth.coerceAtLeast(0f) }
        val scales = FloatArray(n)
        val halfWidths = FloatArray(n)
        val centers = FloatArray(n)
        val hasBounds = rightBound > leftBound

        for (i in 0 until n) {
            val maxWidth = (baseEnds[i] - baseStarts[i]).coerceAtLeast(0f)
            val rw = rubyWidths[i]
            val scale = if (rw > 0f && maxWidth > 0f && rw > maxWidth) {
                (maxWidth / rw).coerceAtLeast(minScaleX)
            } else {
                1f
            }
            scales[i] = scale
            val renderedW = rw * scale
            halfWidths[i] = renderedW / 2f
            val baseCenter = (baseStarts[i] + baseEnds[i]) / 2f
            centers[i] = if (renderedW > maxWidth && hasBounds) {
                val minC = leftBound + halfWidths[i]
                val maxC = (rightBound - halfWidths[i]).coerceAtLeast(minC)
                baseCenter.coerceIn(minC, maxC)
            } else {
                baseCenter
            }
        }

        if (n > 1) {
            var hasOverlap = false
            for (i in 1 until n) {
                if (centers[i - 1] + halfWidths[i - 1] + minGap > centers[i] - halfWidths[i]) {
                    hasOverlap = true
                    break
                }
            }
            if (hasOverlap) {
                // Step 1: Smoothly tighten scaleX on overflowing neighbors to reduce overlap before shifting
                val tightFloor = min(minScaleX, minTightScaleX)
                for (i in 1 until n) {
                    val overlap = (centers[i - 1] + halfWidths[i - 1] + minGap) - (centers[i] - halfWidths[i])
                    if (overlap <= 0f) continue
                    val prevBaseW = (baseEnds[i - 1] - baseStarts[i - 1]).coerceAtLeast(0f)
                    val curBaseW = (baseEnds[i] - baseStarts[i]).coerceAtLeast(0f)
                    val prevMinHalf = if (rubyWidths[i - 1] * scales[i - 1] > prevBaseW) {
                        rubyWidths[i - 1] * tightFloor / 2f
                    } else {
                        halfWidths[i - 1]
                    }
                    val curMinHalf = if (rubyWidths[i] * scales[i] > curBaseW) {
                        rubyWidths[i] * tightFloor / 2f
                    } else {
                        halfWidths[i]
                    }
                    val prevReducible = (halfWidths[i - 1] - prevMinHalf).coerceAtLeast(0f)
                    val curReducible = (halfWidths[i] - curMinHalf).coerceAtLeast(0f)
                    val totalReducible = prevReducible + curReducible
                    if (totalReducible > 0f) {
                        val reduceRatio = min(1f, overlap / totalReducible)
                        if (prevReducible > 0f && rubyWidths[i - 1] > 0f) {
                            halfWidths[i - 1] -= prevReducible * reduceRatio
                            scales[i - 1] = (halfWidths[i - 1] * 2f / rubyWidths[i - 1]).coerceAtLeast(tightFloor)
                            if (hasBounds) {
                                val minC = leftBound + halfWidths[i - 1]
                                val maxC = (rightBound - halfWidths[i - 1]).coerceAtLeast(minC)
                                centers[i - 1] = ((baseStarts[i - 1] + baseEnds[i - 1]) / 2f).coerceIn(minC, maxC)
                            }
                        }
                        if (curReducible > 0f && rubyWidths[i] > 0f) {
                            halfWidths[i] -= curReducible * reduceRatio
                            scales[i] = (halfWidths[i] * 2f / rubyWidths[i]).coerceAtLeast(tightFloor)
                            if (hasBounds) {
                                val minC = leftBound + halfWidths[i]
                                val maxC = (rightBound - halfWidths[i]).coerceAtLeast(minC)
                                centers[i] = ((baseStarts[i] + baseEnds[i]) / 2f).coerceIn(minC, maxC)
                            }
                        }
                    }
                }

                // Step 2: Left-to-right non-overlap offset pass
                for (i in 1 until n) {
                    val prevRight = centers[i - 1] + halfWidths[i - 1]
                    val curLeft = centers[i] - halfWidths[i]
                    val overlap = prevRight + minGap - curLeft
                    if (overlap > 0f) {
                        val prevMinLeft = if (i - 1 == 0) {
                            if (hasBounds) leftBound else Float.NEGATIVE_INFINITY
                        } else {
                            centers[i - 2] + halfWidths[i - 2] + minGap
                        }
                        val leftSlack = ((centers[i - 1] - halfWidths[i - 1]) - prevMinLeft).coerceAtLeast(0f)
                        val shiftLeft = min(overlap * 0.5f, leftSlack)
                        centers[i - 1] -= shiftLeft
                        centers[i] += (overlap - shiftLeft)
                    }
                }

                // Step 3: Right-to-left boundary clamp pass
                if (hasBounds) {
                    for (i in n - 1 downTo 0) {
                        val maxRight = if (i == n - 1) {
                            rightBound
                        } else {
                            centers[i + 1] - halfWidths[i + 1] - minGap
                        }
                        if (centers[i] + halfWidths[i] > maxRight) {
                            centers[i] = maxRight - halfWidths[i]
                        }
                    }

                    // Step 4: Safeguard for wall-to-wall crowded lines overflowing leftBound
                    if (centers[0] - halfWidths[0] < leftBound) {
                        var totalW = 0f
                        for (i in 0 until n) totalW += halfWidths[i] * 2f
                        val available = (rightBound - leftBound - minGap * (n - 1)).coerceAtLeast(1f)
                        if (totalW > available && totalW > 0f) {
                            val compress = (available / totalW).coerceIn(0.35f, 1f)
                            for (i in 0 until n) {
                                scales[i] *= compress
                                halfWidths[i] *= compress
                            }
                            var cursor = leftBound
                            for (i in 0 until n) {
                                centers[i] = cursor + halfWidths[i]
                                cursor += halfWidths[i] * 2f + minGap
                            }
                        } else {
                            centers[0] = leftBound + halfWidths[0]
                            for (i in 1 until n) {
                                val minC = centers[i - 1] + halfWidths[i - 1] + minGap + halfWidths[i]
                                if (centers[i] < minC) {
                                    centers[i] = minC
                                }
                            }
                        }
                    }
                }
            }
        }

        val resolved = arrayOfNulls<ResolvedRubySlot>(n)
        for (i in 0 until n) {
            resolved[order[i]] = ResolvedRubySlot(centers[i], scales[i])
        }
        return resolved.map { it!! }
    }

    private fun sliceRubyText(span: RubySpan, clippedStart: Int, clippedEnd: Int): String {
        val baseLen = span.end - span.start
        if (baseLen <= 0) return ""
        val ruby = span.ruby
        if (ruby.isEmpty()) return ""
        val rubyStart = rubyBoundary(clippedStart - span.start, baseLen, ruby)
        val rubyEnd = rubyBoundary(clippedEnd - span.start, baseLen, ruby)
        if (rubyEnd <= rubyStart) return ""
        return ruby.substring(rubyStart, rubyEnd)
    }

    /**
     * Maps a base-text offset `rel in 0..baseLen` monotonically into `0..ruby.length`.
     * When `ruby.length >= 2`, interior split points are clamped to `1..ruby.length - 1` so
     * cross-line wraps with `baseLen > rubyLen` assign non-empty ruby to both lines and never
     * fall back to reading base text alongside the full ruby on the next line.
     */
    private fun rubyBoundary(rel: Int, baseLen: Int, ruby: String): Int {
        val rubyLen = ruby.length
        if (rel <= 0 || rubyLen == 0) return 0
        if (rel >= baseLen) return rubyLen
        var idx = if (rubyLen >= 2) {
            (((rel.toLong() * rubyLen) + (baseLen / 2L)) / baseLen).toInt()
                .coerceIn(1, rubyLen - 1)
        } else {
            ((rel.toLong() * rubyLen) / baseLen).toInt().coerceIn(0, rubyLen)
        }
        if (idx in 1 until rubyLen && Character.isLowSurrogate(ruby[idx])) {
            idx = if (idx + 1 < rubyLen) idx + 1 else idx - 1
        }
        return idx
    }
}
