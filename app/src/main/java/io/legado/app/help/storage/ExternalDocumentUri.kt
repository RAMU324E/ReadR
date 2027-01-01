package io.legado.app.help.storage

import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/** A validated external-storage document ID. Parsing never probes the filesystem. */
internal class ExternalDocumentUri private constructor(
    private val volume: String,
    private val relativePath: String,
    private val treePath: String?
) {
    fun resolve(primaryRoot: File, storageRoot: File = File("/storage")): File? {
        return try {
            val root = if (volume == "primary") {
                primaryRoot.resolvedFile()
            } else {
                val storage = storageRoot.resolvedFile()
                File(storage, volume).resolvedFile().takeIf { it.parentFile == storage } ?: return null
            }
            val tree = treePath?.let { File(root, it).resolvedFile() } ?: root
            if (!tree.toPath().startsWith(root.toPath())) return null
            File(root, relativePath).resolvedFile().takeIf { it.toPath().startsWith(tree.toPath()) }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    // canonicalFile alone does not follow Windows junctions. Keep missing paths
    // resolvable as well: scoped storage may hide them until access is granted.
    private fun File.resolvedFile(): File {
        var existing = this
        while (!existing.exists()) {
            existing = existing.parentFile ?: return canonicalFile
        }
        val path = existing.toPath()
        return path.toRealPath().resolve(path.relativize(toPath())).normalize().toFile()
    }

    companion object {
        private const val AUTHORITY = "com.android.externalstorage.documents"
        private val volumePattern = Regex("[A-Za-z0-9_-]+")

        fun parse(value: String): ExternalDocumentUri? {
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null
            }
            if (uri.scheme != "content" || uri.rawAuthority != AUTHORITY) return null
            // Split before decoding: escaped slashes belong to the ID, and '+' is literal.
            val parts = uri.rawPath.split('/')
            return when {
                parts.size == 3 && (parts[1] == "document" || parts[1] == "tree") ->
                    parseId(parts[2])
                parts.size == 5 && parts[1] == "tree" && parts[3] == "document" -> {
                    val tree = parseId(parts[2]) ?: return null
                    parseId(parts[4], tree)
                }
                else -> null
            }
        }

        private fun parseId(raw: String, tree: ExternalDocumentUri? = null): ExternalDocumentUri? {
            val id = try {
                URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                return null
            }
            val volume = id.substringBefore(':', "").let { if (it.equals("primary", true)) "primary" else it }
            if (!volumePattern.matches(volume)) return null
            if (tree != null && tree.volume != volume) return null
            val path = id.substringAfter(':').trimStart('/')
            if (path.any { it.isISOControl() || it == '\\' || it == '\uFFFD' } ||
                ".." in path.split('/')
            ) return null
            return ExternalDocumentUri(volume, path, tree?.relativePath)
        }
    }
}
