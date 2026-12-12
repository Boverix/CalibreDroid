package net.calibredroid.local.fts

import net.calibredroid.local.metadata.EpubReader
import net.calibredroid.local.metadata.Xml
import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.descendants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/**
 * Gets the plain text of a book for full-text search, like calibre's FTS indexer
 * (which converts books to text). EPUB, KEPUB, AZW3/MOBI/AZW (PalmDOC-compressed or
 * uncompressed), FB2/FBZ, TXT and HTML are read; PDF and comics are not.
 */
object TextExtractor {
    /** Formats with text, best source first. */
    val FORMATS = listOf("epub", "kepub", "azw3", "mobi", "azw", "fb2", "fbz", "txt", "txtz", "html", "htm", "xhtml")

    /** Stop after this many characters: enough for any novel, bounded for huge files. */
    const val MAX_CHARS = 20_000_000

    fun bestFormat(formats: Collection<String>): String? = FORMATS.firstOrNull { it in formats }

    fun extract(file: File, format: String): String = when (format.lowercase()) {
        "epub", "kepub" -> epub(file)
        "azw3", "mobi", "azw", "prc", "pdb" -> mobi(file)
        "fb2" -> htmlToText(decode(file.readBytes()), fb2 = true)
        "fbz" -> zipped(file, ".fb2") { htmlToText(decode(it), fb2 = true) }
        "txt" -> decode(file.readBytes())
        "txtz" -> zipped(file, ".txt") { decode(it) }
        "html", "htm", "xhtml" -> htmlToText(decode(file.readBytes()))
        else -> throw IllegalArgumentException("No text can be read from $format files")
    }.let { if (it.length > MAX_CHARS) it.substring(0, MAX_CHARS) else it }

    private fun zipped(file: File, ext: String, read: (ByteArray) -> String): String = ZipFile(file).use { zip ->
        val e = zip.entries().asSequence().firstOrNull { !it.isDirectory && it.name.endsWith(ext, ignoreCase = true) }
            ?: throw IllegalArgumentException("No $ext file inside")
        read(zip.getInputStream(e).use { it.readBytes() })
    }

    // ---- EPUB: the spine's documents, in reading order ----------------------------------

    private fun epub(file: File): String = ZipFile(file).use { zip ->
        val container = zip.getEntry("META-INF/container.xml") ?: throw IllegalArgumentException("Not an EPUB")
        val opfPath = zip.getInputStream(container).use { Xml.parse(it) }.documentElement
            .descendants("rootfile").firstNotNullOfOrNull { it.attr("full-path") } ?: throw IllegalArgumentException("Not an EPUB")
        val pkg = zip.getInputStream(zip.getEntry(opfPath) ?: throw IllegalArgumentException("Missing $opfPath")).use { Xml.parse(it) }.documentElement
        val opfDir = opfPath.substringBeforeLast('/', "")
        val manifest = pkg.descendants("item").associate { (it.attr("id") ?: "") to it }
        val spine = pkg.descendants("itemref").mapNotNull { manifest[it.attr("idref")] }
        val out = StringBuilder()
        for (item in spine) {
            val type = item.attr("media-type").orEmpty()
            if (!type.contains("html") && !type.contains("xml")) continue
            val path = EpubReader.resolve(opfDir, item.attr("href") ?: continue)
            val entry = zip.getEntry(path) ?: continue
            out.append(htmlToText(decode(zip.getInputStream(entry).use { it.readBytes() }))).append("\n\n")
            if (out.length > MAX_CHARS) break
        }
        out.toString()
    }

    // ---- MOBI / AZW3 ----------------------------------------------------------------------

    private fun mobi(file: File): String = RandomAccessFile(file, "r").use { raf ->
        val header = ByteArray(78)
        raf.readFully(header)
        val type = String(header, 60, 8, Charsets.ISO_8859_1)
        require(type == "BOOKMOBI" || type == "TEXtREAd") { "Not a MOBI file" }
        val count = ByteBuffer.wrap(header, 76, 2).short.toInt() and 0xFFFF
        val table = ByteArray(count * 8).also { raf.readFully(it) }
        val offsets = LongArray(count) { ByteBuffer.wrap(table).getInt(it * 8).toLong() and 0xFFFFFFFFL }
        fun record(i: Int): ByteArray {
            val start = offsets[i]
            val end = if (i + 1 < count) offsets[i + 1] else raf.length()
            require(end >= start && end - start < 50_000_000) { "Bad record" }
            raf.seek(start)
            return ByteArray((end - start).toInt()).also { raf.readFully(it) }
        }
        val r0 = record(0)
        val b = ByteBuffer.wrap(r0)
        val compression = b.getShort(0).toInt() and 0xFFFF
        val textRecords = b.getShort(8).toInt() and 0xFFFF
        val isMobi = r0.size >= 24 && String(r0, 16, 4, Charsets.ISO_8859_1) == "MOBI"
        val headerLength = if (isMobi) b.getInt(20) else 0
        val charset = if (isMobi && b.getInt(28) == 65001) Charsets.UTF_8 else Charset.forName("windows-1252")
        // Trailing entries after each text record (MOBI header field at 0xF2).
        val extraFlags = if (isMobi && headerLength >= 0xE4 && r0.size >= 0xF4) b.getShort(0xF2).toInt() and 0xFFFF else 0
        require(compression == 1 || compression == 2) { "This MOBI compression (HUFF/CDIC) is not supported" }

        val text = ByteArrayOutputStream()
        for (i in 1..minOf(textRecords, count - 1)) {
            val raw = record(i)
            val data = raw.copyOf(raw.size - trailingSize(raw, extraFlags))
            text.write(if (compression == 2) palmDocDecompress(data) else data)
            if (text.size() > MAX_CHARS * 2) break
        }
        // KF8 (AZW3) text and old MOBI text are both HTML-like markup.
        htmlToText(String(text.toByteArray(), charset))
    }

