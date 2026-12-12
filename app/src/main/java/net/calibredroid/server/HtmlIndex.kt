package net.calibredroid.server

import net.calibredroid.local.AddResult
import net.calibredroid.local.CategoryField
import net.calibredroid.local.ImportSummary
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.SearchSyntaxException
import net.calibredroid.local.fts.FullTextIndex
import java.net.URLEncoder

/**
 * Plain, script-free HTML pages for web browsers and e-reader browsers (like calibre's
 * /mobile view): search, browse by category, download, and upload when allowed.
 */
internal object HtmlIndex {
    private const val PAGE_SIZE = 30
    private val SORTS = listOf("timestamp" to "Newest", "title" to "Title", "authors" to "Author", "series" to "Series", "rating" to "Rating")
    private val BROWSE = listOf(CategoryField.AUTHORS, CategoryField.SERIES, CategoryField.TAGS, CategoryField.PUBLISHER, CategoryField.LANGUAGES)

    private const val CSS =
        "body{font-family:system-ui,sans-serif;margin:0;background:#f6f4ef;color:#222}" +
            "header{background:#3b5b7a;color:#fff;padding:12px 16px}header h1{font-size:1.2em;margin:0 0 8px}" +
            "header h1 a{color:#fff;text-decoration:none}" +
            ".nav{display:flex;gap:4px 14px;flex-wrap:wrap;margin:0 0 10px}.nav a{color:#dfe9f3}.nav a.on{color:#fff;font-weight:600}" +
            "form{display:flex;gap:6px;flex-wrap:wrap}input[type=search]{flex:1;min-width:12em;padding:6px}" +
            "main{padding:8px 16px}ul{list-style:none;padding:0;margin:0}" +
            "li{display:flex;gap:12px;padding:10px 0;border-bottom:1px solid #ddd}" +
            "li.c{justify-content:space-between;padding:8px 0}" +
            "img{width:60px;height:88px;object-fit:cover;background:#ddd;border-radius:3px;flex:none}" +
            ".t{font-weight:600}.m{color:#555;font-size:.9em}a.f{display:inline-block;margin:4px 6px 0 0;padding:2px 8px;" +
            "border:1px solid #3b5b7a;border-radius:4px;color:#3b5b7a;text-decoration:none;font-size:.85em}" +
            "a.f.r{background:#3b5b7a;color:#fff}" +
            ".s{font-size:.9em;margin-top:4px;color:#444}mark{background:#ffe48a;color:inherit}.ft{color:#fff;align-self:center;font-size:.9em}" +
            "nav.p{padding:12px 0;display:flex;gap:12px;align-items:center}.e{color:#b00}.ok{color:#16702e}" +
            "@media(prefers-color-scheme:dark){body{background:#1b1c1e;color:#ddd}li{border-color:#333}.m{color:#aaa}" +
            "a{color:#a9c7e8}a.f{color:#a9c7e8;border-color:#a9c7e8}.ok{color:#7fd48f}}"

    /** "&vl=…" to keep the chosen virtual library in links ([first] for the first parameter). */
    private fun vlParam(vl: String?, first: Boolean = false) =
        if (vl.isNullOrEmpty()) "" else (if (first) "?" else "&amp;") + "vl=" + enc(vl)

