package io.legado.app.help.storage

import cn.hutool.crypto.symmetric.AES
import io.legado.app.constant.PreferKey
import io.legado.app.utils.MD5Utils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.AEADBadTagException

class AppMigrationTest {
    private val debug = "io.legado.app.debug"
    private val release = "io.legado.app.release"
    private val legacy = "io.legado.app"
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
    fun onlyOtherVariantsCanRequestExport() {
        for (own in listOf(debug, release, legacy)) {
            for (caller in listOf(debug, release, legacy)) {
                assertEquals(own != caller, AppMigration.isAllowedCallerPackage(caller, own))
            }
            assertFalse(AppMigration.isAllowedCallerPackage(null, own))
            assertFalse(AppMigration.isAllowedCallerPackage("io.legado.app.fake", own))
        }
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
    fun invalidChapterDataIsRejectedBeforeRemapping() {
        val toc = temp.newFile()
        val row = """{"url":"a","bookUrl":"old","index":0}"""
        toc.writeText("[$row]")
        AppMigration.validateChapters(toc, "old")
        for (field in listOf("title", "baseUrl", "url", "bookUrl")) {
            val malformed = """{"url":"a","bookUrl":"old","baseUrl":"","title":"书"}"""
                .replace(Regex(""""$field":"[^"]*""""), """"$field":null""")
            toc.writeText("[$malformed]")
            assertThrows(IllegalArgumentException::class.java) { AppMigration.validateChapters(toc, "old") }
        }
        for (bad in listOf("not JSON", "[$row,$row]", """[{"url":"a","bookUrl":"other"}]""")) {
            toc.writeText(bad)
            assertThrows(Exception::class.java) { AppMigration.validateChapters(toc, "old") }
        }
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
    fun preferenceTypeValidationRejectsCriticalAndExistingTypeMismatches() {
        val aes = AES(ByteArray(16))
        val existing = mapOf("custom" to 1L)
        for (entry in listOf(
            """<int name="${PreferKey.themeMode}" value="2"/>""",
            """<string name="${PreferKey.ttsEmotionEnabled}">true</string>""",
            """<string name="${PreferKey.ttsEmotionLlmMaxTokens}">512</string>""",
            """<int name="custom" value="1"/>"""
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                AppMigration.readPreferences("<map>$entry</map>".byteInputStream(), aes, existing)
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
