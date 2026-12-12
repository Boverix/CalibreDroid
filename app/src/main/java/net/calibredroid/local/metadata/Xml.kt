package net.calibredroid.local.metadata

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Small DOM helpers usable on both Android and the JVM. Files are untrusted: no DTDs or external entities. */
internal object Xml {
    fun parse(input: InputStream): Document {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        // Android's parser rejects unknown features (and never resolves external entities); the JVM honours them.
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        )) {
            try { f.setFeature(feature, value) } catch (_: Exception) {}
        }
        try { f.isExpandEntityReferences = false } catch (_: Exception) {}
        return f.newDocumentBuilder().parse(input)
    }

    /** Element's local name without prefix, e.g. "dc:title" -> "title". */
    fun Node.local(): String = (localName ?: nodeName).substringAfter(':')

    fun Element.children(name: String? = null): List<Element> {
        val out = ArrayList<Element>()
        val nodes = childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && (name == null || n.local().equals(name, ignoreCase = true))) out += n
        }
        return out
    }

    fun Element.child(name: String): Element? = children(name).firstOrNull()

    /** All descendants with this local name, in document order. */
    fun Element.descendants(name: String): List<Element> {
        val out = ArrayList<Element>()
        fun walk(e: Element) {
            for (c in e.children()) {
                if (c.local().equals(name, ignoreCase = true)) out += c
                walk(c)
            }
        }
        walk(this)
        return out
    }

    fun Element.text(): String = textContent.orEmpty().replace(Regex("\\s+"), " ").trim()

    /** Attribute by local name, whatever its namespace prefix. */
    fun Element.attr(name: String): String? {
        val attrs = attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            if (a.local().equals(name, ignoreCase = true)) return a.nodeValue
        }
        return null
    }
}
