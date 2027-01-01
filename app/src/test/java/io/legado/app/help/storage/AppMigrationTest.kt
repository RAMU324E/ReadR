package io.legado.app.help.storage

import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.BookType
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookChapter
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.MD5Utils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import javax.crypto.AEADBadTagException

class AppMigrationTest {
    private val debug = "io.legado.app.debug"
    private val release = "io.readr.app"
    private val legacy = "io.legado.app.release"
    @get:Rule
    val temp = TemporaryFolder()
    private val book = AppMigration.LocalBookTransfer(
        "7", "/data/$debug/files/书.epub", "书.epub", "data", "toc", 1_721_234_567_000L
    )

    @Test
    fun encryptedMetadataAuthenticatesSecretsAndBookMapping() {
        val meta = AppMigration.MigrationMeta(
            sourcePackage = debug,
            sourceVersionName = "1.0",
            backupPassword = "backup-password",
            ttsEmotionLlmApiKey = "private-api-key",
            ttsEmotionLlmUrl = "https://llm.example/v1?token=private-token",
            localBooks = listOf(book),
            skipped = 2,
            backupDigest = "backup"
        )
        val key = ByteArray(32) { it.toByte() }
        val encrypted = AppMigration.encryptMeta(meta, key)
        assertFalse(encrypted.contentEquals(AppMigration.encryptMeta(meta, key)))
        val decoded = AppMigration.decryptMeta(encrypted, key)
        assertEquals(meta, decoded)
        assertEquals(1_721_234_567_000L, decoded.localBooks.single().originalLastModified)
        val file = temp.newFile()
        AppMigration.preserveTimestamp(file, decoded.localBooks.single().originalLastModified)
        assertEquals(book.originalLastModified, file.lastModified())
        AppMigration.preserveTimestamp(file, 0)
        assertEquals(book.originalLastModified, file.lastModified())
        assertThrows(AEADBadTagException::class.java) {
            AppMigration.decryptMeta(encrypted, ByteArray(32))
        }
        encrypted[15] = (encrypted[15].toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) {
            AppMigration.decryptMeta(encrypted, key)
        }
    }

    @Test
    fun rejectedTimestampsDoNotStopMigration() {
        val file = object : File(temp.root, "untouched.txt") {
            override fun setLastModified(time: Long): Boolean = throw SecurityException()
        }
        AppMigration.preserveTimestamp(file, book.originalLastModified)
        AppMigration.preserveTimestamp(File(temp.root, "missing"), book.originalLastModified)
    }

    @Test
    fun onlyOtherVariantsCanRequestExport() {
        for (own in listOf(debug, release)) {
            for (caller in listOf(debug, release)) {
                assertEquals(own != caller, AppMigration.isAllowedCallerPackage(caller, own))
            }
            assertFalse(AppMigration.isAllowedCallerPackage(null, own))
            assertFalse(AppMigration.isAllowedCallerPackage(legacy, own))
            assertFalse(AppMigration.isAllowedCallerPackage("io.legado.app", own))
            assertFalse(AppMigration.isAllowedCallerPackage("io.legado.app.fake", own))
        }
    }

    @Test
    fun countsOnlyIncomingExternalStorageLocalBooks() {
        val provider = "content://com.android.externalstorage.documents"
        fun local(url: String) = Book(bookUrl = url, type = BookType.text or BookType.local)
        val books = listOf(
            local("$provider/tree/primary%3ADownload/document/primary%3ADownload%2Fa.epub"),
            local("$provider/document/1234-5678%3ABooks%2Fb.txt"),
            Book(bookUrl = "$provider/document/primary%3Ac.txt", type = 0, origin = BookType.localTag),
            local("/storage/emulated/0/Download/d.txt"),
            local("content://other.documents/document/primary%3Ae.txt"),
            local("$provider/document/primary%3A..%2Fsecret"),
            Book(bookUrl = "$provider/document/primary%3Af.txt", origin = "https://source.example"),
            Book(bookUrl = "https://source.example/book", origin = "https://source.example")
        )
        assertEquals(3, AppMigration.countSafLocalBooks(books))
        assertEquals(0, AppMigration.countSafLocalBooks(emptyList()))
    }

