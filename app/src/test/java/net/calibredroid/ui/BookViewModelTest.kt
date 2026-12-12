package net.calibredroid.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import net.calibredroid.data.BookDownloads
import net.calibredroid.testing.FakeLibraryRepository
import net.calibredroid.testing.MainDispatcherRule
import net.calibredroid.ui.book.BookAction
import net.calibredroid.ui.book.BookEvent
import net.calibredroid.ui.book.BookUiState
import net.calibredroid.ui.book.BookViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BookViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val repo = FakeLibraryRepository()
    /** Stands in for the app-wide scope in AppContainer. */
    private val downloads = BookDownloads(CoroutineScope(SupervisorJob() + main.dispatcher))

    private fun newVm(bookId: Int = 7) = BookViewModel({ repo }, downloads, "Main", bookId)

    private fun success(vm: BookViewModel) = vm.uiState.value as BookUiState.Success

    @Test
    fun loadsBook() {
        assertEquals("Book 7", success(newVm()).book.title)
    }

    @Test
    fun errorThenRetry() {
        repo.failWith = "Not found on the server"
        val vm = newVm()
        assertEquals(BookUiState.Error("Not found on the server"), vm.uiState.value)
        repo.failWith = null
        vm.onAction(BookAction.Retry)
        assertTrue(vm.uiState.value is BookUiState.Success)
    }

    @Test
    fun downloadShowsProgressThenOpens() {
        val gate = CompletableDeferred<Unit>()
        repo.downloadGate = gate
        val vm = newVm()
        vm.onAction(BookAction.OpenFormat("epub"))
        assertEquals(mapOf("epub" to 0.5f), success(vm).downloading)
        vm.onAction(BookAction.OpenFormat("epub")) // ignored while downloading
        assertEquals(1, repo.downloadsStarted)
        gate.complete(Unit)
        assertEquals(emptyMap<String, Float>(), success(vm).downloading)
        assertEquals(setOf("epub"), success(vm).downloaded)
        assertEquals("7.epub", (vm.event.value as BookEvent.OpenFile).file.name)
        vm.eventHandled()

        // Second tap opens the local copy without downloading again.
        vm.onAction(BookAction.OpenFormat("epub"))
        assertTrue(vm.event.value is BookEvent.OpenFile)
        assertEquals(1, repo.downloadsStarted)

        vm.onAction(BookAction.DeleteFormat("epub"))
        assertEquals(emptySet<String>(), success(vm).downloaded)
    }

    @Test
    fun failedDownloadReportsMessage() {
        val vm = newVm()
        repo.failWith = "Server error (HTTP 500)"
        vm.onAction(BookAction.OpenFormat("epub"))
        assertEquals(BookEvent.ShowMessage("Download failed: Server error (HTTP 500)"), vm.event.value)
        assertTrue(success(vm).downloading.isEmpty())
    }

    /** The original bug: leaving the book page (ViewModel cleared) cancelled the download. */
    @Test
    fun downloadSurvivesLeavingThePage() {
        val gate = CompletableDeferred<Unit>()
        repo.downloadGate = gate

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = newVm() as T
        }
        val first = ViewModelProvider(store, factory)[BookViewModel::class.java]
        first.onAction(BookAction.OpenFormat("epub"))
        store.clear() // user navigates away: viewModelScope is cancelled

        assertEquals(0, repo.downloadsCancelled)
        assertEquals(1, downloads.progress.value.size)

        // Coming back shows the running download...
        val second = newVm()
        assertEquals(mapOf("epub" to 0.5f), success(second).downloading)
        // ...and when it finishes, says so instead of opening a reader unasked.
        gate.complete(Unit)
        assertEquals(setOf("epub"), success(second).downloaded)
        assertEquals(BookEvent.ShowMessage("EPUB downloaded"), second.event.value)
        assertEquals(setOf(7 to "epub"), repo.downloaded)
    }

    @Test
    fun cancelStopsTheDownload() {
        repo.downloadGate = CompletableDeferred()
        val vm = newVm()
        vm.onAction(BookAction.OpenFormat("epub"))
        vm.onAction(BookAction.CancelDownload("epub"))
        assertEquals(1, repo.downloadsCancelled)
        assertTrue(success(vm).downloading.isEmpty())
        assertTrue(success(vm).downloaded.isEmpty())
        assertNull(vm.event.value)
        // It can be started again afterwards.
        vm.onAction(BookAction.OpenFormat("epub"))
        assertEquals(2, repo.downloadsStarted)
    }
}
