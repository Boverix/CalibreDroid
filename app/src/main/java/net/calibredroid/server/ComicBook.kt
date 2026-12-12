package net.calibredroid.server

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/** The pages of a CBZ comic, in reading order, for page-by-page streaming (Divina). */
class ComicBook(val pages: List<String>, val rightToLeft: Boolean) {

    companion object {
        private val IMAGE = mapOf(
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "gif" to "image/gif",
            "webp" to "image/webp", "avif" to "image/avif", "bmp" to "image/bmp",
        )

        fun mimeType(page: String): String = IMAGE[page.substringAfterLast('.').lowercase()] ?: "application/octet-stream"

        private fun isPage(name: String): Boolean {
            if (name.endsWith('/')) return false
            val parts = name.split('/')
            if (parts.any { it.startsWith('.') } || parts.first() == "__MACOSX") return false
            return name.substringAfterLast('.').lowercase() in IMAGE
        }

        /** Compares names the way people number pages: "page2" before "page10". */
        val naturalOrder = Comparator<String> { a, b ->
            val ca = chunks(a.lowercase())
            val cb = chunks(b.lowercase())
            for (i in 0 until minOf(ca.size, cb.size)) {
                val x = ca[i]
                val y = cb[i]
                val c = if (x[0].isDigit() && y[0].isDigit()) {
                    val nx = x.trimStart('0')
                    val ny = y.trimStart('0')
                    if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny).takeIf { it != 0 } ?: (x.length - y.length)
                } else x.compareTo(y)
                if (c != 0) return@Comparator c
            }
            ca.size - cb.size
        }

        private fun chunks(s: String): List<String> = Regex("\\d+|\\D+").findAll(s).map { it.value }.toList()

        /** Reads the page list (and ComicInfo.xml's manga reading direction) of [file]. */
        fun read(file: File): ComicBook = ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            val pages = names.filter(::isPage).sortedWith(naturalOrder)
            val info = names.firstOrNull { it.equals("ComicInfo.xml", ignoreCase = true) }
                ?: names.firstOrNull { it.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true) }
            val rtl = info != null && try {
                zip.getInputStream(zip.getEntry(info)).use { manga(it) } == "yesandrighttoleft"
            } catch (e: Exception) {
                false
            }
            ComicBook(pages, rtl)
        }

        private fun manga(input: InputStream): String? {
            val f = DocumentBuilderFactory.newInstance()
            // Android's parser rejects unknown features; it never loads external entities anyway.
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            try { f.isExpandEntityReferences = false } catch (_: Exception) {}
            val doc = f.newDocumentBuilder().parse(input)
            return doc.getElementsByTagName("Manga").item(0)?.textContent?.trim()?.lowercase()
        }

        /** Opens [page] of [file], with its size (-1 if unknown); closing the stream closes the archive. */
        fun openPage(file: File, page: String): Pair<InputStream, Long> {
            val zip = ZipFile(file)
            try {
                val entry = zip.getEntry(page) ?: throw IOException("No page $page")
                val input = zip.getInputStream(entry)
                return object : java.io.FilterInputStream(input) {
                    override fun close() { try { super.close() } finally { zip.close() } }
                } to entry.size
            } catch (e: Exception) {
                zip.close()
                throw e
            }
        }
    }
}

/** Remembers the page lists of recently opened comics (keyed by file and modification time). */
internal class ComicCache(private val max: Int = 32) {
    private val map = object : LinkedHashMap<String, ComicBook>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ComicBook>?) = size > max
    }

    @Synchronized
    fun get(file: File): ComicBook {
        val key = "${file.path}:${file.lastModified()}:${file.length()}"
        return map.getOrPut(key) { ComicBook.read(file) }
    }
}
