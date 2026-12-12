package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.local
import org.w3c.dom.Element
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

/** The details a library keeps about a book that can be written into its EPUB. */
data class EpubDetails(
    val title: String,
    val authors: List<String>,
    val series: String? = null,
    val seriesIndex: Double? = null,
    val tags: List<String> = emptyList(),
    val publisher: String? = null,
    /** 0..5 */
    val rating: Double? = null,
    val comments: String? = null,
    val languages: List<String> = emptyList(),
)

/**
 * Writes a book's details and cover into its OPF, like calibre's "embed metadata": Dublin Core
 * for the standard fields, calibre's meta tags for series and rating (which calibre, KOReader and
 * many readers read), and in EPUB 3 also role refinements, belongs-to-collection and dcterms:modified.
 */
object EpubMetadataWriter {
    const val DC = "http://purl.org/dc/elements/1.1/"
    const val OPF = "http://www.idpf.org/2007/opf"

    fun apply(book: EpubBook, d: EpubDetails, now: Instant = Instant.now()) {
        val meta = book.metadata
        val w = Writer(book, meta)

        w.setDc("title", listOf(d.title), keepExtra = false)

        // Authors: replace the creators that are authors (or have no role); keep illustrators etc.
        val authorCreators = meta.children("creator").filter { c ->
            val role = c.attr("role") ?: w.refinement(c, "role")
            role == null || role.equals("aut", ignoreCase = true)
        }
        val anchor = authorCreators.firstOrNull()?.nextSibling
        authorCreators.forEach { w.removeWithRefinements(it) }
        for ((i, author) in d.authors.withIndex()) {
            val c = w.dc("creator", author)
            if (book.isEpub3) {
                val id = book.newId("creator${i + 1}")
                c.setAttribute("id", id)
                w.insert(c, anchor)
                w.insert(w.refine(id, "role", "aut").apply { setAttribute("scheme", "marc:relators") }, anchor)
                w.insert(w.refine(id, "file-as", fileAs(author)), anchor)
            } else {
                c.setAttributeNS(OPF, "opf:role", "aut")
                c.setAttributeNS(OPF, "opf:file-as", fileAs(author))
                w.insert(c, anchor)
            }
        }

        w.setDc("subject", d.tags, keepExtra = false)
        w.setDc("publisher", listOfNotNull(d.publisher), keepExtra = false)
        w.setDc("description", listOfNotNull(d.comments), keepExtra = false)
        if (d.languages.isNotEmpty()) w.setDc("language", d.languages, keepExtra = false) // EPUB needs at least one

        // Series: calibre's tags, and EPUB 3's collection.
        w.setNamedMeta("calibre:series", d.series)
        w.setNamedMeta("calibre:series_index", d.series?.let { formatIndex(d.seriesIndex ?: 1.0) })
        if (book.isEpub3) {
            meta.children("meta").filter { it.attr("property") == "belongs-to-collection" }.forEach { w.removeWithRefinements(it) }
            if (d.series != null) {
                val id = book.newId("series")
                w.insert(w.property("belongs-to-collection", d.series).apply { setAttribute("id", id) }, null)
                w.insert(w.refine(id, "collection-type", "series"), null)
                w.insert(w.refine(id, "group-position", formatIndex(d.seriesIndex ?: 1.0)), null)
            }
        }
        w.setNamedMeta("calibre:rating", d.rating?.takeIf { it > 0 }?.let { formatIndex(it * 2) })

        if (book.isEpub3) {
            meta.children("meta").filter { it.attr("property") == "dcterms:modified" }.forEach { it.parentNode.removeChild(it) }
            w.insert(w.property("dcterms:modified", now.truncatedTo(ChronoUnit.SECONDS).toString()), null)
        }
        book.opfChanged()
    }

