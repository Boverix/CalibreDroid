package net.calibredroid.local.fts

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.calibredroid.local.LocalBookRecord
import net.calibredroid.local.LocalLibrary
import java.io.Closeable

/** The small part of SQLite the full-text index needs (Android's SQLiteDatabase, or JDBC in tests). */
interface FtsDatabase : Closeable {
    fun execute(sql: String, args: List<Any?> = emptyList())
    fun query(sql: String, args: List<Any?> = emptyList()): List<List<String?>>
    fun <T> transaction(block: () -> T): T
}

data class FtsMatch(val bookId: Int, val format: String, val snippets: List<String>)

data class FtsStatus(
    val indexed: Int = 0,
    val total: Int = 0,
    val running: Boolean = false,
    val failed: Int = 0,
    /** The database could not be opened (e.g. SQLite without FTS4): searches find nothing. */
    val unavailable: Boolean = false,
) {
    val complete get() = unavailable || (!running && indexed + failed >= total)
}

/**
 * Full-text search of the books' contents, like calibre's (which also keeps an SQLite
 * full-text index, full-text-search.db, beside the library). Each book's best text format
 * is indexed once, and again only when that file changes.
 *
 * Search syntax: words (all must appear, in any order, accents and case ignored),
 * "quoted phrases", and prefix* searches.
 *
 * Creating one does no I/O, so it is safe on the main thread: the database is opened and its
 * tables created on first use, by [update] or [search], which run on background threads.
 */
