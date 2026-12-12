package net.calibredroid.ui.editbook

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.epub.BookFile
import net.calibredroid.local.epub.EpubBook
import net.calibredroid.local.epub.EpubEditor
import net.calibredroid.local.epub.EpubPolisher
import net.calibredroid.local.epub.EpubReferences
import net.calibredroid.local.epub.EpubToc
import net.calibredroid.local.epub.TocEntry

/** A text file open in the editor: [text] as edited, [applied] as it is in the book. */
data class OpenFile(val path: String, val text: String, val applied: String, val error: String? = null) {
    val changed get() = text != applied
    val name get() = path.substringAfterLast('/')
}

sealed interface EditBookUiState {
    data object Loading : EditBookUiState
    data class Error(val message: String) : EditBookUiState
    data class Ready(
        val title: String,
        val format: String,
        val files: List<BookFile>,
        /** The book in memory differs from the file in the library. */
        val unsaved: Boolean = false,
        val saving: Boolean = false,
        val open: OpenFile? = null,
        /** The table of contents being edited, if the TOC editor is open. */
        val toc: List<TocEntry>? = null,
    ) : EditBookUiState
}

sealed interface EditBookAction {
    data class Open(val path: String) : EditBookAction
    data class ChangeText(val text: String) : EditBookAction
    /** Puts the open file's text into the book (XML must be well formed). */
    data object ApplyText : EditBookAction
    data object CloseFile : EditBookAction
    data class Rename(val path: String, val newPath: String) : EditBookAction
    data class Delete(val path: String) : EditBookAction
    data object OpenToc : EditBookAction
    data class ChangeToc(val entries: List<TocEntry>) : EditBookAction
    /** Fills the TOC editor from the chapters' headings (adding ids to them where needed). */
    data object TocFromHeadings : EditBookAction
    data object ApplyToc : EditBookAction
    data object CloseToc : EditBookAction
    /** Writes the book to the library (keeping the original file the first time). */
    data object Save : EditBookAction
}

sealed interface EditBookEvent {
    data class Message(val text: String) : EditBookEvent
}

/**
 * The book editor: the EPUB is held in memory while the user edits files, renames and deletes
 * them and edits the table of contents; [EditBookAction.Save] writes it back to the library.
 */
