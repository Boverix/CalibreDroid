package net.calibredroid.local

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.calibredroid.data.CalibreJson
import net.calibredroid.local.epub.EpubBook
import net.calibredroid.local.epub.EpubDetails
import net.calibredroid.local.epub.EpubMetadataWriter
import net.calibredroid.local.metadata.ExtractedMetadata
import net.calibredroid.local.metadata.MetadataExtractor
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.UUID

@Serializable
data class FormatFile(
    @SerialName("file") val fileName: String,
    val size: Long,
    val mtime: String,
)

/** One book in the on-device library (the equivalent of a row in calibre's metadata.db). */
@Serializable
data class LocalBookRecord(
    val id: Int,
    val uuid: String,
    val title: String,
    val authors: List<String> = emptyList(),
    val series: String? = null,
    @SerialName("series_index") val seriesIndex: Double? = null,
    val tags: List<String> = emptyList(),
    val comments: String? = null,
    val publisher: String? = null,
    val pubdate: String? = null,
    val languages: List<String> = emptyList(),
    /** 0..5 */
    val rating: Double? = null,
    val identifiers: Map<String, String> = emptyMap(),
    /** Date added, ISO-8601 UTC */
    val timestamp: String,
    @SerialName("last_modified") val lastModified: String,
    /** format (lower case) -> file in the book's folder */
    val formats: Map<String, FormatFile> = emptyMap(),
    @SerialName("has_cover") val hasCover: Boolean = false,
)

@Serializable
private data class LibraryIndex(
    val version: Int = 1,
    @SerialName("next_id") val nextId: Int = 1,
    val books: List<LocalBookRecord> = emptyList(),
    /** calibre's virtual libraries: name -> search. */
    @SerialName("virtual_libraries") val virtualLibraries: Map<String, String> = emptyMap(),
)

/** Fields a user can edit. Null leaves a field unchanged; "" or empty list clears it. */
data class MetadataEdit(
    val title: String? = null,
    val authors: List<String>? = null,
    val series: String? = null,
    val seriesIndex: Double? = null,
    val tags: List<String>? = null,
    val publisher: String? = null,
    val rating: Double? = null,
    val comments: String? = null,
    /** Language codes, e.g. "en", "it". */
    val languages: List<String>? = null,
)

sealed interface AddResult {
    val name: String
    data class Added(override val name: String, val id: Int) : AddResult
    data class AddedFormat(override val name: String, val id: Int, val format: String) : AddResult
    data class Duplicate(override val name: String, val id: Int) : AddResult
    data class Failed(override val name: String, val reason: String) : AddResult
}

/**
 * The on-device book library: what calibre's library folder and metadata.db
 * are on the desktop, and what calibre's content server serves.
 *
 * Layout under [root]:
 *   library.json          index of all books (written atomically)
 *   books/<id>/           the book's format files and cover.jpg
 *   books/<id>/ORIGINAL_EPUB.epub  the EPUB as it was before the first polish or edit
 *   thumbs/<id>-WxH.jpg   cached thumbnails
 *
 * Like calibre, the whole index is held in memory and searched there. Reads use
 * an immutable snapshot and are safe from any thread; writes are serialized.
 */
