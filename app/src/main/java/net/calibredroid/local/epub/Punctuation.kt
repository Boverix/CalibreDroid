package net.calibredroid.local.epub

/**
 * "Smart" punctuation in (X)HTML text, like calibre's: curly quotes and apostrophes, dashes and
 * ellipses. Only text between tags changes; markup, attributes and the contents of
 * pre, code, kbd, samp, script, style and textarea are left exactly as they are.
 */
object Punctuation {
    private val skipped = setOf("pre", "code", "kbd", "samp", "script", "style", "textarea", "math", "svg")

    fun smarten(html: String): String {
        val out = StringBuilder(html.length)
        var i = 0
        var prev = ' ' // last character of text seen, across tags
        while (i < html.length) {
            val lt = html.indexOf('<', i)
            val textEnd = if (lt < 0) html.length else lt
            if (textEnd > i) {
                val text = html.substring(i, textEnd)
                out.append(smartenText(text, prev))
                prev = XmlText.plainText(text).lastOrNull() ?: if (text.isNotBlank()) prev else ' '
                if (text.lastOrNull()?.isWhitespace() == true) prev = ' '
            }
            if (lt < 0) break
            // Copy the markup unchanged.
            val end = markupEnd(html, lt)
            val tag = html.substring(lt, end)
            out.append(tag)
            i = end
            val name = Regex("^<([A-Za-z][A-Za-z0-9:-]*)").find(tag)?.groupValues?.get(1)?.substringAfter(':')?.lowercase()
            if (name != null && name in skipped && !tag.endsWith("/>")) {
                val close = Regex("</(?:[A-Za-z0-9-]+:)?$name\\s*>", RegexOption.IGNORE_CASE).find(html, i)
                val stop = close?.range?.last?.plus(1) ?: html.length
                out.append(html, i, stop)
                i = stop
            }
            if (name in BLOCKS) prev = ' '
        }
        return out.toString()
    }

    private val BLOCKS = setOf("p", "div", "br", "li", "h1", "h2", "h3", "h4", "h5", "h6", "td", "th", "blockquote", "body", "dt", "dd")

    private fun markupEnd(html: String, lt: Int): Int {
        fun after(token: String, from: Int) = html.indexOf(token, from).let { if (it < 0) html.length else it + token.length }
        return when {
            html.startsWith("<!--", lt) -> after("-->", lt + 4)
            html.startsWith("<![CDATA[", lt) -> after("]]>", lt + 9)
            html.startsWith("<?", lt) -> after("?>", lt + 2)
            else -> {
                // A tag: skip quoted attribute values, which may contain '>'.
                var j = lt + 1
                var quote: Char? = null
                while (j < html.length) {
                    val c = html[j]
                    if (quote != null) { if (c == quote) quote = null }
                    else if (c == '"' || c == '\'') quote = c
                    else if (c == '>') return j + 1
                    j++
                }
                html.length
            }
        }
    }

    /** [before] is the character preceding this text (from earlier text or a tag boundary). */
    internal fun smartenText(raw: String, before: Char = ' '): String {
        // Entities for quotes become characters so they can be curled; others stay as written.
        val text = raw.replace("&quot;", "\"").replace("&#34;", "\"").replace("&apos;", "'").replace("&#39;", "'")
            .replace(". . .", "…").replace("...", "…").replace("---", "—").replace("--", "—")
        val sb = StringBuilder(text.length)
        for ((k, c) in text.withIndex()) {
            val p = if (k == 0) before else text[k - 1]
            val n = text.getOrNull(k + 1) ?: ' '
            when (c) {
                '"' -> sb.append(if (opens(p)) '“' else '”')
                '\'' -> sb.append(
                    when {
                        p.isLetterOrDigit() && n.isLetter() -> '’' // it's, rock'n'roll
                        opens(p) && n.isDigit() && text.drop(k + 1).takeWhile { it.isDigit() }.length == 2 -> '’' // the '90s
                        opens(p) -> '‘'
                        else -> '’'
                    },
                )
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun opens(prev: Char) = prev.isWhitespace() || prev in "([{<—–-‘“/\u00A0"
}
