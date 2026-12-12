package net.calibredroid.server

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.calibredroid.data.CalibreJson
import net.calibredroid.local.LocalLibrary
import net.calibredroid.network.CalibreApi
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory

/** The content server features beyond browsing: categories, uploads, KOReader sync, OPDS navigation. */
class ServerFeaturesTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var library: LocalLibrary
    private var server: ContentServer? = null
    private val http = OkHttpClient()

    private fun start(config: ServerConfig = ServerConfig(port = 0)): String {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        library.add("r.epub", TestBooks.epub(title = "I, Robot", series = null, tags = listOf("Science Fiction", "Robots")).inputStream())
        library.add("Kindred - Octavia E. Butler.azw3", TestBooks.mobi().inputStream())
        val s = ContentServer(library, config, "127.0.0.1")
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}/"
    }

    @After fun stop() { server?.stop() }

    private fun call(r: Request): Pair<Int, String> = http.newCall(r).execute().use { it.code to it.body!!.string() }
    private fun get(url: String, vararg headers: Pair<String, String>) =
        call(Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build())
    private fun json(s: String) = CalibreJson.parseToJsonElement(s)
    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    // ---- Categories ---------------------------------------------------------------

    @Test
    fun tagBrowserApi() = runBlocking {
        val base = start()
        val (code, body) = get(base + "ajax/categories/Calibredroid_Library")
        assertEquals(200, code)
        val names = json(body).jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertEquals(listOf("All books", "Newest", "Authors", "Languages", "Series", "Tags"), names.filter { it != "Publishers" })

        // The app's own client reads a category the way it reads calibre's.
        val api = Retrofit.Builder().baseUrl(base).client(http)
            .addConverterFactory(CalibreJson.asConverterFactory("application/json".toMediaType()))
            .build().create(CalibreApi::class.java)
        val tags = api.category(toHex("tags"), "Calibredroid_Library", num = 100)
        val counts = tags.items.associate { it.name to it.count }
        assertEquals(1, counts["Robots"])
        assertEquals(2, counts["Science Fiction"])
        assertEquals(tags.items.map { it.name }.sortedBy { it.lowercase() }, tags.items.map { it.name })

        // Each item links to its books, as in calibre.
        val sf = json(get(base + "ajax/category/${toHex("tags")}/Calibredroid_Library").second)
            .jsonObject["items"]!!.jsonArray.first { it.jsonObject["name"]!!.jsonPrimitive.content == "Science Fiction" }
        val booksIn = json(get(base.trimEnd('/') + sf.jsonObject["url"]!!.jsonPrimitive.content).second).jsonObject
        assertEquals(2, booksIn["total_num"]!!.jsonPrimitive.int)
        assertEquals(setOf(1, 2), booksIn["book_ids"]!!.jsonArray.map { it.jsonPrimitive.int }.toSet())

        val newest = json(get(base + "ajax/category/${toHex("newest")}/Calibredroid_Library").second).jsonObject
        assertEquals(listOf(3, 2, 1), newest["book_ids"]!!.jsonArray.map { it.jsonPrimitive.int })
        assertEquals(404, get(base + "ajax/category/${toHex("nope")}/Calibredroid_Library").first)
        assertEquals(404, get(base + "ajax/category/zz/Calibredroid_Library").first)
    }

    @Test
    fun htmlBrowsingAndMobileView() {
        val base = start()
        val authors = get(base + "browse/authors").second
        assertTrue(authors.contains("href=\"/?q=authors%3A%22%3DIsaac+Asimov%22\">Isaac Asimov</a>"))
        assertTrue(authors.contains("Octavia E. Butler"))
        val asimov = get(base + "?q=authors%3A%22%3DIsaac+Asimov%22").second
        assertTrue(asimov.contains("2 books"))
        assertTrue(get(base + "mobile").second.contains("Kindred"))
        assertFalse("no upload link when changes are off", get(base).second.contains("href=\"/upload\""))
        assertEquals(404, get(base + "browse/nothing").first)
    }

    // ---- Adding books -------------------------------------------------------------

    /** What a browser sends from the upload form: file parts always have a Content-Type. */
    private fun uploadForm(base: String): Request {
        val bin = "application/octet-stream".toMediaType()
        return Request.Builder().url(base + "upload").post(
            MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "Parable.epub", TestBooks.epub(title = "Parable of the Sower", authors = listOf("Octavia E. Butler")).toRequestBody(bin))
                .addFormDataPart("file", "dune.fb2", TestBooks.fb2().toRequestBody(bin))
                .addFormDataPart("file", "notes.exe", byteArrayOf(1, 2, 3).toRequestBody(bin))
                .build(),
        ).build()
    }

    @Test
    fun uploadsFromTheWebPage() {
        val base = start(ServerConfig(port = 0, allowChanges = true))
        assertTrue(get(base).second.contains("href=\"/upload\""))
        assertTrue(get(base + "upload").second.contains("enctype=\"multipart/form-data\""))
        val (code, page) = call(uploadForm(base))
        assertEquals(200, code)
        assertTrue(page, page.contains("Added 2 books"))
        assertTrue(page, page.contains("notes.exe: not an e-book format"))
        assertEquals(5, library.count())
        assertEquals(1, library.search("title:Parable").size)
    }

    @Test
    fun changesAreOffByDefault() {
        val base = start()
        assertEquals(403, call(uploadForm(base)).first)
        assertEquals(403, get(base + "upload").first)
        val put = Request.Builder().url(base + "cdb/add-book/1/n/x.epub/Calibredroid_Library").put(TestBooks.epub().toRequestBody()).build()
        assertEquals(403, call(put).first)
        assertEquals(3, library.count())
    }

    @Test
    fun calibresAddBookEndpoint() {
        val base = start(ServerConfig(port = 0, allowChanges = true))
        fun add(name: String, bytes: ByteArray) = call(
            Request.Builder().url(base + "cdb/add-book/job7/n/$name/Calibredroid_Library").post(bytes.toRequestBody()).build(),
        )
        val (code, body) = add("Wild%20Seed.epub", TestBooks.epub(title = "Wild Seed", authors = listOf("Octavia E. Butler")))
        assertEquals(body, 200, code)
        val o = json(body).jsonObject
        assertEquals("job7", o["id"]!!.jsonPrimitive.content)
        assertEquals("Wild Seed", o["title"]!!.jsonPrimitive.content)
        assertEquals("Wild Seed.epub", o["filename"]!!.jsonPrimitive.content)
        assertEquals(4, o["book_id"]!!.jsonPrimitive.int)

        val dup = json(add("again.epub", TestBooks.epub(title = "Wild Seed", authors = listOf("Octavia E. Butler"))).second).jsonObject
        assertFalse(dup.containsKey("book_id"))
        assertEquals("Wild Seed", (dup["duplicates"] as JsonArray)[0].jsonObject["title"]!!.jsonPrimitive.content)

        assertEquals(400, add("noextension", byteArrayOf(1)).first)
        // The connection stays usable after a refused body.
        assertEquals(200, get(base + "ajax/library-info").first)
        assertEquals(4, library.count())
    }

    @Test
    fun uploadsNeedTheLoginWhenOneIsSet() {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret", allowChanges = true))
        assertEquals(401, call(uploadForm(base)).first)
        assertEquals(3, library.count())
    }

    // ---- KOReader progress sync ----------------------------------------------------

    private fun ko(base: String, path: String, user: String, pass: String, method: String = "GET", body: String? = null): Pair<Int, JsonObject> {
        val r = Request.Builder().url(base + "kosync/" + path)
            .header("X-Auth-User", user).header("X-Auth-Key", md5(pass))
            .header("Accept", "application/vnd.koreader.v1+json")
            .method(method, body?.toRequestBody("application/json".toMediaType()))
            .build()
        val (code, text) = call(r)
        return code to json(text).jsonObject
    }

    @Test
    fun koreaderSyncWithLogin() {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret", allowChanges = true))
        assertEquals(200, get(base + "kosync/healthcheck").first)
        assertEquals("OK", ko(base, "users/auth", "reader", "s3cret").second["authorized"]!!.jsonPrimitive.content)
        assertEquals(401, ko(base, "users/auth", "reader", "wrong").first)
        assertEquals(402, ko(base, "users/create", "new", "x", "POST", "{\"username\":\"new\",\"password\":\"x\"}").first)

        val doc = "0b6b2e1c5c1d4b7f9f1a2b3c4d5e6f70"
        val (code, put) = ko(base, "syncs/progress", "reader", "s3cret", "PUT",
            """{"document":"$doc","progress":"/body/DocFragment[12]/body/p[3]/text().0","percentage":0.4213,"device":"Kobo Libra","device_id":"ABC"}""")
        assertEquals(put.toString(), 200, code)
        assertEquals(doc, put["document"]!!.jsonPrimitive.content)

        val (getCode, got) = ko(base, "syncs/progress/$doc", "reader", "s3cret")
        assertEquals(200, getCode)
        assertEquals("/body/DocFragment[12]/body/p[3]/text().0", got["progress"]!!.jsonPrimitive.content)
        assertEquals(0.4213, got["percentage"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("Kobo Libra", got["device"]!!.jsonPrimitive.content)
        assertEquals("ABC", got["device_id"]!!.jsonPrimitive.content)

        // PDF pages come as numbers; bad values are refused with KOReader's error codes.
        assertEquals(200, ko(base, "syncs/progress", "reader", "s3cret", "PUT", """{"document":"pdf1","progress":17,"percentage":0.1,"device":"K"}""").first)
        val bad = ko(base, "syncs/progress", "reader", "s3cret", "PUT", """{"document":"x","progress":"p","percentage":1.5,"device":"K"}""")
        assertEquals(403 to 2003, bad.first to bad.second["code"]!!.jsonPrimitive.int)
        assertEquals(2004, ko(base, "syncs/progress", "reader", "s3cret", "PUT", """{"progress":"p","percentage":0.5,"device":"K"}""").second["code"]!!.jsonPrimitive.int)
        assertEquals(2007, ko(base, "syncs/progress", "reader", "s3cret", "PUT", """{"document":"a/b","progress":"p","percentage":0.5,"device":"K"}""").second["code"]!!.jsonPrimitive.int)
        assertEquals(0, ko(base, "syncs/progress/unknown", "reader", "s3cret").second.size)

        // Positions survive a restart of the server.
        server!!.stop()
        val again = ContentServer(library, ServerConfig(port = 0, username = "reader", password = "s3cret"), "127.0.0.1").also { it.start(5_000, true); server = it }
        val base2 = "http://127.0.0.1:${again.listeningPort}/"
        assertEquals("Kobo Libra", ko(base2, "syncs/progress/$doc", "reader", "s3cret").second["device"]!!.jsonPrimitive.content)
    }

    @Test
    fun koreaderBansRepeatedWrongPasswords() {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret"))
        repeat(5) { assertEquals(401, ko(base, "users/auth", "reader", "guess$it").first) }
        val (code, body) = ko(base, "users/auth", "reader", "s3cret")
        assertEquals(403, code)
        assertTrue(body["message"]!!.jsonPrimitive.content.contains("Too many"))
    }

    @Test
    fun koreaderWithoutLoginNeedsChangesAllowedToStore() {
        val base = start()
        assertEquals(200, ko(base, "users/auth", "anyone", "anything").first)
        val (code, body) = ko(base, "syncs/progress", "anyone", "x", "PUT", """{"document":"d1","progress":"p","percentage":0.5,"device":"K"}""")
        assertEquals(403, code)
        assertTrue(body["message"]!!.jsonPrimitive.content.contains("turned off"))
        assertEquals(401, call(Request.Builder().url(base + "kosync/users/auth").build()).first)
    }

    // ---- OPDS navigation ---------------------------------------------------------

    private fun entries(xml: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        .newDocumentBuilder().parse(xml.byteInputStream())
        .getElementsByTagNameNS("http://www.w3.org/2005/Atom", "entry")

    @Test
    fun opdsNavigation() {
        val base = start()
        val root = http.newCall(Request.Builder().url(base + "opds").build()).execute().use { r: Response ->
            assertTrue(r.header("Content-Type")!!.contains("kind=navigation"))
            r.body!!.string()
        }
        assertTrue(root.contains(">Newest<") && root.contains(">By authors<") && root.contains(">By series<"))

        val authors = get(base + "opds/category/authors").second
        assertEquals(2, entries(authors).length)
        val href = Regex("""href="([^"]*opds/books\?query=[^"]*Asimov[^"]*)"""").find(authors)!!.groupValues[1].replace("&amp;", "&")
        val books = get(href).second
        assertEquals(2, entries(books).length)
        assertTrue(books.contains("Foundation") && books.contains("I, Robot") && !books.contains("Kindred"))
        assertEquals(3, entries(get(base + "opds/books?sort=title").second).length)
    }

    // ---- Virtual libraries -----------------------------------------------------------

    @Test
    fun virtualLibrariesEverywhere() = runBlocking {
        val base = start()
        library.setVirtualLibrary("Asimov", "author:asimov")
        val api = Retrofit.Builder().baseUrl(base).client(http)
            .addConverterFactory(CalibreJson.asConverterFactory("application/json".toMediaType()))
            .build().create(CalibreApi::class.java)

        // calibre's web app reads them from books-init; the app's remote mode does the same.
        assertEquals(mapOf("Asimov" to "author:asimov"), api.booksInit("Calibredroid_Library").virtualLibraries)
        val r = api.search("Calibredroid_Library", "", 10, 0, "title", "asc", vl = "Asimov")
        assertEquals(2, r.totalNum)
        assertEquals(2, r.numBooksWithoutSearch)
        assertEquals(listOf("Isaac Asimov"), api.category(toHex("authors"), "Calibredroid_Library", num = 100, vl = "Asimov").items.map { it.name })
        assertEquals(400, get(base + "ajax/search/Calibredroid_Library?vl=Nope").first)

        // Web page: a picker, and links keep the virtual library.
        val page = get(base + "?vl=Asimov").second
        assertTrue(page.contains("<option value=\"Asimov\" selected>Asimov</option>"))
        assertTrue(page.contains("2 books") && !page.contains("Kindred"))
        assertTrue(page.contains("href=\"/browse/authors?vl=Asimov\""))
        assertTrue(get(base + "?vl=Nope").second.contains("There is no virtual library named"))

        // OPDS: listed on the start page, each a catalog of its own.
        val root = get(base + "opds").second
        assertTrue(root.contains("Virtual library: Asimov"))
        val vlRoot = get(base + "opds?vl=Asimov").second
        assertTrue(vlRoot.contains("2 books by title"))
        assertTrue(vlRoot.contains("opds/books?sort=title&amp;vl=Asimov"))
        assertEquals(2, entries(get(base + "opds/books?sort=title&vl=Asimov").second).length)
        assertEquals(404, get(base + "opds?vl=Nope").first)
    }
}
