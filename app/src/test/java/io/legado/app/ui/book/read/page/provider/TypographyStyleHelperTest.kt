package io.legado.app.ui.book.read.page.provider

import io.legado.app.help.book.RubySpan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper as Typography

class TypographyStyleHelperTest {

    @Test(timeout = 1000)
    fun deeplyNestedAndMismatchedDelimiters() {
        val opens = "「".repeat(20_000)
        val nested = Typography.computeParagraphQuoteKinds(opens + "」".repeat(20_000), true)
        val unmatched = Typography.computeParagraphQuoteKinds(opens + "』".repeat(20_000), true)
        assertArrayEquals(ByteArray(40_000) { Typography.QUOTE_PRIMARY }, nested)
        assertArrayEquals(ByteArray(40_000), unmatched)
    }

    @Test
    fun discardedOpenersCannotMatchAcrossAnOuterClosure() {
        val text = "「a『b」c』"
        val expected = ByteArray(text.length)
        expected.fill(Typography.QUOTE_PRIMARY, 0, 5)
        assertArrayEquals(expected, Typography.computeParagraphQuoteKinds(text, true))
    }

    @Test
    fun softRubyUsesMinimumReadableOpacityOnWarmPaper() {
        val fg = 0xFF8C472E.toInt()
        val bg = 0xFFF7F4ED.toInt()
        fun composite(alpha: Int): Int {
            fun channel(shift: Int): Int {
                val a = (fg ushr shift) and 255
                val b = (bg ushr shift) and 255
                return (a * alpha + b * (255 - alpha) + 127) / 255
            }
            return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
        val alpha = Typography.resolveSoftRubyAlpha(fg, bg)
        assertTrue(alpha in 189..255)
        assertTrue(Typography.contrastRatio(composite(alpha), bg) >= 4.5)
        assertTrue(Typography.contrastRatio(composite(alpha - 1), bg) < 4.5)
        assertEquals(189, Typography.resolveSoftRubyAlpha(0, 0xFFFFFF))
        assertEquals(255, Typography.resolveSoftRubyAlpha(bg, bg))
    }

    @Test
    fun imageSurfaceFollowsTextPolarity() {
        assertFalse(Typography.isLightColor(Typography.imageReferenceBackground(0xEEEEEE)))
        assertTrue(Typography.isLightColor(Typography.imageReferenceBackground(0x222222)))
    }

    @Test
    fun spacingUsesSupplementaryIdeographsAndExcludesKanaPunctuation() {
        val text = "𠮷A"
        assertTrue(Typography.needsPanguSpace(text.codePointAt(0), text.codePointAt(2)))
        assertTrue(Typography.needsPanguSpace('A'.code, text.codePointAt(0)))
        for (punctuation in "・ー゠") {
            assertFalse(Typography.needsPanguSpace('A', punctuation))
            assertFalse(Typography.needsPanguSpace(punctuation, 'B'))
        }
    }

    @Test
    fun spacingOnlyCostsWidthBetweenClustersOnTheSameLine() {
        val widths = floatArrayOf(20f, 20f, 10f)
        val gaps = floatArrayOf(0f, 0f, 3f)
        for (width in listOf(40, 50, 52)) {
            assertArrayEquals(intArrayOf(2, 3), Typography.fitSpacedLines("中文A", widths, gaps, width))
        }
        assertArrayEquals(intArrayOf(3), Typography.fitSpacedLines("中文A", widths, gaps, 53))
    }

    @Test
    fun trailingSpaceStaysWithTheFullRow() {
        val text = "中AAAAAAAAAA BBBBBBBBBB"
        val widths = FloatArray(text.length) { 10f }
        widths[0] = 20f
        widths[11] = 5f
        val gaps = FloatArray(text.length)
        gaps[1] = 3.2f
        val ends = Typography.fitSpacedLines(text, widths, gaps, 100)
        assertArrayEquals(intArrayOf(1, 12, 22), ends)
    }

    @Test
    fun silentRubySlicesConsumeTheirBaseWithoutDrawingOrSpeakingIt() {
        val ruby = listOf(RubySpan(1, 3, "X"))
        val first = RubyLayoutHelper.sliceLineSpans(ruby, 0, 2, includeSilent = true).single()
        val second = RubyLayoutHelper.sliceLineSpans(ruby, 2, 3, includeSilent = true).single()
        assertEquals(RubySpan(1, 2, ""), first)
        assertEquals(RubySpan(2, 3, "X"), second)
        assertTrue(RubyLayoutHelper.sliceLineSpans(ruby, 0, 2).isEmpty())
    }

    @Test
    fun dividersRejectFacesAndAcceptSymmetricOrnaments() {
        for (text in listOf("-_-", "=_=", "*_*", "~_~", "o_o", "O_O", "-*=", "--✦-")) {
            assertFalse(text, Typography.isSceneDividerLine(text))
        }
        for (text in listOf("***", "* * *", "·✦·", "───", "-*-", "=*=", "─◇─", "—✦—", "•·•", "---★---")) {
            assertTrue(text, Typography.isSceneDividerLine(text))
        }
    }

    @Test
    fun closedPairsIncludeBothDelimiters() {
        for (quote in listOf("“你好”", "「你好」", "『你好』", "\"hello\"")) {
            val text = "前" + quote + "后"
            val expected = ByteArray(text.length)
            expected.fill(Typography.QUOTE_PRIMARY, 1, expected.lastIndex)
            assertArrayEquals(text, expected, Typography.computeParagraphQuoteKinds(text, false))
        }
    }

    @Test
    fun proseAndSingleQuotesUseEmptyResult() {
        for (text in listOf("", "普通段落。", "don't", "it's", "'single'", "‘独白’", "”」』")) {
            assertTrue(text, Typography.computeParagraphQuoteKinds(text, true).isEmpty())
        }
    }

    @Test
    fun unclosedQuotesDoNotColorTheRestOfTheParagraph() {
        for (text in listOf("他说“未完", "「未完", "『未完", "\"unfinished", "“错配」")) {
            val actual = Typography.computeParagraphQuoteKinds(text, true)
            assertArrayEquals(text, ByteArray(text.length), actual)
        }
    }

    @Test
    fun closedPairsSurviveUnclosedNeighborsAndAncestors() {
        val text = "前“好”后「未『完』"
        val expected = ByteArray(text.length)
        expected.fill(Typography.QUOTE_PRIMARY, 1, 4)
        expected.fill(Typography.QUOTE_INNER, 7, 10)
        assertArrayEquals(expected, Typography.computeParagraphQuoteKinds(text, true))
    }

    @Test
    fun innerStyleIsOptionalAndSurvivesOuterClosure() {
        val text = "「他说『真的吗』」"
        val expected = ByteArray(text.length) { Typography.QUOTE_PRIMARY }
        assertArrayEquals(expected, Typography.computeParagraphQuoteKinds(text, false))
        expected.fill(Typography.QUOTE_INNER, 3, 8)
        assertArrayEquals(expected, Typography.computeParagraphQuoteKinds(text, true))
    }

    @Test
    fun outerPairsHandleNestedQuotesAndDiscardUnclosedFrames() {
        for (text in listOf("“他说‘真的吗’”", "「a \"b\" c」", "「a『b」", "\"a「b\"")) {
            val expected = ByteArray(text.length) { Typography.QUOTE_PRIMARY }
            assertArrayEquals(text, expected, Typography.computeParagraphQuoteKinds(text, true))
        }
        val text = "『a「b」c』"
        val expected = ByteArray(text.length) { Typography.QUOTE_INNER }
        assertArrayEquals(expected, Typography.computeParagraphQuoteKinds(text, true))
    }

    @Test
    fun luminanceUsesLinearSrgbAndIgnoresAlpha() {
        assertEquals(21.0, Typography.contrastRatio(0, 0xFFFFFF), 1e-6)
        assertEquals(4.478, Typography.contrastRatio(0x777777, 0xFFFFFF), 0.001)
        assertFalse(Typography.isLightColor(0xFF777777.toInt()))
        assertTrue(Typography.isLightColor(0xF7F4ED))
    }

    @Test
    fun allPresetsMeetMinimumContrastAndReturnOpaqueColors() {
        val presets = listOf(
            Typography.PRESET_AUTO,
            Typography.PRESET_TERRACOTTA,
            Typography.PRESET_PINE,
            Typography.PRESET_SLATE,
            Typography.PRESET_CUSTOM
        )
        for (bg in listOf(0xF7F4ED, 0xFFFFFF, 0x161618, 0x777777)) {
            val text = if (Typography.isLightColor(bg)) 0x141414 else 0xF5F2EB
            for (preset in presets) {
                for (inner in listOf(false, true)) {
                    for (custom in listOf(0x000000, 0xFFFFFF, bg)) {
                        val color = Typography.resolveQuoteColor(
                            bg, text, 0x7496AD, preset, custom, custom, inner
                        )
                        val ratio = Typography.contrastRatio(color, bg)
                        val case = "bg=$bg preset=$preset inner=$inner custom=$custom"
                        assertEquals(case, 255, color ushr 24)
                        assertTrue("$case ratio=$ratio", ratio >= 4.5)
                    }
                }
            }
        }
    }

    @Test
    fun readableColorsRetainTheirPaletteAndBlendWeights() {
        fun resolve(bg: Int, preset: String, inner: Boolean = false) =
            Typography.resolveQuoteColor(bg, 0x646464, 0, preset, 0, 0xFFFFFF, inner)

        assertEquals(0xFF562D1E.toInt(), resolve(0xFFFFFF, Typography.PRESET_AUTO))
        assertEquals(0xFF6C5243.toInt(), resolve(0xFFFFFF, Typography.PRESET_TERRACOTTA, true))
        assertEquals(0xFF8CC2B0.toInt(), resolve(0, Typography.PRESET_PINE))
        assertEquals(0xFF54687E.toInt(), resolve(0xFFFFFF, Typography.PRESET_SLATE, true))
        assertEquals(0xFF181818.toInt(), resolve(0xFFFFFF, Typography.PRESET_CUSTOM, true))
        assertEquals(0xFFFFFFFF.toInt(), resolve(0, Typography.PRESET_CUSTOM))
    }

    @Test
    fun spacingOnlyAppliesAtCjkAndLatinOrDigitBoundaries() {
        fun boundaries(text: String) = (1 until text.length).filter {
            Typography.needsPanguSpace(text[it - 1], text[it])
        }

        assertEquals(listOf(1, 2), boundaries("第3话"))
        assertEquals(listOf(5), boundaries("LV.99技能"))
        assertEquals(listOf(3), boundaries("50%的"))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), boundaries("あAアb한1㐀"))
        for (text in listOf("「你好」", "hello world", "中%", "A。B", "A，B", "A「中」B")) {
            assertTrue(text, boundaries(text).isEmpty())
        }
    }

    @Test
    fun dividersRequireThreeToThirtySymbolsExcludingPausesAndProse() {
        for (text in listOf("***", "* * *", "---", "◇ ◇ ◇", "===", "＊　＊\t＊", "✧".repeat(30))) {
            assertTrue(text, Typography.isSceneDividerLine(text))
        }
        for (text in listOf("——对话开始", "……", "———", "………", "**重点**", "--", "正文---", "*".repeat(31))) {
            assertFalse(text, Typography.isSceneDividerLine(text))
        }
    }
}
