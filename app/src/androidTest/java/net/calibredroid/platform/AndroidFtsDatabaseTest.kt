package net.calibredroid.platform

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import net.calibredroid.local.AddResult
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.fts.FullTextIndex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Full-text search on Android's own SQLite (FTS4), which the JVM tests replace with JDBC. */
@RunWith(AndroidJUnit4::class)
class AndroidFtsDatabaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dir = File(context.cacheDir, "fts-test-${System.nanoTime()}")

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun fb2(title: String, text: String) = """<?xml version="1.0" encoding="utf-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
          <description><title-info><author><first-name>Test</first-name><last-name>Author</last-name></author>
            <book-title>$title</book-title><lang>en</lang></title-info></description>
          <body><section><p>$text</p></section></body>
        </FictionBook>""".toByteArray()

    @Test fun indexesAndSearchesOnTheDevice() {
        val library = LocalLibrary(File(dir, "library"), AndroidImageTools())
        val foundation = (library.add("f.fb2", fb2("Foundation", "Psychohistory and the Galactic Empire. Café Trantor.").inputStream()) as AddResult.Added).id
        val dune = (library.add("d.fb2", fb2("Dune", "The spice must flow on Arrakis.").inputStream()) as AddResult.Added).id

        val db = AndroidFtsDatabase(File(library.root, FullTextIndex.FILE_NAME))
        val fts = FullTextIndex(library, db)
        assertFalse(File(library.root, FullTextIndex.FILE_NAME).exists()) // nothing opened yet
        fts.update()
        val st = fts.status.value
        assertFalse(st.unavailable)
        assertEquals(2, st.indexed)
        assertTrue(st.complete)

        val hit = fts.search("galactic empire").single()
        assertEquals(foundation, hit.bookId)
        assertTrue(hit.snippets.single().contains("${FullTextIndex.MATCH_START}Galactic${FullTextIndex.MATCH_END}"))
        assertEquals(listOf(dune), fts.search("arrak*").map { it.bookId })
        assertEquals(listOf(foundation), fts.search("café").map { it.bookId })
        assertEquals(emptyList<Int>(), fts.search("NEAR(").map { it.bookId })

        library.delete(dune)
        fts.update()
        assertEquals(emptyList<Int>(), fts.search("arrakis").map { it.bookId })
        fts.close()
    }
}
