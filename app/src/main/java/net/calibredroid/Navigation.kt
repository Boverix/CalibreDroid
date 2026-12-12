package net.calibredroid

import kotlinx.serialization.Serializable

// Type-safe navigation destinations (Navigation 2.8+).

@Serializable data object SettingsDestination

@Serializable data object LibraryDestination

@Serializable data object ShareDestination

@Serializable data class BookDestination(val libraryId: String, val bookId: Int)

/** Search the text of the books on this phone. */
@Serializable data class FullTextDestination(val virtualLibrary: String? = null)

/** Authors, series, tags… of a library; returns the picked search as [BrowseDestination.RESULT_KEY]. */
@Serializable data class BrowseDestination(val libraryId: String, val virtualLibrary: String? = null) {
    companion object {
        const val RESULT_KEY = "browse_query"
    }
}

/** The EPUB editor for one format of a book on this phone. Sets [EDITED_KEY] on the book page when it closes. */
@Serializable data class EditBookDestination(val bookId: Int, val format: String) {
    companion object {
        const val EDITED_KEY = "book_edited"
    }
}
