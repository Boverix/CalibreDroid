package net.calibredroid.local

import java.text.Normalizer

class SearchSyntaxException(message: String) : IllegalArgumentException(message)

/**
 * A subset of calibre's search language, evaluated in memory like calibre's own cache:
 *
 *   dune                          words in title, authors, series, tags or publisher
 *   "the left hand"               a phrase
 *   author:asimov  tags:sf        a field (title, author[s], tag[s], series, publisher,
 *                                 language[s], format[s], comments, identifiers, rating,
 *                                 pubdate, date, id)
 *   title:"=Dune"                 exact match;  title:~^du  regular expression
 *   series:true / series:false    field has a value / is empty
 *   rating:>=4  pubdate:<1990     comparisons (rating 0-5, dates as YYYY[-MM[-DD]])
 *   a and b, a b, a or b, not a, ( ... )
 *
 * Text matching ignores case and accents.
 */
object LibrarySearch {

    fun interface Matcher { fun matches(r: LocalBookRecord): Boolean }

    private val TEXT_FIELDS = mapOf(
        "title" to "title", "author" to "authors", "authors" to "authors", "tag" to "tags", "tags" to "tags",
        "series" to "series", "publisher" to "publisher", "language" to "languages", "languages" to "languages",
        "format" to "formats", "formats" to "formats", "comments" to "comments", "identifier" to "identifiers",
        "identifiers" to "identifiers", "isbn" to "isbn",
    )
    private val NUMBER_FIELDS = setOf("rating", "id", "series_index")
    private val DATE_FIELDS = mapOf("pubdate" to "pubdate", "date" to "timestamp", "timestamp" to "timestamp")
    private val DEFAULT_FIELDS = listOf("title", "authors", "series", "tags", "publisher")

    fun compile(query: String): Matcher {
        val tokens = tokenize(query)
        if (tokens.isEmpty()) return Matcher { true }
        val p = Parser(tokens)
        val m = p.parseOr()
        if (!p.atEnd()) throw SearchSyntaxException("Unexpected \"${p.peek()}\"")
        return m
    }

    // ---- Sorting ---------------------------------------------------------

