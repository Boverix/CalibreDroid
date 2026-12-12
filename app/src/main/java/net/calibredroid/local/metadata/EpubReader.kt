package net.calibredroid.local.metadata

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.descendants
import net.calibredroid.local.metadata.Xml.text
import org.w3c.dom.Element
import java.io.File
import java.net.URLDecoder
import java.util.zip.ZipFile

/** Reads Dublin Core metadata, calibre's series/rating extensions and the cover from an EPUB. */
object EpubReader {

    private const val MAX_COVER_BYTES = 20 * 1024 * 1024

    fun read(file: File): ExtractedMetadata = ZipFile(file).use { zip ->
        val container = zip.getEntry("META-INF/container.xml") ?: error("Not an EPUB: no META-INF/container.xml")
        val opfPath = zip.getInputStream(container).use { Xml.parse(it) }.documentElement
            .descendants("rootfile").firstNotNullOfOrNull { it.attr("full-path") }
            ?: error("Not an EPUB: no OPF package file")
        val opfEntry = zip.getEntry(opfPath) ?: error("Missing $opfPath")
        val pkg = zip.getInputStream(opfEntry).use { Xml.parse(it) }.documentElement
        val opfDir = opfPath.substringBeforeLast('/', "")

        val meta = pkg.child("metadata") ?: pkg.descendants("metadata").firstOrNull()
            ?: return@use ExtractedMetadata()

        val metaByName = meta.children("meta").mapNotNull { m ->
            m.attr("name")?.let { it to (m.attr("content") ?: "") }
        }.toMap()
        // EPUB 3 refinements: <meta refines="#id" property="role">aut</meta>
        val refinements = meta.children("meta").filter { it.attr("refines") != null && it.attr("property") != null }
            .groupBy({ it.attr("refines")!!.removePrefix("#") }, { it.attr("property")!! to it.text() })
            .mapValues { it.value.toMap() }

        val authors = meta.children("creator").filter { c ->
            val role = c.attr("role") ?: refinements[c.attr("id")]?.get("role")
            role == null || role.equals("aut", ignoreCase = true)
        }.map { it.text() }.filter { it.isNotEmpty() }

        var series = metaByName["calibre:series"]?.takeIf { it.isNotBlank() }
        var seriesIndex = metaByName["calibre:series_index"]?.toDoubleOrNull()
        if (series == null) {
            meta.children("meta").firstOrNull { it.attr("property") == "belongs-to-collection" }?.let { c ->
                series = c.text().takeIf { it.isNotEmpty() }
                seriesIndex = refinements[c.attr("id")]?.get("group-position")?.toDoubleOrNull()
            }
        }

        val identifiers = buildMap {
            for (id in meta.children("identifier")) {
                val value = id.text()
                val scheme = id.attr("scheme")?.lowercase()
                when {
                    value.startsWith("urn:isbn:", true) -> put("isbn", value.substring(9))
                    scheme == "isbn" -> put("isbn", value)
                    value.startsWith("urn:uuid:", true) || scheme == "uuid" || scheme == "calibre" -> {}
                    scheme != null && value.isNotEmpty() -> put(scheme, value)
                }
            }
        }

        ExtractedMetadata(
            title = meta.child("title")?.text()?.takeIf { it.isNotEmpty() },
            authors = authors,
            series = series,
            seriesIndex = seriesIndex,
            tags = meta.children("subject").map { it.text() }.filter { it.isNotEmpty() }.distinct(),
            comments = meta.child("description")?.textContent?.trim()?.takeIf { it.isNotEmpty() },
            publisher = meta.child("publisher")?.text()?.takeIf { it.isNotEmpty() },
            pubdate = meta.children("date").firstOrNull { d ->
                val ev = d.attr("event"); ev == null || ev == "publication"
            }?.text()?.takeIf { it.isNotEmpty() && !it.startsWith("0101") },
            languages = meta.children("language").map { it.text() }.filter { it.isNotEmpty() && it != "und" },
            rating = metaByName["calibre:rating"]?.toDoubleOrNull()?.let { it / 2 }?.takeIf { it > 0 },
            identifiers = identifiers,
            cover = findCover(pkg, metaByName["cover"], opfDir)?.let { path ->
                zip.getEntry(path)?.takeIf { it.size in 1..MAX_COVER_BYTES.toLong() || it.size == -1L }
                    ?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
            },
        )
    }

    private fun findCover(pkg: Element, coverId: String?, opfDir: String): String? {
        val items = pkg.child("manifest")?.children("item").orEmpty()
        val isImage = { e: Element -> e.attr("media-type")?.startsWith("image/") == true }
        val item = items.firstOrNull { coverId != null && it.attr("id") == coverId && isImage(it) }
            ?: items.firstOrNull { it.attr("properties")?.split(' ')?.contains("cover-image") == true }
            ?: items.firstOrNull { isImage(it) && (it.attr("id") ?: "").contains("cover", true) }
            ?: items.firstOrNull { isImage(it) && (it.attr("href") ?: "").contains("cover", true) }
            ?: return null
        val href = URLDecoder.decode(item.attr("href") ?: return null, "UTF-8")
        return resolve(opfDir, href)
    }

    /** Resolves a relative href against the OPF's folder inside the zip, handling "../". */
    internal fun resolve(baseDir: String, href: String): String {
        val parts = ArrayDeque<String>()
        (if (baseDir.isEmpty()) "" else "$baseDir/").plus(href).split('/').forEach {
            when (it) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(it)
            }
        }
        return parts.joinToString("/")
    }
}
