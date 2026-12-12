package net.calibredroid.local.metadata

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children
import net.calibredroid.local.metadata.Xml.descendants
import net.calibredroid.local.metadata.Xml.text
import java.io.File
import java.util.Base64

/** Reads metadata and the cover from a FictionBook 2 (.fb2) file. */
object Fb2Reader {
    fun read(file: File): ExtractedMetadata {
        val root = file.inputStream().buffered().use { Xml.parse(it) }.documentElement
        val description = root.child("description") ?: return ExtractedMetadata()
        val info = description.child("title-info") ?: return ExtractedMetadata()

        val authors = info.children("author").mapNotNull { a ->
            listOf("first-name", "middle-name", "last-name").mapNotNull { a.child(it)?.text()?.takeIf(String::isNotEmpty) }
                .joinToString(" ").ifEmpty { a.child("nickname")?.text() }
        }.filter { it.isNotEmpty() }

        val sequence = info.child("sequence")
        val coverId = info.child("coverpage")?.child("image")?.attr("href")?.removePrefix("#")
        val cover = coverId?.let { id ->
            root.children("binary").firstOrNull { it.attr("id") == id }?.textContent
                ?.let { runCatching { Base64.getMimeDecoder().decode(it.trim()) }.getOrNull() }
        }
        val annotation = info.child("annotation")?.let { a ->
            a.descendants("p").joinToString("") { "<p>${escape(it.text())}</p>" }.ifEmpty { a.text().takeIf(String::isNotEmpty) }
        }
        val publish = description.child("publish-info")

        return ExtractedMetadata(
            title = info.child("book-title")?.text()?.takeIf { it.isNotEmpty() },
            authors = authors,
            series = sequence?.attr("name")?.takeIf { it.isNotBlank() },
            seriesIndex = sequence?.attr("number")?.toDoubleOrNull(),
            tags = info.children("genre").map { it.text() }.filter { it.isNotEmpty() },
            comments = annotation,
            publisher = publish?.child("publisher")?.text()?.takeIf { it.isNotEmpty() },
            pubdate = (publish?.child("year")?.text() ?: info.child("date")?.let { it.attr("value") ?: it.text() })
                ?.takeIf { it.isNotEmpty() },
            languages = listOfNotNull(info.child("lang")?.text()?.takeIf { it.isNotEmpty() }),
            identifiers = listOfNotNull(publish?.child("isbn")?.text()?.takeIf { it.isNotEmpty() }?.let { "isbn" to it }).toMap(),
            cover = cover,
        )
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