    @Test
    fun exportsBothEpubCoversAndFallsBackToHashedFile() {
        val covers = temp.newFolder("covers")
        val epub = Book(
            bookUrl = book.originalBookUrl, originName = "书.epub", type = BookType.local,
            customCoverUrl = File(covers, "custom.jpg").apply { writeText("custom") }.path,
            coverUrl = File(covers, "embedded.jpg").apply { writeText("embedded") }.path
        )
        val hashed = File(LocalBook.getCoverPath(epub, covers)).apply { writeText("fallback") }
        val archive = temp.newFile()
        AppMigration.MigrationZip(archive.outputStream(), AppMigration.TransferBudget()).use { zip ->
            val exporter = AppMigration.CoverExporter(covers, zip)
            val exported = exporter.exportBook(epub)
            assertEquals("covers/custom.jpg", exported.customCoverUrl)
            assertEquals("covers/embedded.jpg", exported.coverUrl)
            val stale = epub.copy(coverUrl = "covers/missing.jpg")
            assertEquals("covers/${hashed.name}", exporter.exportBook(stale).coverUrl)
        }
        ZipFile(archive).use { zip ->
            fun read(name: String) = zip.getInputStream(zip.getEntry("covers/$name"))
                .bufferedReader().use { it.readText() }
            assertEquals("custom", read("custom.jpg"))
            assertEquals("embedded", read("embedded.jpg"))
            assertEquals("fallback", read(hashed.name))
        }
    }

    @Test
    fun preservesMergedCoverUrlsEvenWhenAHashedCoverExists() {
        val covers = temp.newFolder("covers")
        val epub = Book(bookUrl = book.originalBookUrl, type = BookType.local)
        val hashed = File(LocalBook.getCoverPath(epub, covers)).apply { writeText("old") }
        AppMigration.MigrationZip(temp.newFile().outputStream(), AppMigration.TransferBudget()).use { zip ->
            val exporter = AppMigration.CoverExporter(covers, zip)
            for (url in listOf("http://a/b.jpg", "HTTPS://a/b.jpg", "data:image/png;base64,AA==")) {
                val exported = exporter.exportBook(epub.copy(coverUrl = url))
                assertEquals(url, exported.coverUrl)
                AppMigration.LocalCoverStage(covers).use { stage ->
                    AppMigration.restoreLocalCover(exported, stage, mapOf(hashed.name to hashed.path))
                    assertEquals(url, exported.coverUrl)
                    assertEquals(url, AppMigration.remapLocalBook(exported, "/new.epub", stage).coverUrl)
                }
            }
        }
    }

    @Test
    fun unrelatedCoverBasenamesCannotReplaceLocalOrCustomCovers() {
        val covers = temp.newFolder("covers")
        val staged = temp.newFolder("staged")
        val epub = Book(bookUrl = book.originalBookUrl, type = BookType.local, coverUrl = "/other/covers/x.jpg")
        val target = File(LocalBook.getCoverPath(epub, covers))
        val collision = File(staged, target.name).apply { writeText("custom") }
        val custom = File(AppMigration.installCustomCover(collision, covers))
        val embedded = File(staged, "x.jpg").apply { writeText("embedded") }
        val files = mapOf(embedded.name to embedded.path)
        AppMigration.LocalCoverStage(covers).use { stage ->
            AppMigration.restoreLocalCover(epub, stage, files, staged)
            stage.commit()
        }
        assertFalse(target.exists())
        epub.coverUrl = "covers/x.jpg"
        AppMigration.LocalCoverStage(covers).use { stage ->
            AppMigration.restoreLocalCover(epub, stage, files, staged)
            stage.commit()
        }
        assertEquals("embedded", target.readText())
        assertEquals("custom", custom.readText())
    }