    private fun StringBuilder.head(
        library: LocalLibrary, title: String, active: String, allowUpload: Boolean,
        query: String = "", sort: String? = null, vl: String? = null, fullText: Boolean? = null,
    ) {
        append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<title>${esc(title)}</title><style>$CSS</style></head><body><header>")
        append("<h1><a href=\"/\">${esc(library.libraryName)}</a></h1><div class=\"nav\">")
        fun nav(key: String, href: String, label: String) =
            append("<a href=\"$href\"${if (key == active) " class=\"on\"" else ""}>$label</a>")
        nav("books", "/" + vlParam(vl, first = true), "Books")
        for (f in BROWSE) nav(f.key, "/browse/${f.key}" + vlParam(vl, first = true), f.label)
        if (allowUpload) nav("upload", "/upload", "Add books")
        append("</div>")
        append("<form method=\"get\" action=\"/\"><input type=\"search\" name=\"q\" value=\"${esc(query)}\" ")
        append("placeholder=\"Search, e.g. author:asimov\">")
        val vls = library.virtualLibraries()
        if (vls.isNotEmpty() || !vl.isNullOrEmpty()) {
            // calibre's virtual libraries: choosing one limits everything shown.
            append("<select name=\"vl\" title=\"Virtual library\"><option value=\"\">All books</option>")
            for (name in vls.keys) append("<option value=\"${esc(name)}\"${if (name == vl) " selected" else ""}>${esc(name)}</option>")
            append("</select>")
        }
        if (fullText != null) {
            append("<label class=\"ft\"><input type=\"checkbox\" name=\"ft\" value=\"1\"${if (fullText) " checked" else ""}> Search the text of books</label>")
        }
        if (sort != null && fullText != true) {
            append("<select name=\"sort\">")
            for ((key, label) in SORTS) append("<option value=\"$key\"${if (key == sort) " selected" else ""}>$label</option>")
            append("</select>")
        }
        append("<button type=\"submit\">Search</button></form></header><main>")
    }

    private fun StringBuilder.foot() {
        append("<p class=\"m\">E-reader apps: add the OPDS catalog at <code>/opds</code>. ")
        append("KOReader progress sync: <code>/kosync</code>.</p></main></body></html>")
    }

    fun page(
        library: LocalLibrary, query: String, sort: String, page: Int, allowUpload: Boolean = false, vl: String? = null,
        reader: Boolean = false, fts: FullTextIndex? = null, fullText: Boolean = false,
    ): String {
        val sortKey = SORTS.firstOrNull { it.first == sort }?.first ?: "timestamp"
        val ascending = sortKey in setOf("title", "authors", "series")
        var error: String? = null
        val searchText = fts != null && fullText && query.isNotBlank()
        var snippets = emptyMap<Int, String>()
        val ids = try {
            if (searchText) {
                // Full-text search: the books whose text matches, best matches first.
                val inVl = if (vl.isNullOrEmpty()) null else library.search("", "title", true, vl).toSet()
                val matches = fts!!.search(query, inVl)
                snippets = matches.associate { m -> m.bookId to m.snippets.firstOrNull().orEmpty() }
                matches.map { it.bookId }
            } else library.search(query, sortKey, ascending, vl)
        } catch (e: SearchSyntaxException) {
            error = e.message; emptyList()
        }
        val pages = maxOf(1, (ids.size + PAGE_SIZE - 1) / PAGE_SIZE)
        val current = page.coerceIn(1, pages)
        val lib = enc(library.libraryId)

        fun link(p: Int) = "/?q=${enc(query)}&amp;sort=$sortKey&amp;page=$p" + vlParam(vl) + if (searchText) "&amp;ft=1" else ""

        return buildString {
            head(library, library.libraryName, "books", allowUpload, query, sortKey, vl, if (fts != null) fullText else null)
            if (error != null) append("<p class=\"e\">Invalid search: ${esc(error!!)}</p>")
            append("<p class=\"m\">${ids.size} book${if (ids.size == 1) "" else "s"}")
            if (searchText) {
                append(" with this text")
                val st = fts!!.status.value
                if (!st.complete) append(" (still indexing: ${st.indexed} of ${st.total} books searchable)")
            }
            append("</p><ul>")
            for (id in ids.drop((current - 1) * PAGE_SIZE).take(PAGE_SIZE)) {
                val r = library.get(id) ?: continue
                append("<li>")
                if (r.hasCover) append("<img loading=\"lazy\" alt=\"\" src=\"/get/thumb/$id/$lib?sz=120x176\">") else append("<img alt=\"\">")
                append("<div><div class=\"t\">${esc(r.title)}</div><div class=\"m\">")
                append(r.authors.joinToString(" &amp; ") { "<a href=\"${searchLink(CategoryField.AUTHORS, it, vl)}\">${esc(it)}</a>" })
                append("</div>")
                r.series?.let { s ->
                    val idx = r.seriesIndex?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
                    append("<div class=\"m\"><a href=\"${searchLink(CategoryField.SERIES, s, vl)}\">${esc(s)}</a>${idx?.let { " [$it]" } ?: ""}</div>")
                }
                snippets[id]?.takeIf { it.isNotEmpty() }?.let { append("<div class=\"s\">${snippetHtml(it)}</div>") }
                if (reader) ReaderPage.readableFormat(r.formats.keys)?.let { fmt ->
                    append("<a class=\"f r\" href=\"/read/$id/$fmt\">Read</a>")
                }
                for (fmt in r.formats.keys.sorted()) {
                    append("<a class=\"f\" href=\"/get/$fmt/$id/$lib\">${fmt.uppercase()}</a>")
                }
                append("</div></li>")
            }
            append("</ul>")
            if (pages > 1) {
                append("<nav class=\"p\">")
                if (current > 1) append("<a href=\"${link(current - 1)}\">‹ Previous</a>")
                append("<span class=\"m\">Page $current of $pages</span>")
                if (current < pages) append("<a href=\"${link(current + 1)}\">Next ›</a>")
                append("</nav>")
            }
            foot()
        }
    }