    /** Sort keys accepted by the content server and the app (calibre names). */
    fun comparator(sort: String, ascending: Boolean): Comparator<LocalBookRecord> {
        val base: Comparator<LocalBookRecord> = when (sort.lowercase()) {
            "title", "sort" -> compareBy(String.CASE_INSENSITIVE_ORDER) { titleSort(it.title) }
            "authors", "author_sort", "author" -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.authors.joinToString(" & ") { a -> authorSort(a) } }
            "timestamp", "date" -> compareBy { it.timestamp }
            "pubdate" -> compareBy(nullsFirst()) { it.pubdate }
            "rating" -> compareBy { it.rating ?: 0.0 }
            "last_modified" -> compareBy { it.lastModified }
            "series" -> compareBy<LocalBookRecord, String?>(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.series }
                .thenBy { it.seriesIndex ?: 0.0 }
            "id" -> compareBy { it.id }
            "size" -> compareBy { it.formats.values.sumOf { f -> f.size } }
            else -> throw SearchSyntaxException("$sort is not a valid sort field")
        }
        val ordered = if (ascending) base else base.reversed()
        return ordered.thenBy { it.id }
    }

    private val ARTICLES = Regex("^(the|a|an)\\s+", RegexOption.IGNORE_CASE)

    /** "The Hobbit" -> "Hobbit, The" (calibre's default title sort). */
    fun titleSort(title: String): String {
        val m = ARTICLES.find(title) ?: return title
        return title.substring(m.range.last + 1) + ", " + m.value.trim()
    }

    /** "Isaac Asimov" -> "Asimov, Isaac" (calibre's default author sort). */
    fun authorSort(author: String): String {
        if (author.contains(',')) return author
        val parts = author.trim().split(Regex("\\s+"))
        if (parts.size < 2) return author
        return parts.last() + ", " + parts.dropLast(1).joinToString(" ")
    }

    fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    // ---- Tokenizer -------------------------------------------------------

    private sealed interface Token
    private data class Word(val text: String, val quoted: Boolean = false) : Token
    private data object LParen : Token
    private data object RParen : Token

    private fun tokenize(q: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        while (i < q.length) {
            val c = q[i]
            when {
                c.isWhitespace() -> i++
                c == '(' -> { out += LParen; i++ }
                c == ')' -> { out += RParen; i++ }
                else -> {
                    // A word, possibly field:"quoted value", possibly a whole "quoted phrase".
                    val sb = StringBuilder()
                    var quoted = false
                    while (i < q.length && !q[i].isWhitespace() && q[i] != '(' && q[i] != ')') {
                        if (q[i] == '"') {
                            quoted = true
                            i++
                            while (i < q.length && q[i] != '"') {
                                if (q[i] == '\\' && i + 1 < q.length) i++
                                sb.append(q[i]); i++
                            }
                            if (i >= q.length) throw SearchSyntaxException("Missing closing quote")
                            i++
                        } else {
                            sb.append(q[i]); i++
                        }
                    }
                    out += Word(sb.toString(), quoted)
                }
            }
        }
        return out
    }

    // ---- Parser ----------------------------------------------------------

    private class Parser(val tokens: List<Token>) {
        var pos = 0
        fun atEnd() = pos >= tokens.size
        fun peek(): Any? = tokens.getOrNull(pos)?.let { if (it is Word) it.text else if (it is LParen) "(" else ")" }
        private fun isKeyword(k: String) = (tokens.getOrNull(pos) as? Word)?.let { !it.quoted && it.text.equals(k, true) } == true

        fun parseOr(): Matcher {
            var left = parseAnd()
            while (isKeyword("or")) {
                pos++
                val l = left; val r = parseAnd()
                left = Matcher { l.matches(it) || r.matches(it) }
            }
            return left
        }

        fun parseAnd(): Matcher {
            var left = parseNot()
            while (!atEnd() && tokens[pos] != RParen && !isKeyword("or")) {
                if (isKeyword("and")) pos++
                val l = left; val r = parseNot()
                left = Matcher { l.matches(it) && r.matches(it) }
            }
            return left
        }

        fun parseNot(): Matcher {
            if (isKeyword("not")) {
                pos++
                val inner = parseNot()
                return Matcher { !inner.matches(it) }
            }
            return parseAtom()
        }

        fun parseAtom(): Matcher {
            val t = tokens.getOrNull(pos) ?: throw SearchSyntaxException("Search ends too early")
            pos++
            return when (t) {
                LParen -> {
                    val m = parseOr()
                    if (tokens.getOrNull(pos) != RParen) throw SearchSyntaxException("Missing )")
                    pos++
                    m
                }
                RParen -> throw SearchSyntaxException("Unexpected )")
                is Word -> term(t)
            }
        }
    }

    // ---- Terms -----------------------------------------------------------

    private fun term(w: Word): Matcher {
        val colon = w.text.indexOf(':')
        val field = if (colon > 0) w.text.substring(0, colon).lowercase() else null
        if (field == null || (field !in TEXT_FIELDS && field !in NUMBER_FIELDS && field !in DATE_FIELDS)) {
            // Not a known field ("Star Wars: Episode"): search the whole word as text.
            val m = textMatcher(w.text)
            return Matcher { r -> DEFAULT_FIELDS.any { f -> values(r, f).any(m) } }
        }
        val value = w.text.substring(colon + 1)
        return when (field) {
            in NUMBER_FIELDS -> numberMatcher(field, value)
            in DATE_FIELDS -> dateMatcher(DATE_FIELDS.getValue(field), value)
            else -> {
                val f = TEXT_FIELDS.getValue(field)
                when (value.lowercase()) {
                    "true" -> Matcher { r -> values(r, f).isNotEmpty() }
                    "false" -> Matcher { r -> values(r, f).isEmpty() }
                    else -> { val m = textMatcher(value); Matcher { r -> values(r, f).any(m) } }
                }
            }
        }
    }

    private fun textMatcher(v: String): (String) -> Boolean = when {
        v.startsWith("=") -> { val t = fold(v.substring(1)); { s -> fold(s) == t } }
        v.startsWith("~") -> {
            val re = try { Regex(v.substring(1), RegexOption.IGNORE_CASE) } catch (e: Exception) {
                throw SearchSyntaxException("Invalid regular expression")
            }
            { s -> re.containsMatchIn(s) }
        }
        else -> { val t = fold(v); { s -> fold(s).contains(t) } }
    }

    private fun values(r: LocalBookRecord, field: String): List<String> = when (field) {
        "title" -> listOf(r.title)
        "authors" -> r.authors
        "tags" -> r.tags
        "series" -> listOfNotNull(r.series)
        "publisher" -> listOfNotNull(r.publisher)
        "languages" -> r.languages
        "formats" -> r.formats.keys.toList()
        "comments" -> listOfNotNull(r.comments)
        "identifiers" -> r.identifiers.map { (k, v) -> "$k:$v" }
        "isbn" -> listOfNotNull(r.identifiers["isbn"])
        else -> emptyList()
    }

    private val COMPARISON = Regex("^(>=|<=|!=|>|<|=)?(.*)$")

    private fun numberMatcher(field: String, raw: String): Matcher {
        val (op, num) = COMPARISON.find(raw)!!.destructured
        if (num.equals("true", true)) return Matcher { r -> (number(r, field) ?: 0.0) > 0 }
        if (num.equals("false", true)) return Matcher { r -> (number(r, field) ?: 0.0) == 0.0 }
        val target = num.toDoubleOrNull() ?: throw SearchSyntaxException("\"$num\" is not a number")
        return Matcher { r -> compare(op, number(r, field) ?: 0.0, target) }
    }

    private fun number(r: LocalBookRecord, field: String): Double? = when (field) {
        "rating" -> r.rating
        "id" -> r.id.toDouble()
        "series_index" -> r.seriesIndex
        else -> null
    }

    private fun dateMatcher(field: String, raw: String): Matcher {
        val (op, v) = COMPARISON.find(raw)!!.destructured
        if (v.equals("true", true)) return Matcher { r -> date(r, field) != null }
        if (v.equals("false", true)) return Matcher { r -> date(r, field) == null }
        if (!Regex("^\\d{4}(-\\d{2}(-\\d{2})?)?$").matches(v)) throw SearchSyntaxException("Dates look like 2020 or 2020-05-31")
        // Compare on the precision given: pubdate:2001 means "in 2001".
        return Matcher { r ->
            val d = date(r, field)?.take(v.length) ?: return@Matcher false
            compare(op, d.compareTo(v).toDouble(), 0.0)
        }
    }

    private fun date(r: LocalBookRecord, field: String) = when (field) {
        "pubdate" -> r.pubdate
        "timestamp" -> r.timestamp
        else -> null
    }

    private fun compare(op: String, a: Double, b: Double) = when (op) {
        ">" -> a > b
        "<" -> a < b
        ">=" -> a >= b
        "<=" -> a <= b
        "!=" -> a != b
        else -> a == b
    }
}
