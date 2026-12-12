package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml
import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.descendants
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** One file listed in the OPF manifest. */
data class ManifestItem(
    val id: String,
    /** Path inside the book. */
    val path: String,
    val mediaType: String,
    val properties: Set<String> = emptySet(),
) {
    val isHtml get() = mediaType == "application/xhtml+xml" || mediaType == "text/html"
    val isCss get() = mediaType == "text/css"
    val isImage get() = mediaType.startsWith("image/")
    val isFont get() = mediaType.startsWith("font/") || mediaType.contains("font") || mediaType == "application/vnd.ms-opentype"
    val isNcx get() = mediaType == "application/x-dtbncx+xml"
}

/**
 * An EPUB held in memory for editing: its files in their original order, and its OPF package
 * document. Changes are made in memory and written by [writeTo], which produces a valid EPUB
 * (the "mimetype" file first and uncompressed) and replaces the target file only on success.
 */
class EpubBook private constructor(private val files: LinkedHashMap<String, ByteArray>) {

    val paths: List<String> get() = files.keys.toList()

    operator fun contains(path: String) = path in files

    fun bytes(path: String): ByteArray? = files[path]

    /** A text file's content (UTF-8, byte-order mark removed). */
    fun text(path: String): String? = files[path]?.let { String(it, Charsets.UTF_8).removePrefix("\uFEFF") }

    fun put(path: String, bytes: ByteArray) {
        require(path.isNotEmpty() && !path.startsWith("/") && ".." !in path.split('/')) { "Bad path: $path" }
        files[path] = bytes
    }

    fun putText(path: String, text: String) = put(path, text.toByteArray(Charsets.UTF_8))

    fun remove(path: String) { files.remove(path) }

    /** Moves a file, keeping its place in the zip's order. */
    fun move(from: String, to: String) {
        val bytes = files[from] ?: throw IOException("No $from in the book")
        require(to !in files) { "$to already exists" }
        val reordered = LinkedHashMap<String, ByteArray>()
        for ((k, v) in files) reordered[if (k == from) to else k] = v
        files.clear()
        files.putAll(reordered)
        put(to, bytes)
    }

    // ---- The package document (OPF) -----------------------------------------

    val opfPath: String = run {
        val container = text(CONTAINER) ?: throw IOException("Not an EPUB: no $CONTAINER")
        Xml.parse(container.byteInputStream()).documentElement.descendants("rootfile")
            .firstNotNullOfOrNull { it.attr("full-path") }?.takeIf { it in files }
            ?: throw IOException("Not an EPUB: the package file is missing")
    }
    val opfDir get() = EpubPaths.dir(opfPath)

    private var opfDoc: Document? = null

    /** The OPF, parsed once; call [opfChanged] after changing it so [writeTo] saves it. */
    val opf: Document get() = opfDoc ?: XmlText.parse(text(opfPath)!!).also { opfDoc = it }
    private var opfDirty = false

    fun opfChanged() { opfDirty = true }

    /** Replaces the OPF text (e.g. edited by hand); it must parse. */
    fun replaceOpf(text: String) {
        val doc = XmlText.parse(text)
        putText(opfPath, text)
        opfDoc = doc
        opfDirty = false
    }

    val pkg: Element get() = opf.documentElement
    val version: String get() = pkg.getAttribute("version").ifEmpty { "2.0" }
    val isEpub3: Boolean get() = version.startsWith("3")
    val metadata: Element get() = pkg.child("metadata") ?: throw IOException("The package file has no metadata")
    val manifestElement: Element get() = pkg.child("manifest") ?: throw IOException("The package file has no manifest")

    fun manifest(): List<ManifestItem> = manifestElement.children("item").mapNotNull { e ->
        val href = e.attr("href") ?: return@mapNotNull null
        val path = EpubPaths.resolve(opfDir, href) ?: return@mapNotNull null
        ManifestItem(
            id = e.attr("id").orEmpty(),
            path = path,
            mediaType = e.attr("media-type").orEmpty().lowercase(),
            properties = e.attr("properties")?.split(' ')?.filter { it.isNotBlank() }?.toSet().orEmpty(),
        )
    }

    fun manifestElementFor(path: String): Element? = manifestElement.children("item")
        .firstOrNull { e -> e.attr("href")?.let { EpubPaths.resolve(opfDir, it) } == path }

