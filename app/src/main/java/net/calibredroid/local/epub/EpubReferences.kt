package net.calibredroid.local.epub

/**
 * Finds and rewrites references between the book's files: href/src-like attributes in markup
 * (XHTML, SVG, NCX) and url(...)/@import in CSS (also inside style attributes and <style>).
 */
object EpubReferences {
    enum class Kind { MARKUP, CSS }

    fun kindOf(path: String, mediaType: String? = null): Kind? {
        val mt = mediaType ?: EpubBook.mediaTypeFor(path)
        return when {
            mt == "text/css" -> Kind.CSS
            mt == "application/xhtml+xml" || mt == "text/html" || mt == "image/svg+xml" ||
                mt == "application/x-dtbncx+xml" || mt == "application/smil+xml" -> Kind.MARKUP
            else -> null
        }
    }

    private val tag = Regex("<[A-Za-z][^>]*>")
    private val attr = Regex("(\\s(?:xlink:)?(?:href|src|poster|data|altimg)\\s*=\\s*)(\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
    private val cssUrl = Regex("url\\(\\s*(?:\"([^\"]*)\"|'([^']*)'|([^)\\s\"']*))\\s*\\)", RegexOption.IGNORE_CASE)
    private val cssImport = Regex("@import\\s+(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)

    /**
     * Calls [f] with every reference in [text]; where it returns a new href, the reference is
     * replaced (quoting kept). External references (http:, #fragment-only...) are not passed.
     */
    fun rewrite(text: String, kind: Kind, f: (String) -> String?): String {
        fun repl(value: String): String? = if (value.isBlank() || EpubPaths.isExternal(value)) null else f(value)
        var out = text
        if (kind == Kind.MARKUP) {
            out = tag.replace(out) { t ->
                attr.replace(t.value) { m ->
                    val doubleQuoted = m.groupValues[2].startsWith("\"")
                    val raw = if (doubleQuoted) m.groupValues[3] else m.groupValues[4]
                    val new = repl(decode(raw)) ?: return@replace m.value
                    val q = if (doubleQuoted) '"' else '\''
                    m.groupValues[1] + q + XmlText.escape(new, attribute = true) + q
                }
            }
        }
        out = cssUrl.replace(out) { m ->
            val (dq, sq, bare) = m.destructured
            val value = dq.ifEmpty { sq.ifEmpty { bare } }
            val new = repl(value) ?: return@replace m.value
            when {
                dq.isNotEmpty() -> "url(\"$new\")"
                sq.isNotEmpty() -> "url('$new')"
                else -> "url($new)"
            }
        }
        out = cssImport.replace(out) { m ->
            val (dq, sq) = m.destructured
            val new = repl(dq.ifEmpty { sq }) ?: return@replace m.value
            if (dq.isNotEmpty()) "@import \"$new\"" else "@import '$new'"
        }
        return out
    }

    /** Decodes the XML entities an attribute value may hold (&amp; and numeric references). */
    private fun decode(v: String): String = if ('&' !in v) v else
        Regex("&(amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+);").replace(v) { m ->
            when (val e = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                else -> (if (e.startsWith("#x")) e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull())
                    ?.let { String(Character.toChars(it)) } ?: m.value
            }
        }

    /** Every internal reference in [text], resolved to paths in the book (fragments dropped). */
    fun targets(text: String, kind: Kind, fromFile: String): Set<String> {
        val out = HashSet<String>()
        rewrite(text, kind) { href ->
            EpubPaths.resolve(EpubPaths.dir(fromFile), href.substringBefore('#'))?.let { out += it }
            null
        }
        return out
    }

    /** The files that refer to [path] (OPF manifest aside). */
    fun referrers(book: EpubBook, path: String): List<String> = book.paths.filter { p ->
        val kind = kindOf(p) ?: return@filter false
        p != path && path in targets(book.text(p) ?: "", kind, p)
    }

    /**
     * Updates every reference after files moved: [moves] maps old paths to new ones. Each text
     * file's references are resolved from where it was and written relative to where it is now.
     */
    fun updateAfterMoves(book: EpubBook, moves: Map<String, String>) {
        val back = moves.entries.associate { (o, n) -> n to o }
        for (p in book.paths) {
            val kind = kindOf(p) ?: continue
            val oldPath = back[p] ?: p
            val oldDir = EpubPaths.dir(oldPath)
            val newDir = EpubPaths.dir(p)
            val text = book.text(p) ?: continue
            val updated = rewrite(text, kind) { href ->
                val frag = href.substringAfter('#', "")
                val target = EpubPaths.resolve(oldDir, href.substringBefore('#')) ?: return@rewrite null
                val newTarget = moves[target] ?: target
                if (newTarget == target && newDir == oldDir) return@rewrite null
                EpubPaths.relative(newDir, newTarget) + if (frag.isEmpty()) "" else "#$frag"
            }
            if (updated != text) book.putText(p, updated)
        }
    }
}