class FullTextIndex(
    private val library: LocalLibrary,
    private val db: FtsDatabase,
    private val extract: (java.io.File, String) -> String = TextExtractor::extract,
) : Closeable {
    private val lock = Any()
    // Until the first update has counted the books, the index reports itself as still indexing.
    private val _status = MutableStateFlow(FtsStatus(running = true))
    val status: StateFlow<FtsStatus> = _status.asStateFlow()

    /** null until the first use; then whether the database could be opened. Guarded by [lock]. */
    private var opened: Boolean? = null

    /** Opens the database and creates its tables, once. False when that is impossible. */
    private fun open(): Boolean = synchronized(lock) {
        opened?.let { return it }
        val ok = try {
            db.execute("CREATE TABLE IF NOT EXISTS books_text (id INTEGER PRIMARY KEY, book INTEGER NOT NULL UNIQUE, format TEXT, size INTEGER, mtime TEXT, error TEXT)")
            try {
                db.execute("CREATE VIRTUAL TABLE IF NOT EXISTS books_fts USING fts4(text, tokenize=unicode61 \"remove_diacritics=1\")")
            } catch (e: Exception) {
                // SQLite builds without the unicode61 tokenizer: case is still ignored for ASCII.
                db.execute("CREATE VIRTUAL TABLE IF NOT EXISTS books_fts USING fts4(text)")
            }
            true
        } catch (e: Exception) {
            false // e.g. SQLite without FTS4: the search simply finds nothing
        }
        opened = ok
        if (!ok) _status.value = FtsStatus(unavailable = true)
        ok
    }

    private fun refreshStatus(running: Boolean = _status.value.running) {
        val wanted = library.all().count { TextExtractor.bestFormat(it.formats.keys) != null }
        val rows = synchronized(lock) { db.query("SELECT COUNT(*), SUM(CASE WHEN error IS NULL THEN 0 ELSE 1 END) FROM books_text") }
        val done = rows.firstOrNull()?.get(0)?.toIntOrNull() ?: 0
        val failed = rows.firstOrNull()?.get(1)?.toIntOrNull() ?: 0
        _status.value = FtsStatus(indexed = done - failed, total = wanted, running = running, failed = failed)
    }

    private fun key(r: LocalBookRecord, fmt: String): Pair<Long, String> {
        val f = r.formats.getValue(fmt)
        return f.size to f.mtime
    }

    /**
     * Brings the index up to date: indexes new and changed books and forgets deleted ones.
     * Blocking and possibly long: run it on a background thread. [isActive] stops it early.
     */
    fun update(isActive: () -> Boolean = { true }) {
        if (!open()) return
        _status.value = _status.value.copy(running = true)
        try {
            val books = library.all()
            val current = synchronized(lock) {
                db.query("SELECT book, format, size, mtime FROM books_text").associate { row ->
                    row[0]!!.toInt() to Triple(row[1], row[2]?.toLongOrNull(), row[3])
                }
            }
            val ids = books.map { it.id }.toSet()
            for (gone in current.keys - ids) remove(gone)
            for (r in books) {
                if (!isActive()) break
                val fmt = TextExtractor.bestFormat(r.formats.keys)
                if (fmt == null) {
                    if (r.id in current) remove(r.id)
                    continue
                }
                val (size, mtime) = key(r, fmt)
                val old = current[r.id]
                if (old != null && old.first == fmt && old.second == size && old.third == mtime) continue
                index(r, fmt, size, mtime)
                refreshStatus(running = true)
            }
        } finally {
            refreshStatus(running = false)
        }
    }

    private fun index(r: LocalBookRecord, fmt: String, size: Long, mtime: String) {
        val file = library.formatFile(r.id, fmt)
        var error: String? = null
        val text = try {
            if (file == null) throw IllegalStateException("file missing")
            extract(file, fmt)
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
            ""
        } catch (e: OutOfMemoryError) {
            error = "too large"
            ""
        }
        synchronized(lock) {
            db.transaction {
                db.execute("DELETE FROM books_fts WHERE docid IN (SELECT id FROM books_text WHERE book = ?)", listOf(r.id))
                db.execute("DELETE FROM books_text WHERE book = ?", listOf(r.id))
                db.execute("INSERT INTO books_text (book, format, size, mtime, error) VALUES (?, ?, ?, ?, ?)", listOf(r.id, fmt, size, mtime, error))
                if (error == null) {
                    val id = db.query("SELECT id FROM books_text WHERE book = ?", listOf(r.id)).single()[0]!!.toLong()
                    db.execute("INSERT INTO books_fts (docid, text) VALUES (?, ?)", listOf(id, text))
                }
            }
        }
    }

    private fun remove(book: Int) = synchronized(lock) {
        db.transaction {
            db.execute("DELETE FROM books_fts WHERE docid IN (SELECT id FROM books_text WHERE book = ?)", listOf(book))
            db.execute("DELETE FROM books_text WHERE book = ?", listOf(book))
        }
    }

    /**
     * Books whose text matches [query], with up to one snippet each, the matches marked with
     * [MATCH_START] and [MATCH_END]. Limited to [restrictTo] when given (e.g. a virtual library).
     */
    fun search(query: String, restrictTo: Set<Int>? = null, limit: Int = 1000): List<FtsMatch> {
        val match = toMatchExpression(query) ?: return emptyList()
        if (!open()) return emptyList()
        val rows = synchronized(lock) {
            db.query(
                "SELECT t.book, t.format, snippet(books_fts, ?, ?, '…', -1, 24) FROM books_fts " +
                    "JOIN books_text t ON t.id = books_fts.docid WHERE books_fts MATCH ? LIMIT ${if (restrictTo == null) limit else -1}",
                listOf(MATCH_START, MATCH_END, match),
            )
        }
        return rows.mapNotNull { row ->
            val id = row[0]?.toIntOrNull() ?: return@mapNotNull null
            if (restrictTo != null && id !in restrictTo) return@mapNotNull null
            FtsMatch(id, row[1].orEmpty(), listOfNotNull(row[2]?.replace(Regex("\\s+"), " ")?.trim()))
        }.take(limit)
    }

    override fun close() = synchronized(lock) { if (opened != null) db.close() }

    companion object {
        const val MATCH_START = "\u0002"
        const val MATCH_END = "\u0003"
        const val FILE_NAME = "full-text-search.db"

        /**
         * Turns a search into an FTS MATCH expression that cannot be a syntax error:
         * every word and phrase is quoted; a trailing * on a word is kept as a prefix search.
         */
        fun toMatchExpression(query: String): String? {
            val terms = mutableListOf<String>()
            val m = Regex("\"([^\"]*)\"|(\\S+)").findAll(query)
            for (t in m) {
                val phrase = t.groups[1]?.value
                if (phrase != null) {
                    val words = words(phrase)
                    if (words.isNotEmpty()) terms += "\"" + words.joinToString(" ") + "\""
                } else {
                    val raw = t.groups[2]!!.value
                    val prefix = raw.endsWith("*")
                    val words = words(raw)
                    if (words.isEmpty()) continue
                    terms += if (words.size == 1) "\"${words[0]}${if (prefix) "*" else ""}\"" else "\"" + words.joinToString(" ") + "\""
                }
            }
            return terms.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

        private fun words(s: String) = s.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.map { it.lowercase() }
    }
}