    @Test
    fun restoresRenamedEpubCoverAndCopiesItWhenPrivateBookIsRemapped() {
        val covers = temp.newFolder("covers")
        val epub = Book(
            bookUrl = book.originalBookUrl, originName = "书.epub", type = BookType.local,
            coverUrl = "covers/embedded.jpg"
        )
        val imported = File(covers, "embedded (2).jpg").apply { writeText("embedded") }
        val newUrl = "/data/$release/files/migrated_books/书.epub"
        val updated = AppMigration.LocalCoverStage(covers).use { stage ->
            AppMigration.restoreLocalCover(epub, stage, mapOf("embedded.jpg" to imported.path))
            AppMigration.remapLocalBook(epub, newUrl, stage).also { stage.commit() }
        }
        assertEquals(LocalBook.getCoverPath(epub, covers), epub.coverUrl)
        assertEquals("embedded", File(epub.coverUrl!!).readText())

        assertEquals(book.originalBookUrl, epub.bookUrl)
        assertEquals(newUrl, updated.bookUrl)
        assertEquals(File(covers, "${MD5Utils.md5Encode16(newUrl)}.jpg").path, updated.coverUrl)
        assertEquals("embedded", File(updated.coverUrl!!).readText())
    }

    @Test
    fun rollbackLeavesBothOriginalAndRemappedCoversIntact() {
        val covers = temp.newFolder("covers")
        val epub = Book(bookUrl = "old", type = BookType.local, coverUrl = "covers/x.jpg")
        val old = File(LocalBook.getCoverPath(epub, covers)).apply { writeText("old cover") }
        val new = File(LocalBook.getCoverPath(epub.copy(bookUrl = "new"), covers))
            .apply { writeText("other cover") }
        val incoming = temp.newFile("x.jpg").apply { writeText("incoming") }
        assertThrows(IllegalStateException::class.java) {
            AppMigration.LocalCoverStage(covers).use { stage ->
                AppMigration.restoreLocalCover(epub, stage, mapOf("x.jpg" to incoming.path), temp.root)
                AppMigration.remapLocalBook(epub, "new", stage)
                assertEquals("incoming", stage.sourceFor(new).readText())
                error("Room transaction failed")
            }
        }
        assertEquals("old cover", old.readText())
        assertEquals("other cover", new.readText())
        assertEquals(setOf(old, new), covers.listFiles()!!.toSet())
    }

    @Test
    fun privatePathsRequireACompleteDirectoryAndPackageMatch() {
        val internal = "/data/user/0/$debug/files"
        val storage = "/storage/emulated/0"
        val external = "$storage/Android/data/$debug/files"
        fun matches(path: String) = AppMigration.isPrivateLocalPath(path, debug, internal, external)
        assertTrue(matches("$internal/book.txt"))
        assertTrue(matches("$external/book_cache/书.epub"))
        assertTrue(matches("$external/migrated_books/书.epub"))
        assertTrue(matches("/storage/1234-5678/Android/data/$debug/cache/book.pdf"))
        assertFalse(matches("$internal-other/book.txt"))
        assertFalse(matches("$internal/../secrets"))
        assertFalse(matches("$storage/Android/data/$debug.other/files/book.epub"))
        assertFalse(matches("$storage/Download/book.epub"))
        assertFalse(matches("content://provider$external/book.epub"))
    }

    @Test
    fun onlySingleSafeFilenameComponentsAreAccepted() {
        assertEquals("三 体.epub", AppMigration.sanitizeEntryName("三 体.epub"))
        listOf("", ".", "..", "../escape", "/absolute", "sub/file", "..\\file", "C:book", "a\u0000b")
            .forEach { name ->
                assertThrows(IllegalArgumentException::class.java) { AppMigration.sanitizeEntryName(name) }
            }
    }

    @Test
    fun destinationNamesKeepExtensionsAndDisambiguateSanitizedCollisions() {
        val reserved = mutableSetOf("书_1.epub")
        assertEquals("书_1 (2).epub", AppMigration.reserveName("书:1.epub", reserved::add))
        assertEquals("书_1 (3).epub", AppMigration.reserveName("书?1.epub", reserved::add))
        val safe = AppMigration.sanitizeFileName("../a\\b\u0000.jpg")
        assertEquals(safe, AppMigration.sanitizeEntryName(safe))
        assertTrue(safe.endsWith(".jpg"))
    }

