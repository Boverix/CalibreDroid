package net.calibredroid.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import net.calibredroid.data.ServerSettings
import net.calibredroid.testing.FakeLibraryRepository
import net.calibredroid.testing.FakeSettingsRepository
import net.calibredroid.testing.MainDispatcherRule
import net.calibredroid.ui.library.LibraryAction
import net.calibredroid.ui.library.LibraryViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val settings = FakeSettingsRepository()
    private val repo = FakeLibraryRepository()
    private val vm = LibraryViewModel(settings, repository = { repo })

    @Test
    fun loadsDefaultLibraryAndFirstPage() {
        vm.refreshIfServerChanged()
        val s = vm.uiState.value
        assertEquals("Main", s.libraryId)
        assertEquals(50, s.books.size)
        assertEquals(120, s.total)
        assertFalse(s.endReached)
        assertFalse(s.loading)
    }

    @Test
    fun pagesUntilTheEnd() {
        vm.refreshIfServerChanged()
        vm.onAction(LibraryAction.LoadMore)
        vm.onAction(LibraryAction.LoadMore)
        val s = vm.uiState.value
        assertEquals(120, s.books.size)
        assertEquals((1..120).toList(), s.books.map { it.id })
        assertTrue(s.endReached)
        vm.onAction(LibraryAction.LoadMore)
        assertEquals(listOf(0, 50, 100), repo.searchCalls.map { it.third })
    }

    @Test
    fun usesSavedLibraryAndSavesSelection() {
        settings.update { it.copy(libraryId = "Other") }
        vm.refreshIfServerChanged()
        assertEquals(listOf(500), vm.uiState.value.books.map { it.id })
        vm.onAction(LibraryAction.SelectLibrary("Main"))
        assertEquals("Main", settings.settings.value.libraryId)
        assertEquals(50, vm.uiState.value.books.size)
    }

    @Test
    fun searchIsDebounced() = runTest(main.dispatcher) {
        vm.refreshIfServerChanged()
        repo.searchCalls.clear()
        vm.onAction(LibraryAction.SetQuery("Book 1"))
        vm.onAction(LibraryAction.SetQuery("Book 11"))
        advanceTimeBy(300)
        assertTrue(repo.searchCalls.isEmpty())
        advanceTimeBy(200)
        assertEquals(listOf("Book 11"), repo.searchCalls.map { it.second })
        // "Book 11" and "Book 110".."Book 119"
        assertEquals(11, vm.uiState.value.total)
    }

    @Test
    fun errorThenRetry() {
        repo.failWith = "Wrong username or password"
        vm.refreshIfServerChanged()
        assertEquals("Wrong username or password", vm.uiState.value.error)
        repo.failWith = null
        vm.onAction(LibraryAction.Retry)
        assertNull(vm.uiState.value.error)
        assertEquals(50, vm.uiState.value.books.size)
    }

    @Test
    fun reloadsWhenServerChanges() {
        var current = repo
        val vm = LibraryViewModel(FakeSettingsRepository(ServerSettings(url = "a")), repository = { current })
        vm.refreshIfServerChanged()
        assertEquals("Main", vm.uiState.value.libraryId)
        current = FakeLibraryRepository(libraries = mapOf("X" to "X"), defaultLibrary = "X", books = mapOf("X" to emptyList()))
        vm.refreshIfServerChanged()
        assertEquals("X", vm.uiState.value.libraryId)
        assertTrue(vm.uiState.value.books.isEmpty())
    }

    @Test
    fun remoteVirtualLibrariesCanBeChosenButNotEdited() {
        repo.virtualLibraries = mapOf("Ones" to "Book 1")
        vm.refreshIfServerChanged()
        val s = vm.uiState.value
        assertEquals(mapOf("Ones" to "Book 1"), s.virtualLibraries)
        assertFalse(s.canEditVirtualLibraries)

        vm.onAction(LibraryAction.SelectVirtualLibrary("Ones"))
        assertEquals("Ones", repo.lastVl)
        // "Book 1", "Book 10".."Book 19", "Book 100".."Book 120"
        assertEquals(32, vm.uiState.value.total)

        vm.onAction(LibraryAction.SaveVirtualLibrary("X", "y"))
        assertEquals("Virtual libraries of a calibre server are edited in calibre", vm.uiState.value.message)

        vm.onAction(LibraryAction.SelectVirtualLibrary(null))
        assertNull(repo.lastVl)
        assertEquals(120, vm.uiState.value.total)
    }
}
