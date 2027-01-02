package io.readr.app.translate

import io.legado.app.help.book.BookContent
import io.legado.app.help.book.FootnoteSpan
import io.legado.app.help.book.RubySpan
import io.legado.app.ui.book.read.page.provider.TypographyStyleHelper
import io.readr.app.translate.model.ChapterTranslation
import io.readr.app.translate.model.GlossaryEntry
import io.readr.app.translate.model.PositionMapper
import io.readr.app.translate.model.SegmentCodec
import io.readr.app.translate.model.TranslationComposer
import io.readr.app.translate.model.TranslationModes
import io.readr.app.translate.model.TranslatedParagraph
import io.readr.app.translate.store.GlossaryStore
import io.readr.app.translate.store.TranslationStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslateModelsAndStoresTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun segmentCodecPreservesHintsAndFootnotes() {
        val encoded = SegmentCodec.encodeParagraphForLlm(
            "　超電磁砲と漢字注",
            listOf(RubySpan(1, 5, "レールガン"), RubySpan(6, 8, "かんじ")),
            listOf(FootnoteSpan(8, 9, "注", "note")),
        )
        assertTrue(encoded.text.contains("超電磁砲(レールガン)"))
        assertFalse(encoded.text.contains("漢字(かんじ)"))
        assertTrue(encoded.text.contains("⟦FN0⟧"))
        val decoded = SegmentCodec.decodeTranslatedParagraph(
            "訳⟦FN0⟧",
            listOf(FootnoteSpan(0, 1, "注", "原注")),
            mapOf(0 to "译注"),
        )
        assertEquals("訳注", decoded.first)
        assertEquals(1, decoded.second.single().start)
        assertEquals("译注", decoded.second.single().content)
        assertEquals(
            "缺注",
            SegmentCodec.decodeTranslatedParagraph("缺", listOf(FootnoteSpan(0, 1, "注", "原注")), emptyMap()).first,
        )
    }

    @Test
    fun composerMapsOriginalReplaceAndBilingualPositions() {
        val source = BookContent(false, listOf("甲", "乙"), null)
        val translation = ChapterTranslation(
            chapterIndex = 0,
            chapterTitle = "C",
            translatedTitle = "T",
            sourceContentHash = source.toString().hashCode().toString(),
            targetLang = "en",
            model = "m",
            updatedAt = 1,
            paragraphs = listOf(TranslatedParagraph(0, 1, "A"), TranslatedParagraph(1, 2, "B")),
        )
        val off = TranslationComposer.compose("C", source, null, TranslationModes.MODE_OFF)
        assertTrue(off.content.positionMapper.isIdentity)
        val replaced = TranslationComposer.compose("C", source, translation, TranslationModes.MODE_REPLACE)
        assertEquals(listOf("A", "B"), replaced.content.textList)
        val replacedMapper = replaced.content.positionMapper
        assertEquals(2, replacedMapper.displayToSourcePos(replacedMapper.sourceToDisplayPos(2)))
        val bilingual = TranslationComposer.compose("C", source, translation, TranslationModes.MODE_BILINGUAL)
        assertEquals(listOf("甲", "A", "乙", "B"), bilingual.content.textList)
        assertEquals(TranslationModes.ROLE_PRIMARY, bilingual.content.paragraphRoles[1])
        assertTrue(bilingual.content.positionMapper.displayToSourcePos(2) < 2)
        assertTrue(bilingual.content.positionMapper.displayToSourcePos(6) >= 2)
    }

    @Test
    fun translatedFootnoteFollowsIndentAfterAnEditedParagraph() {
        val source = BookContent(
            false,
            listOf("已改", "　　原注"),
            null,
            footnoteList = listOf(emptyList(), listOf(FootnoteSpan(3, 4, "注", "note"))),
        )
        val translation = ChapterTranslation(
            chapterIndex = 0,
            chapterTitle = "C",
            translatedTitle = "T",
            sourceContentHash = "old",
            targetLang = "en",
            model = "m",
            updatedAt = 1,
            paragraphs = listOf(
                TranslatedParagraph(0, "旧".hashCode(), "old"),
                TranslatedParagraph(1, source.textList[1].hashCode(), " A⟦FN0⟧B"),
            ),
        )
        for (mode in listOf(TranslationModes.MODE_REPLACE, TranslationModes.MODE_BILINGUAL)) {
            val chapter = TranslationComposer.compose("C", source, translation, mode)
            val text = chapter.content.textList
            val note = chapter.content.footnoteList.last().single()
            assertEquals("已改", text.first())
            assertEquals("　　A注B", text.last())
            assertEquals("注", text.last().substring(note.start, note.end))
            assertEquals(3, chapter.content.positionMapper.displayParaStarts[1])
            assertEquals(chapter.content.toString().length, chapter.content.positionMapper.displayParaStarts.last())
        }
    }

    @Test
    fun forwardPageStartDoesNotRoundBackAcrossThePageBoundary() {
        val mapper = PositionMapper(intArrayOf(0, 10), intArrayOf(0, 30)).withTitle(2, 7)
        assertEquals(7, mapper.sourceToDisplayPos(2))
        val pageStart = 11
        assertTrue(mapper.sourceToDisplayPos(mapper.displayToSourcePos(pageStart)) < pageStart)
        assertTrue(mapper.sourceToDisplayPos(mapper.pageStartToSourcePos(pageStart)) >= pageStart)
        assertEquals(12, mapper.pageStartToSourcePos(37))
    }

    @Test
    fun translationStoreHistoryManualLockAndArchive() {
        val root = tempFolder.newFolder("readr-translate")
        val store = TranslationStore(root)
        assertNull(store.getChapter("missing", 0))
        assertFalse(File(root, "missing/chapters").exists())
        fun chapter(version: Int) = ChapterTranslation(
            chapterIndex = 1,
            chapterTitle = "C",
            translatedTitle = "T",
            sourceContentHash = "h",
            targetLang = "en",
            model = "m",
            updatedAt = version.toLong(),
            paragraphs = listOf(TranslatedParagraph(0, 1, "v$version")),
        )
        store.saveChapter("book", chapter(1))
        store.saveChapter("book", chapter(2))
        store.editParagraphManually("book", 1, 0, "manual")
        store.saveChapter("book", chapter(3))
        store.saveChapter("book", chapter(4))
        assertEquals("manual", store.getChapter("book", 1)!!.paragraphs.single().dst)
        assertEquals(3, store.getHistoryCount("book", 1))
        assertEquals("manual", store.rollbackChapter("book", 1)!!.paragraphs.single().dst)
        val glossary = GlossaryStore(root)
        glossary.upsertManual("book", GlossaryEntry("甲", dst = "A"))
        val archive = ByteArrayOutputStream()
        store.exportArchive("book", "Book", "Author", glossary, archive)
        val importedRoot = tempFolder.newFolder("readr-import")
        val importedStore = TranslationStore(importedRoot)
        val importedGlossary = GlossaryStore(importedRoot)
        val summary = importedStore.importArchive("book", importedGlossary, ByteArrayInputStream(archive.toByteArray()))
        assertEquals(1, summary.chaptersImported)
        assertEquals("manual", importedStore.getChapter("book", 1)!!.paragraphs.single().dst)
    }

    @Test
    fun glossaryLocksSharesCopiesAndParsesFormats() {
        val root = tempFolder.newFolder("readr-glossary")
        val store = GlossaryStore(root)
        store.upsertManual("one", GlossaryEntry("Al", dst = "艾尔"))
        assertEquals(0, store.upsertFromAgent("one", listOf(GlossaryEntry("Al", dst = "wrong")), "Al walks"))
        assertEquals(0, store.upsertFromAgent("one", listOf(GlossaryEntry("幻觉", dst = "hallucination")), "没有这个词"))
        store.upsertManual("one", GlossaryEntry("甲", dst = "A"))
        val shared = store.shareLiveBetweenBooks("one", "two", "Volumes")
        assertTrue(store.readBookGlossary("two").linkedGlossaryIds.contains(shared))
        assertEquals("A", store.resolveEffectiveEntries("two").first { it.src == "甲" }.dst)
        assertEquals(2, store.copyFromBook("one", "three"))
        assertEquals(1, store.importStandalone("原文\t译文\t备注").size)
        assertEquals(1, store.importStandalone("{\"原文\":\"译文\"}").size)
        assertEquals(0, store.matchForText("one", "also").count { it.src == "Al" })
        assertEquals(1, store.matchForText("one", "Al went").count { it.src == "Al" })
        val txStore = TranslationStore(root)
        txStore.saveChapter("one", ChapterTranslation(
            chapterIndex = 0, chapterTitle = "C", translatedTitle = "T", sourceContentHash = "h",
            targetLang = "zh", model = "m", updatedAt = 1, paragraphs = listOf(TranslatedParagraph(0, 1, "a"))
        ))
        store.upsertManual("one", GlossaryEntry("Hero", dst = "勇者", aliases = listOf("Al-kun")))
        assertEquals(
            listOf(0 to 1),
            store.findAffectedSegments("one", "Hero", mapOf(0 to listOf("also safe", "Al-kun arrived")), txStore)
        )
        assertTrue(store.findAffectedSegments("one", "Al", mapOf(0 to listOf("also safe")), txStore).isEmpty())
    }

    @Test
    fun composerPreservesTranslationsAcrossIndentChangesAndMapsImagesAsOneChar() {
        val rawUnindented = listOf("<img src=\"images/cover_001.jpg\">", "原文段落")
        val translation = ChapterTranslation(
            chapterIndex = 0,
            chapterTitle = "C",
            translatedTitle = "T",
            sourceContentHash = SegmentCodec.chapterHash(rawUnindented),
            targetLang = "zh",
            model = "m",
            updatedAt = 1,
            paragraphs = listOf(TranslatedParagraph(1, SegmentCodec.contentHash("原文段落"), "译文段落")),
        )
        val reindented = BookContent(false, listOf("　　<img src=\"images/cover_001.jpg\">", "　　原文段落"), null)
        val composed = TranslationComposer.compose("C", reindented, translation, TranslationModes.MODE_BILINGUAL)
        assertEquals(listOf("　　<img src=\"images/cover_001.jpg\">", "　　原文段落", "　　译文段落"), composed.content.textList)
        // Block image drops blank leading indentation and occupies 1 display char + 1 newline -> offset 2.
        assertEquals(2, composed.content.positionMapper.sourceParaStarts[1])
        assertEquals(2, composed.content.positionMapper.displayParaStarts[1])
        val inlineComposed = TranslationComposer.compose(
            "C", reindented, translation, TranslationModes.MODE_BILINGUAL, inlineImages = true
        )
        // Inline TEXT image keeps the 2-char indentation + 1 image char + 1 newline -> offset 4.
        assertEquals(4, inlineComposed.content.positionMapper.sourceParaStarts[1])
        assertEquals(4, inlineComposed.content.positionMapper.displayParaStarts[1])
    }

    @Test
    fun composerSplitsLongBilingualMonologuePreservingRubyQuoteKindsAndPositionMapper() {
        val rawPara = "　　『なんてことだ、この学園都市の裏側でこんな実験がずっと続いていたなんて信じられない！" +
            "　あいつらは最初からおれたちを実験動物として扱うつもりだったんだ！" +
            "　これまで信じてきた仲間との日々まで全部が偽物だったとでも言うつもりなのか！" +
            "　しかもあの超電磁砲の威力まで計算に入れたうえで、わざとこの地下施設へ誘い込んだというのか！" +
            "　どれだけ冷酷な連中ならそんな非道な計画を平然と実行できるんだ！" +
            "　ふざけるな、誰がそんな茶番に付き合ってやるもんか、絶対に許さない！" +
            "　今すぐここで全員を叩き潰して、あいつらの計画を根こそぎぶち壊してやる！" +
            "　この街に隠された闇をすべて白日の下に晒して、二度と誰も傷つかないようにしてやる！" +
            "　覚悟しておけよ、おまえたちを絶対に逃がしはしないからな！』"
        val dstPara = "“怎么会这样，真不敢相信在这座学园都市的暗面竟然一直持续着这样的实验！" +
            "那些家伙从一开始就打算把我们当成实验动物来摆布！" +
            "难道说连迄今为止深信不疑的与同伴共度的日常也全都是虚假的吗！" +
            "而且竟然连那招超电磁炮的威力都算计在内，故意把我们引诱到这座地下设施里来！" +
            "究竟要冷酷到什么地步，才能如此面不改色地执行这般惨无人道的计划！" +
            "别开玩笑了，谁会陪他们演这种荒唐的闹剧，我绝对饶不了他们！" +
            "我现在就要在这里把他们全都揍趴下，把他们的计划连根彻底摧毁！" +
            "我要把潜藏在这座城市里的黑暗统统公之于众，绝不再让任何人受到伤害！" +
            "给我做好觉悟吧，我绝对不会放跑你们任何一个人的！”"
        assertTrue(rawPara.length > 300)
        assertTrue(dstPara.length > 220)

        val railgunStart = rawPara.indexOf("超電磁砲")
        val railgunSpan = RubySpan(railgunStart, railgunStart + 4, "レールガン")
        val source = BookContent(
            false,
            listOf(rawPara, "　　次の短い段。"),
            null,
            rubyList = listOf(listOf(railgunSpan), emptyList()),
        )
        val translation = ChapterTranslation(
            chapterIndex = 0,
            chapterTitle = "C",
            translatedTitle = "T",
            sourceContentHash = SegmentCodec.chapterHash(source.textList),
            targetLang = "zh",
            model = "m",
            updatedAt = 1,
            paragraphs = listOf(
                TranslatedParagraph(0, SegmentCodec.contentHash(rawPara), dstPara),
                TranslatedParagraph(1, SegmentCodec.contentHash("　　次の短い段。"), "下一段很短。"),
            ),
        )

        val unsplit = TranslationComposer.compose(
            "C", source, translation, TranslationModes.MODE_BILINGUAL,
            indent = "　　", splitLongBilingual = false, quoteInnerDistinct = true,
        )
        assertEquals(4, unsplit.content.textList.size)
        assertTrue(unsplit.content.precomputedQuoteKinds.isEmpty())

        val split = TranslationComposer.compose(
            "C", source, translation, TranslationModes.MODE_BILINGUAL,
            indent = "　　", splitLongBilingual = true, quoteInnerDistinct = true,
        )
        val lines = split.content.textList
        // Paragraph 0 split into >= 3 interleaved (orig, dst) pairs + 2 lines for paragraph 1.
        val pairCount = (lines.size - 2) / 2
        assertTrue("Expected at least 3 split pairs, got $pairCount", pairCount >= 3)
        assertEquals(lines.size, split.content.paragraphRoles.size)
        assertEquals(lines.size, split.content.speakRoles.size)
        assertEquals(lines.size, split.content.precomputedQuoteKinds.size)

        for (b in 0 until pairCount) {
            assertEquals(TranslationModes.ROLE_SECONDARY, split.content.paragraphRoles[b * 2])
            assertEquals(TranslationModes.ROLE_PRIMARY, split.content.paragraphRoles[b * 2 + 1])
            assertEquals(TranslationModes.SPEAK_ORIGINAL, split.content.speakRoles[b * 2])
            assertEquals(TranslationModes.SPEAK_TRANSLATED, split.content.speakRoles[b * 2 + 1])
        }

        // Verify middle beat has neither opening nor closing quote char, yet keeps precomputed quote highlighting!
        val middleOrigIdx = 2
        val middleDstIdx = 3
        val middleOrig = lines[middleOrigIdx]
        val middleDst = lines[middleDstIdx]
        assertFalse(middleOrig.contains('『') || middleOrig.contains('』'))
        assertFalse(middleDst.contains('“') || middleDst.contains('”'))
        val middleOrigKinds = split.content.precomputedQuoteKinds[middleOrigIdx]!!
        val middleDstKinds = split.content.precomputedQuoteKinds[middleDstIdx]!!
        assertEquals(middleOrig.length, middleOrigKinds.size)
        assertEquals(middleDst.length, middleDstKinds.size)
        assertEquals(TypographyStyleHelper.QUOTE_NONE, middleOrigKinds[0])
        assertEquals(TypographyStyleHelper.QUOTE_INNER, middleOrigKinds[2])
        assertEquals(TypographyStyleHelper.QUOTE_INNER, middleOrigKinds.last())
        assertEquals(TypographyStyleHelper.QUOTE_NONE, middleDstKinds[0])
        assertEquals(TypographyStyleHelper.QUOTE_PRIMARY, middleDstKinds[2])
        assertEquals(TypographyStyleHelper.QUOTE_PRIMARY, middleDstKinds.last())

        // Verify remapped RubySpan still points to exact kanji base word "超電磁砲".
        val rubyMatches = split.content.rubyList.mapIndexedNotNull { idx, spans ->
            spans.firstOrNull()?.let { span -> lines[idx].substring(span.start, span.end) to span.ruby }
        }
        assertEquals(listOf("超電磁砲" to "レールガン"), rubyMatches)

        // Verify PositionMapper display length matches joined textList length to the exact char.
        val expectedDisplayTotal = lines.sumOf { it.length } + lines.size - 1
        assertEquals(expectedDisplayTotal, split.content.positionMapper.displayParaStarts.last())
    }
}
