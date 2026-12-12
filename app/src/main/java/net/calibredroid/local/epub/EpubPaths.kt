package net.calibredroid.local.epub

import java.net.URI
import java.net.URLDecoder

/** Paths inside an EPUB: forward slashes, no leading slash, relative references resolved. */
object EpubPaths {
    /** The folder of [path] ("" for the root). */
    fun dir(path: String) = path.substringBeforeLast('/', "")

    /** Resolves [href] (relative, possibly %-encoded) against [baseDir]; null if it leaves the book. */
    fun resolve(baseDir: String, href: String): String? {
        val decoded = try { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { href }
        val parts = ArrayDeque<String>()
        for (p in (if (baseDir.isEmpty()) decoded else "$baseDir/$decoded").split('/')) {
            when (p) {
                "", "." -> {}
                ".." -> if (parts.isEmpty()) return null else parts.removeLast()
                else -> parts.addLast(p)
            }
        }
        return parts.joinToString("/").ifEmpty { null }
    }

    /** A relative, %-encoded href from a file in [fromDir] to [target]. */
    fun relative(fromDir: String, target: String): String {
        val from = if (fromDir.isEmpty()) emptyList() else fromDir.split('/')
        val to = target.split('/')
        var common = 0
        while (common < from.size && common < to.size - 1 && from[common] == to[common]) common++
        val up = List(from.size - common) { ".." }
        return (up + to.drop(common)).joinToString("/") { encode(it) }
    }

    /** %-encodes one path segment the way EPUB hrefs need (spaces, %, #, ? and non-ASCII). */
    fun encode(segment: String): String = if (segment == "..") segment else
        URI(null, null, segment, null).rawPath.replace("#", "%23").replace("?", "%3F").replace(":", "%3A")

    /** True for references that point outside the book (http:, mailto:, data:, absolute paths...). */
    fun isExternal(href: String): Boolean =
        href.startsWith("/") || href.startsWith("#") || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(href)

    /** Whether [path] is safe to create inside a book: relative, no "..", no odd characters. */
    fun isValidNewPath(path: String): Boolean =
        path.isNotBlank() && !path.startsWith("/") && !path.endsWith("/") &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
            path.none { it < ' ' || it in "\\:*?\"<>|" }
}
