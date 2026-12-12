package net.calibredroid.local.metadata

/**
 * Guesses title and author from a file name, like calibre's default
 * "Title - Author" pattern: "Foundation - Isaac Asimov.epub".
 */
object FilenameParser {
    fun parse(fileName: String): ExtractedMetadata {
        val base = fileName.substringBeforeLast('.').replace('_', ' ').replace(Regex("\\s+"), " ").trim()
        val sep = base.lastIndexOf(" - ")
        return if (sep > 0) {
            ExtractedMetadata(
                title = base.substring(0, sep).trim(),
                authors = base.substring(sep + 3).split(" & ", ";", ",").map { it.trim() }.filter { it.isNotEmpty() },
            )
        } else ExtractedMetadata(title = base.ifEmpty { "Unknown" })
    }
}
