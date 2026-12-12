package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children

/** Which polish steps to run. */
data class PolishOptions(
    val smartenPunctuation: Boolean = false,
    val removeUnusedCss: Boolean = false,
    val removeUnusedFiles: Boolean = false,
    val rebuildToc: Boolean = false,
) {
    val any get() = smartenPunctuation || removeUnusedCss || removeUnusedFiles || rebuildToc
}

/** What polishing changed, one line per step, for the user. */
data class PolishReport(val lines: List<String>)

/**
 * calibre's "Polish books", for EPUBs on the phone: tidy a book without changing how it reads.
 * The library also writes the book's details and cover on every save, so those need no step here.
 */
object EpubPolisher {

    fun polish(book: EpubBook, options: PolishOptions, bookTitle: String? = null): PolishReport {
        val lines = ArrayList<String>()
        if (options.rebuildToc) lines += rebuildToc(book, bookTitle)
        if (options.smartenPunctuation) lines += smartenPunctuation(book)
        if (options.removeUnusedCss) lines += removeUnusedCss(book)
        if (options.removeUnusedFiles) lines += removeUnusedFiles(book)
        return PolishReport(lines)
    }

    private fun htmlItems(book: EpubBook) = book.manifest().filter { it.isHtml && it.path in book && "nav" !in it.properties }

    fun smartenPunctuation(book: EpubBook): String {
        var changed = 0
        for (item in htmlItems(book)) {
            val text = book.text(item.path) ?: continue
            val smart = Punctuation.smarten(text)
            if (smart != text) { book.putText(item.path, smart); changed++ }
        }
        return if (changed == 0) "Punctuation: nothing to change." else "Punctuation: smartened in $changed file${s(changed)}."
    }

    fun removeUnusedCss(book: EpubBook): String {
        val used = UsedNames.of(book.manifest().filter { it.isHtml }.mapNotNull { book.text(it.path) })
        var rules = 0
        var selectors = 0
        for (item in book.manifest().filter { it.isCss && it.path in book }) {
            val css = book.text(item.path) ?: continue
            val r = CssCleaner.clean(css, used)
            if (r.css != css) book.putText(item.path, r.css)
            rules += r.removedRules
            selectors += r.removedSelectors
        }
        return if (selectors == 0) "CSS: no unused rules found."
        else "CSS: removed $rules unused rule${s(rules)} ($selectors selector${s(selectors)})."
    }

    /** Images, fonts and stylesheets that nothing in the book refers to. */
    fun unusedFiles(book: EpubBook): List<ManifestItem> {
        val items = book.manifest()
        val byPath = items.associateBy { it.path }
        val roots = HashSet<String>()
        roots += book.spine()
        EpubToc.navPath(book)?.let { roots += it }
        EpubToc.ncxPath(book)?.let { roots += it }
        val coverId = book.metadata.children("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
        items.filter { it.id == coverId || "cover-image" in it.properties }.forEach { roots += it.path }
        // The OPF's guide references (cover page, text start...).
        book.pkg.child("guide")?.children("reference")?.mapNotNull { it.attr("href") }
            ?.mapNotNull { EpubPaths.resolve(book.opfDir, it.substringBefore('#')) }?.let { roots += it }

        val reachable = HashSet<String>()
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            if (!reachable.add(p)) continue
            val kind = EpubReferences.kindOf(p, byPath[p]?.mediaType) ?: continue
            EpubReferences.targets(book.text(p) ?: continue, kind, p).forEach { if (it !in reachable) queue += it }
        }
        return items.filter { (it.isImage || it.isFont || it.isCss) && it.path !in reachable }
    }

    fun removeUnusedFiles(book: EpubBook): String {
        val unused = unusedFiles(book)
        for (item in unused) EpubEditor.delete(book, item.path)
        return if (unused.isEmpty()) "Files: none unused."
        else "Files: removed ${unused.size} unused (${unused.joinToString(", ") { it.path.substringAfterLast('/') }})."
    }

    private val heading = Regex("<h([1-6])\\b([^>]*)>(.*?)</h\\1\\s*>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val idAttr = Regex("\\bid\\s*=\\s*[\"']([^\"']+)[\"']")
    private val titleTag = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    /** The entries a table of contents built from h1-h3 headings would have; adds ids where needed if [addIds]. */
    fun tocFromHeadings(book: EpubBook, addIds: Boolean): List<TocEntry> {
        data class Found(val title: String, val target: String, val rank: Int)
        val found = ArrayList<Found>()
        var counter = 0
        for (path in book.spine()) {
            val html = book.text(path) ?: continue
            val usedIds = idAttr.findAll(html).map { it.groupValues[1] }.toMutableSet()
            val first = found.size
            val updated = heading.replace(html) { m ->
                val rank = m.groupValues[1].toInt()
                val title = XmlText.plainText(m.groupValues[3])
                if (rank > 3 || title.isEmpty()) return@replace m.value
                val existing = idAttr.find(m.groupValues[2])?.groupValues?.get(1)
                // A heading with nothing before it in the body links to the file itself (no id needed).
                if (existing == null && found.size == first) {
                    val before = html.substring(0, m.range.first)
                    val body = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE).find(before)
                    val lead = body?.let { before.substring(it.range.last + 1) }
                    if (lead != null && XmlText.plainText(lead).isEmpty() && !lead.contains("<img", ignoreCase = true)) {
                        found += Found(title, path, rank)
                        return@replace m.value
                    }
                }
                val id = existing ?: run {
                    var candidate: String
                    do { candidate = "toc_${++counter}" } while (candidate in usedIds)
                    usedIds += candidate
                    candidate
                }
                found += Found(title, "$path#$id", rank)
                if (existing != null || !addIds) m.value
                else "<h$rank id=\"$id\"${m.groupValues[2]}>${m.groupValues[3]}</h$rank>"
            }
            if (addIds && updated != html) book.putText(path, updated)
            if (found.size == first) {
                // No headings: use the file's <title>, if it has one.
                titleTag.find(html)?.let { XmlText.plainText(it.groupValues[1]) }?.takeIf { it.isNotEmpty() }
                    ?.let { found += Found(it, path, 1) }
            }
        }
        val ranks = found.map { it.rank }.distinct().sorted()
        return found.map { TocEntry(it.title, it.target, ranks.indexOf(it.rank) + 1) }
    }

    fun rebuildToc(book: EpubBook, bookTitle: String?): String {
        val entries = tocFromHeadings(book, addIds = true)
        if (entries.isEmpty()) return "Table of contents: no headings found; left as it was."
        EpubToc.write(book, entries, bookTitle)
        return "Table of contents: rebuilt with ${entries.size} entr${if (entries.size == 1) "y" else "ies"}."
    }

    private fun s(n: Int) = if (n == 1) "" else "s"
}
