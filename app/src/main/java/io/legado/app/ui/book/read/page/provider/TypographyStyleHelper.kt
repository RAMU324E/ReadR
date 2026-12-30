package io.legado.app.ui.book.read.page.provider

import java.text.BreakIterator
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.math.roundToInt

object TypographyStyleHelper {
    const val QUOTE_NONE: Byte = 0
    const val QUOTE_PRIMARY: Byte = 1
    const val QUOTE_INNER: Byte = 2

    const val PRESET_AUTO = "auto"
    const val PRESET_TERRACOTTA = "terracotta"
    const val PRESET_PINE = "pine"
    const val PRESET_SLATE = "slate"
    const val PRESET_CUSTOM = "custom"
    const val DEFAULT_CUSTOM_LIGHT: Int = 0xFF8C472E.toInt()
    const val DEFAULT_CUSTOM_DARK: Int = 0xFFDFA67E.toInt()

    const val TITLE_DECOR_NONE = "none"
    const val TITLE_DECOR_LINE = "line"
    const val TITLE_DECOR_BAR = "bar"
    const val SCENE_DIVIDER_NONE = "none"
    const val SCENE_DIVIDER_LINE = "line"
    const val SCENE_DIVIDER_STARS = "stars"

    private const val MIN_CONTRAST = 4.5
    private const val DIVIDER_SYMBOLS = "*-_=~◇◆☆★·•○●─━═#+※✦✧＊－＝～"
    private const val ORNAMENT_CENTERS = "*＊◇◆☆★·•○●✦✧"
    private val EMPTY_BYTE_ARRAY = ByteArray(0)
    private val openingQuotes = charArrayOf('“', '「', '『', '"')
    private val closingQuotes = charArrayOf('”', '」', '』', '"')

    fun computeParagraphQuoteKinds(paragraph: String, innerDistinct: Boolean): ByteArray {
        val start = paragraph.indexOfAny(openingQuotes)
        if (start < 0) return EMPTY_BYTE_ARRAY

        val stack = IntArray(paragraph.length - start)
        val counts = IntArray(openingQuotes.size)
        var depth = 0
        val primary = IntArray(paragraph.length + 1)
        val inner = if (innerDistinct) IntArray(paragraph.length + 1) else primary
        for (index in start until paragraph.length) {
            val char = paragraph[index]
            val close = closingQuotes.indexOf(char)
            if (close >= 0 && counts[close] > 0) {
                // Each opener is popped at most once, including discarded unmatched children.
                var open: Int
                do {
                    open = stack[--depth]
                    counts[openingQuotes.indexOf(paragraph[open])]--
                } while (paragraph[open] != openingQuotes[close])
                val coverage = if (char == '』') inner else primary
                coverage[open]++
                coverage[index + 1]--
            } else {
                val type = openingQuotes.indexOf(char)
                if (type < 0) continue
                counts[type]++
                stack[depth++] = index
            }
        }
        val kinds = ByteArray(paragraph.length)
        var primaryDepth = 0
        var innerDepth = 0
        for (index in start until paragraph.length) {
            primaryDepth += primary[index]
            if (innerDistinct) innerDepth += inner[index]
            kinds[index] = when {
                innerDepth > 0 -> QUOTE_INNER
                primaryDepth > 0 -> QUOTE_PRIMARY
                else -> QUOTE_NONE
            }
        }
        return kinds
    }

    fun imageReferenceBackground(textColor: Int): Int =
        if (isLightColor(textColor)) 0xFF202020.toInt() else 0xFFF5F5F5.toInt()

    fun resolveSoftRubyAlpha(fgColor: Int, bgColor: Int, targetAlpha: Float = 0.74f): Int {
        val minimum = ceil(targetAlpha.coerceIn(0f, 1f) * 255f).toInt()
        for (alpha in minimum until 255) {
            val composite = blend(bgColor, fgColor, alpha / 255.0)
            if (contrastRatio(composite, bgColor) >= MIN_CONTRAST) return alpha
        }
        return 255
    }

