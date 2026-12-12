package net.calibredroid.ui.book

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.calibredroid.data.Book
import net.calibredroid.data.BookDownloads
import net.calibredroid.data.DownloadKey
import net.calibredroid.data.DownloadResult
import net.calibredroid.data.LibraryRepository
import net.calibredroid.local.MetadataEdit
import net.calibredroid.local.epub.PolishOptions
import java.io.File

sealed interface BookUiState {
    data object Loading : BookUiState
    data class Error(val message: String) : BookUiState
    data class Success(
        val book: Book,
        /** Formats already on the device. */
        val downloaded: Set<String> = emptySet(),
        /** Format being downloaded -> progress 0..1, or -1 if unknown. */
        val downloading: Map<String, Float> = emptyMap(),
        /** A book in the on-device library: metadata can be edited and the book deleted. */
        val editable: Boolean = false,
        /** Formats whose files can be polished and edited (EPUB, KEPUB). */
        val epubFormats: List<String> = emptyList(),
        /** Formats with a copy kept from before the first polish or edit. */
        val originals: Set<String> = emptySet(),
        /** Polishing, restoring or changing the cover. */
        val working: Boolean = false,
    ) : BookUiState
}

sealed interface BookAction {
    data class OpenFormat(val format: String) : BookAction
    data class CancelDownload(val format: String) : BookAction
    data class DeleteFormat(val format: String) : BookAction
    data class Edit(val edit: MetadataEdit) : BookAction
    /** A new cover; [read] is called off the main thread (it reads a picked image). */
    data class SetCover(val read: () -> ByteArray) : BookAction
    data class Polish(val format: String, val options: PolishOptions) : BookAction
    data class RestoreOriginal(val format: String) : BookAction
    data object DeleteBook : BookAction
    data object Retry : BookAction
}

/** One-shot effects the screen performs once. */
sealed interface BookEvent {
    data class OpenFile(val file: File) : BookEvent
    data class ShowMessage(val text: String) : BookEvent
    /** What polishing did, to show in a dialog. */
    data class Polished(val lines: List<String>) : BookEvent
    /** The book was deleted: leave the page. */
    data object Closed : BookEvent
}

/**
 * Book page. Downloads run in the app-wide [BookDownloads], not here, so they
 * continue when the user leaves this page; this ViewModel only observes them.
 */
