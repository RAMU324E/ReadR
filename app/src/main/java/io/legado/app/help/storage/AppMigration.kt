package io.legado.app.help.storage

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.database.sqlite.SQLiteConstraintException
import androidx.annotation.Keep
import cn.hutool.crypto.symmetric.AES
import com.google.gson.Gson
import io.legado.app.BuildConfig
import io.legado.app.constant.PreferKey
import io.legado.app.data.AppDatabase
import io.legado.app.data.appDb
import io.legado.app.data.entities.*
import io.legado.app.constant.AppConst.androidId
import io.legado.app.help.AppWebDav
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.upType
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
import io.legado.app.help.coroutine.Coroutine
import io.legado.app.model.BookCover
import io.legado.app.model.localBook.LocalBook
import io.legado.app.utils.GSON
import io.legado.app.utils.GSONStrict
import io.legado.app.utils.MD5Utils
import io.legado.app.utils.defaultSharedPreferences
import io.legado.app.utils.externalFiles
import io.legado.app.utils.fromJsonArray
import io.legado.app.utils.ACache
import io.legado.app.utils.getPrefBoolean
import io.legado.app.utils.getPrefInt
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Dispatchers.Main
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.logging.Logger
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.io.encoding.Base64

internal fun sameHttpOrigin(first: String, second: String): Boolean {
    val a = first.toHttpUrlOrNull() ?: return false
    val b = second.toHttpUrlOrNull() ?: return false
    return a.scheme == b.scheme && a.host == b.host && a.port == b.port
}

object AppMigration {
    const val ACTION_EXPORT_MIGRATION = "io.legado.app.ACTION_EXPORT_MIGRATION"
    const val EXTRA_TRANSFER_KEY = "io.legado.app.EXTRA_TRANSFER_KEY"
    const val EXTRA_SOURCE_PACKAGE = "io.legado.app.EXTRA_SOURCE_PACKAGE"
    const val DEBUG_PACKAGE = "io.legado.app.debug"
    const val RELEASE_PACKAGE = "io.readr.app"
    private val ALLOWED_PEER_PACKAGES = listOf(DEBUG_PACKAGE, RELEASE_PACKAGE)
    private val log = Logger.getLogger("AppMigration")
    private val mutex = Mutex()
    private val random = SecureRandom()
    private const val NONCE_SIZE = 12
    private const val META_LIMIT = 16 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAX_ARCHIVE_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAX_EXPANDED_BYTES = 8L * 1024 * 1024 * 1024
    private const val JSON_LIMIT = 64L * 1024 * 1024
    private const val CONFIG_LIMIT = 8L * 1024 * 1024

    data class PeerAppInfo(
        val packageName: String,
        val versionName: String,
        val supportsDirectExport: Boolean
    ) {
        fun exportIntent() = Intent(ACTION_EXPORT_MIGRATION).setPackage(packageName)
    }

    data class MigrationResult(
        val booksCount: Int,
        val sourcesCount: Int,
        val ttsCount: Int,
        val localBooksMigrated: Int,
        val safLocalBooksCount: Int,
        val emotionApiKeyMigrated: Boolean,
        val skipped: Int
    )

    data class ExportedBundle(val file: File, val keyBase64: String)
    data class Summary(val books: Int, val sources: Int, val engines: Int, val local: Int, val bytes: Long)

    @Keep
    internal data class LocalBookTransfer(
        val entryName: String,
        val originalBookUrl: String,
        val fileName: String,
        val digest: String,
        val chaptersDigest: String,
        val originalLastModified: Long = 0L
    )

    @Keep
    internal data class MigrationMeta(
        val schemaVersion: Int = 1,
        val sourcePackage: String,
        val sourceVersionName: String,
        val backupPassword: String?,
        val ttsEmotionLlmApiKey: String?,
        val localBooks: List<LocalBookTransfer>,
        val skipped: Int,
        val backupDigest: String,
        val ttsEmotionLlmUrl: String? = null,
        val translateApiKey: String? = null,
        val translateMcpServers: String? = null
    )

    fun isAllowedCallerPackage(callerPackage: String?, ownPackage: String): Boolean =
        callerPackage != null && callerPackage != ownPackage && callerPackage in ALLOWED_PEER_PACKAGES

    @Suppress("DEPRECATION")
    fun findInstalledPeer(context: Context): PeerAppInfo? {
        val pm = context.packageManager
        val peers = ALLOWED_PEER_PACKAGES.filterNot { it == context.packageName }.mapNotNull { pkg ->
            val info = try {
                pm.getPackageInfo(pkg, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            val resolved = pm.resolveActivity(Intent(ACTION_EXPORT_MIGRATION).setPackage(pkg), 0)
            PeerAppInfo(pkg, info.versionName.orEmpty(), resolved?.activityInfo?.exported == true)
        }
        return peers.firstOrNull { it.supportsDirectExport } ?: peers.firstOrNull()
    }

    internal fun encryptMeta(meta: MigrationMeta, key: ByteArray): ByteArray {
        require(key.size == 32)
        val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        val encrypted = nonce + cipher.doFinal(Gson().toJson(meta).encodeToByteArray())
        require(encrypted.size <= META_LIMIT)
        return encrypted
    }

    internal fun decryptMeta(bytes: ByteArray, key: ByteArray): MigrationMeta {
        require(key.size == 32 && bytes.size in (NONCE_SIZE + 16)..META_LIMIT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, bytes, 0, NONCE_SIZE))
        val json = cipher.doFinal(bytes, NONCE_SIZE, bytes.size - NONCE_SIZE).decodeToString()
        return Gson().fromJson(json, MigrationMeta::class.java).also { require(it.schemaVersion == 1) }
    }

    internal fun sanitizeEntryName(name: String): String {
        require(name.isNotBlank() && name != "." && name != "..")
        require(name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() })
        return name
    }

