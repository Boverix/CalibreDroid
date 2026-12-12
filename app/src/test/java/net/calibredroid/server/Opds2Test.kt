package net.calibredroid.server

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.calibredroid.data.CalibreJson
import net.calibredroid.local.LocalLibrary
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Opds2Test {
    @get:Rule val tmp = TemporaryFolder()
    private var server: ContentServer? = null
    private lateinit var library: LocalLibrary
    private val http = OkHttpClient()
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1)
    private val jpg2 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 2)
    private val jpg10 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 10)

    @After fun stop() { server?.stop() }

    private fun comic(manga: Boolean) = TestBooks.zip(
        "ComicInfo.xml" to """<?xml version="1.0"?><ComicInfo><Title>Zone</Title>${if (manga) "<Manga>YesAndRightToLeft</Manga>" else ""}</ComicInfo>""".toByteArray(),
        "pages/p10.jpg" to jpg10,
        "pages/p2.jpg" to jpg2,
        "pages/p1.png" to png,
        "__MACOSX/pages/._p1.png" to byteArrayOf(0),
        "pages/.thumb.jpg" to byteArrayOf(0),
        "notes.txt" to "x".toByteArray(),
    )

    private fun start(): String {
        library = LocalLibrary(tmp.root.resolve("lib"), FakeImageTools())
        library.add("f.epub", TestBooks.epub().inputStream())
        library.add("Manga.cbz", comic(manga = true).inputStream())
        val s = ContentServer(library, ServerConfig(port = 0), "127.0.0.1")
        s.start(5_000, true)
        server = s
        return "http://127.0.0.1:${s.listeningPort}"
    }

    private fun json(url: String, accept: String? = null): Pair<String, JsonObject> {
        val req = Request.Builder().url(url).apply { if (accept != null) header("Accept", accept) }.build()
        http.newCall(req).execute().use {
            assertEquals(url, 200, it.code)
            return it.header("Content-Type")!! to CalibreJson.parseToJsonElement(it.body!!.string()).jsonObject
        }
    }

    private fun JsonObject.arr(k: String) = get(k)!!.jsonArray
    private fun JsonObject.str(k: String) = get(k)!!.jsonPrimitive.content
    private fun JsonArray.objs() = map { it.jsonObject }

    @Test fun naturalPageOrder() {
        val names = listOf("p10.jpg", "p2.jpg", "P1.jpg", "p02b.jpg", "a/p3.jpg")
        assertEquals(listOf("a/p3.jpg", "P1.jpg", "p2.jpg", "p02b.jpg", "p10.jpg"), names.sortedWith(ComicBook.naturalOrder))
    }

    @Test fun catalogInJson() {
        val base = start()
        val (type, root) = json("$base/opds2")
        assertTrue(type.startsWith("application/opds+json"))
        val nav = root.arr("navigation").objs()
        assertTrue(nav.any { it.str("title") == "Newest" })
        assertTrue(nav.any { it.str("title") == "By authors" })
        assertTrue(root.arr("links").objs().any { it.str("rel") == "search" && it.str("href").endsWith("/opds2/books{?query}") })

        // The OPDS 1 address answers JSON when a client asks for it.
        val (type2, same) = json("$base/opds", accept = "application/opds+json")
        assertTrue(type2.startsWith("application/opds+json"))
        assertEquals(root.arr("navigation").size, same.arr("navigation").size)
        http.newCall(Request.Builder().url("$base/opds").build()).execute().use {
            assertTrue(it.header("Content-Type")!!.startsWith("application/atom+xml"))
            assertTrue(it.body!!.string().contains("type=\"application/opds+json\""))
        }

        val (_, books) = json("$base/opds2/books?sort=title")
        assertEquals(2, books["metadata"]!!.jsonObject.str("numberOfItems").toInt())
        val pubs = books.arr("publications").objs()
        val foundation = pubs.single { it["metadata"]!!.jsonObject.str("title") == "Foundation" }
        val meta = foundation["metadata"]!!.jsonObject
        assertEquals("Isaac Asimov", meta.arr("author").objs().single().str("name"))
        assertEquals("Foundation", meta["belongsTo"]!!.jsonObject.arr("series").objs().single().str("name"))
        val acq = foundation.arr("links").objs().single()
        assertEquals("application/epub+zip", acq.str("type"))
        http.newCall(Request.Builder().url(acq.str("href")).build()).execute().use { assertEquals(200, it.code) }

        val (_, search) = json("$base/opds2/books?query=asimov")
        assertEquals(1, search.arr("publications").size)
        val (_, authors) = json("$base/opds2/category/authors")
        assertTrue(authors.arr("navigation").objs().any { it.str("title") == "Isaac Asimov" })
    }

    @Test fun comicsStreamPageByPage() {
        val base = start()
        val (_, books) = json("$base/opds2/books?query=formats:cbz")
        val pub = books.arr("publications").objs().single()
        assertEquals("http://schema.org/ComicIssue", pub["metadata"]!!.jsonObject.str("@type"))
        val divinaLink = pub.arr("links").objs().single { it.str("type") == "application/divina+json" }

        val (type, manifest) = json(divinaLink.str("href"))
        assertTrue(type.startsWith("application/divina+json"))
        val meta = manifest["metadata"]!!.jsonObject
        assertEquals("rtl", meta.str("readingProgression"))
        assertEquals("https://readium.org/webpub-manifest/profiles/divina", meta.str("conformsTo"))
        val pages = manifest.arr("readingOrder").objs()
        assertEquals(listOf("image/png", "image/jpeg", "image/jpeg"), pages.map { it.str("type") })
        val bytes = pages.map { p -> http.newCall(Request.Builder().url(p.str("href")).build()).execute().use { it.body!!.bytes() } }
        assertArrayEquals(png, bytes[0])
        assertArrayEquals(jpg2, bytes[1])
        assertArrayEquals(jpg10, bytes[2])

        val id = library.search("formats:cbz", "title", true).single()
        http.newCall(Request.Builder().url("$base/comic/$id/4").build()).execute().use { assertEquals(404, it.code) }
        http.newCall(Request.Builder().url("$base/comic/$id/0").build()).execute().use { assertEquals(404, it.code) }
        val epub = library.search("formats:epub", "title", true).single()
        http.newCall(Request.Builder().url("$base/opds2/divina/$epub").build()).execute().use { assertEquals(404, it.code) }
    }

    @Test fun leftToRightWithoutMangaFlag() {
        val f = tmp.newFile("c.cbz").apply { writeBytes(comic(manga = false)) }
        val c = ComicBook.read(f)
        assertFalse(c.rightToLeft)
        assertEquals(listOf("pages/p1.png", "pages/p2.jpg", "pages/p10.jpg"), c.pages)
    }
}