    @Test
    fun persistentDirectoryRejectsPathsOutsideItsCanonicalRoot() {
        val root = AppMigration.migratedBooksDir(temp.root)
        assertEquals(File(temp.root, "migrated_books"), root)
        assertTrue(root.isDirectory)
        AppMigration.requireContained(root, File(root, "书.epub"))
        for (name in listOf("../book_cache/book.epub", "../migrated_books_old/book.epub")) {
            assertThrows(IllegalArgumentException::class.java) {
                AppMigration.requireContained(root, File(root, name))
            }
        }
    }

    @Test
    fun mappingsMayShareFileNamesButNotUrlsOrEntries() {
        val other = book.copy(entryName = "8", originalBookUrl = "/another/书.epub")
        AppMigration.validateMappings(listOf(book, other))
        assertThrows(IllegalArgumentException::class.java) {
            AppMigration.validateMappings(listOf(book, other.copy(entryName = book.entryName)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppMigration.validateMappings(listOf(book, other.copy(originalBookUrl = book.originalBookUrl)))
        }
    }

    @Test
    fun streamingLimitsApplyToActualBytesAndAcrossEntries() {
        val output = ByteArrayOutputStream()
        val budget = AppMigration.TransferBudget(remaining = 70_000)
        assertThrows(IllegalArgumentException::class.java) {
            budget.copy(ByteArrayInputStream(ByteArray(70_001)), output, 100_000)
        }
        assertTrue(output.size() <= 70_000)
        val shared = AppMigration.TransferBudget(remaining = 10)
        shared.copy(ByteArray(6).inputStream(), output, 6)
        assertThrows(IllegalArgumentException::class.java) {
            shared.copy(ByteArray(5).inputStream(), output, 6)
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppMigration.TransferBudget().copy(ByteArray(7).inputStream(), output, 6)
        }
        val single = AppMigration.TransferBudget(entries = 1)
        single.copy(ByteArray(0).inputStream(), output, 1)
        assertThrows(IllegalArgumentException::class.java) {
            single.copy(ByteArray(0).inputStream(), output, 1)
        }
    }

    @Test
    fun omittedPrivateExtrasKeepExistingKeyWithItsOwnEndpointAndModel() {
        val own = AppMigration.LlmSettings("https://destination", "dest", "existing")
        val incoming = AppMigration.LlmSettings("https://source", "source", "")
        assertEquals(own, AppMigration.pairedSettings(own, incoming))
        assertEquals(own, AppMigration.pairedSettings(own, incoming.copy(apiKey = "  ")))
        val full = incoming.copy(apiKey = "new-key")
        assertEquals(full, AppMigration.pairedSettings(own, full))
        assertEquals(incoming, AppMigration.pairedSettings(own.copy(apiKey = ""), incoming))
    }

    @Test
    fun encryptedSettingsRequireTheCandidatePasswordForBothFiles() {
        val aes = AES(MD5Utils.md5Encode("pass").encodeToByteArray(0, 16))
        val tts = temp.newFile("httpTTS.json")
        val servers = temp.newFile("servers.json")
        tts.writeText(aes.encryptBase64("[]"))
        servers.writeText(aes.encryptBase64("[]"))
        AppMigration.validatePassword(temp.root, "pass")
        assertThrows(Exception::class.java) { AppMigration.validatePassword(temp.root, "wrong") }
        for (file in listOf(tts, servers)) {
            assertTrue(file.delete())
            assertThrows(IllegalArgumentException::class.java) { AppMigration.validatePassword(temp.root, "pass") }
            file.writeText("[]")
            assertThrows(IllegalArgumentException::class.java) { AppMigration.validatePassword(temp.root, "pass") }
            file.writeText(aes.encryptBase64("[]"))
        }
        servers.writeText(aes.encryptBase64("not an array"))
        assertThrows(Exception::class.java) { AppMigration.validatePassword(temp.root, "pass") }
    }

    @Test
    fun malformedChapterListsAreSkippedAsAUnit() {
        val toc = temp.newFile()
        val row = """{"url":"a","bookUrl":"old","index":0}"""
        for (bad in listOf("not JSON", "[$row,$row]", """[{"url":"a","bookUrl":"other"}]""",
            """[$row,{"url":"b","bookUrl":"old","index":1,"title":null}]""",
            """[{"url":"c","bookUrl":"old","baseUrl":null}]""", "[null]")) {
            toc.writeText(bad)
            assertNull(AppMigration.readChapters(toc, "old"))
        }
        toc.writeText("[$row]")
        assertEquals("a", AppMigration.readChapters(toc, "old")?.single()?.url)
    }

    @Test
    fun malformedChaptersPreserveExistingRowsUnderRemappedBook() {
        val toc = temp.newFile().apply { writeText("""[{"url":"bad","bookUrl":"other"}]""") }
        val existing = listOf(
            BookChapter(url = "a", bookUrl = "old", baseUrl = "old", title = "First"),
            BookChapter(url = "b", bookUrl = "old", baseUrl = "other", index = 1)
        )
        val rows = AppMigration.remapChapters(toc, "old", "new", existing)
        assertEquals(listOf("a", "b"), rows.map { it.url })
        assertEquals(listOf("new", "new"), rows.map { it.bookUrl })
        assertEquals(listOf("new", "other"), rows.map { it.baseUrl })
        assertEquals("First", rows.first().title)
    }

    @Test
    fun preferencesXmlRoundTripsTypesAndEscapingWithoutAndroidPreferences() {
        val aes = AES(ByteArray(16))
        val prefs = mapOf(
            "enabled" to true, "size" to 17, "time" to Long.MAX_VALUE, "scale" to 1.25f,
            "a&b" to "<书> & \"quotes\"\nline", "empty" to "",
            PreferKey.webDavPassword to "private-password"
        )
        val output = ByteArrayOutputStream()
        AppMigration.writePreferences(prefs, aes, output)
        val xml = output.toString("UTF-8")
        assertTrue(xml.contains("<map>"))
        assertFalse(xml.contains("private-password"))
        assertEquals(prefs, AppMigration.readPreferences(output.toByteArray().inputStream(), aes))
        assertThrows(IllegalArgumentException::class.java) {
            AppMigration.readPreferences("""<!DOCTYPE map SYSTEM "file:///missing"><map/>""".byteInputStream(), aes)
        }
    }

    @Test
    fun unreadableWebDavPasswordIsClearedOnlyWhenChangingServers() {
        val url = PreferKey.webDavUrl
        val password = PreferKey.webDavPassword
        val existing = mapOf(url to "https://old.example", password to "old-password")
        fun read(server: String) = AppMigration.readPreferences(
            """<map><string name="$password">AQ==</string><string name="$url">$server</string></map>"""
                .byteInputStream(), AES(ByteArray(16)), existing
        )
        assertEquals("", read("https://new.example")[password])
        assertFalse(password in read("https://old.example"))
    }

    @Test
    fun privateLlmUrlsAreSeparatedFromPlaintextPreferences() {
        val aes = AES(ByteArray(16))
        val key = PreferKey.ttsEmotionLlmUrl
        val endpoint = "https://llm.example/v1"
        for (url in listOf("https://user:pass@llm.example/v1", "$endpoint?api-key=value",
            "$endpoint?api-version=1&access_TOKEN=value", "$endpoint?client_secret=value",
            "$endpoint?%61uthCode=value")) {
            val output = ByteArrayOutputStream()
            assertEquals(url, AppMigration.writePreferences(mapOf(key to url), aes, output))
            assertFalse(output.toString("UTF-8").contains(key))
        }
        val publicPrefs = mapOf(key to "$endpoint?api-version=2025-01-01&mode=token")
        val output = ByteArrayOutputStream()
        assertNull(AppMigration.writePreferences(publicPrefs, aes, output))
        assertEquals(publicPrefs, AppMigration.readPreferences(output.toByteArray().inputStream(), aes))
    }

    @Test
    fun convertsHistoricalTypesAndSkipsOnlyIncompatiblePreferences() {
        val xml = """
            <map>
              <int name="${PreferKey.themeMode}" value="2"/>
              <string name="${PreferKey.ttsEmotionEnabled}">true</string>
              <string name="${PreferKey.ttsEmotionLlmMaxTokens}">512</string>
              <int name="custom" value="1"/>
              <long name="overflow" value="2147483648"/>
              <float name="fraction" value="1.25"/>
              <int name="invalid" value="bad"/>
              <string name="scale">1.5</string>
              <float name="speed" value="42.0"/>
            </map>
        """.trimIndent()
        val existing = mapOf("custom" to 1L, "overflow" to 0, "fraction" to 0, "scale" to 0f, "speed" to 0)
        val prefs = AppMigration.readPreferences(xml.byteInputStream(), AES(ByteArray(16)), existing)
        assertEquals(mapOf(
            PreferKey.themeMode to "2", PreferKey.ttsEmotionEnabled to true,
            PreferKey.ttsEmotionLlmMaxTokens to 512, "custom" to 1L, "scale" to 1.5f, "speed" to 42
        ), prefs)
    }

    @Test
    fun migrationXmlExcludesDeviceSettingsAndApiKeyInBothDirections() {
        val aes = AES(ByteArray(16))
        val output = ByteArrayOutputStream()
        val values = mapOf(PreferKey.themeMode to "2", PreferKey.backupPath to "device-path",
            PreferKey.ttsEmotionLlmApiKey to "secret")
        AppMigration.writePreferences(values, aes, output)
        val xml = output.toString("UTF-8")
        assertFalse(xml.contains("secret"))
        assertFalse(xml.contains("device-path"))
        val incoming = xml.replace("</map>", """<string name="${PreferKey.ttsEmotionLlmApiKey}">key</string></map>""")
        assertEquals(mapOf(PreferKey.themeMode to "2"), AppMigration.readPreferences(incoming.byteInputStream(), aes))
    }

    @Test
    fun nestedArchiveDoesNotConsumeExpandedBudgetTwice() {
        val expanded = AppMigration.TransferBudget(remaining = 10)
        val inner = ByteArrayOutputStream()
        AppMigration.MigrationZip(inner, expanded).use { zip ->
            zip.entry("bookshelf.json") { it.write(ByteArray(6)) }
        }
        AppMigration.MigrationZip(ByteArrayOutputStream(), expanded).use { zip ->
            zip.entry("backup.zip") { inner.writeTo(it) }
            zip.entry("local_books/1") { it.write(ByteArray(4)) }
            assertThrows(IllegalArgumentException::class.java) {
                zip.entry("local_books/2") { it.write(1) }
            }
        }
    }

    @Test
    fun exportsShareExpandedLimitsAndBoundTheFinalWireFile() {
        fun archive(budget: AppMigration.TransferBudget, bytes: Int) {
            AppMigration.MigrationZip(ByteArrayOutputStream(), budget).use { zip ->
                zip.entry("bookshelf.json") { it.write(ByteArray(bytes)) }
            }
        }
        val shared = AppMigration.TransferBudget(remaining = 10)
        archive(shared, 6)
        assertThrows(IllegalArgumentException::class.java) { archive(shared, 5) }
        val one = AppMigration.TransferBudget(entries = 1)
        archive(one, 0)
        assertThrows(IllegalArgumentException::class.java) { archive(one, 0) }
        val out = ByteArrayOutputStream()
        assertThrows(IllegalArgumentException::class.java) {
            AppMigration.MigrationZip(out, AppMigration.TransferBudget(), wireLimit = 10).use {}
        }
        assertTrue(out.size() <= 10)
        AppMigration.MigrationZip(ByteArrayOutputStream(), AppMigration.TransferBudget()).use { zip ->
            val block = ByteArray(1024 * 1024)
            assertThrows(IllegalArgumentException::class.java) {
                zip.entry("config.xml") { sink ->
                    repeat(8) { sink.write(block) }
                    sink.write(0)
                }
            }
        }
    }
}
