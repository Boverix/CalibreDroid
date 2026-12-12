package net.calibredroid.local

/** E-book formats the library accepts, with their MIME types. */
object BookFormats {
    private val MIME = mapOf(
        "epub" to "application/epub+zip",
        "kepub" to "application/epub+zip",
        "pdf" to "application/pdf",
        "mobi" to "application/x-mobipocket-ebook",
        "prc" to "application/x-mobipocket-ebook",
        "azw" to "application/vnd.amazon.ebook",
        "azw3" to "application/vnd.amazon.ebook",
        "fb2" to "application/x-fictionbook+xml",
        "djvu" to "image/vnd.djvu",
        "cbz" to "application/vnd.comicbook+zip",
        "cbr" to "application/vnd.comicbook-rar",
        "cb7" to "application/x-cb7",
        "txt" to "text/plain",
        "md" to "text/markdown",
        "rtf" to "application/rtf",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "odt" to "application/vnd.oasis.opendocument.text",
        "html" to "text/html",
        "htm" to "text/html",
        "htmlz" to "application/zip",
        "lit" to "application/x-ms-reader",
        "pdb" to "application/vnd.palm",
    )

    val supported: Set<String> get() = MIME.keys

    fun isSupported(format: String) = format.lowercase() in MIME

    fun mimeType(format: String): String = MIME[format.lowercase()] ?: "application/octet-stream"

    /** The usual extension for a MIME type ("application/epub+zip" -> "epub"), or null. */
    fun extensionForMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        if (m == "application/zip" || m == "application/octet-stream") return null // too vague
        return MIME.entries.firstOrNull { it.value == m }?.key
    }

    /**
     * A file name to import under: [name] if its extension is a supported format,
     * else [name] with the extension of [mime] added (shared files often have no extension).
     */
    fun importName(name: String, mime: String?): String {
        if (isSupported(extensionOf(name))) return name
        val ext = extensionForMime(mime) ?: return name
        return "$name.$ext"
    }

    /** "My Book.EPUB" -> "epub"; "x.fb2.zip" is not supported. */
    fun extensionOf(fileName: String): String = fileName.substringAfterLast('.', "").lowercase()
}