    /** The size of the trailing entries the flags announce (they are not text). */
    internal fun trailingSize(data: ByteArray, flags: Int): Int {
        var size = 0
        var f = flags shr 1
        while (f != 0) {
            if (f and 1 != 0) {
                // A backward-encoded variable width integer at the end gives the entry's size.
                var value = 0
                var shift = 0
                var pos = data.size - size - 1
                for (n in 0 until 4) {
                    if (pos < 0) break
                    val byte = data[pos].toInt() and 0xFF
                    value = value or ((byte and 0x7F) shl shift)
                    shift += 7
                    pos--
                    if (byte and 0x80 != 0) break
                }
                size += value
            }
            f = f shr 1
        }
        if (flags and 1 != 0) {
            val pos = data.size - size - 1
            if (pos >= 0) size += (data[pos].toInt() and 0x3) + 1
        }
        return size.coerceIn(0, data.size)
    }

    /** PalmDOC (LZ77) decompression, as used by MOBI text records. */
    fun palmDocDecompress(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size * 2)
        var buf = ByteArray(src.size * 8 + 16)
        var o = 0
        fun put(v: Int) {
            if (o == buf.size) buf = buf.copyOf(buf.size * 2)
            buf[o++] = v.toByte()
        }
        var i = 0
        while (i < src.size) {
            val c = src[i++].toInt() and 0xFF
            when {
                c == 0 || c in 0x09..0x7F -> put(c)
                c in 0x01..0x08 -> repeat(c) { if (i < src.size) put(src[i++].toInt()) }
                c in 0x80..0xBF -> {
                    if (i >= src.size) break
                    val pair = (c shl 8) or (src[i++].toInt() and 0xFF)
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 7) + 3
                    if (distance in 1..o) repeat(length) { put(buf[o - distance].toInt()) }
                }
                else -> { put(' '.code); put(c xor 0x80) }
            }
        }
        out.write(buf, 0, o)
        return out.toByteArray()
    }

    // ---- Markup to text -------------------------------------------------------------------

    private val dropped = Regex("(?is)<(script|style|head|binary)\\b[^>]*>.*?</\\1\\s*>")
    private val comments = Regex("(?s)<!--.*?-->")
    private val blocks = Regex("(?i)</?(p|div|br|h[1-6]|li|tr|section|title|v|stanza|subtitle|blockquote|table|dd|dt)\\b[^>]*>")
    private val tags = Regex("(?s)<[^>]*>")
    private val entity = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
        "mdash" to "—", "ndash" to "–", "hellip" to "…", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”",
        "laquo" to "«", "raquo" to "»", "shy" to "", "copy" to "©",
    )

    fun htmlToText(html: String, fb2: Boolean = false): String {
        var s = html
        if (fb2) {
            // Only the book's bodies, not its description or embedded images.
            val bodies = Regex("(?is)<body\\b[^>]*>(.*?)</body>").findAll(s).map { it.groupValues[1] }.toList()
            if (bodies.isNotEmpty()) s = bodies.joinToString("\n\n")
        }
        s = comments.replace(s, " ")
        s = dropped.replace(s, " ")
        s = blocks.replace(s, "\n")
        s = tags.replace(s, "")
        s = entity.replace(s) { m ->
            val e = m.groupValues[1]
            when {
                e.startsWith("#x") || e.startsWith("#X") -> e.substring(2).toIntOrNull(16)?.let(::codePoint)
                e.startsWith("#") -> e.substring(1).toIntOrNull()?.let(::codePoint)
                else -> NAMED[e]
            } ?: m.value
        }
        return s.lines().map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }
            .joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun codePoint(cp: Int): String? = if (Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else null

    /** UTF-8 (with or without BOM), or the encoding an XML/HTML declaration names, else windows-1252. */
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, Charsets.UTF_16LE).drop(1)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, Charsets.UTF_16BE).drop(1)
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        val declared = Regex("(?i)(?:encoding|charset)\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)").find(head)?.groupValues?.get(1)
        val utf8 = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            null
        }
        if (utf8 != null && (declared == null || declared.equals("utf-8", true) || declared.equals("utf8", true))) return utf8.removePrefix("\uFEFF")
        val cs = try { declared?.let { Charset.forName(it) } } catch (e: Exception) { null }
        return when {
            cs != null -> String(bytes, cs)
            utf8 != null -> utf8.removePrefix("\uFEFF")
            else -> String(bytes, Charset.forName("windows-1252"))
        }
    }
}