    // Only display names may be rewritten. Archive paths still require strict validation.
    internal fun sanitizeFileName(name: String): String = buildString {
        for (c in name) append(if (c.isISOControl() || c in "/\\:*?\"<>|") '_' else c)
    }.trim { it.isWhitespace() || it == '.' }.ifBlank { "book" }

    internal fun reserveName(name: String, reserve: (String) -> Boolean): String {
        val base = sanitizeFileName(name)
        val stem = base.substringBeforeLast('.')
        val suffix = base.removePrefix(stem)
        var candidate = base
        var i = 2
        while (!reserve(candidate)) candidate = "$stem (${i++})$suffix"
        return candidate
    }

    internal fun isPrivateLocalPath(
        path: String, packageName: String, filesDir: String, externalFilesDir: String
    ): Boolean {
        if (!path.startsWith('/') || ".." in path.split('/')) return false
        return path.startsWith("${filesDir.trimEnd('/')}/") ||
            path.startsWith("${externalFilesDir.trimEnd('/')}/") ||
            (path.substringBefore("/Android/data/$packageName/", "").let {
                it.matches(Regex("/storage/(emulated/[0-9]+|[^/]+)"))
            })
    }

    private fun privateBook(context: Context, book: Book): File? {
        if (!book.isLocal) return null
        val path = if (book.bookUrl.startsWith("file://")) {
            Uri.parse(book.bookUrl).path ?: return null
        } else book.bookUrl
        if (!path.startsWith('/')) return null
        val file = File(path).canonicalFile
        return file.takeIf {
            isPrivateLocalPath(it.path, context.packageName, context.filesDir.canonicalPath,
                context.externalFiles.canonicalPath)
        }
    }

    fun summary(context: Context): Summary {
        val books = appDb.bookDao.all
        val files = books.mapNotNull {
            runCatching { privateBook(context, it)?.takeIf { f -> f.isFile && f.canRead() } }.getOrNull()
        }
        return Summary(books.size, appDb.bookSourceDao.allCount(), appDb.httpTTSDao.count,
            files.size, files.sumOf { it.length() })
    }

    fun cleanStaleFiles(context: Context) {
        // A returned URI can still be in use by the peer on the next launch.
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        File(context.cacheDir, "migration").listFiles()?.forEach {
            if (it.lastModified() < cutoff) it.deleteRecursively()
        }
    }

    private fun entryLimit(name: String): Long = when {
        name == "migration_meta.enc" -> META_LIMIT.toLong()
        name == "config.xml" -> CONFIG_LIMIT
        name == "backup.zip" -> MAX_ARCHIVE_BYTES
        name.startsWith("local_books/") -> MAX_EXPANDED_BYTES
        name.startsWith("covers/") || name.endsWith(".json") -> JSON_LIMIT
        else -> error("Unexpected migration entry")
    }

    internal class TransferBudget(
        private var remaining: Long = MAX_EXPANDED_BYTES,
        private var entries: Int = MAX_ENTRIES
    ) {
        fun limited(output: OutputStream, limit: Long): OutputStream {
            require(entries-- > 0) { "Too many migration entries" }
            return object : OutputStream() {
                private var allowance = limit

                private fun consume(count: Int) {
                    require(count >= 0 && count <= allowance && count <= remaining) {
                        "Migration size limit exceeded"
                    }
                    allowance -= count
                    remaining -= count
                }

                override fun write(b: Int) {
                    consume(1)
                    output.write(b)
                }

                override fun write(bytes: ByteArray, off: Int, len: Int) {
                    consume(len)
                    output.write(bytes, off, len)
                }

                override fun flush() = output.flush()
                override fun close() = output.close()
            }
        }

        fun copy(input: InputStream, output: OutputStream, limit: Long, expected: String? = null) {
            val sink = limited(output, limit)
            if (expected == null) input.copyTo(sink, 64 * 1024)
            else require(input.copyWithDigest(sink) == expected) { "Migration file checksum mismatch" }
        }
    }

    internal class MigrationZip(
        output: OutputStream,
        private val budget: TransferBudget,
        wireLimit: Long = MAX_ARCHIVE_BYTES
    ) : java.io.Closeable {
        private val zip = ZipOutputStream(TransferBudget(wireLimit).limited(output, wireLimit))

        fun <T> entry(name: String, write: (OutputStream) -> T): T {
            // The nested archive's contents already count toward the expanded budget.
            val entryBudget = if (name == "backup.zip") TransferBudget(MAX_ARCHIVE_BYTES) else budget
            val sink = entryBudget.limited(zip, entryLimit(name))
            zip.putNextEntry(ZipEntry(name))
            val result = write(sink)
            zip.closeEntry()
            return result
        }

        override fun close() = zip.close()
    }