class BookViewModel(
    private val repository: () -> LibraryRepository?,
    private val downloads: BookDownloads,
    val libraryId: String,
    private val bookId: Int,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    /** Book and on-device formats; in-progress downloads are merged in from [downloads]. */
    private val loaded = MutableStateFlow<BookUiState>(BookUiState.Loading)

    val uiState: StateFlow<BookUiState> = combine(loaded, downloads.progress) { state, progress ->
        if (state !is BookUiState.Success) state
        else state.copy(
            downloading = progress
                .filterKeys { it.libraryId == libraryId && it.bookId == bookId }
                .mapKeys { it.key.format },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BookUiState.Loading)

    private val _event = MutableStateFlow<BookEvent?>(null)
    val event: StateFlow<BookEvent?> = _event.asStateFlow()

    /** Formats the user asked for on this page: open them when they arrive. */
    private val openWhenDone = mutableSetOf<String>()

    init {
        load()
        viewModelScope.launch {
            downloads.results.collect { result ->
                val key = result.key
                if (key.libraryId != libraryId || key.bookId != bookId) return@collect
                when (result) {
                    is DownloadResult.Finished -> {
                        loaded.updateSuccess { it.copy(downloaded = it.downloaded + key.format) }
                        _event.value =
                            if (openWhenDone.remove(key.format)) BookEvent.OpenFile(result.file)
                            else BookEvent.ShowMessage("${key.format.uppercase()} downloaded")
                    }
                    is DownloadResult.Failed -> {
                        openWhenDone.remove(key.format)
                        _event.value = BookEvent.ShowMessage("Download failed: ${result.message}")
                    }
                }
            }
        }
    }

    fun onAction(action: BookAction) = when (action) {
        is BookAction.OpenFormat -> openFormat(action.format)
        is BookAction.CancelDownload -> cancelDownload(action.format)
        is BookAction.DeleteFormat -> deleteFormat(action.format)
        is BookAction.Edit -> edit(action.edit)
        is BookAction.SetCover -> setCover(action.read)
        is BookAction.Polish -> polish(action.format, action.options)
        is BookAction.RestoreOriginal -> restoreOriginal(action.format)
        BookAction.DeleteBook -> deleteBook()
        BookAction.Retry -> load()
    }

    /** Call after handling [event]. */
    fun eventHandled() { _event.value = null }

    fun showMessage(text: String) { _event.value = BookEvent.ShowMessage(text) }

    private fun load() {
        val repo = repository() ?: return
        loaded.value = BookUiState.Loading
        viewModelScope.launch {
            loaded.value = try {
                val book = repo.book(libraryId, bookId)
                val epubs = repo.editableFormats(libraryId, book)
                BookUiState.Success(
                    book, downloaded = repo.downloadedFormats(libraryId, book), editable = repo.isLocal,
                    epubFormats = epubs, originals = epubs.filter { repo.hasOriginal(libraryId, bookId, it) }.toSet(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BookUiState.Error(e.message ?: "Could not load the book")
            }
        }
    }

    private fun key(format: String) = DownloadKey(libraryId, bookId, format)

    /** Opens the format if it is on the device, otherwise downloads it and then opens it. */
    private fun openFormat(format: String) {
        val repo = repository() ?: return
        val state = loaded.value as? BookUiState.Success ?: return
        if (format in state.downloaded) {
            _event.value = BookEvent.OpenFile(repo.localFile(libraryId, state.book, format))
            return
        }
        openWhenDone += format
        downloads.start(repo, state.book, key(format)) // no-op if already running
    }

    private fun cancelDownload(format: String) {
        openWhenDone.remove(format)
        downloads.cancel(key(format))
    }

    private fun deleteFormat(format: String) {
        val repo = repository() ?: return
        val state = loaded.value as? BookUiState.Success ?: return
        repo.deleteDownload(libraryId, state.book, format)
        loaded.updateSuccess { it.copy(downloaded = it.downloaded - format) }
    }

    private fun edit(edit: MetadataEdit) {
        val repo = repository() ?: return
        viewModelScope.launch {
            try {
                val book = repo.updateMetadata(libraryId, bookId, edit)
                loaded.updateSuccess { it.copy(book = book) }
                _event.value = BookEvent.ShowMessage("Saved")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _event.value = BookEvent.ShowMessage("Could not save: ${e.message}")
            }
        }
    }

    /** Runs [block] with the "working" flag set, reporting failures as a message. */
    private fun work(failure: String, block: suspend (LibraryRepository) -> Unit) {
        val repo = repository() ?: return
        if ((loaded.value as? BookUiState.Success)?.working == true) return
        loaded.updateSuccess { it.copy(working = true) }
        viewModelScope.launch {
            try {
                block(repo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _event.value = BookEvent.ShowMessage("$failure: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                loaded.updateSuccess { it.copy(working = false) }
            }
        }
    }

    private fun refreshOriginals(repo: LibraryRepository) = loaded.updateSuccess { s ->
        s.copy(originals = s.epubFormats.filter { repo.hasOriginal(libraryId, bookId, it) }.toSet())
    }

    private fun setCover(read: () -> ByteArray) = work("Could not change the cover") { repo ->
        val image = withContext(io) { read() }
        val book = repo.setCover(libraryId, bookId, image)
        loaded.updateSuccess { it.copy(book = book) }
        _event.value = BookEvent.ShowMessage("Cover changed")
    }

    private fun polish(format: String, options: PolishOptions) = work("Could not polish the book") { repo ->
        if (!options.any) return@work
        val report = repo.polish(libraryId, bookId, format, options)
        val book = repo.book(libraryId, bookId)
        loaded.updateSuccess { it.copy(book = book) }
        refreshOriginals(repo)
        _event.value = BookEvent.Polished(report.lines)
    }

    private fun restoreOriginal(format: String) = work("Could not restore the original") { repo ->
        val book = repo.restoreOriginal(libraryId, bookId, format)
        loaded.updateSuccess { it.copy(book = book) }
        refreshOriginals(repo)
        _event.value = BookEvent.ShowMessage("Original ${format.uppercase()} restored")
    }

    /** Called when returning from the book editor, which may have changed the file. */
    fun refreshAfterEditing() {
        val repo = repository() ?: return
        viewModelScope.launch {
            try {
                val book = repo.book(libraryId, bookId)
                loaded.updateSuccess { it.copy(book = book) }
                refreshOriginals(repo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The page keeps what it showed.
            }
        }
    }

    private fun deleteBook() {
        val repo = repository() ?: return
        viewModelScope.launch {
            try {
                repo.deleteBook(libraryId, bookId)
                _event.value = BookEvent.Closed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _event.value = BookEvent.ShowMessage("Could not delete: ${e.message}")
            }
        }
    }

    private fun MutableStateFlow<BookUiState>.updateSuccess(transform: (BookUiState.Success) -> BookUiState.Success) =
        update { if (it is BookUiState.Success) transform(it) else it }
}
