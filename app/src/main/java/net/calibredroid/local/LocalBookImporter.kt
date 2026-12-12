package net.calibredroid.local

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** A file to import: its original name and a way to read it (Android builds these from content URIs). */
class ImportSource(val name: String, val open: () -> InputStream)

data class ImportSummary(val results: List<AddResult>) {
    val added get() = results.count { it is AddResult.Added }
    val addedFormats get() = results.count { it is AddResult.AddedFormat }
    val duplicates get() = results.count { it is AddResult.Duplicate }
    val failed get() = results.filterIsInstance<AddResult.Failed>()

    /** "Added 3 books · 1 already in the library · 1 failed (notes.doc: not an e-book format)" */
    fun message(): String = buildList {
        if (added > 0) add("Added $added book${if (added == 1) "" else "s"}")
        if (addedFormats > 0) add("added $addedFormats format${if (addedFormats == 1) "" else "s"} to existing books")
        if (duplicates > 0) add("$duplicates already in the library")
        if (failed.isNotEmpty()) add("${failed.size} failed (" + failed.take(3).joinToString { "${it.name}: ${it.reason}" } +
            (if (failed.size > 3) ", …" else "") + ")")
    }.joinToString(" · ").replaceFirstChar { it.uppercase() }.ifEmpty { "Nothing to add" }
}

fun interface BookImporter {
    suspend fun import(sources: List<ImportSource>): ImportSummary
}

class LocalBookImporter(
    private val library: LocalLibrary,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : BookImporter {
    override suspend fun import(sources: List<ImportSource>) = withContext(io) {
        ImportSummary(sources.map { src ->
            try {
                library.add(src.name, src.open())
            } catch (e: Exception) {
                AddResult.Failed(src.name, e.message ?: "could not read the file")
            }
        })
    }
}
