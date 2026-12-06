package me.ag2s.epublib.epub

import me.ag2s.epublib.domain.EpubBook
import me.ag2s.epublib.domain.MediaTypes
import me.ag2s.epublib.domain.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NCXDocumentV3Test {

    @Test
    fun selectsTocNavOverLandmarksAndHandlesSpanVolumeAndRuby() {
        val navHtml = """
            <?xml version="1.0" encoding="utf-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <body>
                <nav epub:type="landmarks">
                  <ol>
                    <li><a href="text/ch1.xhtml">Start</a></li>
                  </ol>
                </nav>
                <nav epub:type="toc" id="toc">
                  <ol>
                    <li>
                      <span>第一巻</span>
                      <ol>
                        <li><a href="text/ch1.xhtml">第1話 <ruby>異世界<rt>いせかい</rt></ruby>転生</a></li>
                        <li><span><a href="text/ch2.xhtml#sec2">第2話 旅立ち</a></span></li>
                      </ol>
                    </li>
                  </ol>
                </nav>
              </body>
            </html>
        """.trimIndent()

        val book = EpubBook()
        val navRes = Resource("nav", navHtml.toByteArray(Charsets.UTF_8), "OEBPS/nav.xhtml", MediaTypes.XHTML)
        val ch1 = Resource("ch1", "<html/>".toByteArray(), "OEBPS/text/ch1.xhtml", MediaTypes.XHTML)
        val ch2 = Resource("ch2", "<html/>".toByteArray(), "OEBPS/text/ch2.xhtml", MediaTypes.XHTML)
        book.resources.add(navRes)
        book.resources.add(ch1)
        book.resources.add(ch2)
        book.spine.tocResource = navRes

        NCXDocumentV3.read(book, EpubReader())

        val roots = book.tableOfContents.tocReferences
        assertEquals(1, roots.size)
        assertEquals("第一巻", roots[0].title)
        assertNull(roots[0].resource)
        assertEquals(2, roots[0].children.size)
        assertEquals("第1話 異世界転生", roots[0].children[0].title)
        assertEquals("OEBPS/text/ch1.xhtml", roots[0].children[0].resource.href)
        assertEquals("第2話 旅立ち", roots[0].children[1].title)
        assertEquals("sec2", roots[0].children[1].fragmentId)
    }
}
