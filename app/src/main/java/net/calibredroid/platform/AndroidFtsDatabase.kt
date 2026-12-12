package net.calibredroid.platform

import android.database.sqlite.SQLiteDatabase
import net.calibredroid.local.fts.FtsDatabase
import java.io.File

/**
 * The full-text index's SQLite database, with Android's built-in SQLite (which has FTS4).
 * The file is opened on first use, never in the constructor, so creating one at app start
 * does no disk I/O on the main thread.
 */
class AndroidFtsDatabase(private val file: File) : FtsDatabase {
    private val db: SQLiteDatabase by lazy { SQLiteDatabase.openOrCreateDatabase(file, null) }

    private fun bind(args: List<Any?>): Array<Any?> = args.toTypedArray()

    override fun execute(sql: String, args: List<Any?>) {
        if (args.isEmpty()) db.execSQL(sql) else db.execSQL(sql, bind(args))
    }

    override fun query(sql: String, args: List<Any?>): List<List<String?>> =
        db.rawQuery(sql, args.map { it?.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(List(c.columnCount) { i -> if (c.isNull(i)) null else c.getString(i) }) }
        }

    override fun <T> transaction(block: () -> T): T {
        db.beginTransaction()
        try {
            return block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    override fun close() = db.close()
}
