package io.legado.app.model.localBook

import io.legado.app.help.book.RubyText
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubDomHelperTest {

    @Test
    fun encodeCompositeRubyVariants() {
        // Multi-pair inline ruby
        val el1 = Jsoup.parseBodyFragment("<ruby>東<rt>とう</rt>京<rt>きょう</rt></ruby>").selectFirst("ruby")!!
        val parsed1 = RubyText.parse(EpubDomHelper.encodeRubyElement(el1))
        assertEquals("東京", parsed1.text)
        assertEquals(2, parsed1.spans.size)
        assertEquals("とう", parsed1.spans[0].ruby)
        assertEquals(0, parsed1.spans[0].start)
        assertEquals(1, parsed1.spans[0].end)
        assertEquals("きょう", parsed1.spans[1].ruby)
        assertEquals(1, parsed1.spans[1].start)
        assertEquals(2, parsed1.spans[1].end)

        // Ruby with okurigana
        val el2 = Jsoup.parseBodyFragment("<ruby>思<rt>おも</rt>い<rt></rt>出<rt>で</rt></ruby>").selectFirst("ruby")!!
        val parsed2 = RubyText.parse(EpubDomHelper.encodeRubyElement(el2))
        assertEquals("思い出", parsed2.text)
        assertEquals(2, parsed2.spans.size)
        assertEquals(0 to 1, parsed2.spans[0].start to parsed2.spans[0].end)
        assertEquals("おも", parsed2.spans[0].ruby)
        assertEquals(2 to 3, parsed2.spans[1].start to parsed2.spans[1].end)
        assertEquals("で", parsed2.spans[1].ruby)

        // Tabular HTML5 <rb>/<rt> with <rp>
        val el3 = Jsoup.parseBodyFragment(
            "<ruby><rb>日</rb><rb>本</rb><rp>(</rp><rt>に</rt><rt>ほん</rt><rp>)</rp></ruby>"
        ).selectFirst("ruby")!!
        val parsed3 = RubyText.parse(EpubDomHelper.encodeRubyElement(el3))
        assertEquals("日本", parsed3.text)
        assertEquals(2, parsed3.spans.size)
        assertEquals("に", parsed3.spans[0].ruby)
        assertEquals("ほん", parsed3.spans[1].ruby)

        // XHTML 1.1 <rbc>/<rtc>
        val el4 = Jsoup.parseBodyFragment(
            "<ruby><rbc><rb>魔</rb><rb>法</rb></rbc><rtc><rt>ま</rt><rt>ほう</rt></rtc></ruby>"
        ).selectFirst("ruby")!!
        val parsed4 = RubyText.parse(EpubDomHelper.encodeRubyElement(el4))
        assertEquals("魔法", parsed4.text)
        assertEquals(2, parsed4.spans.size)
        assertEquals("ま", parsed4.spans[0].ruby)
        assertEquals("ほう", parsed4.spans[1].ruby)
    }

    @Test
    fun extractBodyRangeUsesDomNotStringMatching() {
        val html = """
            <body>
              <div class="sec"><a id="ch1"></a><p class="same">第一章正文A</p></div>
              <div class="sec"><a id="ch2"></a><p class="same">第二章正文B</p></div>
              <div class="sec"><a id="ch3"></a><p class="same">第三章正文C</p></div>
            </body>
        """.trimIndent()
        val body = Jsoup.parse(html).body()
        val ch1 = EpubDomHelper.extractBodyRange(body, "ch1", "ch2")
        assertTrue(ch1.text().contains("第一章正文A"))
        assertFalse(ch1.text().contains("第二章正文B"))

        val ch2 = EpubDomHelper.extractBodyRange(body, "ch2", "ch3")
        assertFalse(ch2.text().contains("第一章正文A"))
        assertTrue(ch2.text().contains("第二章正文B"))
        assertFalse(ch2.text().contains("第三章正文C"))
    }

    @Test
    fun coverDetectionDoesNotSwallowStoryChapters() {
        val coverBody = Jsoup.parse("<body><div><img src=\"cover.jpg\"/></div></body>").body()
        assertTrue(EpubDomHelper.isCoverPage("OEBPS/Text/cover.xhtml", coverBody))
        assertTrue(EpubDomHelper.isCoverPage("titlepage.xhtml", coverBody))

        val storyBody = Jsoup.parse("<body><p>${"故事正文内容很长。".repeat(20)}</p></body>").body()
        assertFalse(EpubDomHelper.isCoverPage("OEBPS/Text/discovery.xhtml", storyBody))
        assertFalse(EpubDomHelper.isCoverPage("OEBPS/Text/cover.xhtml", storyBody))
    }

    @Test
    fun unescapeTextKeepingImgTags() {
        val input = "A &amp; B &lt;test&gt; &quot;hi&quot;\n<img src=\"images/a&amp;b.jpg\">\n&hellip;结束"
        val out = EpubDomHelper.unescapeTextKeepingImgTags(input)
        assertEquals("A & B <test> \"hi\"\n<img src=\"images/a&amp;b.jpg\">\n…结束", out)
    }

    @Test
    fun detectAndExtractOversizedXhtmlSubChapters() {
        val para = "<p>" + "这是一段很长的正文章节测试内容，用于验证超大单文件二次拆章。".repeat(40) + "</p>"
        val html = buildString {
            append("<body><div class=\"main\">")
            append("<p>").append("序言文字内容。".repeat(50)).append("</p>")
            append("<h2>第一章 启程</h2>").append(para.repeat(5))
            append("<h2>第二章 相遇</h2>").append(para.repeat(5))
            append("<p>第三章 决战</p>").append(para.repeat(5))
            append("</div></body>")
        }
        val body = Jsoup.parse(html).body()
        val subs = EpubDomHelper.detectOversizedSubChapters(body, minTextLength = 10_000)
        assertEquals(4, subs.size)
        assertEquals("卷首", subs[0].title)
        assertEquals("第一章 启程", subs[1].title)
        assertEquals("第二章 相遇", subs[2].title)
        assertEquals("第三章 决战", subs[3].title)

        val ch2 = EpubDomHelper.extractBlockIndexRange(body, subs[2].startBlockIndex, subs[2].endBlockIndex)
        assertTrue(ch2.text().contains("第二章 相遇"))
        assertFalse(ch2.text().contains("第一章 启程"))
        assertFalse(ch2.text().contains("第三章 决战"))
    }

    @Test
    fun nestedRubyAndSpecialNameAnchorDoNotBreak() {
        val nested = Jsoup.parseBodyFragment(
            "<ruby><rb><ruby>漢<rt>かん</rt></ruby>字</rb><rt>かんじ</rt></ruby>"
        ).selectFirst("ruby")!!
        val parsed = RubyText.parse(EpubDomHelper.encodeRubyElement(nested))
        assertEquals("漢字", parsed.text)
        assertFalse(parsed.text.contains('\uE000'))
        assertEquals(1, parsed.spans.size)
        assertEquals("かんじ", parsed.spans[0].ruby)

        val html = "<body><a name=\"sec[1]\"></a><p>第一段</p><a name=\"sec[2]\"></a><p>第二段</p></body>"
        val range = EpubDomHelper.extractBodyRange(Jsoup.parse(html).body(), "sec[1]", "sec[2]")
        assertTrue(range.text().contains("第一段"))
        assertFalse(range.text().contains("第二段"))
    }

    @Test
    fun resolveRelativeHrefPreservesPlusAndDecodesPercent() {
        assertEquals(
            "Images/illust+01 彩插.jpg",
            EpubDomHelper.resolveRelativeHref("Text/ch01.xhtml", "../Images/illust+01%20%E5%BD%A9%E6%8F%92.jpg")
        )
        assertEquals(
            "OEBPS/img/a+b.png",
            EpubDomHelper.resolveRelativeHref("OEBPS/text/p1.xhtml", "../img/a+b.png")
        )
        assertEquals(
            "images/cover+1.jpg",
            EpubDomHelper.decodeUriPath("images/cover+1.jpg")
        )
        assertEquals(
            "images/cover+1 2.jpg",
            EpubDomHelper.decodeUriPath("images/cover+1%202.jpg")
        )
    }

    @Test
    fun decodeDataImageUriHandlesInlineBase64() {
        // 1x1 PNG header bytes "PNG"
        val dataUri = "data:image/png;base64,iVBORw0K"
        val bytes = EpubDomHelper.decodeDataImageUri(dataUri)
        assertTrue(bytes != null && bytes.size == 6)
        assertEquals(0x89.toByte(), bytes!![0])
        assertEquals(null, EpubDomHelper.decodeDataImageUri("Images/normal.png"))
    }
}
