package net.calibredroid.server

import net.calibredroid.local.LocalBookRecord
import java.io.InputStream

/** The reader's static files (foliate-js and its interface), from the app's assets folder "reader". */
fun interface StaticFiles {
    /** Opens [path] (relative, e.g. "foliate/view.js"), or returns null when there is no such file. */
    fun open(path: String): InputStream?
}

/** The in-browser reader page, built on foliate-js. */
internal object ReaderPage {
    /** Formats foliate-js can show, best first. PDF is opened by the browser itself. */
    val FORMATS = listOf("epub", "kepub", "azw3", "azw", "mobi", "fb2", "fbz", "cbz")

    fun readableFormat(formats: Collection<String>): String? = FORMATS.firstOrNull { it in formats }

    fun page(r: LocalBookRecord, format: String, libraryId: String, canSave: Boolean): String {
        val esc = HtmlIndex::esc
        val file = r.formats[format]
        val name = "book.$format"
        return buildString {
            append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            append("<title>${esc(r.title)}</title><link rel=\"stylesheet\" href=\"/reader-assets/reader.css\"></head>")
            append("<body data-book=\"${r.id}\" data-format=\"${esc(format)}\" data-library=\"${esc(libraryId)}\" ")
            append("data-src=\"/get/${esc(format)}/${r.id}/${esc(libraryId)}\" data-filename=\"${esc(name)}\" ")
            append("data-title=\"${esc(r.title)}\" data-can-save=\"$canSave\" data-size=\"${file?.size ?: 0}\">")
            append("<div id=\"bar\"><a href=\"/\" title=\"Back to the library\">&#8592;</a>")
            append("<button id=\"toc-button\" title=\"Contents\" hidden>&#9776;</button>")
            append("<span id=\"title\">${esc(r.title)}</span>")
            append("<button id=\"smaller\" title=\"Smaller text\">A&#8722;</button><button id=\"larger\" title=\"Larger text\">A+</button>")
            append("<button id=\"theme\" title=\"Light or dark pages\">Night</button>")
            append("<a href=\"/get/${esc(format)}/${r.id}/${esc(libraryId)}\" title=\"Download\">&#8681;</a></div>")
            append("<nav id=\"toc\"></nav><div id=\"msg\" hidden></div><div id=\"view\"></div>")
            append("<div id=\"foot\"><button id=\"prev\" title=\"Previous page\">&#8249;</button>")
            append("<input id=\"progress\" type=\"range\" min=\"0\" max=\"1\" step=\"any\" value=\"0\" aria-label=\"Position in the book\">")
            append("<span id=\"where\"></span><button id=\"next\" title=\"Next page\">&#8250;</button></div>")
            append("<noscript>The reader needs JavaScript. You can <a href=\"/get/${esc(format)}/${r.id}/${esc(libraryId)}\">download the book</a> instead.</noscript>")
            append("<script type=\"module\" src=\"/reader-assets/reader.js\"></script></body></html>")
        }
    }

    fun mimeType(path: String): String = when (path.substringAfterLast('.').lowercase()) {
        "js", "mjs" -> "text/javascript; charset=UTF-8"
        "css" -> "text/css; charset=UTF-8"
        "html" -> "text/html; charset=UTF-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "json" -> "application/json"
        else -> "application/octet-stream"
    }

    /** Only plain relative paths: no "..", no absolute paths, no odd characters. */
    fun isSafePath(path: String): Boolean =
        path.isNotEmpty() && path.length < 200 && Regex("[A-Za-z0-9_\\-]+(/[A-Za-z0-9_\\-]+)*\\.[a-z]+").matches(path)
}