class LocalLibrary(
    val root: File,
    private val images: ImageTools,
    private val clock: () -> Instant = Instant::now,
) {
    val libraryId = "Calibredroid_Library"
    val libraryName = "Calibredroid Library"

    private val lock = Any()
    private val indexFile = File(root, "library.json")
    private val booksDir = File(root, "books")
    private val thumbsDir = File(root, "thumbs")
    private val extractor = MetadataExtractor(images)

    @Volatile private var loaded: LibraryIndex? = null

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Emits after books are added, edited or deleted. */
    val changes: SharedFlow<Unit> = _changes.asSharedFlow()

    private fun index(): LibraryIndex = loaded ?: synchronized(lock) {
        loaded ?: load().also { loaded = it }
    }

    private fun load(): LibraryIndex {
        if (!indexFile.isFile) return LibraryIndex()
        return try {
            CalibreJson.decodeFromString(LibraryIndex.serializer(), indexFile.readText())
        } catch (e: Exception) {
            // Never silently start empty over a damaged index: keep a copy for recovery.
            indexFile.copyTo(File(root, "library.json.damaged-${System.currentTimeMillis()}"), overwrite = true)
            throw IOException("The library index is damaged; a copy was kept next to it", e)
        }
    }

    private fun save(index: LibraryIndex) {
        root.mkdirs()
        val tmp = File(root, "library.json.tmp")
        tmp.writeText(CalibreJson.encodeToString(LibraryIndex.serializer(), index))
        if (!tmp.renameTo(indexFile)) throw IOException("Could not save the library index")
        loaded = index
        _changes.tryEmit(Unit)
    }

    private fun now() = clock().toString()

    // ---- Reading -----------------------------------------------------------

    fun all(): List<LocalBookRecord> = index().books

    fun get(id: Int): LocalBookRecord? = index().books.firstOrNull { it.id == id }

    /** Number of books, in the virtual library [vl] when given. */
    fun count(vl: String? = null): Int = books(vl).size

    /**
     * Ids matching a calibre-style [query], sorted by a calibre sort key. With [vl], only
     * books of that virtual library, as calibre's `vl` parameter.
     */
    fun search(query: String, sort: String = "timestamp", ascending: Boolean = false, vl: String? = null): List<Int> {
        val matcher = LibrarySearch.compile(query)
        val comparator = LibrarySearch.comparator(sort, ascending)
        return books(vl).filter { matcher.matches(it) }.sortedWith(comparator).map { it.id }
    }

    /** Authors, series, tags… with book counts (calibre's Tag browser), within [vl] when given. */
    fun categories(field: CategoryField, sort: String = "name", ascending: Boolean = true, vl: String? = null): List<CategoryItem> =
        LibraryCategories.items(books(vl), field, sort, ascending)

    // ---- Virtual libraries -----------------------------------------------------------

    /** calibre's virtual libraries: named searches that limit what is shown. Sorted by name. */
    fun virtualLibraries(): Map<String, String> =
        index().virtualLibraries.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    /**
     * Creates or changes a virtual library. [previousName] renames an existing one.
     * Throws [SearchSyntaxException] for an invalid search or an empty name.
     */
    fun setVirtualLibrary(name: String, search: String, previousName: String? = null) {
        val n = name.trim()
        val q = search.trim()
        if (n.isEmpty()) throw SearchSyntaxException("A virtual library needs a name")
        if (q.isEmpty()) throw SearchSyntaxException("A virtual library needs a search")
        LibrarySearch.compile(q) // validate
        synchronized(lock) {
            val index = index()
            val vls = index.virtualLibraries - (previousName ?: n) + (n to q)
            save(index.copy(virtualLibraries = vls))
        }
    }

    fun deleteVirtualLibrary(name: String) = synchronized(lock) {
        val index = index()
        if (name in index.virtualLibraries) save(index.copy(virtualLibraries = index.virtualLibraries - name))
    }

    /** The books of virtual library [vl] (all books for null or ""). */
    private fun books(vl: String?): List<LocalBookRecord> {
        val index = index()
        if (vl.isNullOrEmpty()) return index.books
        val search = index.virtualLibraries[vl] ?: throw SearchSyntaxException("There is no virtual library named \"$vl\"")
        val matcher = LibrarySearch.compile(search)
        return index.books.filter { matcher.matches(it) }
    }

    fun bookDir(id: Int) = File(booksDir, id.toString())

    fun formatFile(id: Int, format: String): File? =
        get(id)?.formats?.get(format.lowercase())?.let { File(bookDir(id), it.fileName) }?.takeIf { it.isFile }

    fun coverFile(id: Int): File? =
        get(id)?.takeIf { it.hasCover }?.let { File(bookDir(id), "cover.jpg") }?.takeIf { it.isFile }

    /** A cached JPEG thumbnail fitting inside width x height, or null if the book has no cover. */
    fun thumbnail(id: Int, width: Int, height: Int): File? {
        val cover = coverFile(id) ?: return null
        val thumb = File(thumbsDir, "$id-${width}x$height.jpg")
        if (thumb.isFile && thumb.lastModified() >= cover.lastModified()) return thumb
        val bytes = images.toJpeg(cover.readBytes(), width, height) ?: return cover
        thumbsDir.mkdirs()
        val tmp = File(thumbsDir, thumb.name + ".tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(thumb)
        return thumb
    }

    // ---- Adding --------------------------------------------------------------

    /** Adds an e-book from a stream (a file picked by the user). [name] is its original file name. */
    fun add(name: String, input: InputStream): AddResult {
        val format = BookFormats.extensionOf(name)
        if (!BookFormats.isSupported(format)) {
            input.close()
            return AddResult.Failed(name, "not an e-book format")
        }
        val incoming = try {
            receive(input, format)
        } catch (e: IOException) {
            return AddResult.Failed(name, e.message ?: "could not read the file")
        }
        try {
            if (incoming.length() == 0L) return AddResult.Failed(name, "the file is empty")
            val meta = extractor.extract(incoming, name)
            return addFiles(name, meta, listOf(format to incoming), timestamp = null, uuid = null)
        } catch (e: IOException) {
            return AddResult.Failed(name, e.message ?: "could not store the file")
        } finally {
            incoming.delete()
        }
    }

    /** One file of a book being imported with known metadata (see [addBook]). */
    class IncomingFormat(val format: String, val open: () -> InputStream)

    /**
     * Adds a book whose metadata is already known, with all its formats, as when
     * importing a calibre library. [timestamp] (date added) and [uuid] are kept when given.
     * The same duplicate rules as [add] apply.
     */
    fun addBook(
        name: String,
        meta: ExtractedMetadata,
        formats: List<IncomingFormat>,
        timestamp: String? = null,
        uuid: String? = null,
    ): AddResult {
        val received = ArrayList<Pair<String, File>>()
        try {
            for (f in formats) {
                val fmt = f.format.lowercase()
                if (received.any { it.first == fmt }) continue
                received += fmt to receive(f.open(), fmt)
            }
            if (received.isEmpty()) return AddResult.Failed(name, "no book files")
            return addFiles(name, meta, received, timestamp, uuid)
        } catch (e: IOException) {
            return AddResult.Failed(name, e.message ?: "could not read the files")
        } finally {
            received.forEach { it.second.delete() }
        }
    }

    /** Copies a stream into a temporary file in the library folder. */
    private fun receive(input: InputStream, format: String): File {
        root.mkdirs()
        val f = File.createTempFile("import", ".$format", root)
        try {
            input.use { src -> f.outputStream().use { src.copyTo(it) } }
        } catch (e: IOException) {
            f.delete()
            throw e
        }
        return f
    }

    private fun addFiles(
        name: String,
        meta: ExtractedMetadata,
        files: List<Pair<String, File>>,
        timestamp: String?,
        uuid: String?,
    ): AddResult {
        val title = meta.title?.takeIf { it.isNotBlank() } ?: "Unknown"
        val authors = meta.authors.filter { it.isNotBlank() }.ifEmpty { listOf("Unknown") }

        synchronized(lock) {
            val index = index()
            // Same title and authors: calibre's duplicate check. Add new formats, or skip.
            val existing = index.books.firstOrNull {
                LibrarySearch.fold(it.title) == LibrarySearch.fold(title) &&
                    it.authors.map(LibrarySearch::fold).toSet() == authors.map(LibrarySearch::fold).toSet()
            }
            if (existing != null) {
                val missing = files.filter { it.first !in existing.formats }
                if (missing.isEmpty()) return AddResult.Duplicate(name, existing.id)
                val added = missing.associate { (fmt, f) -> fmt to storeFormat(existing.id, existing.title, existing.authors, fmt, f) }
                val coverAdded = !existing.hasCover && storeCover(existing.id, meta)
                val updated = existing.copy(
                    formats = existing.formats + added,
                    hasCover = existing.hasCover || coverAdded,
                    lastModified = now(),
                )
                save(index.copy(books = index.books.map { if (it.id == existing.id) updated else it }))
                return AddResult.AddedFormat(name, existing.id, missing.joinToString(", ") { it.first })
            }

            val id = index.nextId
            val time = now()
            try {
                val stored = files.associate { (fmt, f) -> fmt to storeFormat(id, title, authors, fmt, f) }
                val record = LocalBookRecord(
                    id = id,
                    uuid = uuid?.takeIf { u -> u.isNotBlank() && index.books.none { it.uuid == u } } ?: UUID.randomUUID().toString(),
                    title = title,
                    authors = authors,
                    series = meta.series,
                    seriesIndex = meta.seriesIndex ?: meta.series?.let { 1.0 },
                    tags = meta.tags,
                    comments = meta.comments,
                    publisher = meta.publisher,
                    pubdate = meta.pubdate,
                    languages = meta.languages,
                    rating = meta.rating,
                    identifiers = meta.identifiers,
                    timestamp = timestamp ?: time,
                    lastModified = time,
                    formats = stored,
                    hasCover = storeCover(id, meta),
                )
                save(index.copy(nextId = id + 1, books = index.books + record))
                return AddResult.Added(name, id)
            } catch (e: IOException) {
                bookDir(id).deleteRecursively()
                throw e
            }
        }
    }

    private fun storeFormat(id: Int, title: String, authors: List<String>, format: String, src: File): FormatFile {
        val dir = bookDir(id).apply { mkdirs() }
        val fileName = "${safeName("$title - ${authors.joinToString(" & ")}").take(100)}.$format"
        val dest = File(dir, fileName)
        src.copyTo(dest, overwrite = true)
        return FormatFile(fileName, dest.length(), now())
    }

    private fun storeCover(id: Int, meta: ExtractedMetadata): Boolean {
        val raw = meta.cover ?: return false
        // Store covers as JPEG (as calibre does), at most 1600 px high.
        val jpeg = images.toJpeg(raw, 1200, 1600) ?: return false
        File(bookDir(id).apply { mkdirs() }, "cover.jpg").writeBytes(jpeg)
        return true
    }

    // ---- Editing -----------------------------------------------------------------

    fun update(id: Int, edit: MetadataEdit): LocalBookRecord = synchronized(lock) {
        val index = index()
        val old = index.books.firstOrNull { it.id == id } ?: throw IOException("Book $id not found")
        fun clean(s: String?) = s?.trim()?.takeIf { it.isNotEmpty() }
        val series = if (edit.series != null) clean(edit.series) else old.series
        val updated = old.copy(
            title = edit.title?.let { clean(it) ?: "Unknown" } ?: old.title,
            authors = edit.authors?.map { it.trim() }?.filter { it.isNotEmpty() }?.ifEmpty { listOf("Unknown") } ?: old.authors,
            series = series,
            seriesIndex = if (series == null) null else edit.seriesIndex ?: old.seriesIndex ?: 1.0,
            tags = edit.tags?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: old.tags,
            publisher = if (edit.publisher != null) clean(edit.publisher) else old.publisher,
            rating = if (edit.rating != null) edit.rating.coerceIn(0.0, 5.0).takeIf { it > 0 } else old.rating,
            comments = if (edit.comments != null) clean(edit.comments) else old.comments,
            languages = edit.languages?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct() ?: old.languages,
            lastModified = now(),
        )
        save(index.copy(books = index.books.map { if (it.id == id) updated else it }))
        embedMetadata(id)
        get(id) ?: updated
    }

    // ---- Changing the EPUB files themselves ---------------------------------------

    /** Formats whose files are EPUBs and can be edited. */
    fun editableFormats(id: Int): List<String> =
        get(id)?.formats?.keys?.filter { it in EPUB_FORMATS }.orEmpty().sortedBy { EPUB_FORMATS.indexOf(it) }

    /** The copy kept before the first polish or edit of [format], if any. */
    fun originalFile(id: Int, format: String): File? =
        File(bookDir(id), "ORIGINAL_${format.uppercase()}.${format.lowercase()}").takeIf { it.isFile }

    /**
     * Opens the book's [format] file as an [EpubBook], lets [block] change it, and writes it back.
     * With [keepOriginal], the file as it was is kept first (once) so it can be restored.
     * Updates the format's size and time in the index, which also makes the full-text index re-read it.
     */
    fun <T> editEpub(id: Int, format: String, keepOriginal: Boolean, block: (EpubBook) -> T): T = synchronized(lock) {
        val fmt = format.lowercase()
        require(fmt in EPUB_FORMATS) { "${format.uppercase()} files cannot be edited" }
        val file = formatFile(id, fmt) ?: throw IOException("This book has no ${format.uppercase()} file")
        val book = EpubBook.open(file)
        val result = block(book)
        saveEpub(id, fmt, book, keepOriginal)
        result
    }

    /** Opens the book's [format] file for editing in memory (the book editor); save with [saveEpub]. */
    fun openEpub(id: Int, format: String): EpubBook {
        val fmt = format.lowercase()
        require(fmt in EPUB_FORMATS) { "${format.uppercase()} files cannot be edited" }
        return EpubBook.open(formatFile(id, fmt) ?: throw IOException("This book has no ${format.uppercase()} file"))
    }

    /** Writes [book] as the book's [format] file, keeping the original first if asked (once). */
    fun saveEpub(id: Int, format: String, book: EpubBook, keepOriginal: Boolean) = synchronized(lock) {
        val fmt = format.lowercase()
        val file = formatFile(id, fmt) ?: throw IOException("This book has no ${format.uppercase()} file")
        if (keepOriginal && originalFile(id, fmt) == null) {
            file.copyTo(File(bookDir(id), "ORIGINAL_${fmt.uppercase()}.$fmt"))
        }
        book.writeTo(file)
        touchFormat(id, fmt)
    }

    /** Puts back the file kept before the first polish or edit, and forgets the copy. */
    fun restoreOriginal(id: Int, format: String) = synchronized(lock) {
        val fmt = format.lowercase()
        val original = originalFile(id, fmt) ?: throw IOException("There is no original ${format.uppercase()} to restore")
        val file = formatFile(id, fmt) ?: throw IOException("This book has no ${format.uppercase()} file")
        original.copyTo(file, overwrite = true)
        original.delete()
        touchFormat(id, fmt)
        embedMetadata(id) // the original has the details the book had then
    }

    /**
     * Makes [image] the book's cover: the library's cover.jpg and thumbnails, and the cover image
     * inside its EPUB files.
     */
    fun setCover(id: Int, image: ByteArray): LocalBookRecord = synchronized(lock) {
        val index = index()
        val old = index.books.firstOrNull { it.id == id } ?: throw IOException("Book $id not found")
        val jpeg = images.toJpeg(image, 1200, 1600) ?: throw IOException("This image cannot be read")
        File(bookDir(id).apply { mkdirs() }, "cover.jpg").writeBytes(jpeg)
        thumbsDir.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }
        val updated = old.copy(hasCover = true, lastModified = now())
        save(index.copy(books = index.books.map { if (it.id == id) updated else it }))
        for (fmt in editableFormats(id)) {
            try {
                editEpub(id, fmt, keepOriginal = false) { EpubMetadataWriter.setCover(it, jpeg) }
            } catch (e: Exception) {
                // A damaged EPUB keeps its old cover; the library's cover is changed all the same.
            }
        }
        get(id) ?: updated
    }

    /** Writes the book's details into its EPUB files (calibre's "embed metadata"). Errors are ignored. */
    fun embedMetadata(id: Int): Unit = synchronized(lock) {
        val r = get(id) ?: return@synchronized
        for (fmt in editableFormats(id)) {
            try {
                editEpub(id, fmt, keepOriginal = false) { EpubMetadataWriter.apply(it, r.toEpubDetails(), clock()) }
            } catch (e: Exception) {
                // An EPUB that cannot be read keeps its old details; the library's are saved anyway.
            }
        }
    }

    private fun touchFormat(id: Int, fmt: String) {
        val index = index()
        val old = index.books.firstOrNull { it.id == id } ?: return
        val f = old.formats[fmt] ?: return
        val file = File(bookDir(id), f.fileName)
        val updated = old.copy(formats = old.formats + (fmt to f.copy(size = file.length(), mtime = now())), lastModified = now())
        save(index.copy(books = index.books.map { if (it.id == id) updated else it }))
    }

    fun delete(id: Int) = synchronized(lock) {
        val index = index()
        if (index.books.none { it.id == id }) return@synchronized
        save(index.copy(books = index.books.filter { it.id != id }))
        bookDir(id).deleteRecursively()
        thumbsDir.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }
    }

    fun removeFormat(id: Int, format: String) = synchronized(lock) {
        val index = index()
        val old = index.books.firstOrNull { it.id == id } ?: return@synchronized
        val f = old.formats[format] ?: return@synchronized
        if (old.formats.size == 1) return@synchronized delete(id)
        save(index.copy(books = index.books.map { if (it.id == id) it.copy(formats = it.formats - format, lastModified = now()) else it }))
        File(bookDir(id), f.fileName).delete()
        originalFile(id, format)?.delete()
    }

    companion object {
        /** Formats stored as EPUB files (KEPUB is an EPUB with Kobo additions). */
        val EPUB_FORMATS = listOf("epub", "kepub")

        fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "book" }
    }
}

/** The record's details in the form written into EPUB files. */
fun LocalBookRecord.toEpubDetails() = EpubDetails(
    title = title,
    authors = authors,
    series = series,
    seriesIndex = seriesIndex,
    tags = tags,
    publisher = publisher,
    rating = rating,
    comments = comments,
    languages = languages,
)
