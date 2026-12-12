package net.calibredroid.server

import kotlinx.coroutines.runBlocking
import net.calibredroid.data.CalibreJson
import net.calibredroid.data.SortField
import net.calibredroid.local.LocalLibrary
import net.calibredroid.network.CalibreApi
import net.calibredroid.network.CalibreAuth
import net.calibredroid.network.CalibreUrls
import net.calibredroid.network.FileDownloader
import net.calibredroid.network.decodeBooks
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import javax.xml.parsers.DocumentBuilderFactory

/** Runs the built-in server and talks to it with the app's own calibre client code. */
class ContentServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var library: LocalLibrary
    private var server: ContentServer? = null

    private fun start(config: ServerConfig = ServerConfig(port = 0)): String {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        library.add("Kindred - Octavia E. Butler.azw3", TestBooks.mobi().inputStream())
        library.add("p.fb2", TestBooks.fb2().inputStream())
        val s = ContentServer(library, config, "127.0.0.1")
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}/"
    }

    @After fun stop() { server?.stop() }

    private fun client(user: String = "", pass: String = ""): OkHttpClient {
        val auth = CalibreAuth(user, pass)
        return OkHttpClient.Builder().addInterceptor(auth).authenticator(auth).build()
    }

    private fun api(base: String, client: OkHttpClient = client()): CalibreApi = Retrofit.Builder()
        .baseUrl(base).client(client)
        .addConverterFactory(CalibreJson.asConverterFactory("application/json".toMediaType()))
        .build().create(CalibreApi::class.java)

    private fun get(client: OkHttpClient, url: String) = client.newCall(Request.Builder().url(url).build()).execute()

    @Test
    fun speaksCalibresJsonApi() = runBlocking {
        val base = start()
        val api = api(base)
        val info = api.libraryInfo()
        assertEquals("Calibredroid_Library", info.defaultLibrary)
        assertEquals(mapOf("Calibredroid_Library" to "Calibredroid Library"), info.libraryMap)

        val all = api.search("Calibredroid_Library", "", 10, 0, SortField.TITLE.key, "asc")
        assertEquals(3, all.totalNum)
        val books = decodeBooks(api.books("Calibredroid_Library", all.bookIds.joinToString(",")))
        assertEquals(listOf("Foundation", "Kindred", "Roadside Picnic"), all.bookIds.map { books[it.toString()]!!.title })

        val foundation = books[all.bookIds[0].toString()]!!
        assertEquals(listOf("Isaac Asimov"), foundation.authors)
        assertEquals(4.0, foundation.rating)
        assertEquals(listOf("epub"), foundation.formats)
        assertEquals(mapOf("epub" to "/get/epub/${all.bookIds[0]}/Calibredroid_Library"), foundation.mainFormat)

        val page2 = api.search("Calibredroid_Library", "", 2, 2, SortField.TITLE.key, "asc")
        assertEquals(1, page2.num)
        val asimov = api.search("Calibredroid_Library", "author:asimov or tags:sf", 10, 0, "title", "asc")
        assertEquals(2, asimov.totalNum)
        // Calibre answers null for a missing or hidden book; that must not break the whole page.
        val mixed = decodeBooks(api.books("Calibredroid_Library", "1,999"))
        assertEquals("Foundation", mixed["1"]!!.title)
        assertNull(mixed["999"])
    }

    @Test
    fun downloadsFormatsAndCovers() = runBlocking {
        val base = start()
        val urls = CalibreUrls(okhttp3.HttpUrl.Builder().scheme("http").host("127.0.0.1").port(server!!.listeningPort).build())
        val target = tmp.root.resolve("dl/f.epub")
        FileDownloader.download(client(), urls.format("Calibredroid_Library", 1, "EPUB"), target)
        assertArrayEquals(TestBooks.epub(), target.readBytes())

        get(client(), base + "get/epub/1/Calibredroid_Library").use {
            assertEquals("application/epub+zip", it.header("Content-Type"))
            assertTrue(it.header("Content-Disposition")!!.contains("Foundation - Isaac Asimov.epub"))
        }
        get(client(), urls.thumbnail("Calibredroid_Library", 1)).use {
            assertEquals(200, it.code)
            assertTrue(it.body!!.string().endsWith("@300x400")) // fake image tools mark the size
        }
        get(client(), urls.cover("Calibredroid_Library", 2)).use { assertEquals(200, it.code) }
        get(client(), base + "get/pdf/1/Calibredroid_Library").use { assertEquals(404, it.code) }
        get(client(), base + "get/epub/1/Other_Library").use { assertEquals(404, it.code) }
        get(client(), base + "get/epub/42").use { assertEquals(404, it.code) }
    }

    @Test
    fun badSearchIs400() = runBlocking {
        val base = start()
        val e = runCatching { api(base).search("Calibredroid_Library", "(oops", 10, 0, "title", "asc") }.exceptionOrNull()
        assertTrue(e is HttpException && e.code() == 400)
        val s = runCatching { api(base).search("Calibredroid_Library", "", 10, 0, "nonsense", "asc") }.exceptionOrNull()
        assertTrue(s is HttpException && s.code() == 400)
    }

    @Test
    fun digestLoginWithTheAppsClient() = runBlocking {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret"))
        assertEquals("Calibredroid_Library", api(base, client("reader", "s3cret")).libraryInfo().defaultLibrary)
        // Downloads with a query string and pre-emptive digest work too.
        get(client("reader", "s3cret"), base + "get/thumb/1/Calibredroid_Library?sz=60x80").use { assertEquals(200, it.code) }

        val e = runCatching { api(base, client("reader", "wrong")).libraryInfo() }.exceptionOrNull()
        assertTrue(e is HttpException && e.code() == 401)
        get(client(), base + "ajax/library-info").use {
            assertEquals(401, it.code)
            assertTrue(it.header("WWW-Authenticate")!!.startsWith("Digest realm=\"calibredroid\""))
        }
    }

    @Test
    fun bansAfterRepeatedFailures() = runBlocking {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret"))
        repeat(5) { runCatching { api(base, client("reader", "wrong")).libraryInfo() } }
        get(client("reader", "s3cret"), base + "ajax/library-info").use { assertEquals(403, it.code) }
    }

    @Test
    fun basicAuthMode() = runBlocking {
        val base = start(ServerConfig(port = 0, username = "reader", password = "s3cret", basicAuth = true))
        assertEquals("Calibredroid_Library", api(base, client("reader", "s3cret")).libraryInfo().defaultLibrary)
        val plain = OkHttpClient()
        val ok = plain.newCall(Request.Builder().url(base + "ajax/library-info")
            .header("Authorization", Credentials.basic("reader", "s3cret")).build()).execute()
        ok.use { assertEquals(200, it.code) }
    }

    @Test
    fun htmlPageForBrowsers() {
        val base = start()
        library.add("x.epub", TestBooks.epub(title = "<script>alert(1)</script>", authors = listOf("Evil & Co")).inputStream())
        val html = get(client(), "${base}?q=author%3Aasimov").use { it.body!!.string() }
        assertTrue(html.contains("Foundation"))
        assertTrue(html.contains("href=\"/get/epub/1/Calibredroid_Library\""))
        assertTrue(!html.contains("Kindred"))
        val all = get(client(), base).use { it.body!!.string() }
        assertTrue(all.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertTrue(!all.contains("<script>"))
        assertTrue(all.contains("Evil &amp; Co"))
    }

    @Test
    fun opdsCatalog() {
        val base = start()
        val xml = get(client(), base + "opds/books").use { r ->
            assertTrue(r.header("Content-Type")!!.startsWith("application/atom+xml"))
            r.body!!.string()
        }
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(xml.byteInputStream())
        val entries = doc.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "entry")
        assertEquals(3, entries.length)
        assertTrue(xml.contains("rel=\"http://opds-spec.org/acquisition\" type=\"application/epub+zip\""))
        assertTrue(xml.contains("http://127.0.0.1:${server!!.listeningPort}/get/epub/1/Calibredroid_Library"))
        val search = get(client(), base + "opds/search?query=picnic").use { it.body!!.string() }
        assertTrue(search.contains("Roadside Picnic") && !search.contains("Kindred"))
        get(client(), base + "opds/opensearch.xml").use { assertTrue(it.body!!.string().contains("{searchTerms}")) }
    }

    @Test
    fun onlyGet() {
        val base = start()
        val r = OkHttpClient().newCall(Request.Builder().url(base + "ajax/library-info")
            .post(okhttp3.RequestBody.Companion.run { "x".toByteArray().toRequestBody() }).build()).execute()
        r.use { assertEquals(405, it.code) }
    }
}
