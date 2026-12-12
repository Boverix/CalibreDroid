package net.calibredroid.server

import net.calibredroid.local.LocalLibrary
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/** The in-browser reader: its page, files and saved positions (and, when asked for, a real browser). */
class ReaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server: ContentServer? = null
    private lateinit var library: LocalLibrary
    private val http = OkHttpClient()

    @After fun stop() { server?.stop() }

    private fun start(config: ServerConfig = ServerConfig(port = 0)): String {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        library.add("p.fb2", TestBooks.fb2().inputStream())
        val dir = assetsDir()
        val s = ContentServer(library, config, "127.0.0.1", readerFiles = StaticFiles { p -> File(dir, p).takeIf { it.isFile }?.inputStream() })
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}"
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute()
    private fun put(url: String, body: String) = http.newCall(
        Request.Builder().url(url).put(body.toRequestBody("application/json".toMediaType())).build(),
    ).execute()

    @Test fun readerPageAndFiles() {
        val base = start()
        val epub = library.search("formats:epub", "title", true).single()
        get("$base/").use { assertTrue(it.body!!.string().contains("href=\"/read/$epub/epub\"")) }
        get("$base/read/$epub").use {
            val html = it.body!!.string()
            assertEquals(200, it.code)
            assertTrue(html, html.contains("data-src=\"/get/epub/$epub/${library.libraryId}\""))
            assertTrue(html.contains("data-can-save=\"false\""))
            assertTrue(html.contains("/reader-assets/reader.js"))
        }
        get("$base/reader-assets/reader.js").use {
            assertEquals(200, it.code)
            assertTrue(it.header("Content-Type")!!.startsWith("text/javascript"))
            assertTrue(it.body!!.string().contains("./foliate/view.js"))
        }
        get("$base/reader-assets/foliate/view.js").use { assertEquals(200, it.code) }
        get("$base/reader-assets/foliate/vendor/zip.js").use { assertEquals(200, it.code) }
        get("$base/reader-assets/..%2F..%2Fmetadata.json").use { assertEquals(404, it.code) }
        get("$base/reader-assets/nothing.js").use { assertEquals(404, it.code) }
        get("$base/read/$epub/pdf").use { assertEquals(404, it.code) }
        get("$base/read/9999/epub").use { assertEquals(404, it.code) }
    }

    @Test fun positionsAreSavedOnlyWhenChangesAreAllowed() {
        val base = start()
        val epub = library.search("formats:epub", "title", true).single()
        put("$base/reader-position/$epub/epub", """{"cfi":"epubcfi(/6/4!/4/2)","fraction":0.25}""").use { assertEquals(403, it.code) }
        get("$base/reader-position/$epub/epub").use { assertEquals("{}", it.body!!.string()) }
        server!!.stop()

        val base2 = startAgain(ServerConfig(port = 0, allowChanges = true))
        put("$base2/reader-position/$epub/epub", """{"cfi":"epubcfi(/6/4!/4/2)","fraction":0.25}""").use { assertEquals(200, it.code) }
        get("$base2/reader-position/$epub/epub").use {
            val body = it.body!!.string()
            assertTrue(body, body.contains("\"cfi\":\"epubcfi(/6/4!/4/2)\"") && body.contains("\"fraction\":0.25"))
        }
        put("$base2/reader-position/$epub/epub", """{"cfi":"javascript:alert(1)","fraction":0.25}""").use { assertEquals(400, it.code) }
        put("$base2/reader-position/$epub/epub", """{"cfi":"epubcfi(/6/4)","fraction":3}""").use { assertEquals(400, it.code) }
        put("$base2/reader-position/$epub/epub", "nonsense").use { assertEquals(400, it.code) }
        // The connection still works after refused bodies.
        get("$base2/reader-position/$epub/epub").use { assertEquals(200, it.code) }
    }

    private fun startAgain(config: ServerConfig): String {
        val dir = assetsDir()
        val s = ContentServer(library, config, "127.0.0.1", readerFiles = StaticFiles { p -> File(dir, p).takeIf { it.isFile }?.inputStream() })
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}"
    }

    @Test fun noReaderWithoutItsFiles() {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        val s = ContentServer(library, ServerConfig(port = 0), "127.0.0.1").also { it.start(5_000, true); server = it }
        val base = "http://127.0.0.1:${s.listeningPort}"
        get("$base/").use { assertFalse(it.body!!.string().contains("/read/")) }
        get("$base/read/1").use { assertEquals(404, it.code) }
    }

    /**
     * Opens the reader in Chromium (Playwright) and checks that book text is shown, pages turn
     * and the position is saved. Runs only with READER_BROWSER_TEST set to a Node script runner.
     */
    @Test fun readsInARealBrowser() {
        val script = System.getenv("READER_BROWSER_TEST")
        assumeTrue(script != null && File(script).isFile)
        val base = start(ServerConfig(port = 0, allowChanges = true))
        for ((fmt, text) in listOf("epub" to "Hi", "fb2" to "Text")) {
            val id = library.search("formats:$fmt", "title", true).single()
            val p = ProcessBuilder("node", script!!, "$base/read/$id/$fmt", "$base/reader-position/$id/$fmt", text)
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            assertTrue("timeout", p.waitFor(120, TimeUnit.SECONDS))
            assertEquals("$fmt: $out", 0, p.exitValue())
        }
    }

    companion object {
        fun assetsDir(): File = listOfNotNull(
            System.getProperty("reader.assets")?.let(::File),
            File("src/main/assets/reader"),
            File("app/src/main/assets/reader"),
        ).firstOrNull { File(it, "reader.js").isFile } ?: error("reader assets not found")
    }
}
