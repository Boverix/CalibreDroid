package net.calibredroid.server

import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import net.calibredroid.data.CalibreJson
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.JsonArray
import net.calibredroid.local.AddResult
import net.calibredroid.local.BookFormats
import net.calibredroid.local.CategoryField
import net.calibredroid.local.LibrarySearch
import net.calibredroid.local.LocalBookRecord
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.LocalLibraryRepository
import net.calibredroid.local.SearchSyntaxException
import net.calibredroid.local.fts.FullTextIndex
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URLEncoder

data class ServerConfig(
    val port: Int = 8080,
    /** Login is required when both username and password are set. */
    val username: String = "",
    val password: String = "",
    /** Basic instead of Digest auth, for e-reader apps that only support Basic. */
    val basicAuth: Boolean = false,
    /**
     * Lets clients change the library: add books (from the web page or calibre's
     * /cdb/add-book) and sync KOReader reading positions. Like calibre's
     * --enable-local-write, off by default.
     */
    val allowChanges: Boolean = false,
    /** Largest accepted upload, as calibre's --max-request-body-size (MB). */
    val maxUploadMb: Int = 500,
    /** HTTPS with the phone's self-signed certificate instead of plain HTTP. */
    val https: Boolean = false,
) {
    val requiresLogin get() = username.isNotEmpty() && password.isNotEmpty()
}

/**
 * Serves the on-device library over HTTP with calibre's content server API, so
 * calibre clients (including this app on another phone) can browse and
 * download from it. Endpoints, as in calibre's src/calibre/srv:
 *
 *   GET /ajax/library-info
 *   GET /ajax/search[/{library_id}]?query=&num=&offset=&sort=&sort_order=
 *   GET /ajax/books[/{library_id}]?ids=1,2,3|all
 *   GET /ajax/book/{book_id}[/{library_id}]
 *   GET /get/{cover|thumb|json|<format>}/{book_id}[/{library_id}]   (thumb: ?sz=300x400)
 *
 *   GET /ajax/categories[/{library_id}]                        (Tag browser: authors, series, tags…)
 *   GET /ajax/category/{hex name}[/{library_id}]?num=&offset=&sort=name|popularity|rating&sort_order=
 *   GET /ajax/books_in/{hex category}/{hex item}[/{library_id}]?num=&offset=&sort=&sort_order=
 *   POST|PUT /cdb/add-book/{job_id}/{add_duplicates}/{filename}[/{library_id}]   (body: the file)
 *   /kosync/...                                                  KOReader progress sync
 *
 * plus a plain HTML page at / (and /mobile, as in calibre) for web browsers, with
 * browsing by category and uploads, and an OPDS catalog at /opds for e-reader apps.
 */