    /** All authors (series, tags…) with book counts, each linking to its books. */
    fun browse(library: LocalLibrary, field: CategoryField, sort: String, allowUpload: Boolean = false, vl: String? = null): String {
        val bySize = sort == "popularity"
        var error: String? = null
        val items = try {
            library.categories(field, if (bySize) "popularity" else "name", ascending = !bySize, vl = vl)
        } catch (e: SearchSyntaxException) {
            error = e.message; emptyList()
        }
        return buildString {
            head(library, "${field.label} – ${library.libraryName}", field.key, allowUpload, vl = vl)
            if (error != null) append("<p class=\"e\">${esc(error!!)}</p>")
            append("<p class=\"m\">${items.size} ${field.label.lowercase()} · sort by ")
            append(
                if (bySize) "<a href=\"/browse/${field.key}${vlParam(vl, first = true)}\">name</a> | <b>number of books</b>"
                else "<b>name</b> | <a href=\"/browse/${field.key}?sort=popularity${vlParam(vl)}\">number of books</a>",
            )
            append("</p><ul>")
            for (item in items) {
                append("<li class=\"c\"><a href=\"${searchLink(field, item.name, vl)}\">${esc(item.name)}</a><span class=\"m\">${item.count}</span></li>")
            }
            append("</ul>")
            foot()
        }
    }

    fun uploadForm(library: LocalLibrary, allowUpload: Boolean, message: String? = null, ok: Boolean = true): String = buildString {
        head(library, "Add books – ${library.libraryName}", "upload", allowUpload)
        if (message != null) append("<p class=\"${if (ok) "ok" else "e"}\">${esc(message)}</p>")
        append("<form method=\"post\" action=\"/upload\" enctype=\"multipart/form-data\">")
        append("<input type=\"file\" name=\"file\" multiple required>")
        append("<button type=\"submit\">Add to the library</button></form>")
        append("<p class=\"m\">EPUB, AZW3, MOBI, PDF, FB2, CBZ and other e-book files. ")
        append("Metadata and covers are read from the files, as on the phone.</p>")
        foot()
    }

    fun uploaded(library: LocalLibrary, results: List<AddResult>, allowUpload: Boolean): String {
        val summary = ImportSummary(results)
        return uploadForm(library, allowUpload, summary.message(), ok = summary.failed.isEmpty() && results.isNotEmpty())
    }

    /** A full-text search snippet, with the matched words highlighted. */
    fun snippetHtml(s: String) = esc(s).replace(FullTextIndex.MATCH_START, "<mark>").replace(FullTextIndex.MATCH_END, "</mark>")

    private fun searchLink(field: CategoryField, item: String, vl: String? = null) = "/?q=${enc(field.query(item))}" + vlParam(vl)

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
