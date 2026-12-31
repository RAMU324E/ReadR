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
import io.legado.app.data.appDb
import io.legado.app.data.entities.*
import io.legado.app.constant.AppConst.androidId
import io.legado.app.help.DirectLinkUpload
import io.legado.app.help.book.isLocal
import io.legado.app.help.book.upType
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.LocalConfig
import io.legado.app.help.config.ReadBookConfig
import io.legado.app.help.config.ThemeConfig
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

object AppMigration {
    const val ACTION_EXPORT_MIGRATION = "io.legado.app.ACTION_EXPORT_MIGRATION"
    const val EXTRA_TRANSFER_KEY = "io.legado.app.EXTRA_TRANSFER_KEY"
    const val EXTRA_SOURCE_PACKAGE = "io.legado.app.EXTRA_SOURCE_PACKAGE"
    const val DEBUG_PACKAGE = "io.legado.app.debug"
    private val ALLOWED_PEER_PACKAGES = listOf(DEBUG_PACKAGE, "io.legado.app.release", "io.legado.app")
    private val mutex = Mutex()
    private val random = SecureRandom()
    private const val NONCE_SIZE = 12
    private const val META_LIMIT = 16 * 1024 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024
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
        val backupDigest: String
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
        name == "backup.zip" || name.startsWith("local_books/") -> MAX_BYTES
        name.startsWith("covers/") || name.endsWith(".json") -> JSON_LIMIT
        else -> error("Unexpected migration entry")
    }

    // One budget counts the expanded entries of BOTH archives, including backup.zip
    // itself. A separate cap on the wire file includes ZIP headers and central directory.
    internal class TransferBudget(
        private var remaining: Long = MAX_BYTES,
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
            else require(input.copyWithDigest(sink) == expected)
        }
    }

    internal class MigrationZip(
        output: OutputStream,
        private val budget: TransferBudget,
        wireLimit: Long = MAX_BYTES
    ) : java.io.Closeable {
        private val zip = ZipOutputStream(TransferBudget().limited(output, wireLimit))

        fun <T> entry(name: String, write: (OutputStream) -> T): T {
            val sink = budget.limited(zip, entryLimit(name))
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

    suspend fun exportMigrationBundle(context: Context, includePrivateExtras: Boolean) =
        withContext(IO) {
            mutex.withLock {
                cleanStaleFiles(context)
                val dir = File(context.cacheDir, "migration").apply { mkdirs() }
                val backup = File.createTempFile("standard_", ".zip", dir)
                val bundle = File(dir, "migration_${System.currentTimeMillis()}.zip")
                val key = ByteArray(32).also(random::nextBytes)
                try {
                    val password = LocalConfig.password
                    val books = appDb.bookDao.all
                    val budget = TransferBudget()
                    writeBackup(context, backup, books, budget)
                    check(password == LocalConfig.password)
                    MigrationZip(bundle.outputStream().buffered(), budget).use { zip ->
                        val digest = zip.entry("backup.zip") { out ->
                            backup.inputStream().use { it.copyWithDigest(out) }
                        }
                        val entries = mutableListOf<LocalBookTransfer>()
                        var skipped = 0
                        if (includePrivateExtras) {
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
                            ttsEmotionLlmApiKey = if (includePrivateExtras) AppConfig.ttsEmotionLlmApiKey else null,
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
        val input = runCatching {
            sanitizeEntryName(file.name)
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
        return LocalBookTransfer(name, book.bookUrl, file.name, digest, Base64.encode(hash.digest()),
            originalLastModified = file.lastModified())
    }

    // Backup.backupLocked also deletes externalFiles/backup.zip, uploads to WebDAV and
    // falls back to plaintext on encryption errors. Emit the same Restore format locally.
    private fun writeBackup(context: Context, file: File, books: List<Book>, budget: TransferBudget) {
        val aes = BackupAES()
        MigrationZip(file.outputStream().buffered(), budget).use { zip ->
            fun json(name: String, data: Any) = zip.entry(name) {
                val writer = it.bufferedWriter()
                GSON.toJson(data, writer)
                writer.flush()
            }
            fun encrypted(name: String, data: Any) = zip.entry(name) {
                it.write(aes.encryptBase64(GSON.toJson(data)).encodeToByteArray())
            }
            json("bookshelf.json", books)
            json("bookmark.json", appDb.bookmarkDao.all)
            val groups = appDb.bookGroupDao.all
            json("bookGroup.json", groups)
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
                withAllSettings {
                    val prefs = context.defaultSharedPreferences.all.filterKeys(BackupConfig::keyIsNotIgnore)
                    writePreferences(prefs, aes, out)
                }
            }

            val covers = File(context.externalFiles, "covers").canonicalFile
            val copied = hashSetOf<String>()
            fun copyCover(rawPath: String?) {
                val path = rawPath?.replace('\\', '/') ?: return
                if ("://" in path || "/covers/" !in "/$path") return
                val source = if (path.startsWith("covers/")) File(context.externalFiles, path) else File(path)
                val cover = source.canonicalFile
                if (cover.parentFile == covers && cover.isFile && copied.add(cover.name)) {
                    zip.entry("covers/${sanitizeEntryName(cover.name)}") { out ->
                        cover.inputStream().use { it.copyTo(out) }
                    }
                }
            }
            books.forEach { copyCover(it.customCoverUrl) }
            groups.forEach { copyCover(it.cover) }
        }
    }

    internal fun writePreferences(values: Map<String, *>, aes: AES, out: OutputStream) {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument()
        val map = doc.createElement("map")
        doc.appendChild(map)
        for ((key, value) in values) {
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
        val nodes = root.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i) as? Element ?: continue
            val key = node.getAttribute("name")
            require(key.isNotEmpty() && key !in result)
            val raw = node.getAttribute("value")
            val value = when (node.tagName) {
                "string" -> node.textContent
                "boolean" -> raw.toBooleanStrict()
                "int" -> raw.toInt()
                "long" -> raw.toLong()
                "float" -> raw.toFloat()
                else -> error("Unsupported preference type")
            }
            require(isPreferenceTypeCompatible(key, value, existing[key])) {
                "Invalid migration preference type: $key"
            }
            result[key] = if (key == PreferKey.webDavPassword) aes.decryptStr(value as String) else value
        }
        return result
    }

    internal fun validateMappings(books: List<LocalBookTransfer>) {
        val urls = hashSetOf<String>()
        val entries = hashSetOf<String>()
        books.forEach {
            require(it.originalBookUrl.isNotBlank() && urls.add(it.originalBookUrl))
            require(entries.add(sanitizeEntryName(it.entryName)))
            sanitizeEntryName(it.fileName)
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

    private fun reserveFile(root: File, name: String): File {
        val base = File(root, sanitizeEntryName(name))
        val stem = base.nameWithoutExtension
        val suffix = name.removePrefix(stem)
        var target = base
        var i = 2
        while (true) {
            requireContained(root, target)
            if (!appDb.bookDao.has(target.absolutePath) && target.createNewFile()) return target
            target = File(root, "$stem (${i++})$suffix")
        }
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
                        incoming.outputStream().buffered().use { TransferBudget().copy(input, it, MAX_BYTES) }
                    }
                    val backup = File(stage, "restore")
                    val meta = ZipFile(incoming).use { zip ->
                        zip.stageBundle(context, uri, transferKeyBase64, backup, pending)
                    }
                    restore(context, meta, backup, pending)
                    MigrationResult(
                        appDb.bookDao.allBookCount, appDb.bookSourceDao.allCount(),
                        appDb.httpTTSDao.count, meta.localBooks.size,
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

        val budget = TransferBudget(MAX_BYTES - bytes.size, MAX_ENTRIES - 1)
        val archive = File(backup.parentFile, "backup.zip")
        extract("backup.zip", archive, budget, meta.backupDigest)
        unpackBackup(archive, backup, budget)
        if (meta.localBooks.isEmpty()) return meta

        val root = migratedBooksDir(context.externalFiles)
        meta.localBooks.forEachIndexed { index, item ->
            val toc = File(backup.parentFile, "toc_$index.json")
            extract("chapters/${item.entryName}.json", toc, budget, item.chaptersDigest)
            validateChapters(toc, item.originalBookUrl)
            val target = reserveFile(root, item.fileName)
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
        if (originalLastModified > 0) check(target.setLastModified(originalLastModified))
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

    internal fun validateChapters(toc: File, bookUrl: String) {
        val urls = hashSetOf<String>()
        val indices = hashSetOf<Int>()
        toc.inputStream().use { GSONStrict.fromJsonArray<BookChapter>(it).getOrThrow() }.forEach {
            // Gson can assign null to Kotlin non-null fields without invoking a setter.
            requireNotNull(it.title)
            requireNotNull(it.baseUrl)
            require(requireNotNull(it.bookUrl) == bookUrl)
            require(requireNotNull(it.url).isNotBlank() && urls.add(it.url))
            require(it.index >= 0 && indices.add(it.index))
        }
    }

    private fun remapBook(pending: PendingBook) {
        val oldUrl = pending.item.originalBookUrl
        val old = checkNotNull(appDb.bookDao.getBook(oldUrl))
        check(old.isLocal && !appDb.bookDao.has(pending.target.absolutePath))
        val updated = old.copy(bookUrl = pending.target.absolutePath)
        updated.coverUrl = LocalBook.getCoverPath(updated)
        // Re-read one validated TOC at a time. replace deletes first, cascading to chapters.
        val rows = pending.toc.inputStream().use {
            GSON.fromJsonArray<BookChapter>(it).getOrThrow()
        }.ifEmpty { appDb.bookChapterDao.getChapterList(oldUrl) }
        appDb.bookDao.replace(old, updated)
        rows.forEach {
            it.bookUrl = updated.bookUrl
            if (it.baseUrl == oldUrl) it.baseUrl = updated.bookUrl
        }
        appDb.bookChapterDao.insert(*rows.toTypedArray())
    }

    internal data class LlmSettings(val url: String, val model: String, val apiKey: String)

    internal fun pairedSettings(destination: LlmSettings, incoming: LlmSettings): LlmSettings =
        if (incoming.apiKey.isBlank() && destination.apiKey.isNotBlank()) destination else incoming

    private fun preparePreferences(context: Context, backup: File, meta: MigrationMeta): android.content.SharedPreferences.Editor {
        val destination = LlmSettings(AppConfig.ttsEmotionLlmUrl, AppConfig.ttsEmotionLlmModel,
            AppConfig.ttsEmotionLlmApiKey)
        val destinationPrefs = context.defaultSharedPreferences
        val prefs = File(backup, "config.xml").inputStream().buffered().use {
            readPreferences(it, candidateCipher(meta.backupPassword), destinationPrefs.all)
        }
        val incoming = LlmSettings(
            (prefs[PreferKey.ttsEmotionLlmUrl] as String?).orEmpty(),
            (prefs[PreferKey.ttsEmotionLlmModel] as String?).orEmpty(),
            meta.ttsEmotionLlmApiKey.orEmpty()
        )
        val llm = pairedSettings(destination, incoming)
        val editor = destinationPrefs.edit()
        withAllSettings {
            for ((key, value) in prefs) {
                require(BackupConfig.keyIsNotIgnore(key))
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                    is Long -> editor.putLong(key, value)
                    is String -> editor.putString(key, value)
                }
            }
        }
        return editor.putString(PreferKey.ttsEmotionLlmUrl, llm.url)
            .putString(PreferKey.ttsEmotionLlmModel, llm.model)
            .putString(PreferKey.ttsEmotionLlmApiKey, llm.apiKey)
    }

    private fun isPreferenceTypeCompatible(key: String, value: Any, existing: Any?): Boolean {
        if (existing != null && existing.javaClass != value.javaClass) return false
        // These keys can be read before defaults are populated on a fresh install.
        return when (key) {
            PreferKey.themeMode, PreferKey.userAgent, PreferKey.defaultHomePage,
            PreferKey.webDavUrl, PreferKey.webDavAccount, PreferKey.webDavPassword,
            PreferKey.webDavDir, PreferKey.webDavDeviceName, PreferKey.ttsEngine,
            PreferKey.ttsEmotionLlmUrl, PreferKey.ttsEmotionLlmApiKey, PreferKey.ttsEmotionLlmModel,
            PreferKey.ttsEmotionLlmReasoningEffort, PreferKey.ttsEmotionLlmTemperature -> value is String

            PreferKey.ttsEmotionEnabled, PreferKey.ttsFollowSys, PreferKey.shareLayout,
            PreferKey.hideStatusBar, PreferKey.hideNavigationBar, PreferKey.showDiscovery,
            PreferKey.showRss, PreferKey.autoRefresh, PreferKey.autoCheckNewBackup,
            PreferKey.syncBookProgress, PreferKey.syncBookProgressPlus, PreferKey.onlyLatestBackup,
            PreferKey.antiAlias, PreferKey.useDefaultCover, PreferKey.optimizeRender,
            PreferKey.recordLog, PreferKey.readBodyToLh, PreferKey.useZhLayout,
            "migrationPromptDismissed" -> value is Boolean

            PreferKey.ttsEmotionLlmMaxTokens, PreferKey.ttsEmotionLlmTimeoutSec,
            PreferKey.ttsSpeechRate, PreferKey.ttsTimer, PreferKey.bookGroupStyle,
            PreferKey.bookshelfLayout, PreferKey.threadCount, PreferKey.comicStyleSelect,
            PreferKey.readStyleSelect, PreferKey.autoReadSpeed, PreferKey.clickActionTL,
            PreferKey.clickActionTC, PreferKey.clickActionTR, PreferKey.clickActionML,
            PreferKey.clickActionMC, PreferKey.clickActionMR, PreferKey.clickActionBL,
            PreferKey.clickActionBC, PreferKey.clickActionBR -> value is Int

            else -> true
        }
    }

    private inline fun withAllSettings(action: () -> Unit) {
        val ignored = BackupConfig.ignoreConfig.toMap()
        try {
            BackupConfig.ignoreConfig.clear()
            action()
        } finally {
            BackupConfig.ignoreConfig.putAll(ignored)
        }
    }

    private inline fun <reified T> File.rows(name: String): List<T> {
        val file = File(this, name)
        if (!file.isFile) return emptyList()
        return file.inputStream().use { GSONStrict.fromJsonArray<T>(it).getOrThrow() }
    }

    // Restore.restoreLocked always redirects the application's preferences directory,
    // even without a config.xml. Import the validated rows directly instead.
    private fun restoreRows(backup: File, data: BackupData, covers: File) {
        fun remapCover(original: String?): String? {
            val path = original?.replace('\\', '/') ?: return null
            if ("://" in path || "/covers/" !in "/$path") return original
            val name = sanitizeEntryName(path.substringAfterLast('/'))
            val cover = File(covers, name)
            return if (File(backup, "covers/$name").isFile && cover.isFile) cover.absolutePath else original
        }
        for (book in data.books) {
            book.upType()
            book.customCoverUrl = remapCover(book.customCoverUrl)
            if (book.isLocal) book.coverUrl = LocalBook.getCoverPath(book)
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

    private suspend fun restore(
        context: Context, meta: MigrationMeta, backup: File, pending: MutableList<PendingBook>
    ) {
        val data = validateBackup(backup, meta)
        val prefs = preparePreferences(context, backup, meta)
        val covers = File(context.externalFiles, "covers")
        File(backup, "covers").listFiles()?.forEach { source ->
            val dest = File(covers, source.name)
            requireContained(covers, dest)
            source.copyTo(dest, overwrite = true)
        }
        appDb.runInTransaction {
            restoreRows(backup, data, covers)
            pending.forEach { remapBook(it) }
            File(backup, BookCover.configFileName).takeIf { it.isFile }?.let {
                BookCover.saveCoverRule(it.readText())
            }
        }
        pending.clear()
        restoreFiles(backup)
        if (!meta.backupPassword.isNullOrBlank() || LocalConfig.password == null) {
            LocalConfig.password = meta.backupPassword.orEmpty()
        }
        check(prefs.commit())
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
    }
}
