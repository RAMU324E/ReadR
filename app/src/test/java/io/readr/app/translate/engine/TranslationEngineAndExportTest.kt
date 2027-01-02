package io.readr.app.translate.engine

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.help.book.BookContent
import io.legado.app.help.book.FootnoteSpan
import io.legado.app.help.book.RubySpan
import io.readr.app.llm.OpenAiChatClient
import io.readr.app.llm.TranslateLlmConfig
import io.readr.app.translate.TranslateExportOptions
import io.readr.app.translate.model.GlossaryEntry
import io.readr.app.translate.store.GlossaryStore
import io.readr.app.translate.store.TranslationStore
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

class TranslationEngineAndExportTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { TranslationStore(temp.root) }
    private val glossary by lazy { GlossaryStore(temp.root) }
    private val book = Book(bookUrl = "book", name = "Novel", author = "Writer")
    private val chapter = BookChapter(title = "First")
    private val source = BookContent(false, listOf("Alice", "***", "<img src='a'/>", "Moon"), null)
    private val config = TranslateLlmConfig(useSharedEndpoint = false, apiUrl = "https://test.invalid",
        mainModel = "director", subModel = "translator", enableNativeWebSearch = false)
    private val requests = mutableListOf<JsonObject>()

    private fun reply(text: String) = mapOf("content" to text)
    private fun call(name: String, args: String = "{}") = mapOf("tool_calls" to listOf(
        mapOf("id" to name, "function" to mapOf("name" to name, "arguments" to args))
    ))

    private fun scripted(vararg messages: Map<String, Any>): OpenAiChatClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val buffer = Buffer()
            request.body!!.writeTo(buffer)
            requests += JsonParser.parseString(buffer.readUtf8()).asJsonObject
            val response = json.toJson(messages[requests.lastIndex])
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":$response}]}""".toResponseBody()).build()
        }.build()
        return OpenAiChatClient(http)
    }

    private fun toolOutput(turn: Int) =
        requests[turn].getAsJsonArray("messages").last().asJsonObject["content"].asString

    @Test fun repairsMissingAndDuplicateIdsThenRetranslatesOnlyRequestedLine() = runBlocking {
        val submit = "submit_chunk_translation"
        val client = scripted(
            call(submit, """{"items":[{"id":0,"dst":" " }]}"""),
            call(submit, """{"items":[{"id":0,"dst":"A"},{"id":3,"dst":"B"},{"id":3,"dst":"C"}]}"""),
            call(submit, """{"translatedTitle":"一","items":[{"id":3,"dst":"月"},{"id":0,"dst":"艾丽丝"}]}"""),
            reply("Done"), reply("""{"items":[{"id":3,"dst":"月亮"}]}""")
        )
        val agent = TranslatorSubagent(config, store, glossary, emptyList(), client)
        val original = agent.translateChapter(book, chapter, source)
        assertTrue(toolOutput(1).contains("Missing or blank IDs: [0, 3]"))
        assertTrue(toolOutput(2).contains("duplicate IDs"))
        assertEquals(listOf(0, 3), original.paragraphs.map { it.index })
        val fixed = agent.retranslateSpecificParagraphs(book, chapter, source, original, listOf(3), "Expand")
        assertEquals(original.paragraphs.first(), fixed.paragraphs.first())
        assertEquals("月亮", fixed.paragraphs.last().dst)
        assertEquals("一", fixed.translatedTitle)
        val messages = requests.last().getAsJsonArray("messages")
        assertEquals(2, messages.size())
        val prompt = JsonParser.parseString(messages.last().asJsonObject["content"].asString).asJsonObject
        assertEquals(3, prompt.getAsJsonArray("items").single().asJsonObject["id"].asInt)
        assertEquals("艾丽丝", prompt.getAsJsonArray("previous").single().asString)
    }

    @Test fun chunksKeepSourceIdsAndJoinLongParagraphs() = runBlocking {
        val lines = List(29) { "word" } + "月".repeat(2601)
        val first = (0..27).joinToString(",") { """{"id":$it,"dst":"word"}""" }
        val client = scripted(
            reply("""{"items":[$first]}"""), reply("""{"items":[{"id":28,"dst":"word"}]}"""),
            reply("""{"items":[{"id":29,"dst":"first"}]}"""), reply("""{"items":[{"id":29,"dst":"second"}]}""")
        )
        val result = TranslatorSubagent(config, store, glossary, emptyList(), client)
            .translateChapter(book, chapter, BookContent(false, lines, null))
        assertEquals(lines.indices.toList(), result.paragraphs.map { it.index })
        assertEquals("firstsecond", result.paragraphs.last().dst)
        val prompts = requests.map {
            JsonParser.parseString(it.getAsJsonArray("messages")[1].asJsonObject["content"].asString).asJsonObject
        }
        assertEquals(listOf(28, 1, 1, 1), prompts.map { it.getAsJsonArray("items").size() })
        assertEquals(2600, prompts[2].getAsJsonArray("items").single().asJsonObject["src"].asString.length)
        assertEquals("first", prompts.last().getAsJsonArray("previous").last().asString)
    }

    @Test fun directorChecksLockedNamesRepairsAndCommitsEvenWhenItSkipsAChapter() = runBlocking {
        val folder = book.getFolderName()
        glossary.upsertManual(folder, GlossaryEntry("Alice", dst = "爱丽丝"))
        val args = """{"chapterIndex":0}"""
        val client = scripted(
            call("inspect_batch_overview"),
            call("upsert_glossary", """{"entries":[{"src":"Moon","dst":"月"},{"src":"Alice","dst":"艾"}]}"""),
            call("translate_chapter", args),
            reply("""{"title":"一","items":[{"id":0,"dst":"艾"},{"id":3,"dst":"月"}]}"""),
            call("retranslate_segments", """{"chapterIndex":0,"paragraphIndices":[0],"instruction":"Use 爱丽丝"}"""),
            reply("""{"items":[{"id":0,"dst":"爱丽丝"}]}"""),
            call("commit_chapter", args), reply("Done"),
            reply("""{"title":"二","items":[{"id":0,"dst":"结束"}]}""")
        )
        val refreshed = mutableListOf<Int>()
        val director = MainTranslationDirector(config, store, glossary, emptyList(), client,
            source = { _, c -> if (c.index == 0) source else BookContent(false, listOf("End"), null) },
            refresh = { _, i -> refreshed += i })
        director.run(book, listOf(chapter, chapter.copy(index = 1, title = "Second")))
        assertTrue(toolOutput(1).contains("Moon"))
        assertEquals("1", toolOutput(2))
        assertTrue(toolOutput(4).contains("爱丽丝"))
        assertTrue(toolOutput(4).contains(""""paragraphIndex":0"""))
        assertTrue(toolOutput(6).contains(""""lockedViolations":[]"""))
        assertEquals("director", requests.first()["model"].asString)
        assertEquals("translator", requests[3]["model"].asString)
        assertEquals(listOf(0, 1), refreshed)
        assertEquals("爱丽丝", store.getChapter(folder, 0)!!.paragraphs.first().dst)
        assertEquals("二", store.getChapter(folder, 1)!!.translatedTitle)
        assertEquals(setOf("爱丽丝", "月"), glossary.resolveEffectiveEntries(folder).map { it.dst }.toSet())
    }

    @Test fun txtAndEpubPreserveBilingualRubyLinkedFootnotesAndEmbeddedImages() = runBlocking {
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val original = BookContent(
            false,
            listOf("月1", "　　<img src=\"OEBPS/images/illust.png\"/>", "　　<img src=\"missing.png\"/>"),
            null,
            listOf(listOf(RubySpan(0, 1, "つき")), emptyList(), emptyList()),
            listOf(listOf(FootnoteSpan(1, 2, "1", "原注")), emptyList(), emptyList()),
        )
        val client = scripted(reply("""{"title":"Night","items":[{"id":0,"dst":"Moon & sky⟦FN0⟧"}],
            "footnotes":[{"id":0,"fnId":0,"dst":"Note"}]}"""))
        val translated = TranslatorSubagent(config, store, glossary, emptyList(), client)
            .translateChapter(book, chapter, original)
        store.saveChapter(book.getFolderName(), translated)
        val chapters = listOf(chapter, chapter.copy(index = 1, title = "Other"))
        val exporter = TranslationBookExporter(
            store,
            source = { _, c -> if (c.index == 0) original else BookContent(false, listOf("Untranslated"), null) },
            imageLoader = { _, src -> if (src == "OEBPS/images/illust.png") pngMagic else null },
        )
        for (bilingual in listOf(false, true)) {
            val txt = ByteArrayOutputStream()
            exporter.write(book, chapters, TranslateExportOptions("txt", bilingual), txt)
            val text = txt.toString("UTF-8")
            assertTrue(text.contains("Novel\nWriter") && text.contains("Moon & sky1"))
            assertFalse(text.contains("<img"))
            assertEquals(bilingual, text.contains("月1\nMoon"))
            assertTrue(text.contains("Untranslated"))
            val epub = ByteArrayOutputStream()
            exporter.write(book, chapters, TranslateExportOptions("epub", bilingual, true), epub)
            val entries = linkedMapOf<String, ByteArray>()
            ZipInputStream(epub.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes()
                }
            }
            assertEquals("mimetype", entries.keys.first())
            assertEquals("application/epub+zip", entries["mimetype"]!!.toString(Charsets.UTF_8))
            assertTrue(entries.getValue("META-INF/container.xml").toString(Charsets.UTF_8).contains("OEBPS/content.opf"))
            val opf = entries.getValue("OEBPS/content.opf").toString(Charsets.UTF_8)
            assertTrue(opf.contains("chapter-0.xhtml"))
            assertTrue(opf.contains("images/img-1.png"))
            assertArrayEquals(pngMagic, entries.getValue("OEBPS/images/img-1.png"))
            assertFalse(entries.containsKey("OEBPS/chapter-1.xhtml"))
            assertTrue(entries.getValue("OEBPS/css/style.css").toString(Charsets.UTF_8).contains("0.88em"))
            val html = entries.getValue("OEBPS/chapter-0.xhtml").toString(Charsets.UTF_8)
            assertEquals(bilingual, html.contains("<ruby>月<rt>つき</rt></ruby>"))
            assertTrue(html.contains("Moon &amp; sky"))
            assertTrue(html.contains("""<p class="illust"><img src="images/img-1.png" alt=""/></p>"""))
            assertFalse(html.contains("&lt;img"))
            assertFalse(html.contains("missing.png"))
            assertTrue(html.contains("""href="#fn-1" epub:type="noteref">[1]</a>"""))
            assertTrue(html.contains("""<aside id="fn-1" epub:type="footnote""""))
            assertTrue(html.contains("Note"))
        }
    }

    @Test fun combinesGlobalAndBookStyleAndParsesCustomPresets() {
        val folder = book.getFolderName()
        glossary.setStyleDirective(folder, "本书使用第一人称。", "我的预设")
        assertEquals("我的预设", glossary.readBookGlossary(folder).stylePresetName)
        val global = config.copy(customPrompt = "  日式轻小说文风  ")
        assertEquals("日式轻小说文风\n本书使用第一人称。", effectiveStyle(global, glossary, folder))
        assertEquals("本书使用第一人称。", effectiveStyle(config, glossary, folder))

        val builtInPrompt = TranslateLlmConfig.BUILT_IN_STYLE_PRESETS[1].prompt
        val presets = listOf(
            io.readr.app.llm.StylePreset("古风", "半文言雅致译文"),
            io.readr.app.llm.StylePreset("我的轻小说", builtInPrompt)
        )
        val roundTrip = TranslateLlmConfig.parseStylePresets(TranslateLlmConfig.serializeStylePresets(presets))
        assertEquals(presets, roundTrip)
        assertEquals("默认直译", TranslateLlmConfig.resolveActivePresetName("", "", roundTrip))
        assertEquals("古风", TranslateLlmConfig.resolveActivePresetName("半文言雅致译文", "古风", roundTrip))
        assertEquals("我的轻小说", TranslateLlmConfig.resolveActivePresetName(builtInPrompt, "我的轻小说", roundTrip))
        assertEquals("日式轻小说", TranslateLlmConfig.resolveActivePresetName(builtInPrompt, "日式轻小说", roundTrip))
        assertEquals("", TranslateLlmConfig.resolveActivePresetName("其他临时要求", "古风", roundTrip))
        assertTrue(TranslateLlmConfig.parseStylePresets("not-json").isEmpty())
    }
}