    private fun InputStream.copyWithDigest(output: OutputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
            output.write(buffer, 0, n)
        }
        return Base64.encode(digest.digest())
    }

    suspend fun exportMigrationBundle(
        context: Context,
        includePrivateBooks: Boolean,
        includeLlmApiKey: Boolean
    ) =
        withContext(IO) {
            mutex.withLock {
                cleanStaleFiles(context)
                val dir = File(context.cacheDir, "migration").apply { mkdirs() }
                val backup = File.createTempFile("standard_", ".zip", dir)
                val bundle = File(dir, "migration_${System.currentTimeMillis()}.zip")
                val key = ByteArray(32).also(random::nextBytes)
                try {
                    val password = LocalConfig.password
                    val prefs = context.defaultSharedPreferences.all
                    fun secret(key: String) = if (includeLlmApiKey) prefs[key] as? String else null
                    val books = appDb.bookDao.all
                    val expanded = TransferBudget(entries = MAX_ENTRIES - 1)
                    val privateLlmUrl = writeBackup(context, backup, books, expanded, prefs)
                    check(password == LocalConfig.password) { "Backup password changed during export" }
                    MigrationZip(bundle.outputStream().buffered(), expanded).use { zip ->
                        val digest = zip.entry("backup.zip") { out ->
                            backup.inputStream().use { it.copyWithDigest(out) }
                        }
                        val entries = mutableListOf<LocalBookTransfer>()
                        var skipped = 0
                        if (includePrivateBooks) {
                            books.forEachIndexed { index, book ->
                                val file = try {
                                    privateBook(context, book) ?: return@forEachIndexed
                                } catch (_: IOException) {
                                    skipped++
                                    return@forEachIndexed
                                }
                                val entry = zip.addBook(index, book, file)
                                if (entry == null) skipped++ else entries.add(entry)
                            }
                        }
                        val meta = MigrationMeta(
                            sourcePackage = BuildConfig.APPLICATION_ID,
                            sourceVersionName = BuildConfig.VERSION_NAME,
                            backupPassword = password,
                            ttsEmotionLlmApiKey = secret(PreferKey.ttsEmotionLlmApiKey),
                            translateApiKey = secret(BackupConfig.translateApiKey),
                            translateMcpServers = secret(BackupConfig.translateMcpServers),
                            ttsEmotionLlmUrl = if (includeLlmApiKey) privateLlmUrl else null,
                            localBooks = entries,
                            skipped = skipped,
                            backupDigest = digest
                        )
                        zip.entry("migration_meta.enc") { it.write(encryptMeta(meta, key)) }
                    }
                    ExportedBundle(bundle, Base64.encode(key))
                } catch (e: Throwable) {
                    bundle.delete()
                    throw e
                } finally {
                    backup.delete()
                }
            }
        }

    private fun MigrationZip.addBook(index: Int, book: Book, file: File): LocalBookTransfer? {
        val safeFileName = sanitizeFileName(file.name)
        val input = runCatching {
            if (!file.isFile || !file.canRead()) return null
            file.inputStream()
        }.getOrNull() ?: return null
        val name = index.toString()
        val digest = input.use { stream ->
            entry("local_books/$name") { stream.copyWithDigest(it) }
        }
        val chapters = appDb.bookChapterDao.getChapterList(book.bookUrl)
        val hash = MessageDigest.getInstance("SHA-256")
        entry("chapters/$name.json") { out ->
            val writer = DigestOutputStream(out, hash).bufferedWriter()
            GSON.toJson(chapters, writer)
            writer.flush()
        }
        return LocalBookTransfer(name, book.bookUrl, safeFileName, digest, Base64.encode(hash.digest()),
            originalLastModified = file.lastModified())
    }

    internal class CoverExporter(private val covers: File, private val zip: MigrationZip) {
        private val root = covers.canonicalFile
        private val copied = mutableMapOf<File, String>()
        private val names = hashSetOf<String>()

        fun copyCover(path: String?): String? {
            if (path == null || "://" in path || path.startsWith("data:", true)) return null
            if ("/covers/" !in "/$path".replace('\\', '/')) return null
            val source = if (path.startsWith("covers/")) File(covers.parentFile, path) else File(path)
            val cover = source.canonicalFile
            if (cover.parentFile != root || !cover.isFile || cover.length() == 0L) return null
            return copied.getOrPut(cover) {
                val entry = "covers/${reserveName(cover.name, names::add)}"
                zip.entry(entry) { out -> cover.inputStream().use { it.copyTo(out) } }
                entry
            }
        }

        fun exportBook(book: Book): Book {
            val custom = copyCover(book.customCoverUrl) ?: book.customCoverUrl
            val local = if (book.isLocal && !LocalBook.isOnlineCover(book.coverUrl)) {
                copyCover(book.coverUrl) ?: copyCover(LocalBook.getCoverPath(book, covers))
            } else null
            if (custom == book.customCoverUrl && local == null) return book
            return book.copy(customCoverUrl = custom, coverUrl = local ?: book.coverUrl)
        }
    }

    // Backup.backupLocked also deletes externalFiles/backup.zip, uploads to WebDAV and
    // falls back to plaintext on encryption errors. Emit the same Restore format locally.
    private fun writeBackup(
        context: Context, file: File, books: List<Book>, budget: TransferBudget, prefs: Map<String, *>
    ): String? {
        val aes = BackupAES()
        return MigrationZip(file.outputStream().buffered(), budget).use { zip ->
            fun json(name: String, data: Any) = zip.entry(name) {
                val writer = it.bufferedWriter()
                GSON.toJson(data, writer)
                writer.flush()
            }
            fun encrypted(name: String, data: Any) = zip.entry(name) {
                it.write(aes.encryptBase64(GSON.toJson(data)).encodeToByteArray())
            }
            val covers = CoverExporter(File(context.externalFiles, "covers"), zip)
            json("bookshelf.json", books.map(covers::exportBook))
            json("bookmark.json", appDb.bookmarkDao.all)
            json("bookGroup.json", appDb.bookGroupDao.all.map {
                it.copy(cover = covers.copyCover(it.cover) ?: it.cover)
            })
            json("bookSource.json", appDb.bookSourceDao.all)
            json("rssSources.json", appDb.rssSourceDao.all)
            json("rssStar.json", appDb.rssStarDao.all)
            json("replaceRule.json", appDb.replaceRuleDao.all)
            json("readRecord.json", appDb.readRecordDao.all)
            json("searchHistory.json", appDb.searchKeywordDao.all)
            json("sourceSub.json", appDb.ruleSubDao.all)
            json("txtTocRule.json", appDb.txtTocRuleDao.all)
            json("keyboardAssists.json", appDb.keyboardAssistsDao.all)
            json("dictRule.json", appDb.dictRuleDao.all)
            encrypted("httpTTS.json", appDb.httpTTSDao.all)
            encrypted("servers.json", appDb.serverDao.all)
            json(ReadBookConfig.configFileName, ReadBookConfig.configList)
            json(ReadBookConfig.shareConfigFileName, ReadBookConfig.shareConfig)
            json(ThemeConfig.configFileName, ThemeConfig.configList)
            DirectLinkUpload.getConfig()?.let { json(DirectLinkUpload.ruleFileName, it) }
            BookCover.getConfig()?.let { json(BookCover.configFileName, it) }
            zip.entry("config.xml") { out ->
                writePreferences(prefs, aes, out)
            }
        }
    }

    private val credentialParameter = Regex("key|token|secret|auth", RegexOption.IGNORE_CASE)

    internal fun isPrivateLlmUrl(value: String): Boolean {
        if (value.isEmpty()) return false
        val url = value.toHttpUrlOrNull() ?: return true
        return url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.queryParameterNames.any(credentialParameter::containsMatchIn)
    }

    // Return sensitive endpoints for optional encrypted transfer, never for config.xml.
    internal fun writePreferences(values: Map<String, *>, aes: AES, out: OutputStream): String? {
        var privateLlmUrl: String? = null
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val map = doc.createElement("map")
        doc.appendChild(map)
        for ((key, value) in values) {
            if (!isMigrationPreferenceIncluded(key)) continue
            if (key == PreferKey.ttsEmotionLlmUrl && value is String && isPrivateLlmUrl(value)) {
                privateLlmUrl = value
                continue
            }
            val tag = when (value) {
                is String -> "string"
                is Int -> "int"
                is Long -> "long"
                is Boolean -> "boolean"
                is Float -> "float"
                else -> continue
            }
            val node = doc.createElement(tag)
            node.setAttribute("name", key)
            if (value is String) {
                node.textContent = if (key == PreferKey.webDavPassword) aes.encryptBase64(value) else value
            } else {
                node.setAttribute("value", value.toString())
            }
            map.appendChild(node)
        }
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(doc), StreamResult(out))
        return privateLlmUrl
    }

    internal fun readPreferences(
        input: InputStream, aes: AES, existing: Map<String, *> = emptyMap<String, Any>()
    ): Map<String, Any> {
        // Decode once and reject DTDs before parsing. Android's DOM implementation
        // doesn't support the JDK's disallow-doctype-decl feature on all versions.
        val text = input.readBytes().decodeToString(throwOnInvalidSequence = true)
        require("<!DOCTYPE" !in text)
        val builder = DocumentBuilderFactory.newInstance().apply {
            isExpandEntityReferences = false
        }.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> error("External XML entities are disabled") }
        val root = builder.parse(InputSource(StringReader(text))).documentElement
        require(root.tagName == "map")
        val result = mutableMapOf<String, Any>()
        val seen = hashSetOf<String>()
        val nodes = root.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as? Element ?: continue
            val key = node.getAttribute("name")
            require(key.isNotEmpty() && seen.add(key)) { "Invalid or duplicate preference name" }
            if (!isMigrationPreferenceIncluded(key)) continue
            val raw = node.getAttribute("value")
            val value = when (node.tagName) {
                "string" -> node.textContent
                "boolean" -> raw.toBooleanStrictOrNull()
                "int" -> raw.toIntOrNull()
                "long" -> raw.toLongOrNull()
                "float" -> raw.toFloatOrNull()?.takeIf { it.isFinite() }
                else -> null
            }
            val converted = if (key == PreferKey.webDavPassword) {
                (value as? String)?.let { runCatching { aes.decryptStr(it) }.getOrNull() }
            } else {
                value?.let { coercePreferenceValue(key, it, existing[key]) }
            }
            if (converted == null) {
                log.warning("Skipping incompatible migration preference: $key")
                continue
            }
            result[key] = converted
        }
        if (PreferKey.webDavUrl !in result && PreferKey.webDavUrl in existing &&
            (PreferKey.webDavAccount in result || PreferKey.webDavPassword in result)
        ) {
            result[PreferKey.webDavUrl] = ""
        }
        if (PreferKey.webDavUrl in result && result[PreferKey.webDavUrl] != existing[PreferKey.webDavUrl] &&
            PreferKey.webDavPassword !in result && PreferKey.webDavPassword in existing
        ) {
            result[PreferKey.webDavPassword] = ""
        }
        return result
    }

    internal fun validateMappings(books: List<LocalBookTransfer>) {
        val urls = hashSetOf<String>()
        val entries = hashSetOf<String>()
        books.forEach {
            require(it.originalBookUrl.isNotBlank() && urls.add(it.originalBookUrl))
            require(entries.add(sanitizeEntryName(it.entryName)))
        }
    }

    internal fun migratedBooksDir(externalFiles: File): File {
        val root = File(externalFiles, "migrated_books")
        require(root.canonicalFile == File(externalFiles.canonicalFile, root.name))
        check(root.mkdirs() || root.isDirectory)
        return root
    }

    internal fun requireContained(root: File, target: File) {
        require(target.canonicalFile.parentFile == root.canonicalFile)
    }

    private fun reserveFile(root: File, name: String, forBook: Boolean): File {
        val reserved = reserveName(name) {
            val target = File(root, it)
            requireContained(root, target)
            (!forBook || !appDb.bookDao.has(target.absolutePath)) && target.createNewFile()
        }
        return File(root, reserved)
    }

    private data class PendingBook(val item: LocalBookTransfer, val target: File, val toc: File)

    suspend fun importMigrationBundle(context: Context, uri: Uri, transferKeyBase64: String) =
        withContext(IO) {
            mutex.withLock {
                require(uri.scheme == "content")
                val stage = File(context.cacheDir, "migration/stage_${System.currentTimeMillis()}")
                check(stage.mkdirs())
                val pending = mutableListOf<PendingBook>()
                try {
                    val incoming = File(stage, "incoming.zip")
                    requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                        incoming.outputStream().buffered().use {
                            TransferBudget(MAX_ARCHIVE_BYTES).copy(input, it, MAX_ARCHIVE_BYTES)
                        }
                    }
                    val backup = File(stage, "restore")
                    val meta = ZipFile(incoming).use { zip ->
                        zip.stageBundle(context, uri, transferKeyBase64, backup, pending)
                    }
                    val safLocalBooksCount = restore(context, meta, backup, pending)
                    MigrationResult(
                        appDb.bookDao.allBookCount, appDb.bookSourceDao.allCount(),
                        appDb.httpTTSDao.count, meta.localBooks.size,
                        safLocalBooksCount,
                        !meta.ttsEmotionLlmApiKey.isNullOrBlank(), meta.skipped
                    )
                } finally {
                    pending.forEach { it.target.delete() }
                    stage.deleteRecursively()
                }
            }
        }

    private fun ZipFile.stageBundle(
        context: Context, uri: Uri, key: String, backup: File, pending: MutableList<PendingBook>
    ): MigrationMeta {
        require(size() in 2..MAX_ENTRIES)
        val entry = requireNotNull(getEntry("migration_meta.enc"))
        require(entry.size in 28L..META_LIMIT.toLong())
        val bytes = ByteArray(entry.size.toInt())
        getInputStream(entry).use {
            DataInputStream(it).readFully(bytes)
            require(it.read() == -1)
        }
        val meta = decryptMeta(bytes, Base64.decode(key))
        require(isAllowedCallerPackage(meta.sourcePackage, context.packageName))
        require(uri.authority == "${meta.sourcePackage}.fileProvider")
        validateMappings(meta.localBooks)
        val expected = hashSetOf("migration_meta.enc", "backup.zip")
        for (item in meta.localBooks) {
            expected.add("local_books/${item.entryName}")
            expected.add("chapters/${item.entryName}.json")
        }
        entries().asSequence().forEach { require(expected.remove(it.name)) }
        require(expected.isEmpty())

        val budget = TransferBudget(MAX_EXPANDED_BYTES - bytes.size, MAX_ENTRIES - 2)
        val archive = File(backup.parentFile, "backup.zip")
        extract("backup.zip", archive, TransferBudget(MAX_ARCHIVE_BYTES), meta.backupDigest)
        unpackBackup(archive, backup, budget)
        if (meta.localBooks.isEmpty()) return meta

        val root = migratedBooksDir(context.externalFiles)
        meta.localBooks.forEachIndexed { index, item ->
            val toc = File(backup.parentFile, "toc_$index.json")
            extract("chapters/${item.entryName}.json", toc, budget, item.chaptersDigest)
            val target = reserveFile(root, item.fileName, forBook = true)
            pending.add(PendingBook(item, target, toc))
            extract("local_books/${item.entryName}", target, budget, item.digest)
            preserveTimestamp(target, item.originalLastModified)
        }
        return meta
    }

    private fun ZipFile.extract(
        name: String, file: File, budget: TransferBudget, digest: String? = null
    ) {
        val limit = entryLimit(name)
        val entry = requireNotNull(getEntry(name))
        require(!entry.isDirectory && entry.size in 0..limit)
        getInputStream(entry).use { input ->
            file.outputStream().buffered().use { budget.copy(input, it, limit, digest) }
        }
    }

    private fun unpackBackup(archive: File, backup: File, budget: TransferBudget) {
        check(backup.mkdir())
        ZipFile(archive).use { zip ->
            require(zip.size() in 1..MAX_ENTRIES)
            val names = hashSetOf<String>()
            for (entry in zip.entries()) {
                val name = entry.name
                require(names.add(name))
                val cover = name.startsWith("covers/")
                val parent = when {
                    cover -> File(backup, "covers").apply { mkdirs() }
                    else -> backup
                }
                val file = File(parent, sanitizeEntryName(name.removePrefix("covers/")))
                requireContained(parent, file)
                require(cover || name == "config.xml" || name.endsWith(".json"))
                zip.extract(name, file, budget)
            }
            require("config.xml" in names && "bookshelf.json" in names)
        }
    }

    internal fun preserveTimestamp(target: File, originalLastModified: Long) {
        if (originalLastModified <= 0) return
        val preserved = try {
            target.setLastModified(originalLastModified)
        } catch (_: SecurityException) {
            false
        }
        if (!preserved) log.warning("Could not preserve timestamp for ${target.name}")
    }

    // Same key derivation as BackupAES, without changing the live password for a trial decrypt.
    private fun candidateCipher(password: String?) =
        AES(MD5Utils.md5Encode(password.orEmpty()).encodeToByteArray(0, 16))

    private data class BackupData(
        val books: List<Book>, val engines: List<HttpTTS>, val servers: List<Server>
    )

    internal fun validatePassword(backup: File, password: String?): Pair<List<HttpTTS>, List<Server>> {
        val cipher = candidateCipher(password)
        fun read(name: String): String {
            val file = File(backup, name)
            require(file.isFile && file.length() in 1..JSON_LIMIT)
            val ciphertext = Base64.decode(file.readText())
            require(ciphertext.isNotEmpty() && ciphertext.size % 16 == 0)
            return cipher.decryptStr(ciphertext)
        }
        val engines = GSONStrict.fromJsonArray<HttpTTS>(read("httpTTS.json")).getOrThrow()
        val servers = GSONStrict.fromJsonArray<Server>(read("servers.json")).getOrThrow()
        return engines to servers
    }

    private fun validateBackup(backup: File, meta: MigrationMeta): BackupData {
        val (engines, servers) = validatePassword(backup, meta.backupPassword)
        val books = File(backup, "bookshelf.json").inputStream().use {
            GSONStrict.fromJsonArray<Book>(it).getOrThrow()
        }
        val urls = books.filter { it.isLocal }.mapTo(hashSetOf()) { it.bookUrl }
        require(meta.localBooks.all { it.originalBookUrl in urls })
        return BackupData(books, engines, servers)
    }

    internal fun readChapters(toc: File, bookUrl: String): List<BookChapter>? {
        val rows = toc.inputStream().use { GSONStrict.fromJsonArray<BookChapter>(it) }.getOrNull()
        val urls = hashSetOf<String>()
        val indices = hashSetOf<Int>()
        // Gson can populate non-null Kotlin fields with null.
        if (rows == null || rows.any {
                it.title == null || it.baseUrl == null || it.bookUrl != bookUrl ||
                    it.url.isNullOrBlank() || !urls.add(it.url) ||
                    it.index < 0 || !indices.add(it.index)
            }
        ) {
            log.warning("Skipping malformed chapter list: ${toc.name}")
            return null
        }
        return rows
    }

    internal class LocalCoverStage(val dir: File) : AutoCloseable {
        private val staged = mutableMapOf<File, File>()

        fun prepare(book: Book, source: File?, sourceDir: File) {
            val target = File(LocalBook.getCoverPath(book, dir))
            requireContained(dir, target)
            if (source != null) {
                requireContained(sourceDir, source)
                if (source.canonicalFile != target.canonicalFile) {
                    val temp = staged.getOrPut(target) { File.createTempFile("cover", ".tmp", dir) }
                    source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } }
                }
            }
            book.coverUrl = target.absolutePath
        }

        fun sourceFor(target: File): File = staged[target] ?: target

        fun commit() {
            for ((target, temp) in staged) check(temp.renameTo(target))
        }

        override fun close() {
            staged.values.forEach { it.delete() }
        }
    }

    private fun exportedCoverName(path: String?): String? =
        path?.takeIf { it.startsWith("covers/") }?.removePrefix("covers/")
            ?.takeIf { '/' !in it && '\\' !in it }

    internal fun restoreLocalCover(
        book: Book, stage: LocalCoverStage, covers: Map<String, String>, sourceDir: File = stage.dir
    ) {
        if (LocalBook.isOnlineCover(book.coverUrl)) return
        val source = exportedCoverName(book.coverUrl)?.let { covers[it] }
            ?: covers["${MD5Utils.md5Encode16(book.bookUrl)}.jpg"]
        stage.prepare(book, source?.let { File(it) }, sourceDir)
    }

    internal fun remapLocalBook(old: Book, newUrl: String, stage: LocalCoverStage): Book {
        val updated = old.copy(bookUrl = newUrl)
        if (LocalBook.isOnlineCover(old.coverUrl)) return updated
        val source = old.coverUrl?.let { stage.sourceFor(File(it)) }?.takeIf { it.isFile && it.length() > 0 }
            ?: stage.sourceFor(File(LocalBook.getCoverPath(old, stage.dir))).takeIf { it.isFile && it.length() > 0 }
        stage.prepare(updated, source, stage.dir)
        return updated
    }

    private fun remapBook(pending: PendingBook, stage: LocalCoverStage) {
        val oldUrl = pending.item.originalBookUrl
        val old = checkNotNull(appDb.bookDao.getBook(oldUrl))
        check(old.isLocal && !appDb.bookDao.has(pending.target.absolutePath))
        val updated = remapLocalBook(old, pending.target.absolutePath, stage)
        // Replacing the parent cascades to its chapters, so snapshot them first.
        val existing = appDb.bookChapterDao.getChapterList(oldUrl)
        val rows = remapChapters(pending.toc, oldUrl, updated.bookUrl, existing)
        appDb.bookDao.replace(old, updated)
        appDb.bookChapterDao.insert(*rows.toTypedArray())
    }

    internal fun remapChapters(
        toc: File, oldUrl: String, newUrl: String, existing: List<BookChapter>
    ): List<BookChapter> {
        val rows = readChapters(toc, oldUrl).orEmpty().ifEmpty { existing }
        rows.forEach {
            it.bookUrl = newUrl
            if (it.baseUrl == oldUrl) it.baseUrl = newUrl
        }
        return rows
    }

    internal data class LlmSettings(val url: String, val model: String, val apiKey: String)

    internal fun pairedSettings(destination: LlmSettings, incoming: LlmSettings): LlmSettings =
        if (incoming.apiKey.isBlank() && destination.apiKey.isNotBlank()) destination else incoming

    private fun preparePreferences(
        context: Context, backup: File, meta: MigrationMeta
    ): Pair<android.content.SharedPreferences.Editor, Boolean> {
        val destination = LlmSettings(AppConfig.ttsEmotionLlmUrl, AppConfig.ttsEmotionLlmModel,
            AppConfig.ttsEmotionLlmApiKey)
        val destinationPrefs = context.defaultSharedPreferences
        val prefs = File(backup, "config.xml").inputStream().buffered().use {
            readPreferences(it, candidateCipher(meta.backupPassword), destinationPrefs.all)
        }
        val incoming = LlmSettings(
            meta.ttsEmotionLlmUrl ?: (prefs[PreferKey.ttsEmotionLlmUrl] as String?).orEmpty(),
            (prefs[PreferKey.ttsEmotionLlmModel] as String?).orEmpty(),
            meta.ttsEmotionLlmApiKey.orEmpty()
        )
        val llm = if (meta.ttsEmotionLlmUrl != null) incoming else pairedSettings(destination, incoming)
        val editor = destinationPrefs.edit()
        for ((key, value) in prefs) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Float -> editor.putFloat(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
            }
        }
        editor.putString(PreferKey.ttsEmotionLlmUrl, llm.url)
            .putString(PreferKey.ttsEmotionLlmModel, llm.model)
            .putString(PreferKey.ttsEmotionLlmApiKey, llm.apiKey)
        meta.translateApiKey?.let { editor.putString(BackupConfig.translateApiKey, it) }
        meta.translateMcpServers?.let { editor.putString(BackupConfig.translateMcpServers, it) }
        val refreshWebDav = PreferKey.webDavUrl in prefs || PreferKey.webDavAccount in prefs ||
            PreferKey.webDavPassword in prefs
        return editor to refreshWebDav
    }

    private fun coercePreferenceValue(key: String, value: Any, existing: Any?): Any? {
        // Known types take precedence over stale values on the destination.
        val target = when (key) {
            PreferKey.themeMode, PreferKey.userAgent, PreferKey.defaultHomePage,
            PreferKey.webDavUrl, PreferKey.webDavAccount, PreferKey.webDavPassword,
            PreferKey.webDavDir, PreferKey.webDavDeviceName, PreferKey.ttsEngine,
            PreferKey.ttsEmotionLlmUrl, PreferKey.ttsEmotionLlmApiKey, PreferKey.ttsEmotionLlmModel,
            PreferKey.ttsEmotionLlmReasoningEffort, PreferKey.ttsEmotionLlmTemperature -> String::class.java

            PreferKey.ttsEmotionEnabled, PreferKey.ttsFollowSys, PreferKey.shareLayout,
            PreferKey.hideStatusBar, PreferKey.hideNavigationBar, PreferKey.showDiscovery,
            PreferKey.showRss, PreferKey.autoRefresh, PreferKey.autoCheckNewBackup,
            PreferKey.syncBookProgress, PreferKey.syncBookProgressPlus, PreferKey.onlyLatestBackup,
            PreferKey.antiAlias, PreferKey.useDefaultCover, PreferKey.optimizeRender,
            PreferKey.recordLog, PreferKey.readBodyToLh, PreferKey.useZhLayout,
            "migrationPromptDismissed" -> Boolean::class.javaObjectType

            PreferKey.ttsEmotionLlmMaxTokens, PreferKey.ttsEmotionLlmTimeoutSec,
            PreferKey.ttsEmotionContextBefore, PreferKey.ttsEmotionContextAfter,
            PreferKey.ttsEmotionBatchSize, PreferKey.ttsSynthesisConcurrency,
            PreferKey.ttsSpeechRate, PreferKey.ttsTimer, PreferKey.bookGroupStyle,
            PreferKey.bookshelfLayout, PreferKey.threadCount, PreferKey.comicStyleSelect,
            PreferKey.readStyleSelect, PreferKey.autoReadSpeed, PreferKey.clickActionTL,
            PreferKey.clickActionTC, PreferKey.clickActionTR, PreferKey.clickActionML,
            PreferKey.clickActionMC, PreferKey.clickActionMR, PreferKey.clickActionBL,
            PreferKey.clickActionBC, PreferKey.clickActionBR -> Int::class.javaObjectType

            else -> existing?.javaClass ?: return value
        }
        if (target.isInstance(value)) return value
        val text = value.toString()
        return when (target) {
            String::class.java -> text
            Boolean::class.javaObjectType -> text.toBooleanStrictOrNull()
            Int::class.javaObjectType -> if (value is Float) {
                value.toInt().takeIf { it.toDouble() == value.toDouble() }
            } else text.toIntOrNull()
            Long::class.javaObjectType -> if (value is Float) {
                value.toLong().takeIf { value < Long.MAX_VALUE.toFloat() && it.toFloat() == value }
            } else text.toLongOrNull()
            Float::class.javaObjectType -> text.toFloatOrNull()?.takeIf {
                it.isFinite() && (value !is Number ||
                    (it < Long.MAX_VALUE.toFloat() && it.toLong() == value.toLong()))
            }
            else -> null
        }
    }

    // Migration includes optional restore groups but excludes device-only settings.
    private fun isMigrationPreferenceIncluded(key: String): Boolean = when (key) {
        PreferKey.defaultCover, PreferKey.defaultCoverDark, PreferKey.backupPath,
        PreferKey.defaultBookTreeUri, PreferKey.webDavDeviceName, PreferKey.launcherIcon,
        PreferKey.bitmapCacheSize, PreferKey.webServiceWakeLock, PreferKey.readAloudWakeLock,
        PreferKey.audioPlayWakeLock -> false
        else -> key !in BackupConfig.agentPrefKeys
    }

    private inline fun <reified T> File.rows(name: String): List<T> {
        val file = File(this, name)
        if (!file.isFile) return emptyList()
        return file.inputStream().use { GSONStrict.fromJsonArray<T>(it).getOrThrow() }
    }

    // Reserve hashed names for local covers, including books remapped later.
    private val localCoverName = Regex("[0-9a-f]{16}\\.jpg", RegexOption.IGNORE_CASE)

    internal fun installCustomCover(source: File, coverDir: File): String {
        val base = sanitizeFileName(source.name)
        val name = if (localCoverName.matches(base)) "custom_$base" else base
        val dest = reserveFile(coverDir, name, forBook = false)
        source.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
        return dest.absolutePath
    }

    // Restore.restoreLocked always redirects the application's preferences directory,
    // even without a config.xml. Import the validated rows directly instead.
    private fun restoreRows(backup: File, data: BackupData, stage: LocalCoverStage, covers: Map<String, String>) {
        val custom = mutableMapOf<String, String>()
        val sourceDir = File(backup, "covers")
        fun remapCover(original: String?): String? {
            val name = exportedCoverName(original) ?: return original
            val source = covers[name] ?: return original
            return custom.getOrPut(name) { installCustomCover(File(source), stage.dir) }
        }
        for (book in data.books) {
            book.upType()
            book.customCoverUrl = remapCover(book.customCoverUrl)
            if (book.isLocal) restoreLocalCover(book, stage, covers, sourceDir)
            if (appDb.bookDao.has(book.bookUrl)) {
                try {
                    appDb.bookDao.update(book)
                } catch (_: SQLiteConstraintException) {
                    appDb.bookDao.insert(book)
                }
            } else {
                appDb.bookDao.insert(book)
            }
        }
        appDb.bookmarkDao.insert(*backup.rows<Bookmark>("bookmark.json").toTypedArray())
        val groups = backup.rows<BookGroup>("bookGroup.json")
        groups.forEach { it.cover = remapCover(it.cover) }
        appDb.bookGroupDao.insert(*groups.toTypedArray())
        appDb.bookSourceDao.insert(*backup.rows<BookSource>("bookSource.json").toTypedArray())
        appDb.rssSourceDao.insert(*backup.rows<RssSource>("rssSources.json").toTypedArray())
        appDb.rssStarDao.insert(*backup.rows<RssStar>("rssStar.json").toTypedArray())
        appDb.replaceRuleDao.insert(*backup.rows<ReplaceRule>("replaceRule.json").toTypedArray())
        appDb.searchKeywordDao.insert(*backup.rows<SearchKeyword>("searchHistory.json").toTypedArray())
        appDb.ruleSubDao.insert(*backup.rows<RuleSub>("sourceSub.json").toTypedArray())
        appDb.txtTocRuleDao.insert(*backup.rows<TxtTocRule>("txtTocRule.json").toTypedArray())
        appDb.keyboardAssistsDao.insert(*backup.rows<KeyboardAssist>("keyboardAssists.json").toTypedArray())
        appDb.dictRuleDao.insert(*backup.rows<DictRule>("dictRule.json").toTypedArray())
        appDb.httpTTSDao.insert(*data.engines.toTypedArray())
        AppDatabase.runLegacyCleanup(appDb.openHelper.writableDatabase)
        appDb.serverDao.insert(*data.servers.toTypedArray())
        for (record in backup.rows<ReadRecord>("readRecord.json")) {
            if (record.deviceId == androidId) {
                val time = appDb.readRecordDao.getReadTime(record.deviceId, record.bookName)
                if (time != null && time >= record.readTime) continue
            }
            appDb.readRecordDao.insert(record)
        }
    }

    private fun restoreFiles(backup: File) {
        File(backup, DirectLinkUpload.ruleFileName).takeIf { it.isFile }?.let {
            ACache.get(cacheDir = false).put(it.name, it.readText())
        }
        File(backup, ThemeConfig.configFileName).takeIf { it.isFile }?.let {
            it.copyTo(File(ThemeConfig.configFilePath), overwrite = true)
            ThemeConfig.upConfig()
        }
        File(backup, ReadBookConfig.configFileName).takeIf { it.isFile }?.let {
            it.copyTo(File(ReadBookConfig.configFilePath), overwrite = true)
            ReadBookConfig.initConfigs()
        }
        File(backup, ReadBookConfig.shareConfigFileName).takeIf { it.isFile }?.let {
            it.copyTo(File(ReadBookConfig.shareConfigFilePath), overwrite = true)
            ReadBookConfig.initShareConfig()
        }
    }

    internal fun countSafLocalBooks(books: List<Book>): Int =
        books.count { it.isLocal && ExternalDocumentUri.parse(it.bookUrl) != null }

    private suspend fun restore(
        context: Context, meta: MigrationMeta, backup: File, pending: MutableList<PendingBook>
    ): Int {
        val data = validateBackup(backup, meta)
        val (prefs, refreshWebDav) = preparePreferences(context, backup, meta)
        val coverDir = File(context.externalFiles, "covers")
        val covers = File(backup, "covers").listFiles().orEmpty().associate { it.name to it.absolutePath }
        if (covers.isNotEmpty()) check(coverDir.mkdirs() || coverDir.isDirectory)
        LocalCoverStage(coverDir).use { stage ->
            appDb.runInTransaction {
                restoreRows(backup, data, stage, covers)
                pending.forEach { remapBook(it, stage) }
                File(backup, BookCover.configFileName).takeIf { it.isFile }?.let {
                    BookCover.saveCoverRule(it.readText())
                }
            }
            pending.clear()
            stage.commit()
        }
        restoreFiles(backup)
        if (!meta.backupPassword.isNullOrBlank() || LocalConfig.password == null) {
            LocalConfig.password = meta.backupPassword.orEmpty()
        }
        check(prefs.commit()) { "Could not save migrated preferences" }
        if (refreshWebDav) AppWebDav.upConfig()
        LocalConfig.lastBackup = System.currentTimeMillis()
        withContext(Main) {
            ReadBookConfig.apply {
                comicStyleSelect = context.getPrefInt(PreferKey.comicStyleSelect)
                readStyleSelect = context.getPrefInt(PreferKey.readStyleSelect)
                shareLayout = context.getPrefBoolean(PreferKey.shareLayout)
                hideStatusBar = context.getPrefBoolean(PreferKey.hideStatusBar)
                hideNavigationBar = context.getPrefBoolean(PreferKey.hideNavigationBar)
                autoReadSpeed = context.getPrefInt(PreferKey.autoReadSpeed, 46)
            }
            ThemeConfig.applyDayNight(context)
        }
        LocalBook.clearCoverRepairCache()
        Coroutine.async(context = IO) { LocalBook.repairMissingLocalCovers() }
        return countSafLocalBooks(data.books)
    }
}
