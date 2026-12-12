package net.calibredroid.local.epub

/** What the book's HTML uses: element names, classes and ids. */
data class UsedNames(val elements: Set<String>, val classes: Set<String>, val ids: Set<String>) {
    companion object {
        private val tag = Regex("<([A-Za-z][A-Za-z0-9:-]*)([^>]*)>")
        private val classAttr = Regex("\\bclass\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")
        private val idAttr = Regex("\\bid\\s*=\\s*(\"([^\"]*)\"|'([^']*)')")

        fun of(htmlFiles: Iterable<String>): UsedNames {
            val elements = HashSet<String>(); val classes = HashSet<String>(); val ids = HashSet<String>()
            for (html in htmlFiles) for (m in tag.findAll(html)) {
                elements += m.groupValues[1].substringAfter(':').lowercase()
                val attrs = m.groupValues[2]
                classAttr.find(attrs)?.let { c -> classes += (c.groupValues[2] + c.groupValues[3]).split(Regex("\\s+")).filter { it.isNotEmpty() } }
                idAttr.find(attrs)?.let { i -> ids += (i.groupValues[2] + i.groupValues[3]).trim() }
            }
            return UsedNames(elements, classes, ids)
        }
    }
}

/**
 * Removes CSS rules whose selectors cannot match anything in the book, like calibre's
 * "remove unused CSS". Conservative: a selector is dropped only if it names a class, id or
 * HTML element that appears nowhere in the book; anything it cannot judge is kept.
 * At-rules other than @media and @supports (@font-face, @page...) are kept as they are.
 */
object CssCleaner {
    /** [removedSelectors] counts every selector dropped, including those of removed rules. */
    data class Result(val css: String, val removedRules: Int, val removedSelectors: Int)

    fun clean(css: String, used: UsedNames): Result {
        var rules = 0
        var selectors = 0

        fun block(s: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                // Copy whitespace and comments between rules.
                val start = i
                while (i < s.length && (s[i].isWhitespace() || s.startsWith("/*", i))) {
                    i = if (s.startsWith("/*", i)) s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 } else i + 1
                }
                out.append(s, start, i)
                if (i >= s.length) break
                val stop = scan(s, i, "{;}")
                if (stop >= s.length || s[stop] == '}') { out.append(s, i, minOf(stop + 1, s.length)); i = stop + 1; continue }
                val prelude = s.substring(i, stop)
                if (s[stop] == ';') { out.append(s, i, stop + 1); i = stop + 1; continue } // @import, @charset
                val close = matching(s, stop)
                val body = s.substring(stop + 1, close)
                val p = prelude.trim()
                when {
                    p.startsWith("@media", true) || p.startsWith("@supports", true) -> {
                        val inner = block(body)
                        if (inner.isNotBlank()) out.append(prelude).append('{').append(inner).append('}') else rules++
                    }
                    p.startsWith("@") -> out.append(prelude).append('{').append(body).append('}')
                    else -> {
                        val parts = splitTop(prelude, ',')
                        val kept = parts.filter { mayMatch(it, used) }
                        selectors += parts.size - kept.size
                        if (kept.isEmpty()) {
                            rules++
                            // Drop the rule and the line break before it.
                            while (out.isNotEmpty() && out.last().let { it == ' ' || it == '\t' }) out.setLength(out.length - 1)
                            if (out.endsWith("\n")) out.setLength(out.length - 1)
                        } else {
                            val newPrelude = if (kept.size == parts.size) prelude else kept.joinToString(", ") { it.trim() } + " "
                            out.append(newPrelude).append('{').append(body).append('}')
                        }
                    }
                }
                i = close + 1
            }
            return out.toString()
        }

        val result = block(css)
        return Result(result, rules, selectors)
    }

    private val classRef = Regex("\\.(-?[_a-zA-Z][_a-zA-Z0-9-]*)")
    private val idRef = Regex("#(-?[_a-zA-Z][_a-zA-Z0-9-]*)")
    private val typeRef = Regex("(?:^|[\\s>+~(])([a-zA-Z][a-zA-Z0-9]*)")

    /** False only when [selector] names a class, id or element missing from the book. */
    internal fun mayMatch(selector: String, used: UsedNames): Boolean {
        if ('\\' in selector) return true // escapes: do not guess
        // Ignore what is inside :not(...), attribute selectors and strings.
        val s = selector.replace(Regex(":not\\([^)]*\\)"), "").replace(Regex("\\[[^\\]]*\\]"), "[]")
            .replace(Regex("::?[a-zA-Z-]+(\\([^)]*\\))?"), "")
        if (classRef.findAll(s).any { it.groupValues[1] !in used.classes }) return false
        if (idRef.findAll(s).any { it.groupValues[1] !in used.ids }) return false
        if (typeRef.findAll(s).any { m ->
                val name = m.groupValues[1].lowercase()
                name in HTML_ELEMENTS && name !in used.elements && name !in ALWAYS_PRESENT
            }) return false
        return true
    }

    private val ALWAYS_PRESENT = setOf("html", "body", "head")
    private val HTML_ELEMENTS = ("a abbr address article aside audio b bdi bdo blockquote body br button caption cite code col " +
        "colgroup dd del details dfn div dl dt em figcaption figure footer h1 h2 h3 h4 h5 h6 header hr html i img ins kbd " +
        "label legend li main mark nav ol p pre q rp rt ruby s samp section small span strong sub summary sup table tbody " +
        "td tfoot th thead tr u ul var video").split(' ').toSet()

    /** Index of the first character of [stops] at nesting level 0, outside strings and comments. */
    private fun scan(s: String, from: Int, stops: String): Int {
        var i = from
        var depth = 0
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("/*", i) -> { i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }; continue }
                c == '"' || c == '\'' -> { i = skipString(s, i); continue }
                c == '(' || c == '[' -> depth++
                c == ')' || c == ']' -> depth--
                depth <= 0 && c in stops -> return i
            }
            i++
        }
        return s.length
    }

    /** Index of the '}' closing the '{' at [open]. */
    private fun matching(s: String, open: Int): Int {
        var i = open + 1
        var depth = 1
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("/*", i) -> { i = s.indexOf("*/", i + 2).let { if (it < 0) s.length else it + 2 }; continue }
                c == '"' || c == '\'' -> { i = skipString(s, i); continue }
                c == '{' -> depth++
                c == '}' -> { depth--; if (depth == 0) return i }
            }
            i++
        }
        return s.length - 1
    }

    private fun skipString(s: String, at: Int): Int {
        val q = s[at]
        var i = at + 1
        while (i < s.length && s[i] != q) i += if (s[i] == '\\') 2 else 1
        return minOf(i + 1, s.length)
    }

    private fun splitTop(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        var i = 0
        var last = 0
        while (true) {
            val j = scan(s, i, sep.toString())
            out += s.substring(last, minOf(j, s.length))
            if (j >= s.length) break
            i = j + 1
            last = i
        }
        return out.filter { it.isNotBlank() }
    }
}
