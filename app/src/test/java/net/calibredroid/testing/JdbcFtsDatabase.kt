package net.calibredroid.testing

import net.calibredroid.local.fts.FtsDatabase
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** The full-text index's database on the JVM (sqlite-jdbc), standing in for Android's SQLite. */
class JdbcFtsDatabase(file: File) : FtsDatabase {
    private val c: Connection = DriverManager.getConnection("jdbc:sqlite:${file.path}")

    private fun prepare(sql: String, args: List<Any?>) = c.prepareStatement(sql).apply {
        args.forEachIndexed { i, a -> setObject(i + 1, a) }
    }

    @Synchronized override fun execute(sql: String, args: List<Any?>) {
        prepare(sql, args).use { it.execute() }
    }

    @Synchronized override fun query(sql: String, args: List<Any?>): List<List<String?>> = prepare(sql, args).use { st ->
        st.executeQuery().use { rs ->
            val n = rs.metaData.columnCount
            buildList { while (rs.next()) add(List(n) { rs.getString(it + 1) }) }
        }
    }

    @Synchronized override fun <T> transaction(block: () -> T): T {
        c.autoCommit = false
        try {
            return block().also { c.commit() }
        } catch (e: Throwable) {
            c.rollback()
            throw e
        } finally {
            c.autoCommit = true
        }
    }

    override fun close() = c.close()
}
