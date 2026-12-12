package net.calibredroid.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.TimeUnit

class FileDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient()

    @After fun tearDown() = server.shutdown()

    private val bytes = ByteArray(300_000) { (it % 251).toByte() }
    private fun target() = tmp.root.resolve("books/Main/7/Book.epub")
    private fun leftovers() = tmp.root.walk().filter { it.isFile }.map { it.name }.toList()

    @Test
    fun downloadsAndRenames() = runBlocking {
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)))
        var last = 0f
        val file = FileDownloader.download(client, server.url("/get/epub/7/Main"), target()) { last = it }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(1f, last)
        assertEquals(listOf("Book.epub"), leftovers())
    }

    @Test
    fun httpErrorLeavesNothing() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        try {
            FileDownloader.download(client, server.url("/x"), target(), { "Not found ($it)" })
            fail("expected IOException")
        } catch (e: IOException) {
            assertEquals("Not found (404)", e.message)
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun cancellingAbortsPromptlyAndDeletesPartialFile() = runBlocking {
        // 300 KB at 4 KB per second: would take over a minute.
        server.enqueue(MockResponse().setBody(Buffer().write(bytes)).throttleBody(4096, 1, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        val download = async(Dispatchers.Default) {
            FileDownloader.download(client, server.url("/slow"), target()) { started.complete(Unit) }
        }
        withTimeout(5_000) { started.await() }
        assertTrue(leftovers().single().endsWith(".part"))
        val t0 = System.nanoTime()
        withTimeout(2_000) { download.cancelAndJoin() }
        assertTrue("cancel took too long", (System.nanoTime() - t0) < 1_500_000_000)
        assertTrue(download.isCancelled)
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun deletesStalePartials() {
        val dir = tmp.newFolder("books")
        dir.resolve("Main/1").mkdirs()
        dir.resolve("Main/1/A.epub").writeText("done")
        dir.resolve("Main/1/A.pdf.part").writeText("half")
        dir.resolve("Main/2").mkdirs()
        dir.resolve("Main/2/B.epub.part").writeText("half")
        assertEquals(2, FileDownloader.deleteStalePartials(dir))
        assertEquals(listOf("A.epub"), leftovers())
        assertFalse(dir.resolve("Main/2/B.epub.part").exists())
    }
}
