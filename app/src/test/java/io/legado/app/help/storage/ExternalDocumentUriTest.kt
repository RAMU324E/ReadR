package io.legado.app.help.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class ExternalDocumentUriTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val provider = "content://com.android.externalstorage.documents"
    private val primary get() = File(temp.root, "emulated/0")

    private fun resolve(path: String) =
        ExternalDocumentUri.parse("$provider/$path")?.resolve(primary, temp.root)

    @Test
    fun usesDocumentIdAndDecodesUtf8OnceWithoutChangingPlus() {
        val doc = "tree/primary%3ADownload/document/primary%3ADownload%2F" +
            "%E5%B0%8F%E8%AF%B4%2F%E3%81%82%20%281%29+%252F.epub"
        assertEquals(File(primary, "Download/小说/あ (1)+%2F.epub").canonicalFile, resolve(doc))
    }

    @Test
    fun resolvesOtherTreesSingleDocumentsAndLeadingSlashes() {
        for (dir in listOf("yuedu", "000")) {
            val doc = "tree/primary%3A$dir/document/Primary%3A%2F%2F$dir%2Fbook.txt"
            assertEquals(File(primary, "$dir/book.txt").canonicalFile, resolve(doc))
        }
        assertEquals(File(primary, "foo.pdf").canonicalFile, resolve("document/PRIMARY%3Afoo.pdf"))
        assertEquals(File(primary, "Download").canonicalFile, resolve("tree/primary%3ADownload"))
        assertEquals(primary.canonicalFile, resolve("tree/primary%3A"))
    }

    @Test
    fun treeDocumentsMustStayOnTheSameVolumeAndInsideTheTree() {
        val tree = "tree/primary%3ABooks/document"
        assertEquals(File(primary, "Books").canonicalFile, resolve("$tree/primary%3ABooks"))
        assertNull(resolve("$tree/1234-5678%3ABooks%2Fa.txt"))
        assertNull(resolve("$tree/primary%3ABooks-old%2Fa.txt"))
        assertNull(resolve("$tree/primary%3AOther%2Fa.txt"))
    }

    @Test
    fun resolvesTheOriginalDocumentEvenWhenAnotherDirectoryHasTheSameName() {
        val books = File(primary, "Books").apply { mkdirs() }
        val original = File(books, "a+b.txt").apply { writeText("original") }
        val other = File(primary, original.name).apply { writeText("other") }
        val file = requireNotNull(resolve("tree/primary%3ABooks/document/primary%3ABooks%2Fa+b.txt"))
        assertEquals("original", file.readText())
        assertTrue(file.delete())
        assertTrue(!original.exists())
        assertEquals("other", other.readText())
    }

    @Test
    fun resolvesRemovableVolumeDocumentsAndTrees() {
        val books = File(temp.root, "1234-5678/Books")
        assertEquals(books.canonicalFile, resolve("tree/1234-5678%3ABooks"))
        assertEquals(File(books, "a.epub").canonicalFile, resolve("document/1234-5678%3ABooks%2Fa.epub"))
        assertEquals(File(temp.root, "SD_card/a").canonicalFile, resolve("document/SD_card%3Aa"))
    }

    @Test
    fun rejectsTraversalControlsInvalidVolumesAndMalformedUris() {
        listOf(
            "primary%3A..%2Fsecret", "primary%3Aa%2F%2E%2e%2Fb", "primary%3Afoo%2F..",
            "primary%3A..%5Csecret", "primary%3Aa%00b", "primary%3A%0A", "primary%3A%7f",
            "primary%3A%C2%85", "1234-5678%3A%2E%2E", "..%3Afoo", "%3Afoo", "a.b%3Afoo",
            "a%2Fb%3Afoo", "a%20b%3Afoo", "primary", "primary%3Abad%ZZ", "primary%3A%FF"
        ).forEach { id ->
            assertNull(id, resolve("document/$id"))
            assertNull(id, resolve("tree/$id"))
            assertNull(id, resolve("tree/primary%3A/document/$id"))
        }
        assertNull(resolve("tree/primary%3A../document/primary%3Abook"))
        assertNull(resolve("tree/primary%3ADownload/children"))
        assertNull(resolve("document/primary%3ADownload/book"))
        assertNull(ExternalDocumentUri.parse("content://other.documents/document/primary%3Afoo"))
        assertNull(ExternalDocumentUri.parse("$provider.fake/document/primary%3Afoo"))
        assertNull(ExternalDocumentUri.parse("file://com.android.externalstorage.documents/tree/primary%3Aa"))
    }

    @Test
    fun rejectsSymlinkFromTreeToAnotherDirectoryOnSameVolume() {
        val books = File(primary, "Books").apply { mkdirs() }
        val sibling = File(primary, "Other").apply { mkdir() }
        try {
            Files.createSymbolicLink(File(books, "link").toPath(), sibling.toPath())
        } catch (e: IOException) {
            assumeNoException(e)
        }
        assertNull(resolve("tree/primary%3ABooks/document/primary%3ABooks%2Flink%2Fa.txt"))
    }

    @Test
    fun rejectsSymlinkToSiblingWithSamePathPrefix() {
        check(primary.mkdirs())
        val sibling = File(primary.parentFile, "0-other").apply { mkdir() }
        File(sibling, "book.epub").writeText("outside root")
        try {
            Files.createSymbolicLink(File(primary, "link").toPath(), sibling.toPath())
        } catch (e: IOException) {
            // Windows may require a privilege to create symlinks.
            assumeNoException(e)
        }
        assertNull(resolve("document/primary%3Alink%2Fbook.epub"))
        assertNull(resolve("document/primary%3Alink%2Fmissing.epub"))
    }
}