class EditBookViewModel(
    private val library: LocalLibrary,
    private val bookId: Int,
    private val format: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow<EditBookUiState>(EditBookUiState.Loading)
    val uiState: StateFlow<EditBookUiState> = _state.asStateFlow()

    private val _event = MutableStateFlow<EditBookEvent?>(null)
    val event: StateFlow<EditBookEvent?> = _event.asStateFlow()
    fun eventHandled() { _event.value = null }

    private var book: EpubBook? = null
    private val mutex = Mutex()
    /** Guards [book]'s contents: the preview reads it from a WebView thread. */
    private val bookLock = Any()

    init {
        viewModelScope.launch {
            _state.value = try {
                val opened = withContext(io) { library.openEpub(bookId, format) }
                book = opened
                EditBookUiState.Ready(
                    title = library.get(bookId)?.title.orEmpty(), format = format,
                    files = withContext(io) { EpubEditor.files(opened) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                EditBookUiState.Error(e.message ?: "This book cannot be opened for editing")
            }
        }
    }

    fun onAction(action: EditBookAction) {
        when (action) {
            is EditBookAction.Open -> open(action.path)
            is EditBookAction.ChangeText -> ready { it.copy(open = it.open?.copy(text = action.text, error = null)) }
            EditBookAction.ApplyText -> applyText()
            EditBookAction.CloseFile -> ready { it.copy(open = null) }
            is EditBookAction.Rename -> change("Could not rename") { b ->
                val n = EpubEditor.rename(b, action.path, action.newPath)
                "Renamed; references updated in $n file${if (n == 1) "" else "s"}"
            }
            is EditBookAction.Delete -> change("Could not delete") { b ->
                EpubEditor.delete(b, action.path)
                "${action.path.substringAfterLast('/')} deleted"
            }
            EditBookAction.OpenToc -> withBook { b -> val toc = withContext(io) { synchronized(bookLock) { EpubToc.read(b) } }; ready { it.copy(toc = toc) } }
            is EditBookAction.ChangeToc -> ready { it.copy(toc = action.entries) }
            EditBookAction.TocFromHeadings -> withBook { b ->
                val toc = withContext(io) { synchronized(bookLock) { EpubPolisher.tocFromHeadings(b, addIds = true) } }
                ready { it.copy(toc = toc, unsaved = true, files = synchronized(bookLock) { EpubEditor.files(b) }) }
                if (toc.isEmpty()) _event.value = EditBookEvent.Message("No headings found")
            }
            EditBookAction.ApplyToc -> {
                val entries = (uiState.value as? EditBookUiState.Ready)?.toc ?: return
                change("Could not save the table of contents") { b ->
                    EpubToc.write(b, entries, library.get(bookId)?.title)
                    "Table of contents updated"
                }
                ready { it.copy(toc = null) }
            }
            EditBookAction.CloseToc -> ready { it.copy(toc = null) }
            EditBookAction.Save -> save()
        }
    }

    /** Files that refer to [path], to warn before deleting it. */
    fun referrers(path: String): List<String> = book?.let { synchronized(bookLock) { EpubReferences.referrers(it, path) } }.orEmpty()

    /**
     * A file for the preview: the open file's current text, or the book's content.
     * Called from the WebView's thread.
     */
    fun resource(path: String): Pair<ByteArray, String>? {
        val b = book ?: return null
        val open = (uiState.value as? EditBookUiState.Ready)?.open
        val bytes = if (open?.path == path) open.text.toByteArray() else synchronized(bookLock) { b.bytes(path) } ?: return null
        val type = synchronized(bookLock) { b.manifest().firstOrNull { it.path == path }?.mediaType } ?: EpubBook.mediaTypeFor(path)
        return bytes to type
    }

    private fun ready(transform: (EditBookUiState.Ready) -> EditBookUiState.Ready) =
        _state.update { if (it is EditBookUiState.Ready) transform(it) else it }

    private fun withBook(block: suspend (EpubBook) -> Unit) {
        val b = book ?: return
        viewModelScope.launch { mutex.withLock { block(b) } }
    }

    /** Runs a change to the book; on success marks it unsaved, refreshes the file list and shows [block]'s message. */
    private fun change(failure: String, block: (EpubBook) -> String) = withBook { b ->
        try {
            val message = withContext(io) { synchronized(bookLock) { block(b) } }
            ready { it.copy(unsaved = true, files = synchronized(bookLock) { EpubEditor.files(b) }) }
            _event.value = EditBookEvent.Message(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _event.value = EditBookEvent.Message("$failure: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun open(path: String) = withBook { b ->
        val text = withContext(io) { synchronized(bookLock) { b.text(path) } }
        if (text == null) {
            _event.value = EditBookEvent.Message("No such file")
            return@withBook
        }
        ready { it.copy(open = OpenFile(path, text, text)) }
    }

    private fun applyText() = withBook { b ->
        val file = (uiState.value as? EditBookUiState.Ready)?.open ?: return@withBook
        val problem = withContext(io) { synchronized(bookLock) { EpubEditor.save(b, file.path, file.text) } }
        if (problem != null) {
            ready { it.copy(open = it.open?.copy(error = problem)) }
        } else {
            ready { it.copy(open = it.open?.copy(applied = file.text, error = null), unsaved = true, files = synchronized(bookLock) { EpubEditor.files(b) }) }
        }
    }

    private fun save() = withBook { b ->
        ready { it.copy(saving = true) }
        try {
            withContext(io) { synchronized(bookLock) { library.saveEpub(bookId, format, b, keepOriginal = true) } }
            ready { it.copy(unsaved = false) }
            _event.value = EditBookEvent.Message("Saved. The original file is kept on the book page.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _event.value = EditBookEvent.Message("Could not save: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            ready { it.copy(saving = false) }
        }
    }
}
