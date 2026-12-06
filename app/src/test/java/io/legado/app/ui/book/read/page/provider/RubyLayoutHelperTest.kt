package io.legado.app.ui.book.read.page.provider

import io.legado.app.help.book.RubySpan
import org.junit.Assert.assertEquals
import org.junit.Test

class RubyLayoutHelperTest {

    @Test
    fun crossLineRubyPartitionsWithoutLossOrDuplication() {
        val span = RubySpan(start = 8, end = 12, ruby = "ファンタジー")
        val line1 = RubyLayoutHelper.sliceLineSpans(listOf(span), lineStart = 0, lineEnd = 10)
        val line2 = RubyLayoutHelper.sliceLineSpans(listOf(span), lineStart = 10, lineEnd = 20)

        assertEquals(1, line1.size)
        assertEquals(1, line2.size)
        assertEquals(8 to 10, line1[0].start to line1[0].end)
        assertEquals(10 to 12, line2[0].start to line2[0].end)
        assertEquals("ファンタジー", line1[0].ruby + line2[0].ruby)
    }

    @Test
    fun crossLineShortRubyOverLongBasePartitionsExactly() {
        val span = RubySpan(start = 5, end = 9, ruby = "あい")
        val l1 = RubyLayoutHelper.sliceLineSpans(listOf(span), 0, 6)
        val l2 = RubyLayoutHelper.sliceLineSpans(listOf(span), 6, 12)
        val combined = (l1 + l2).joinToString("") { it.ruby }
        assertEquals("あい", combined)
    }

    @Test
    fun sliceParagraphSpansShiftsOffsetsAfterInlineImage() {
        // Suppose prefix + <img src="a.jpg"> (len 17) + suffix starting at index 20
        val spans = listOf(
            RubySpan(start = 1, end = 3, ruby = "まえ"),
            RubySpan(start = 22, end = 24, ruby = "うしろ")
        )
        val afterImg = RubyLayoutHelper.sliceParagraphSpans(spans, sliceStart = 20, sliceEnd = 30)
        assertEquals(1, afterImg.size)
        assertEquals(RubySpan(start = 2, end = 4, ruby = "うしろ"), afterImg[0])
    }

    @Test
    fun remapSpansAfterPlaceholderReplacement() {
        val spans = listOf(RubySpan(start = 25, end = 27, ruby = "かんじ"))
        val remapped = RubyLayoutHelper.remapSpansAfterReplacements(
            spans,
            listOf(Triple(5, 20, 1)) // 15-char img tag replaced by 1-char placeholder (-14)
        )
        assertEquals(listOf(RubySpan(start = 11, end = 13, ruby = "かんじ")), remapped)
    }
}
