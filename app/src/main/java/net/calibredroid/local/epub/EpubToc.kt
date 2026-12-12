package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.descendants
import org.w3c.dom.Element

/** One table-of-contents entry: a title, the target (path inside the book, with #fragment), and its depth (1 = top). */
data class TocEntry(val title: String, val target: String, val level: Int = 1)

/**
 * Reads and writes the table of contents: the EPUB 3 navigation document and the EPUB 2 NCX.
 * Writing updates whichever the book has (both, for EPUB 3 books that keep an NCX for older
 * readers), and adds the one the book's version requires if it is missing.
 */
object EpubToc {
    fun navPath(book: EpubBook): String? = book.manifest().firstOrNull { "nav" in it.properties }?.path

    fun ncxPath(book: EpubBook): String? {
        val tocId = book.pkg.child("spine")?.attr("toc")
        val items = book.manifest()
        return (items.firstOrNull { it.id == tocId && it.isNcx } ?: items.firstOrNull { it.isNcx })?.path
    }

    fun read(book: EpubBook): List<TocEntry> {
        navPath(book)?.let { path -> readNav(book, path).takeIf { it.isNotEmpty() }?.let { return it } }
        ncxPath(book)?.let { path -> return readNcx(book, path) }
        return emptyList()
    }

    private fun readNav(book: EpubBook, path: String): List<TocEntry> {
        val doc = try { XmlText.parse(book.text(path) ?: return emptyList()) } catch (e: Exception) { return emptyList() }
        val nav = doc.documentElement.descendants("nav").firstOrNull { n ->
            n.attr("type")?.split(' ')?.contains("toc") == true
        } ?: doc.documentElement.descendants("nav").firstOrNull() ?: return emptyList()
        val out = ArrayList<TocEntry>()
        fun walk(ol: Element, level: Int) {
            for (li in ol.children("li")) {
                val link = li.children().firstOrNull { it.localName == "a" || it.localName == "span" }
                val href = link?.attr("href")
                val title = link?.textContent?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                val target = href?.let { resolveTarget(path, it) }
                if (title.isNotEmpty() && target != null) out += TocEntry(title, target, level)
                li.child("ol")?.let { walk(it, if (target != null) level + 1 else level) }
            }
        }
        nav.child("ol")?.let { walk(it, 1) }
        return out
    }

    private fun readNcx(book: EpubBook, path: String): List<TocEntry> {
        val doc = try { XmlText.parse(book.text(path) ?: return emptyList()) } catch (e: Exception) { return emptyList() }
        val out = ArrayList<TocEntry>()
        fun walk(parent: Element, level: Int) {
            for (p in parent.children("navPoint")) {
                val title = p.child("navLabel")?.child("text")?.textContent?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                val target = p.child("content")?.attr("src")?.let { resolveTarget(path, it) }
                if (title.isNotEmpty() && target != null) out += TocEntry(title, target, level)
                walk(p, level + 1)
            }
        }
        doc.documentElement.child("navMap")?.let { walk(it, 1) }
        return out
    }

    private fun resolveTarget(fromFile: String, href: String): String? {
        if (EpubPaths.isExternal(href)) return null
        val frag = href.substringAfter('#', "")
        val path = EpubPaths.resolve(EpubPaths.dir(fromFile), href.substringBefore('#')) ?: return null
        return if (frag.isEmpty()) path else "$path#$frag"
    }

    private fun hrefFrom(fromFile: String, target: String): String {
        val frag = target.substringAfter('#', "")
        val rel = EpubPaths.relative(EpubPaths.dir(fromFile), target.substringBefore('#'))
        return if (frag.isEmpty()) rel else "$rel#$frag"
    }

    /** Nests a flat list: levels may only grow by one from one entry to the next. */
    internal fun normalized(entries: List<TocEntry>): List<TocEntry> {
        var prev = 0
        return entries.filter { it.title.isNotBlank() }.map { e ->
            val level = e.level.coerceIn(1, prev + 1)
            prev = level
            e.copy(title = e.title.trim(), level = level)
        }
    }