    fun resolveQuoteColor(
        bgColor: Int,
        textColor: Int,
        accentColor: Int,
        preset: String,
        customLight: Int,
        customDark: Int,
        innerQuote: Boolean = false
    ): Int {
        val light = isLightColor(bgColor)
        fun palette(lightMain: Int, lightInner: Int, darkMain: Int, darkInner: Int): Int {
            return if (light) {
                if (innerQuote) lightInner else lightMain
            } else {
                if (innerQuote) darkInner else darkMain
            }
        }

        val rgb = when (preset) {
            PRESET_TERRACOTTA -> palette(0x8C472E, 0x6C5243, 0xDFA67E, 0xC3A389)
            PRESET_PINE -> palette(0x346255, 0x4E635D, 0x8CC2B0, 0xA3BEB5)
            PRESET_SLATE -> palette(0x3A597A, 0x54687E, 0x92B6DC, 0xA8BCD2)
            PRESET_CUSTOM -> {
                val custom = if (light) customLight else customDark
                if (innerQuote) blend(custom, textColor, 0.24) else custom
            }
            else -> {
                val base = palette(0x8B4930, 0x4A6962, 0xDDA97C, 0x94B6AE)
                blend(base, accentColor, if (light) 0.38 else 0.32)
            }
        }
        val color = rgb or 0xFF000000.toInt()
        if (contrastRatio(color, bgColor) >= MIN_CONTRAST) return color

        // On midtones the preferred endpoint may be too close to the background.
        val preferred = if (light) 0x141414 else 0xF5F2EB
        val target = when {
            contrastRatio(preferred, bgColor) >= MIN_CONTRAST -> preferred
            contrastRatio(0xFFFFFF, bgColor) >= MIN_CONTRAST -> 0xFFFFFF
            else -> 0x000000
        }
        for (step in 1 until 20) {
            val candidate = blend(color, target, step / 20.0)
            if (contrastRatio(candidate, bgColor) >= MIN_CONTRAST) return candidate
        }
        return target or 0xFF000000.toInt()
    }

    private fun blend(from: Int, to: Int, fraction: Double): Int {
        fun channel(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * fraction).roundToInt() shl shift
        }
        return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
    }

    fun isLightColor(color: Int): Boolean = relativeLuminance(color) > 0.35

    fun contrastRatio(c1: Int, c2: Int): Double {
        val a = relativeLuminance(c1)
        val b = relativeLuminance(c2)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun linear(shift: Int): Double {
            val c = ((color ushr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    fun needsPanguSpace(prev: Char, next: Char): Boolean = needsPanguSpace(prev.code, next.code)

    fun needsPanguSpace(prevCodePoint: Int, nextCodePoint: Int): Boolean =
        (isCjkLetter(prevCodePoint) && isLatinOrDigit(nextCodePoint)) ||
            ((isLatinOrDigit(prevCodePoint) || prevCodePoint == '%'.code) && isCjkLetter(nextCodePoint))

    private fun isCjkLetter(cp: Int): Boolean = when (cp) {
        in 0x4E00..0x9FFF, in 0x3400..0x4DBF, in 0x20000..0x323AF,
        in 0x3041..0x3096, in 0x30A1..0x30FA, in 0xAC00..0xD7A3 -> true
        else -> false
    }

    private fun isLatinOrDigit(cp: Int): Boolean =
        cp in 'A'.code..'Z'.code || cp in 'a'.code..'z'.code || cp in '0'.code..'9'.code

    // Native measurement spans cannot drop their advance at a wrap. Use the platform's
    // line-break opportunities and charge only the boundaries inside each candidate line.
    internal fun fitSpacedLines(
        text: String,
        widths: FloatArray,
        gapBefore: FloatArray,
        width: Int,
    ): IntArray {
        val breaks = BreakIterator.getLineInstance()
        breaks.setText(text)
        val ends = ArrayList<Int>()
        var nextBreak = breaks.next()
        var start = 0
        var lastBreak = 0
        var widthAtBreak = 0f
        var used = 0f
        for (i in text.indices) {
            if (widths[i] == 0f) continue
            // Keep trailing spaces on this row. Their width matters only if more text follows.
            if (text[i] == ' ') {
                used += widths[i]
                continue
            }
            while (nextBreak != BreakIterator.DONE && nextBreak < i) nextBreak = breaks.next()
            if (i == nextBreak || gapBefore[i] > 0f || (i > 0 && text[i - 1] == ' ')) {
                lastBreak = i
                widthAtBreak = used
            }
            if (i > start && used + gapBefore[i] + widths[i] > width) {
                if (lastBreak > start && lastBreak < i) {
                    ends.add(lastBreak)
                    start = lastBreak
                    used -= widthAtBreak + gapBefore[start]
                }
                if (used + gapBefore[i] + widths[i] > width) {
                    ends.add(i)
                    start = i
                    used = 0f
                }
            }
            if (i > start) used += gapBefore[i]
            used += widths[i]
        }
        ends.add(text.length)
        return ends.toIntArray()
    }

    fun isSceneDividerLine(line: String): Boolean {
        val first = line.firstOrNull { !it.isWhitespace() } ?: return false
        if (first !in DIVIDER_SYMBOLS && first != '—') return false
        val symbols = StringBuilder(7)
        for (c in line) {
            if (c.isWhitespace()) continue
            if (symbols.length == 30 || (c !in DIVIDER_SYMBOLS && c != '—')) return false
            symbols.append(c)
        }
        if (symbols.length < 3) return false
        if (symbols.all { it == first }) return first != '—'
        if (symbols.length > 7 || symbols.length % 2 == 0) return false
        val middle = symbols.length / 2
        return symbols[middle] in ORNAMENT_CENTERS &&
            (0 until middle).all { symbols[it] == symbols[symbols.lastIndex - it] }
    }
}
