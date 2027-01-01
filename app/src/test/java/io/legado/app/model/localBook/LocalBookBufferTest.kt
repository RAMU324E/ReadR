package io.legado.app.model.localBook

import me.ag2s.epublib.domain.LazyResource
import me.ag2s.epublib.domain.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalBookBufferTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun txtWindowUsesRemainingBytesButFitsTheRequestedChapter() {
        val file = folder.newFile()
        file.writeBytes(ByteArray(120))
        file.inputStream().use {
            assertEquals(120, TextFile.windowSize(it, 0, 20))
            assertEquals(40, TextFile.windowSize(it, 80, 20))
            assertEquals(20, TextFile.windowSize(it, 110, 20))
        }
    }

    @Test
    fun txtStreamWithoutFileSizeKeepsFullWindow() {
        assertEquals(8 * 1024 * 1024, TextFile.windowSize("abc".byteInputStream(), 0, 3))
    }

    @Test
    fun smallEpubChapterStaysLazy() {
        val res = LazyResource({ error("Unexpected decompression") }, 44_999L, "ch.xhtml")
        assertFalse(res.isOversizedChapter())
        assertFalse(res.isInitialized)
    }

    @Test
    fun unknownEpubSizeUsesActualBytesAtSplitThreshold() {
        fun chapter(bytes: Int) = object : Resource(ByteArray(bytes), "ch.xhtml") {
            override fun getSize() = -1L
        }
        assertFalse(chapter(44_999).isOversizedChapter())
        assertTrue(chapter(45_000).isOversizedChapter())
    }
}