class ContentServer(
    private val library: LocalLibrary,
    val config: ServerConfig,
    hostname: String? = null,
    /** Serve HTTPS with this key and certificate instead of plain HTTP. */
    tls: TlsIdentity? = null,
    /** The in-browser reader's files; without them the reader is not offered. */
    private val readerFiles: StaticFiles? = null,
    /** Full-text search of the books' contents; without it the search is not offered. */
    private val fts: FullTextIndex? = null,
) : NanoHTTPD(hostname, config.port) {

    private val scheme = if (tls != null) "https" else "http"

    init {
        if (tls != null) makeSecure(tls.serverSocketFactory(), tls.protocols)
    }

    private val auth = if (config.requiresLogin) ServerAuth(config.username, config.password, config.basicAuth) else null
    private val koSync = KoSyncStore(File(library.root, "kosync.json"))
    private val koSyncApi = KoSyncApi(koSync, auth, config)

    private class HttpError(val status: Response.Status, message: String) : Exception(message)

    override fun serve(session: IHTTPSession): Response {
        val response = respond(session)
        // A request body that was refused (or only partly read) would be taken for the
        // next request on a kept-alive connection: close the connection after bodies.
        if (session.method == Method.POST || session.method == Method.PUT) response.closeConnection(true)
        return response
    }

    private fun respond(session: IHTTPSession): Response = try {
        val first = session.uri.trim('/').substringBefore('/')
        when {
            // KOReader logs in with its own headers, not HTTP auth (as in calibre).
            first == "kosync" -> koSyncApi.handle(session)
            session.method != Method.GET && session.method != Method.HEAD && !acceptsBody(session) ->
                text(Response.Status.METHOD_NOT_ALLOWED, "Method not allowed")
            else -> authorize(session) ?: route(session)
        }
    } catch (e: HttpError) {
        text(e.status, e.message ?: e.status.description)
    } catch (e: Exception) {
        text(Response.Status.INTERNAL_ERROR, "Internal error: ${e.javaClass.simpleName}")
    }

    private fun acceptsBody(s: IHTTPSession): Boolean {
        val path = s.uri.trim('/')
        return when (s.method) {
            Method.POST -> path == "upload" || path.startsWith("cdb/add-book/")
            Method.PUT -> path.startsWith("cdb/add-book/") || path.startsWith("reader-position/")
            else -> false
        }
    }

    /** Returns a response to send instead of the page, or null when the request may proceed. */
    private fun authorize(session: IHTTPSession): Response? {
        val a = auth ?: return null
        return when (val r = a.check(session.headers["authorization"], session.method.name, session.uri, session.remoteIpAddress)) {
            is ServerAuth.Result.Ok -> null
            is ServerAuth.Result.Challenge -> text(Response.Status.UNAUTHORIZED, "Login required")
                .apply { addHeader("WWW-Authenticate", r.header) }
            ServerAuth.Result.Banned -> text(Response.Status.FORBIDDEN, "Too many login attempts")
            is ServerAuth.Result.BadRequest -> text(Response.Status.BAD_REQUEST, r.message)
        }
    }

    private fun route(s: IHTTPSession): Response {
        val parts = s.uri.trim('/').split('/').filter { it.isNotEmpty() }
        val q = { name: String -> s.parameters[name]?.firstOrNull() }
        return when (parts.firstOrNull()) {
            null, "mobile" -> html(HtmlIndex.page(library, q("q").orEmpty(), q("sort") ?: "timestamp", q("page")?.toIntOrNull() ?: 1, config.allowChanges, vl(q), readerFiles != null, fts, q("ft") == "1"))
            "read" -> {
                if (readerFiles == null) throw notFoundError()
                val r = record(parts.getOrNull(1))
                val fmt = parts.getOrNull(2)?.lowercase() ?: ReaderPage.readableFormat(r.formats.keys) ?: throw notFoundError()
                if (fmt !in r.formats || fmt !in ReaderPage.FORMATS) throw HttpError(Response.Status.NOT_FOUND, "This book has no format the reader can show")
                html(ReaderPage.page(r, fmt, lib, config.allowChanges))
            }
            "reader-assets" -> readerAsset(parts.drop(1).joinToString("/"))
            "reader-position" -> readerPosition(s, record(parts.getOrNull(1)), parts.getOrNull(2)?.lowercase() ?: throw notFoundError())
            "browse" -> {
                val field = CategoryField.fromKey(parts.getOrNull(1).orEmpty()) ?: throw notFoundError()
                html(HtmlIndex.browse(library, field, q("sort") ?: "name", config.allowChanges, vl(q)))
            }
            "interface-data" -> when (parts.getOrNull(1)) {
                "books-init" -> { checkLibrary(q("library_id")); json(booksInit(q)) }
                else -> notFound()
            }
            "upload" -> when {
                !config.allowChanges -> text(Response.Status.FORBIDDEN, "Adding books is turned off in Calibredroid's sharing settings")
                s.method == Method.POST -> html(HtmlIndex.uploaded(library, upload(s), config.allowChanges))
                else -> html(HtmlIndex.uploadForm(library, config.allowChanges))
            }
            "cdb" -> when (parts.getOrNull(1)) {
                "add-book" -> addBook(s, parts)
                else -> notFound()
            }
            "robots.txt" -> text(Response.Status.OK, "User-agent: *\nDisallow: /\n")
            "ajax" -> when (parts.getOrNull(1)) {
                "library-info" -> json(buildJsonObject {
                    putJsonObject("library_map") { put(library.libraryId, library.libraryName) }
                    put("default_library", library.libraryId)
                })
                "search" -> { checkLibrary(parts.getOrNull(2)); json(search(q)) }
                "books" -> { checkLibrary(parts.getOrNull(2)); json(books(q("ids"))) }
                "categories" -> { checkLibrary(parts.getOrNull(2)); jsonArray(categories(vl(q))) }
                "category" -> { checkLibrary(parts.getOrNull(3)); json(category(hex(parts.getOrNull(2)), q)) }
                "books_in" -> {
                    checkLibrary(parts.getOrNull(4))
                    json(booksIn(parts.getOrNull(2).orEmpty(), parts.getOrNull(3).orEmpty(), q))
                }
                "book" -> {
                    checkLibrary(parts.getOrNull(3))
                    json(bookJson(record(parts.getOrNull(2))))
                }
                else -> notFound()
            }
            "get" -> {
                checkLibrary(parts.getOrNull(3))
                get(parts.getOrNull(1) ?: throw notFoundError(), record(parts.getOrNull(2)), q("sz"))
            }
            "opds2" -> opds2(s, parts.drop(1), q)
            "fts" -> when (parts.getOrNull(1)) {
                "search" -> { checkLibrary(q("library_id")); json(ftsSearch(q)) }
                "indexing" -> json(ftsStatus())
                else -> notFound()
            }
            "comic" -> comicPage(record(parts.getOrNull(1)), parts.getOrNull(2)?.toIntOrNull() ?: throw notFoundError())
            "opds" -> {
                // OPDS 2 clients may ask the same address for JSON.
                val accept = s.headers["accept"].orEmpty()
                if (accept.contains(Opds2Feed.TYPE) && !accept.contains("atom")) return opds2(s, parts.drop(1), q)
                val base = s.headers["host"]?.let { "$scheme://$it" } ?: ""
                val offset = q("offset")?.toIntOrNull() ?: 0
                val vl = vl(q)
                if (vl != null && vl !in library.virtualLibraries()) throw notFoundError()
                when (parts.getOrNull(1)) {
                    null -> atom(OpdsFeed.root(library, base, vl), navigation = true)
                    "books" -> atom(OpdsFeed.catalog(library, base, q("query").orEmpty(), q("sort") ?: "timestamp", offset, vl = vl, fullTextIds = fullText(q, vl)))
                    "search" -> atom(OpdsFeed.catalog(library, base, q("query").orEmpty(), "timestamp", offset, search = true, vl = vl, fullTextIds = fullText(q, vl)))
                    "category" -> {
                        val field = CategoryField.fromKey(parts.getOrNull(2).orEmpty()) ?: throw notFoundError()
                        atom(OpdsFeed.category(library, base, field, offset, vl), navigation = true)
                    }
                    "opensearch.xml" -> newFixedLengthResponse(Response.Status.OK, "application/opensearchdescription+xml", OpdsFeed.openSearch(base, vl, fts != null))
                    else -> notFound()
                }
            }
            else -> notFound()
        }
    }

    // ---- Full-text search ------------------------------------------------------------------

    private fun ftsIndex() = fts ?: throw HttpError(Response.Status.NOT_FOUND, "Full-text searching is not available")

    private fun ftsStatus(): JsonObject {
        val st = ftsIndex().status.value
        return buildJsonObject {
            put("indexed", st.indexed); put("total", st.total); put("failed", st.failed)
            put("running", st.running); put("complete", st.complete)
        }
    }

    /** For full_text=y (as in calibre's OPDS feeds): the books whose text matches the query. */
    private fun fullText(q: (String) -> String?, vl: String?): List<Int>? =
        if (q("full_text") == "y" && fts != null) ftsIds(q("query").orEmpty(), vl) else null

    /** Book ids matching a full-text [query], best first, within the virtual library [vl]. */
    private fun ftsIds(query: String, vl: String?): List<Int> {
        val inVl = if (vl == null) null else inVl { library.search("", "title", true, vl) }.toSet()
        return ftsIndex().search(query, inVl).map { it.bookId }
    }

    /** /fts/search?query=…[&vl=…]: books whose text matches, with a snippet of each. */
    private fun ftsSearch(q: (String) -> String?): JsonObject {
        val index = ftsIndex()
        val query = q("query").orEmpty()
        val vl = vl(q)
        val inVl = if (vl == null) null else inVl { library.search("", "title", true, vl) }.toSet()
        val matches = index.search(query, inVl)
        return buildJsonObject {
            put("query", query)
            put("indexing_status", ftsStatus())
            putJsonArray("results") {
                for (m in matches) {
                    val r = library.get(m.bookId) ?: continue
                    add(buildJsonObject {
                        put("book_id", m.bookId)
                        put("format", m.format)
                        put("title", r.title)
                        putJsonArray("authors") { r.authors.forEach { add(JsonPrimitive(it)) } }
                        putJsonArray("snippets") {
                            m.snippets.forEach {
                                add(JsonPrimitive(it.replace(FullTextIndex.MATCH_START, "\u001d").replace(FullTextIndex.MATCH_END, "\u001d")))
                            }
                        }
                    })
                }
            }
        }
    }

    // ---- OPDS 2 and Divina comic streaming ---------------------------------------------

    private val comics = ComicCache()

    private fun opds2(s: IHTTPSession, rest: List<String>, q: (String) -> String?): Response {
        val base = s.headers["host"]?.let { "$scheme://$it" } ?: ""
        val offset = q("offset")?.toIntOrNull() ?: 0
        val vl = vl(q)
        if (vl != null && vl !in library.virtualLibraries()) throw notFoundError()
        val body = when (rest.firstOrNull()) {
            null -> Opds2Feed.root(library, base, vl)
            "books", "search" -> Opds2Feed.catalog(library, base, q("query").orEmpty(), q("sort") ?: "timestamp", offset, vl, fullText(q, vl))
            "category" -> Opds2Feed.category(library, base, CategoryField.fromKey(rest.getOrNull(1).orEmpty()) ?: throw notFoundError(), offset, vl)
            "publication" -> Opds2Feed.publication(record(rest.getOrNull(1)), base, lib)
            "divina" -> {
                val r = record(rest.getOrNull(1))
                val comic = comic(r)
                return newFixedLengthResponse(Response.Status.OK, "${Opds2Feed.DIVINA}; charset=UTF-8", Opds2Feed.divina(r, comic, base, lib).toString())
            }
            else -> throw notFoundError()
        }
        return newFixedLengthResponse(Response.Status.OK, "${Opds2Feed.TYPE}; charset=UTF-8", body.toString())
    }

    private fun comic(r: LocalBookRecord): ComicBook {
        val f = library.formatFile(r.id, "cbz") ?: throw HttpError(Response.Status.NOT_FOUND, "Book ${r.id} is not a CBZ comic")
        return try {
            comics.get(f)
        } catch (e: java.io.IOException) {
            throw HttpError(Response.Status.NOT_FOUND, "The comic could not be read")
        }
    }

    /** Page [n] (1-based) of a CBZ comic, as stored in the archive. */
    private fun comicPage(r: LocalBookRecord, n: Int): Response {
        val comic = comic(r)
        val page = comic.pages.getOrNull(n - 1) ?: throw HttpError(Response.Status.NOT_FOUND, "No page $n")
        val (input, size) = ComicBook.openPage(library.formatFile(r.id, "cbz")!!, page)
        val response = if (size >= 0) newFixedLengthResponse(Response.Status.OK, ComicBook.mimeType(page), input, size)
        else newChunkedResponse(Response.Status.OK, ComicBook.mimeType(page), input)
        response.addHeader("Cache-Control", "private, max-age=3600")
        return response
    }

    // ---- In-browser reader ------------------------------------------------------------

    private fun readerAsset(path: String): Response {
        val files = readerFiles ?: throw notFoundError()
        if (!ReaderPage.isSafePath(path)) throw notFoundError()
        val bytes = files.open(path)?.use { it.readBytes() } ?: throw notFoundError()
        return newFixedLengthResponse(Response.Status.OK, ReaderPage.mimeType(path), bytes.inputStream(), bytes.size.toLong())
            .apply { addHeader("Cache-Control", "public, max-age=3600") }
    }

    /**
     * The reader's position in a book (an EPUB CFI and the fraction read), so reading can
     * go on in another browser. Kept with the KOReader positions, as user "web".
     */
    private fun readerPosition(s: IHTTPSession, r: LocalBookRecord, fmt: String): Response {
        if (fmt !in r.formats) throw notFoundError()
        val document = "$lib:${r.id}:$fmt"
        if (s.method == Method.GET || s.method == Method.HEAD) {
            // No position yet: an empty object (a 404 would be logged as an error by browsers).
            val p = koSync.get(WEB_READER, document) ?: return json(buildJsonObject {})
            return json(buildJsonObject { put("cfi", p.progress); put("fraction", p.percentage); put("timestamp", p.timestamp) })
        }
        if (!config.allowChanges) return text(Response.Status.FORBIDDEN, "Saving reading positions is turned off in Calibredroid's sharing settings")
        val length = s.headers["content-length"]?.toLongOrNull()
        if (length == null || length > 16 * 1024) throw HttpError(Response.Status.BAD_REQUEST, "Invalid position")
        val data = try {
            BodyStream(s.inputStream, length).use { CalibreJson.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)) } as? JsonObject
        } catch (e: Exception) {
            null
        }
        val cfi = (data?.get("cfi") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val fraction = (data?.get("fraction") as? JsonPrimitive)?.doubleOrNull
        if (cfi.isNullOrEmpty() || cfi.length > 4096 || !cfi.startsWith("epubcfi(") || fraction == null || fraction.isNaN() || fraction !in 0.0..1.0) {
            throw HttpError(Response.Status.BAD_REQUEST, "Invalid position")
        }
        val now = System.currentTimeMillis() / 1000
        koSync.put(WEB_READER, KoSyncProgress(document, cfi, fraction, "browser", null, now))
        return json(buildJsonObject { put("timestamp", now) })
    }

    // ---- Categories (calibre's Tag browser API) ------------------------------------

    private val lib get() = library.libraryId

    /** calibre's `vl` parameter: a virtual library name, or null for the whole library. */
    private fun vl(q: (String) -> String?): String? = q("vl")?.takeIf { it.isNotEmpty() }

    private fun <T> inVl(block: () -> T): T = try {
        block()
    } catch (e: SearchSyntaxException) {
        throw HttpError(Response.Status.BAD_REQUEST, e.message ?: "Invalid search")
    }

    /** calibre's /interface-data/books-init: what its web app loads first, including the virtual libraries. */
    private fun booksInit(q: (String) -> String?): JsonObject {
        val num = q("num")?.toIntOrNull()?.coerceIn(0, 1000) ?: 50
        return buildJsonObject {
            put("library_id", lib)
            put("search_result", search { k -> if (k == "num") num.toString() else if (k == "query") q("search") else q(k) })
            putJsonObject("virtual_libraries") { library.virtualLibraries().forEach { (k, v) -> put(k, v) } }
            put("fts_enabled", fts != null)
        }
    }

    private fun categories(vl: String?): JsonArray = JsonArray(buildList {
        add(categoryEntry("All books", "allbooks", isCategory = false))
        add(categoryEntry("Newest", "newest", isCategory = false))
        CategoryField.entries.filter { it != CategoryField.FORMATS && inVl { library.categories(it, vl = vl) }.isNotEmpty() }
            .sortedBy { it.label }
            .forEach { add(categoryEntry(it.label, it.key, isCategory = true)) }
    })

    private fun categoryEntry(name: String, key: String, isCategory: Boolean) = buildJsonObject {
        put("name", name)
        put("url", "/ajax/category/${toHex(key)}/$lib")
        put("icon", "/icon/$key.png")
        put("is_category", isCategory)
    }

    private fun category(name: String, q: (String) -> String?): JsonObject {
        if (name == "allbooks" || name == "newest") {
            return booksIn(toHex(name), toHex("0"), { k -> if (k == "sort") "timestamp" else if (k == "sort_order") "desc" else q(k) })
        }
        val field = CategoryField.fromKey(name) ?: throw HttpError(Response.Status.NOT_FOUND, "Category '$name' not found")
        val (num, offset) = pagination(q)
        val sort = q("sort")?.takeIf { it in setOf("name", "rating", "popularity") } ?: "name"
        val order = q("sort_order")?.takeIf { it == "desc" } ?: "asc"
        val items = inVl { library.categories(field, sort, order == "asc", vl(q)) }
        val page = items.drop(offset).take(num)
        return buildJsonObject {
            put("category_name", field.label)
            put("base_url", "/ajax/category/${toHex(name)}/$lib")
            put("total_num", items.size)
            put("offset", offset)
            put("num", page.size)
            put("sort", sort)
            put("sort_order", order)
            putJsonArray("subcategories") {}
            putJsonArray("items") {
                for (item in page) add(buildJsonObject {
                    put("name", item.name)
                    put("average_rating", item.averageRating)
                    put("count", item.count)
                    put("url", "/ajax/books_in/${toHex(field.key)}/${toHex(item.name)}/$lib")
                    put("has_children", false)
                })
            }
        }
    }

    private fun booksIn(encodedCategory: String, encodedItem: String, q: (String) -> String?): JsonObject {
        val category = hex(encodedCategory)
        val item = hex(encodedItem)
        val query = when (category) {
            "allbooks", "newest" -> ""
            "search" -> item
            else -> (CategoryField.fromKey(category) ?: throw HttpError(Response.Status.NOT_FOUND, "Category '$category' not found")).query(item)
        }
        val (num, offset) = pagination(q)
        val sort = q("sort") ?: "title"
        val order = q("sort_order")?.takeIf { it == "desc" } ?: "asc"
        val ids = try {
            library.search(query, sort, order == "asc", vl(q))
        } catch (e: SearchSyntaxException) {
            throw HttpError(Response.Status.NOT_FOUND, e.message ?: "Invalid search")
        }
        val page = ids.drop(offset).take(num)
        return buildJsonObject {
            put("total_num", ids.size)
            put("sort_order", order)
            put("offset", offset)
            put("num", page.size)
            put("sort", sort)
            put("base_url", "/ajax/books_in/$encodedCategory/$encodedItem/$lib")
            putJsonArray("book_ids") { page.forEach { add(JsonPrimitive(it)) } }
        }
    }

    /** calibre's get_pagination(): num (default 100) and offset. */
    private fun pagination(q: (String) -> String?): Pair<Int, Int> {
        val num = q("num")?.let { it.toIntOrNull() ?: throw HttpError(Response.Status.BAD_REQUEST, "Invalid number of books: $it") } ?: 100
        val offset = q("offset")?.let { it.toIntOrNull() ?: throw HttpError(Response.Status.BAD_REQUEST, "Invalid offset: $it") } ?: 0
        return num.coerceIn(0, 10_000) to offset.coerceAtLeast(0)
    }

    // ---- Adding books -----------------------------------------------------------

    private fun requireChanges() {
        if (!config.allowChanges) throw HttpError(Response.Status.FORBIDDEN, "Adding books is turned off in Calibredroid's sharing settings")
    }

    /** The request body, read exactly to its Content-Length, refusing bodies over [ServerConfig.maxUploadMb]. */
    private fun body(s: IHTTPSession): InputStream {
        val length = s.headers["content-length"]?.toLongOrNull()
            ?: throw HttpError(Response.Status.LENGTH_REQUIRED, "A Content-Length is required")
        if (length > config.maxUploadMb * 1024L * 1024L) throw HttpError(Response.Status.PAYLOAD_TOO_LARGE, "The file is too large")
        return BodyStream(s.inputStream, length)
    }

    /** calibre's /cdb/add-book/{job_id}/{add_duplicates}/{filename}/{library_id}: the file is the request body. */
    private fun addBook(s: IHTTPSession, parts: List<String>): Response {
        if (s.method != Method.POST && s.method != Method.PUT) return text(Response.Status.METHOD_NOT_ALLOWED, "Use POST or PUT")
        requireChanges()
        val jobId = parts.getOrNull(2) ?: throw notFoundError()
        val filename = parts.getOrNull(4)?.takeIf { it.isNotBlank() } ?: throw HttpError(Response.Status.BAD_REQUEST, "An empty filename is not allowed")
        checkLibrary(parts.getOrNull(5))
        if (BookFormats.extensionOf(filename).isEmpty()) throw HttpError(Response.Status.BAD_REQUEST, "A filename with no extension is not allowed")
        val result = body(s).use { library.add(LocalLibrary.safeName(filename), it) }
        if (result is AddResult.Failed) throw HttpError(Response.Status.BAD_REQUEST, "${result.name}: ${result.reason}")
        val book = when (result) {
            is AddResult.Added -> library.get(result.id)
            is AddResult.AddedFormat -> library.get(result.id)
            is AddResult.Duplicate -> library.get(result.id)
            is AddResult.Failed -> null
        }
        return json(buildJsonObject {
            put("title", book?.title)
            putJsonArray("authors") { book?.authors?.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("languages") { book?.languages?.forEach { add(JsonPrimitive(it)) } }
            put("filename", filename)
            put("id", jobId)
            if (result is AddResult.Duplicate) {
                putJsonArray("duplicates") {
                    add(buildJsonObject {
                        put("title", book?.title)
                        putJsonArray("authors") { book?.authors?.forEach { add(JsonPrimitive(it)) } }
                    })
                }
            } else {
                put("book_id", book?.id)
            }
        })
    }

    /** Files sent from the web page's upload form (multipart/form-data). */
    private fun upload(s: IHTTPSession): List<AddResult> {
        val length = s.headers["content-length"]?.toLongOrNull()
            ?: throw HttpError(Response.Status.LENGTH_REQUIRED, "A Content-Length is required")
        if (length > config.maxUploadMb * 1024L * 1024L) throw HttpError(Response.Status.PAYLOAD_TOO_LARGE, "The files are too large")
        val files = HashMap<String, String>()
        s.parseBody(files) // NanoHTTPD stores each file part in a temporary file, deleted after the response.
        // Repeated parts are named "file", "file1", "file2"…, with the original file name as the parameter.
        val results = ArrayList<AddResult>()
        var i = 0
        while (true) {
            val key = if (i == 0) "file" else "file$i"
            val tmp = files[key] ?: break
            i++
            val name = s.parameters[key]?.firstOrNull().orEmpty().substringAfterLast('/').substringAfterLast('\\')
            if (name.isBlank()) continue // the form was sent without choosing a file
            results += FileInputStream(tmp).use { library.add(LocalLibrary.safeName(name), it) }
        }
        return results
    }

    private fun search(q: (String) -> String?): JsonObject {
        val query = q("query").orEmpty()
        val sort = q("sort") ?: "title"
        val order = q("sort_order") ?: "asc"
        val num = q("num")?.toIntOrNull()?.coerceIn(0, 10_000) ?: 100
        val offset = q("offset")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val ids = try {
            library.search(query, sort, order.equals("asc", ignoreCase = true), vl(q))
        } catch (e: SearchSyntaxException) {
            throw HttpError(Response.Status.BAD_REQUEST, "Invalid search expression: ${e.message}")
        }
        val page = ids.drop(offset).take(num)
        return buildJsonObject {
            put("total_num", ids.size)
            put("sort_order", order)
            put("num_books_without_search", library.count(vl(q)))
            put("offset", offset)
            put("num", page.size)
            put("sort", sort)
            put("base_url", "/ajax/search/${library.libraryId}")
            put("query", query)
            put("library_id", library.libraryId)
            putJsonArray("book_ids") { page.forEach { add(JsonPrimitive(it)) } }
            put("vl", vl(q).orEmpty())
        }
    }

    private fun books(ids: String?): JsonObject {
        val wanted = if (ids == null || ids == "all") library.all().map { it.id }
        else ids.split(',').map { it.trim().toIntOrNull() ?: throw HttpError(Response.Status.NOT_FOUND, "ids must a comma separated list of integers") }
        return buildJsonObject {
            for (id in wanted) {
                val r = library.get(id)
                put(id.toString(), if (r == null) JsonNull else bookJson(r))
            }
        }
    }

    private fun get(what: String, r: LocalBookRecord, sz: String?): Response = when (what) {
        "cover" -> file(library.coverFile(r.id) ?: throw notFoundError(), "image/jpeg", null)
        "thumb" -> {
            val size = parseSize(sz)
            val f = if (size == null) library.coverFile(r.id) else library.thumbnail(r.id, size.first, size.second)
            file(f ?: throw notFoundError(), "image/jpeg", null)
        }
        "json" -> json(bookJson(r))
        else -> {
            val fmt = what.lowercase()
            val f = library.formatFile(r.id, fmt)
                ?: throw HttpError(Response.Status.NOT_FOUND, "No $fmt format for the book ${r.id}")
            file(f, BookFormats.mimeType(fmt), f.name)
        }
    }

    /** "300x400" -> 300x400; "300" -> 300x300; "full" -> null (original); default 60x80, like calibre. */
    private fun parseSize(sz: String?): Pair<Int, Int>? {
        if (sz == "full") return null
        if (sz == null) return 60 to 80
        val w = sz.substringBefore('x').toIntOrNull()
        val h = if ('x' in sz) sz.substringAfter('x').toIntOrNull() else w
        return if (w == null || h == null) 60 to 80 else w.coerceIn(1, 2000) to h.coerceIn(1, 2000)
    }

    private fun bookJson(r: LocalBookRecord): JsonObject {
        val lib = library.libraryId
        val main = LocalLibraryRepository.preferredFormat(r.formats.keys)
        return buildJsonObject {
            put("application_id", r.id)
            put("title", r.title)
            put("sort", LibrarySearch.titleSort(r.title))
            putJsonArray("authors") { r.authors.forEach { add(JsonPrimitive(it)) } }
            put("author_sort", r.authors.joinToString(" & ") { LibrarySearch.authorSort(it) })
            put("series", r.series)
            put("series_index", r.seriesIndex)
            putJsonArray("tags") { r.tags.forEach { add(JsonPrimitive(it)) } }
            put("comments", r.comments)
            put("publisher", r.publisher)
            put("pubdate", r.pubdate)
            put("timestamp", r.timestamp)
            put("last_modified", r.lastModified)
            putJsonArray("languages") { r.languages.forEach { add(JsonPrimitive(it)) } }
            put("rating", r.rating ?: 0.0)
            put("uuid", r.uuid)
            putJsonObject("identifiers") { r.identifiers.forEach { (k, v) -> put(k, v) } }
            put("cover", "/get/cover/${r.id}/$lib")
            put("thumbnail", "/get/thumb/${r.id}/$lib")
            putJsonArray("formats") { r.formats.keys.sorted().forEach { add(JsonPrimitive(it)) } }
            putJsonObject("format_metadata") {
                r.formats.forEach { (fmt, f) -> putJsonObject(fmt) { put("size", f.size); put("mtime", f.mtime) } }
            }
            if (main == null) put("main_format", JsonNull)
            else putJsonObject("main_format") { put(main, "/get/$main/${r.id}/$lib") }
            putJsonObject("other_formats") {
                r.formats.keys.filter { it != main }.sorted().forEach { put(it, "/get/$it/${r.id}/$lib") }
            }
        }
    }

    private fun record(id: String?): LocalBookRecord {
        val n = id?.substringBefore('_')?.toIntOrNull() ?: throw HttpError(Response.Status.NOT_FOUND, "Book with id ${id.orEmpty()} does not exist")
        return library.get(n) ?: throw HttpError(Response.Status.NOT_FOUND, "Book with id $n does not exist")
    }

    private fun checkLibrary(id: String?) {
        if (id != null && id != library.libraryId) throw HttpError(Response.Status.NOT_FOUND, "Library $id not found")
    }

    private fun notFoundError() = HttpError(Response.Status.NOT_FOUND, "Not found")
    private fun notFound() = text(Response.Status.NOT_FOUND, "Not found")

    private fun text(status: Response.Status, body: String) =
        newFixedLengthResponse(status, "text/plain; charset=UTF-8", body)

    private fun json(o: JsonObject) =
        newFixedLengthResponse(Response.Status.OK, "application/json; charset=UTF-8", o.toString())

    private fun jsonArray(a: JsonArray) =
        newFixedLengthResponse(Response.Status.OK, "application/json; charset=UTF-8", a.toString())

    /** calibre encodes category names in URLs as hex of their UTF-8 bytes. */
    private fun hex(s: String?): String = try {
        val h = s.orEmpty()
        require(h.length % 2 == 0)
        String(ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }, Charsets.UTF_8)
    } catch (e: IllegalArgumentException) {
        throw HttpError(Response.Status.NOT_FOUND, "Invalid encoding of category name ${s.orEmpty()}")
    }

    private fun html(body: String) =
        newFixedLengthResponse(Response.Status.OK, "text/html; charset=UTF-8", body)

    private fun atom(body: String, navigation: Boolean = false) = newFixedLengthResponse(
        Response.Status.OK,
        "application/atom+xml;profile=opds-catalog;kind=${if (navigation) "navigation" else "acquisition"};charset=UTF-8",
        body,
    )

    private fun file(f: File, mime: String, downloadName: String?): Response {
        val r = newFixedLengthResponse(Response.Status.OK, mime, FileInputStream(f), f.length())
        if (downloadName != null) {
            val ascii = downloadName.replace(Regex("[^\\x20-\\x7e]"), "_").replace("\"", "_")
            val utf8 = URLEncoder.encode(downloadName, "UTF-8").replace("+", "%20")
            r.addHeader("Content-Disposition", "attachment; filename=\"$ascii\"; filename*=UTF-8''$utf8")
        }
        r.addHeader("Cache-Control", "private, max-age=60")
        return r
    }

    // Images and books are already compressed; only gzip text.
    override fun useGzipWhenAccepted(r: Response) =
        r.mimeType?.let { it.startsWith("text/") || it.contains("json") || it.contains("xml") } == true
}

private const val WEB_READER = "web-reader"

/** calibre's encode_name(): the hex of a name's UTF-8 bytes. */
fun toHex(s: String): String = s.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }

/**
 * A request body: exactly [length] bytes of the connection's stream. Closing it reads
 * any unread rest, so the connection stays usable, but leaves the connection open.
 */
internal class BodyStream(input: InputStream, private var remaining: Long) : FilterInputStream(input) {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = super.read()
        if (b >= 0) remaining-- else remaining = 0
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0) return -1
        val n = super.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n else if (n < 0) remaining = 0
        return n
    }

    override fun skip(n: Long): Long {
        val s = super.skip(minOf(n, remaining))
        remaining -= s
        return s
    }

    override fun available() = minOf(super.available().toLong(), remaining).toInt()

    override fun close() {
        val buf = ByteArray(8192)
        while (remaining > 0 && read(buf, 0, buf.size) >= 0) Unit
    }
}
