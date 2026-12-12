package net.calibredroid.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import net.calibredroid.data.BookDownloads
import net.calibredroid.data.LibraryRepository
import net.calibredroid.data.LibrarySource
import net.calibredroid.local.ImportSource
import net.calibredroid.local.LocalBookImporter
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.LocalLibraryRepository
import net.calibredroid.local.MetadataEdit
import net.calibredroid.testing.FakeImageTools
import net.calibredroid.testing.FakeLibraryRepository
import net.calibredroid.testing.FakeSettingsRepository
import net.calibredroid.testing.MainDispatcherRule
import net.calibredroid.testing.TestBooks
import net.calibredroid.ui.book.BookAction
import net.calibredroid.ui.book.BookEvent
import net.calibredroid.ui.book.BookUiState
import net.calibredroid.ui.book.BookViewModel
import net.calibredroid.ui.library.LibraryAction
import net.calibredroid.ui.library.LibraryViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The standalone app: screens on top of the on-device library, no server involved. */
class LocalLibraryFlowTest {
    @get:Rule val main = MainDispatcherRule()
    @get:Rule val tmp = TemporaryFolder()

    private val library by lazy { LocalLibrary(tmp.root.resolve("lib"), FakeImageTools()) }
    private val local by lazy { LocalLibraryRepository(library, io = main.dispatcher) }
    private val importer by lazy { LocalBookImporter(library, io = main.dispatcher) }
    private val remote = FakeLibraryRepository()
    private val settings = FakeSettingsRepository() // source = LOCAL by default

    private fun repository(): LibraryRepository =
        if (settings.settings.value.source == LibrarySource.LOCAL) local else remote

    private fun source(name: String, bytes: ByteArray) = ImportSource(name) { bytes.inputStream() }

    private fun libraryVm() = LibraryViewModel(settings, ::repository, importer, io = main.dispatcher).also { it.refreshIfServerChanged() }

    @Test
    fun startsEmptyAndLocal() {
        val s = libraryVm().uiState.value
        assertTrue(s.isLocal)
        assertEquals("Calibredroid_Library", s.libraryId)
        assertEquals(0, s.total)
        assertNull(s.error)
    }

