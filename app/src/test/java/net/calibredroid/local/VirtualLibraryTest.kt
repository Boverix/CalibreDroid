package net.calibredroid.local

import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.TestBooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VirtualLibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val library by lazy {
        LocalLibrary(tmp.root, FakeImageTools()).apply {
            add("f.epub", TestBooks.epub().inputStream())
            add("r.epub", TestBooks.epub(title = "I, Robot", series = null, tags = listOf("Robots")).inputStream())
            add("k.azw3", TestBooks.mobi().inputStream())
        }
    }

    private fun titles(ids: List<Int>) = ids.map { library.get(it)!!.title }

    @Test
    fun limitsSearchesCountsAndCategories() {
        library.setVirtualLibrary("Asimov", "author:asimov")
        assertEquals(mapOf("Asimov" to "author:asimov"), library.virtualLibraries())
        assertEquals(listOf("Foundation", "I, Robot"), titles(library.search("", "title", true, vl = "Asimov")))
        assertEquals(listOf("I, Robot"), titles(library.search("robot", "title", true, vl = "Asimov")))
        assertEquals(2, library.count("Asimov"))
        assertEquals(3, library.count())
        assertEquals(listOf("Isaac Asimov"), library.categories(CategoryField.AUTHORS, vl = "Asimov").map { it.name })
        assertThrows(SearchSyntaxException::class.java) { library.search("", vl = "Nope") }
    }

    @Test
    fun renameValidateDeleteAndPersist() {
        library.setVirtualLibrary("SF", "tags:\"Science Fiction\"")
        library.setVirtualLibrary("Science fiction", "tags:\"Science Fiction\"", previousName = "SF")
        assertEquals(setOf("Science fiction"), library.virtualLibraries().keys)
        assertThrows(SearchSyntaxException::class.java) { library.setVirtualLibrary("Bad", "title:\"unclosed") }
        assertThrows(SearchSyntaxException::class.java) { library.setVirtualLibrary(" ", "x") }
        // Kept in library.json.
        assertEquals(setOf("Science fiction"), LocalLibrary(tmp.root, FakeImageTools()).virtualLibraries().keys)
        library.deleteVirtualLibrary("Science fiction")
        assertEquals(emptyMap<String, String>(), library.virtualLibraries())
    }
}
