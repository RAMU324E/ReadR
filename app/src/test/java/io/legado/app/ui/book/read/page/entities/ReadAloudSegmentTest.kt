package io.legado.app.ui.book.read.page.entities

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAloudSegmentTest {
    private data class Line(
        override val text: String,
        override val readAloudText: String = text,
        override val isParagraphEnd: Boolean = false,
        override val readAloudDisplayToSpeakMap: IntArray = intArrayOf(0)
    ) : ReadAloudLine {
        override val speakRole: Byte = 0
        override val paragraphNum = 1
        override val readAloudSpeakToDisplayMap = intArrayOf(0)
    }

    private fun chapter(vararg pages: Line) = object : ReadAloudPages {
        override val lastIndex = pages.lastIndex
        override fun linesAt(index: Int) = listOf(pages[index])
    }

    @Test
    fun fullChapterCompatibilityIgnoresPageBreaksButChecksTextAndOffsets() {
        val end = Line("gh", isParagraphEnd = true)
        val narrow = chapter(Line("ab"), Line("cd"), Line("ef"), end)
        val wide = chapter(Line("abc"), Line("def"), end)
        assertFalse(
            areReadAloudSegmentsCompatible(
                narrow.getNeedReadAloudSegments(0, false, 0, 1),
                wide.getNeedReadAloudSegments(0, false, 0, 1)
            )
        )

        val original = narrow.getNeedReadAloudSegments(0, false, 0)
        assertEquals("abcdefgh", original.single().displayText)
        assertTrue(areReadAloudSegmentsCompatible(original, wide.getNeedReadAloudSegments(0, false, 0)))

        fun compatibleWith(lastLine: Line): Boolean {
            val changed = chapter(Line("abc"), Line("def"), lastLine)
            return areReadAloudSegmentsCompatible(original, changed.getNeedReadAloudSegments(0, false, 0))
        }
        assertFalse(compatibleWith(end.copy(text = "Gh")))
        assertFalse(compatibleWith(end.copy(readAloudText = "GH")))
        assertFalse(compatibleWith(end.copy(readAloudDisplayToSpeakMap = intArrayOf(0, 0, 2))))
    }

    private fun segment(map: IntArray = intArrayOf(0, 1)) = ReadAloudSegment(
        displayText = "ab",
        speakText = "ab",
        speakToDisplayMap = map,
        displayToSpeakMap = map.copyOf()
    )

    @Test
    fun compatibilityUsesContentEqualsForOffsetMaps() {
        assertTrue(areReadAloudSegmentsCompatible(listOf(segment()), listOf(segment())))
        assertFalse(
            areReadAloudSegmentsCompatible(
                listOf(segment()), listOf(segment(intArrayOf(0, 2)))
            )
        )
    }
}