    fun write(book: EpubBook, entries: List<TocEntry>, bookTitle: String? = null) {
        val list = normalized(entries)
        val nav = navPath(book)
        val ncx = ncxPath(book)
        if (nav != null) book.putText(nav, navDocument(book.text(nav), nav, list))
        else if (book.isEpub3) {
            val path = book.newPath(book.opfDir, "nav.xhtml")
            book.putText(path, navDocument(null, path, list))
            book.addManifestItem(path, "application/xhtml+xml", "nav", properties = "nav")
        }
        if (ncx != null) book.putText(ncx, ncxDocument(book.text(ncx), ncx, list, bookTitle))
        else if (!book.isEpub3) {
            val path = book.newPath(book.opfDir, "toc.ncx")
            book.putText(path, ncxDocument(null, path, list, bookTitle))
            val id = book.addManifestItem(path, "application/x-dtbncx+xml", "ncx")
            book.pkg.child("spine")?.setAttribute("toc", id)
            book.opfChanged()
        }
    }

    private fun esc(s: String) = XmlText.escape(s, attribute = true)

    /** Nested <ol> for the nav document. */
    private fun navList(path: String, list: List<TocEntry>, indent: String = "    "): String = buildString {
        var depth = 0
        for ((i, e) in list.withIndex()) {
            when {
                e.level > depth -> { append("\n").append(indent.repeat(e.level)).append("<ol>"); depth = e.level }
                else -> {
                    append("</li>")
                    while (depth > e.level) { append("\n").append(indent.repeat(depth)).append("</ol></li>"); depth-- }
                }
            }
            append("\n").append(indent.repeat(depth + 1)).append("<li><a href=\"").append(esc(hrefFrom(path, e.target))).append("\">")
                .append(XmlText.escape(e.title, attribute = false)).append("</a>")
            if (i == list.lastIndex) {
                append("</li>")
                while (depth > 1) { append("\n").append(indent.repeat(depth)).append("</ol></li>"); depth-- }
                append("\n").append(indent).append("</ol>")
            }
        }
        if (list.isEmpty()) append("<ol></ol>")
    }

    private val tocNav = Regex("(<nav\\b[^>]*\\btype=\"[^\"]*\\btoc\\b[^\"]*\"[^>]*>)(.*?)(</nav>)", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    private fun navDocument(existing: String?, path: String, list: List<TocEntry>): String {
        val ol = navList(path, list)
        if (existing != null) {
            tocNav.find(existing)?.let { m ->
                val heading = Regex("^\\s*<h[1-6]\\b.*?</h[1-6]>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .find(m.groupValues[2])?.value?.trim().orEmpty()
                val inner = (if (heading.isNotEmpty()) "\n    $heading" else "") + ol + "\n  "
                return existing.replaceRange(m.groups[2]!!.range, inner)
            }
        }
        return """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>Contents</title></head>
<body>
  <nav epub:type="toc" id="toc">
    <h1>Contents</h1>$ol
  </nav>
</body>
</html>
"""
    }

    private fun ncxDocument(existing: String?, path: String, list: List<TocEntry>, bookTitle: String?): String {
        var order = 0
        val map = buildString {
            append("<navMap>")
            var depth = 0
            for (e in list) {
                while (depth >= e.level) { append("</navPoint>"); depth-- }
                order++
                append("\n").append("  ".repeat(e.level + 1))
                    .append("<navPoint id=\"np$order\" playOrder=\"$order\"><navLabel><text>")
                    .append(XmlText.escape(e.title, attribute = false))
                    .append("</text></navLabel><content src=\"").append(esc(hrefFrom(path, e.target))).append("\"/>")
                depth = e.level
            }
            while (depth > 0) { append("</navPoint>"); depth-- }
            append("\n  </navMap>")
        }
        val maxDepth = list.maxOfOrNull { it.level } ?: 1
        if (existing != null && existing.contains("<navMap", ignoreCase = true)) {
            return existing
                .replace(Regex("<navMap\\b.*?</navMap>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), Regex.escapeReplacement(map))
                .replace(Regex("(<meta\\s+name=\"dtb:depth\"\\s+content=\")[^\"]*\""), "$1$maxDepth\"")
        }
        return """<?xml version="1.0" encoding="utf-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head><meta name="dtb:depth" content="$maxDepth"/></head>
  <docTitle><text>${XmlText.escape(bookTitle ?: "Contents", attribute = false)}</text></docTitle>
  $map
</ncx>
"""
    }
}
