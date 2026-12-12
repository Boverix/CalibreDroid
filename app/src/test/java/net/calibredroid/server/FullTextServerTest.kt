package net.calibredroid.server

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.calibredroid.data.CalibreJson
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.fts.FullTextIndex
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.JdbcFtsDatabase
import net.calibredroid.testing.TestBooks
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FullTextServerTest {
    @get:Rule val tmp = TemporaryFolder()
    private var server: ContentServer? = null
    private var fts: FullTextIndex? = null
    private lateinit var library: LocalLibrary
    private val http = OkHttpClient()

    @After fun stop() { server?.stop(); fts?.close() }

    private fun start(withFts: Boolean = true): String {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream()) // text: "Hi"
        library.add("p.fb2", TestBooks.fb2().inputStream()) // text: "Text"
        if (withFts) fts = FullTextIndex(library, JdbcFtsDatabase(tmp.root.resolve("fts.db"))).also { it.update() }
        library.setVirtualLibrary("Russian", "languages:rus")
        val s = ContentServer(library, ServerConfig(port = 0), "127.0.0.1", fts = fts)
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}"
    }

    private fun get(url: String): Pair<Int, String> = http.newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body!!.string() }

    @Test fun searchApi() {
        val base = start()
        val fb2 = library.search("formats:fb2", "title", true).single()
        val (code, body) = get("$base/fts/search?query=text")
        assertEquals(body, 200, code)
        val o = CalibreJson.parseToJsonElement(body).jsonObject
        val r = o["results"]!!.jsonArray.single().jsonObject
        assertEquals(fb2, r["book_id"]!!.jsonPrimitive.content.toInt())
        assertEquals("Roadside Picnic", r["title"]!!.jsonPrimitive.content)
        assertTrue(o["indexing_status"]!!.jsonObject["complete"]!!.jsonPrimitive.content.toBoolean())
        assertEquals(0, CalibreJson.parseToJsonElement(get("$base/fts/search?query=hi&vl=Russian").second).jsonObject["results"]!!.jsonArray.size)
        assertEquals(400, get("$base/fts/search?query=hi&vl=Nope").first) // unknown virtual library
        assertTrue(get("$base/interface-data/books-init").second.contains("\"fts_enabled\":true"))
    }

    @Test fun htmlAndOpds() {
        val base = start()
        val (_, html) = get("$base/?q=hi&ft=1")
        assertTrue(html, html.contains("<mark>Hi</mark>"))
        assertTrue(html.contains("Foundation"))
        assertFalse(html.contains("Roadside Picnic</div>"))
        assertTrue(get("$base/").second.contains("name=\"ft\""))

        val (_, atom) = get("$base/opds/search?query=text&full_text=y")
        assertTrue(atom.contains("Roadside Picnic"))
        assertFalse(atom.contains("<title>Foundation</title>"))
        assertTrue(atom.contains("full_text=y"))
        val (_, json) = get("$base/opds2/books?query=text&full_text=y")
        assertTrue(json.contains("Roadside Picnic") && !json.contains("\"Foundation\""))
        assertTrue(get("$base/opds/opensearch.xml").second.contains("full_text=y"))
    }

    @Test fun withoutAnIndex() {
        val base = start(withFts = false)
        assertEquals(404, get("$base/fts/search?query=hi").first)
        assertFalse(get("$base/").second.contains("name=\"ft\""))
        assertTrue(get("$base/interface-data/books-init").second.contains("\"fts_enabled\":false"))
        // full_text=y is ignored: an ordinary search.
        assertTrue(get("$base/opds/search?query=asimov&full_text=y").second.contains("Foundation"))
    }
}