    /** The reading order: paths of the spine's items. */
    fun spine(): List<String> {
        val byId = manifest().associateBy { it.id }
        return pkg.child("spine")?.children("itemref").orEmpty().mapNotNull { byId[it.attr("idref")]?.path }
    }

    /** A manifest id not used yet, based on [base]. */
    fun newId(base: String): String {
        val used = pkg.descendants("item").mapNotNull { it.attr("id") }.toSet() +
            metadata.children().mapNotNull { it.attr("id") }
        val clean = base.replace(Regex("[^A-Za-z0-9_.-]"), "_").let { if (it.firstOrNull()?.isLetter() == true) it else "id_$it" }
        if (clean !in used) return clean
        var n = 1
        while ("$clean$n" in used) n++
        return "$clean$n"
    }

    /** A file name not used yet in [dir], based on [name]. */
    fun newPath(dir: String, name: String): String {
        fun at(n: String) = if (dir.isEmpty()) n else "$dir/$n"
        if (at(name) !in files) return at(name)
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var n = 1
        while (at("$stem$n$ext") in files) n++
        return at("$stem$n$ext")
    }

    /** Adds a manifest item for [path] (already put in the book). */
    fun addManifestItem(path: String, mediaType: String, idBase: String, properties: String? = null): String {
        val id = newId(idBase)
        val item = opf.createElementNS(manifestElement.namespaceURI, qualified(manifestElement, "item"))
        item.setAttribute("id", id)
        item.setAttribute("href", EpubPaths.relative(opfDir, path))
        item.setAttribute("media-type", mediaType)
        if (properties != null) item.setAttribute("properties", properties)
        manifestElement.appendChild(item)
        opfChanged()
        return id
    }

    /** "prefix:name" when [sibling] uses a prefix, so new elements match the document's style. */
    internal fun qualified(sibling: Element, name: String): String =
        sibling.prefix?.let { "$it:$name" } ?: name

    // ---- Writing ---------------------------------------------------------------

    /** Writes the book to [file], replacing it only once the new file is complete. */
    fun writeTo(file: File) {
        if (opfDirty) {
            putText(opfPath, XmlText.write(opf))
            opfDirty = false
        }
        val tmp = File(file.parentFile, file.name + ".writing")
        try {
            ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
                // The OCF rules: "mimetype" first, stored (not compressed), no extra field.
                val mime = MIMETYPE_BYTES
                zip.putNextEntry(ZipEntry(MIMETYPE).apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                })
                zip.write(mime)
                zip.closeEntry()
                for ((path, bytes) in files) {
                    if (path == MIMETYPE) continue
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) throw IOException("Could not replace ${file.name}")
            }
        } finally {
            tmp.delete()
        }
    }

    companion object {
        const val MIMETYPE = "mimetype"
        const val CONTAINER = "META-INF/container.xml"
        private val MIMETYPE_BYTES = "application/epub+zip".toByteArray(Charsets.US_ASCII)

        /** Refuses books that would not fit comfortably in memory, or zip bombs. */
        const val MAX_TOTAL_BYTES = 300L * 1024 * 1024
        const val MAX_FILES = 20_000

        fun open(file: File): EpubBook = ZipFile(file).use { zip ->
            val files = LinkedHashMap<String, ByteArray>()
            var total = 0L
            val entries = zip.entries().toList()
            if (entries.size > MAX_FILES) throw IOException("Too many files in this EPUB")
            for (e in entries) {
                if (e.isDirectory) continue
                val name = e.name.replace('\\', '/')
                if (name.startsWith("/") || name.split('/').any { it == ".." }) throw IOException("Unsafe path in the EPUB: $name")
                val bytes = zip.getInputStream(e).use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw IOException("This EPUB is too large to edit on the phone")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                files[name] = bytes
            }
            EpubBook(files)
        }

        /** Media types by file extension, for files added to a book. */
        fun mediaTypeFor(path: String): String = when (path.substringAfterLast('.').lowercase()) {
            "xhtml", "html", "htm" -> "application/xhtml+xml"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ncx" -> "application/x-dtbncx+xml"
            "js" -> "application/javascript"
            "smil" -> "application/smil+xml"
            "mp3" -> "audio/mpeg"
            else -> "application/octet-stream"
        }
    }
}
