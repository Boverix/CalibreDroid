package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml
import org.w3c.dom.Attr
import org.w3c.dom.CDATASection
import org.w3c.dom.Comment
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.ProcessingInstruction
import org.w3c.dom.Text

/**
 * XML for the book's own files. Parsing never loads DTDs: the DOCTYPE is dropped and the
 * HTML named entities XHTML files commonly use (&nbsp; ...) become numeric references.
 * Writing uses a small serializer that keeps prefixes as written, the same on Android and the JVM.
 */
object XmlText {
    private val doctype = Regex("<!DOCTYPE[^>\\[]*(\\[[^\\]]*\\])?\\s*>", RegexOption.IGNORE_CASE)
    private val entity = Regex("&([A-Za-z][A-Za-z0-9]*);")

    /** Parses XML or XHTML text; throws with the parser's message (line and column) if malformed. */
    fun parse(text: String): Document = Xml.parse(prepare(text).byteInputStream(Charsets.UTF_8))

    /** Null if well-formed, else the parser's message. */
    fun problem(text: String): String? = try {
        parse(text); null
    } catch (e: Exception) {
        e.message ?: e.javaClass.simpleName
    }

    internal fun prepare(text: String): String =
        doctype.replace(text.removePrefix("\uFEFF"), "").replace(entity) { m ->
            val name = m.groupValues[1]
            if (name in XML_ENTITIES) m.value else HTML_ENTITIES[name]?.let { "&#$it;" } ?: "&amp;$name;"
        }

    fun write(doc: Document): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        val children = doc.childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n is Element) writeNode(n, this, emptyMap()) else if (n is Comment || n is ProcessingInstruction) { writeNode(n, this, emptyMap()); append('\n') }
        }
        if (!endsWith("\n")) append('\n')
    }

    private const val XML_NS = "http://www.w3.org/XML/1998/namespace"

    /**
     * Writes [n]. [scope] maps prefixes ("" for the default) to namespaces declared by ancestors.
     * Declarations are written where elements or attributes need them, whether or not the
     * parser kept the original xmlns attributes (Android's does not always).
     */
    private fun writeNode(n: Node, out: StringBuilder, scope: Map<String, String>) {
        when (n) {
            is Element -> {
                val declared = scope.toMutableMap()
                val decls = LinkedHashMap<String, String>() // prefix -> uri, written on this element
                val plain = ArrayList<Attr>()
                val attrs = n.attributes
                for (i in 0 until attrs.length) {
                    val a = attrs.item(i) as Attr
                    when {
                        a.nodeName == "xmlns" -> decls[""] = a.value
                        a.nodeName.startsWith("xmlns:") -> decls[a.nodeName.substring(6)] = a.value
                        else -> plain += a
                    }
                }
                fun need(prefix: String, uri: String?) {
                    if (prefix == "xml") return
                    val have = decls[prefix] ?: declared[prefix]
                    if ((uri ?: "") != (have ?: "")) decls[prefix] = uri ?: ""
                }
                need(n.prefix ?: "", n.namespaceURI)
                for (a in plain) if (a.prefix != null && a.namespaceURI != XML_NS) need(a.prefix, a.namespaceURI)
                declared.putAll(decls)

                out.append('<').append(n.nodeName)
                for ((prefix, uri) in decls) {
                    out.append(if (prefix.isEmpty()) " xmlns" else " xmlns:$prefix").append("=\"").append(escape(uri, attribute = true)).append('"')
                }
                for (a in plain) out.append(' ').append(a.nodeName).append("=\"").append(escape(a.value, attribute = true)).append('"')
                if (!n.hasChildNodes()) {
                    out.append("/>")
                } else {
                    out.append('>')
                    val c = n.childNodes
                    for (i in 0 until c.length) writeNode(c.item(i), out, declared)
                    out.append("</").append(n.nodeName).append('>')
                }
            }
            is CDATASection -> out.append("<![CDATA[").append(n.data).append("]]>")
            is Text -> out.append(escape(n.data, attribute = false))
            is Comment -> out.append("<!--").append(n.data).append("-->")
            is ProcessingInstruction -> out.append("<?").append(n.target).append(' ').append(n.data).append("?>")
        }
    }

    fun escape(s: String, attribute: Boolean): String {
        val sb = StringBuilder(s.length)
        for (ch in s) when (ch) {
            '&' -> sb.append("&amp;")
            '<' -> sb.append("&lt;")
            '>' -> sb.append("&gt;")
            '"' -> if (attribute) sb.append("&quot;") else sb.append(ch)
            '\n' -> if (attribute) sb.append("&#10;") else sb.append(ch)
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    /** Text with markup removed and entities decoded, whitespace collapsed (for titles). */
    fun plainText(html: String): String {
        val noTags = html.replace(Regex("<[^>]*>"), " ")
        val decoded = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z][A-Za-z0-9]*);").replace(noTags) { m ->
            val v = m.groupValues[1]
            when {
                v.startsWith("#x") -> v.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                v.startsWith("#") -> v.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                else -> XML_ENTITY_CHARS[v] ?: HTML_ENTITIES[v]?.let { String(Character.toChars(it)) } ?: m.value
            }
        }
        return decoded.replace(Regex("\\s+"), " ").trim()
    }

    private val XML_ENTITIES = setOf("amp", "lt", "gt", "quot", "apos")
    private val XML_ENTITY_CHARS = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

    /** The HTML entities seen in e-books (Latin-1 plus common punctuation and symbols). */
    private val HTML_ENTITIES: Map<String, Int> = buildMap {
        val latin1 = "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 " +
            "acute micro para middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring " +
            "AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times " +
            "Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave " +
            "eacute ecirc euml igrave iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave " +
            "uacute ucirc uuml yacute thorn yuml"
        latin1.split(' ').forEachIndexed { i, name -> put(name, 160 + i) }
        putAll(mapOf(
            "OElig" to 338, "oelig" to 339, "Scaron" to 352, "scaron" to 353, "Yuml" to 376, "fnof" to 402, "circ" to 710,
            "tilde" to 732, "ensp" to 8194, "emsp" to 8195, "thinsp" to 8201, "zwnj" to 8204, "zwj" to 8205, "lrm" to 8206,
            "rlm" to 8207, "ndash" to 8211, "mdash" to 8212, "lsquo" to 8216, "rsquo" to 8217, "sbquo" to 8218,
            "ldquo" to 8220, "rdquo" to 8221, "bdquo" to 8222, "dagger" to 8224, "Dagger" to 8225, "bull" to 8226,
            "hellip" to 8230, "permil" to 8240, "prime" to 8242, "Prime" to 8243, "lsaquo" to 8249, "rsaquo" to 8250,
            "oline" to 8254, "euro" to 8364, "trade" to 8482, "larr" to 8592, "uarr" to 8593, "rarr" to 8594,
            "darr" to 8595, "harr" to 8596, "minus" to 8722, "infin" to 8734, "ne" to 8800, "le" to 8804, "ge" to 8805,
            "alpha" to 945, "beta" to 946, "gamma" to 947, "delta" to 948, "pi" to 960, "sigma" to 963, "omega" to 969,
        ))
    }
}