    @Test
    fun importsBooksAndReportsTheResult() {
        val vm = libraryVm()
        vm.onAction(LibraryAction.Import(listOf(
            source("f.epub", TestBooks.epub()),
            source("k.azw3", TestBooks.mobi()),
            source("again.epub", TestBooks.epub()),
            source("notes.exe", byteArrayOf(1, 2)),
        )))
        val s = vm.uiState.value
        assertFalse(s.importing)
        assertEquals(listOf("Kindred", "Foundation"), s.books.map { it.title }) // newest first
        assertEquals("Added 2 books · 1 already in the library · 1 failed (notes.exe: not an e-book format)", s.message)
        vm.onAction(LibraryAction.MessageShown)
        assertNull(vm.uiState.value.message)

        vm.onAction(LibraryAction.SetQuery("author:butler"))
        main.dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("Kindred"), vm.uiState.value.books.map { it.title })
    }

    @Test
    fun invalidSearchShowsError() {
        val vm = libraryVm()
        vm.onAction(LibraryAction.SetQuery("(unclosed"))
        main.dispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value.error!!.startsWith("Invalid search"))
    }

    @Test
    fun editingOnTheBookPageUpdatesTheList() {
        library.add("f.epub", TestBooks.epub().inputStream())
        val list = libraryVm()
        val id = list.uiState.value.books.single().id
        val downloads = BookDownloads(CoroutineScope(SupervisorJob() + main.dispatcher))
        val book = BookViewModel(::repository, downloads, "Calibredroid_Library", id)

        val loaded = book.uiState.value as BookUiState.Success
        assertTrue(loaded.editable)
        assertEquals(setOf("epub"), loaded.downloaded) // local files: open directly, no download

        book.onAction(BookAction.Edit(MetadataEdit(title = "Foundation (Revised)", tags = listOf("Classic"))))
        assertEquals("Foundation (Revised)", (book.uiState.value as BookUiState.Success).book.title)
        assertEquals(BookEvent.ShowMessage("Saved"), book.event.value)
        assertEquals(listOf("Foundation (Revised)"), list.uiState.value.books.map { it.title })

        book.onAction(BookAction.OpenFormat("epub"))
        assertTrue((book.event.value as BookEvent.OpenFile).file.isFile)

        book.onAction(BookAction.DeleteBook)
        assertEquals(BookEvent.Closed, book.event.value)
        assertTrue(list.uiState.value.books.isEmpty())
    }

    @Test
    fun switchesBetweenPhoneAndServer() {
        settings.update { it.copy(url = "http://pc:8080/") }
        library.add("f.epub", TestBooks.epub().inputStream())
        val vm = libraryVm()
        assertEquals(1, vm.uiState.value.total)

        vm.onAction(LibraryAction.SwitchSource(LibrarySource.REMOTE))
        assertFalse(vm.uiState.value.isLocal)
        assertEquals("Main", vm.uiState.value.libraryId)
        assertEquals(120, vm.uiState.value.total)
        assertEquals(LibrarySource.REMOTE, settings.settings.value.source)

        vm.onAction(LibraryAction.SwitchSource(LibrarySource.LOCAL))
        assertTrue(vm.uiState.value.isLocal)
        assertEquals(1, vm.uiState.value.total)
    }

    @Test
    fun applyQuerySearchesAtOnce() {
        val vm = libraryVm()
        vm.onAction(LibraryAction.Import(listOf(source("f.epub", TestBooks.epub()), source("k.azw3", TestBooks.mobi()))))
        vm.onAction(LibraryAction.ApplyQuery("authors:\"=Isaac Asimov\""))
        assertEquals(listOf("Foundation"), vm.uiState.value.books.map { it.title })
    }

    @Test
    fun sharedBooksGoToThePhoneLibraryEvenWhenAServerIsShown() {
        settings.update { it.copy(source = LibrarySource.REMOTE) }
        val vm = libraryVm()
        assertFalse(vm.uiState.value.isLocal)
        vm.onAction(LibraryAction.Import(listOf(source("f.epub", TestBooks.epub()))))
        assertTrue(vm.uiState.value.isLocal)
        assertEquals(LibrarySource.LOCAL, settings.settings.value.source)
        assertEquals(listOf("Foundation"), vm.uiState.value.books.map { it.title })
    }

    @Test
    fun importsACalibreLibraryWithProgress() {
        val seen = mutableListOf<Pair<Int, Int>?>()
        lateinit var vm: LibraryViewModel
        val calibre = net.calibredroid.local.calibre.CalibreLibraryImporter { open, onProgress ->
            open().close()
            onProgress(0, 2)
            library.add("f.epub", TestBooks.epub().inputStream())
            onProgress(1, 2)
            seen += vm.uiState.value.importProgress
            library.add("k.azw3", TestBooks.mobi().inputStream())
            onProgress(2, 2)
            net.calibredroid.local.ImportSummary(listOf(
                net.calibredroid.local.AddResult.Added("Foundation", 1), net.calibredroid.local.AddResult.Added("Kindred", 2),
            ))
        }
        vm = LibraryViewModel(settings, ::repository, importer, calibre, io = main.dispatcher).also { it.refreshIfServerChanged() }
        var closed = false
        val folder = object : net.calibredroid.local.calibre.CalibreLibraryFolder {
            override val db = net.calibredroid.local.calibre.SqlQuery { emptyList() }
            override val files = net.calibredroid.local.calibre.LibraryFiles { null }
            override fun close() { closed = true }
        }
        vm.onAction(LibraryAction.ImportCalibreLibrary { folder })
        assertTrue(closed)
        assertTrue(seen.toString(), seen.contains(1 to 2))
        val s = vm.uiState.value
        assertFalse(s.importing)
        assertEquals("calibre library: added 2 books", s.message)
        assertEquals(2, s.total)
    }

    @Test
    fun calibreLibraryErrorsAreShown() {
        val calibre = net.calibredroid.local.calibre.CalibreLibraryImporter { open, _ -> open(); error("unreachable") }
        val vm = LibraryViewModel(settings, ::repository, importer, calibre, io = main.dispatcher).also { it.refreshIfServerChanged() }
        vm.onAction(LibraryAction.ImportCalibreLibrary { throw java.io.IOException("This folder is not a calibre library: it has no metadata.db") })
        assertEquals("This folder is not a calibre library: it has no metadata.db", vm.uiState.value.message)
        assertFalse(vm.uiState.value.importing)
    }

    @Test
    fun createsEditsAndDeletesVirtualLibraries() {
        val vm = libraryVm()
        vm.onAction(LibraryAction.Import(listOf(source("f.epub", TestBooks.epub()), source("k.azw3", TestBooks.mobi()))))
        assertTrue(vm.uiState.value.canEditVirtualLibraries)

        vm.onAction(LibraryAction.SaveVirtualLibrary("Asimov", "author:asimov"))
        var s = vm.uiState.value
        assertEquals("Asimov", s.virtualLibrary) // a new one is shown at once
        assertEquals(listOf("Foundation"), s.books.map { it.title })

        vm.onAction(LibraryAction.SaveVirtualLibrary("Butler", "author:butler", previousName = "Asimov"))
        s = vm.uiState.value
        assertEquals(setOf("Butler"), s.virtualLibraries.keys)
        assertEquals(listOf("Kindred"), s.books.map { it.title })

        vm.onAction(LibraryAction.SaveVirtualLibrary("Broken", "title:\"unclosed"))
        assertTrue(vm.uiState.value.message!!.contains("closing quote"))

        vm.onAction(LibraryAction.DeleteVirtualLibrary("Butler"))
        s = vm.uiState.value
        assertNull(s.virtualLibrary)
        assertEquals(2, s.total)
    }
}