    /**
     * Makes [jpeg] the book's cover image: replaces the current cover image file, or adds one
     * (with the EPUB 2 "cover" meta and the EPUB 3 cover-image property) if there is none.
     */
    fun setCover(book: EpubBook, jpeg: ByteArray) {
        val items = book.manifest()
        val coverId = book.metadata.children("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        val current = items.firstOrNull { it.id == coverId && it.isImage }
            ?: items.firstOrNull { "cover-image" in it.properties }
        if (current != null) {
            book.put(current.path, jpeg)
            if (current.mediaType != "image/jpeg") {
                book.manifestElementFor(current.path)?.setAttribute("media-type", "image/jpeg")
                book.opfChanged()
            }
            return
        }
        val path = book.newPath(book.opfDir, "cover.jpg")
        book.put(path, jpeg)
        val id = book.addManifestItem(path, "image/jpeg", "cover-image", properties = if (book.isEpub3) "cover-image" else null)
        val w = Writer(book, book.metadata)
        book.metadata.children("meta").filter { it.attr("name") == "cover" }.forEach { it.parentNode.removeChild(it) }
        w.insert(w.namedMeta("cover", id), null)
        book.opfChanged()
    }

    /** "Ursula K. Le Guin" -> "Le Guin, Ursula K." is hard; calibre's default rule: last word first. */
    fun fileAs(author: String): String {
        val parts = author.trim().split(Regex("\\s+"))
        if (parts.size < 2 || author.contains(',')) return author.trim()
        return parts.last() + ", " + parts.dropLast(1).joinToString(" ")
    }

    private fun formatIndex(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

    /** Creates and places elements in the metadata block, matching the document's prefixes. */
    private class Writer(private val book: EpubBook, private val meta: Element) {
        private val doc = book.opf
        private val dcPrefix = meta.children().firstOrNull { it.namespaceURI == DC }?.prefix ?: "dc"
        private val opfPrefix = meta.prefix

        fun dc(name: String, text: String): Element =
            doc.createElementNS(DC, "$dcPrefix:$name").apply { textContent = text }

        private fun opfElement(name: String): Element =
            doc.createElementNS(meta.namespaceURI ?: OPF, if (opfPrefix != null) "$opfPrefix:$name" else name)

        fun namedMeta(name: String, content: String) = opfElement("meta").apply {
            setAttribute("name", name); setAttribute("content", content)
        }

        fun property(property: String, text: String) = opfElement("meta").apply {
            setAttribute("property", property); textContent = text
        }

        fun refine(id: String, property: String, text: String) = property(property, text).apply { setAttribute("refines", "#$id") }

        fun refinement(e: Element, property: String): String? {
            val id = e.attr("id") ?: return null
            return meta.children("meta").firstOrNull { it.attr("refines") == "#$id" && it.attr("property") == property }?.textContent?.trim()
        }

        fun removeWithRefinements(e: Element) {
            e.attr("id")?.let { id ->
                meta.children("meta").filter { it.attr("refines") == "#$id" }.forEach { it.parentNode.removeChild(it) }
            }
            e.parentNode?.removeChild(e)
        }

        /** Inserts before [anchor] (if it is still in the metadata), else at the end. */
        fun insert(e: Element, anchor: org.w3c.dom.Node?) {
            if (anchor != null && anchor.parentNode == meta) meta.insertBefore(e, anchor) else meta.appendChild(e)
        }

        /** Replaces all dc:[name] elements with one per value, where the first one was. */
        fun setDc(name: String, values: List<String>, keepExtra: Boolean) {
            val old = meta.children(name).filter { it.namespaceURI == DC || it.local() == name }
            val anchor = old.firstOrNull()?.nextSibling
            if (!keepExtra) old.forEach { removeWithRefinements(it) }
            for (v in values.filter { it.isNotBlank() }) insert(dc(name, v.trim()), anchor)
        }

        /** Sets (or removes, for null) a calibre-style <meta name="..." content="..."/>. */
        fun setNamedMeta(name: String, content: String?) {
            val old = meta.children("meta").filter { it.attr("name") == name }
            val anchor = old.firstOrNull()?.nextSibling
            old.forEach { it.parentNode.removeChild(it) }
            if (content != null) insert(namedMeta(name, content), anchor)
        }
    }
}
