package net.calibredroid.local.epub

import net.calibredroid.local.metadata.Xml.attr
import net.calibredroid.local.metadata.Xml.child
import net.calibredroid.local.metadata.Xml.children
import java.io.IOException

/** A file in the book, as the editor lists it. */
data class BookFile(
    val path: String,
    val mediaType: String,
    val size: Int,
    val group: Group,
    /** Position in the reading order, for text in the spine. */
    val spineIndex: Int? = null,
    val editable: Boolean,
    /** Package, container, nav and NCX: they cannot be renamed or deleted here. */
    val protected: Boolean,
) {
    enum class Group(val label: String) { TEXT("Text"), STYLES("Styles"), IMAGES("Images"), FONTS("Fonts"), OTHER("Other") }
    val name get() = path.substringAfterLast('/')
}

/** The operations of the book editor, on an [EpubBook] in memory. */
object EpubEditor {
    /** Text files the editor opens. */
    fun isText(path: String, mediaType: String): Boolean =
        mediaType.startsWith("text/") || mediaType.endsWith("+xml") || mediaType == "application/xml" ||
            mediaType == "application/x-dtbncx+xml" || mediaType == "application/javascript" ||
            path.endsWith(".opf") || path.endsWith(".xml") || path.endsWith(".ncx")

    fun files(book: EpubBook): List<BookFile> {
        val items = book.manifest().associateBy { it.path }
        val spine = book.spine()
        val protected = setOfNotNull(book.opfPath, EpubBook.CONTAINER, EpubBook.MIMETYPE, EpubToc.navPath(book), EpubToc.ncxPath(book))
        return book.paths.map { path ->
            val item = items[path]
            val mt = item?.mediaType ?: when {
                path.endsWith(".opf") -> "application/oebps-package+xml"
                path == EpubBook.MIMETYPE -> "text/plain"
                else -> EpubBook.mediaTypeFor(path).let { if (it == "application/octet-stream" && path.endsWith(".xml")) "application/xml" else it }
            }
            val group = when {
                item?.isHtml == true || mt == "application/xhtml+xml" -> BookFile.Group.TEXT
                mt == "text/css" -> BookFile.Group.STYLES
                mt.startsWith("image/") -> BookFile.Group.IMAGES
                item?.isFont == true || mt.startsWith("font/") -> BookFile.Group.FONTS
                else -> BookFile.Group.OTHER
            }
            BookFile(
                path = path, mediaType = mt, size = book.bytes(path)?.size ?: 0, group = group,
                spineIndex = spine.indexOf(path).takeIf { it >= 0 },
                editable = isText(path, mt) && path != EpubBook.MIMETYPE,
                protected = path in protected,
            )
        }.sortedWith(compareBy<BookFile>({ it.group.ordinal }, { it.spineIndex ?: Int.MAX_VALUE }, { it.path }))
    }

    /**
     * Saves [text] as the content of [path]. XML files (XHTML, OPF, NCX, SVG) must be well formed:
     * otherwise nothing is saved and the parser's message is returned. Null means saved.
     */
    fun save(book: EpubBook, path: String, text: String): String? {
        val mt = book.manifest().firstOrNull { it.path == path }?.mediaType ?: EpubBook.mediaTypeFor(path)
        val xml = mt.endsWith("xml") || mt == "application/xhtml+xml" || path.endsWith(".opf") || path.endsWith(".ncx") || path.endsWith(".xml")
        if (xml) XmlText.problem(text)?.let { return it }
        if (path == book.opfPath) book.replaceOpf(text) else book.putText(path, text)
        return null
    }

    /**
     * Renames (moves) a file, updating the manifest and every reference to it in the book's
     * text, stylesheets, navigation and NCX. Returns how many files had references updated.
     */
    fun rename(book: EpubBook, from: String, to: String): Int {
        if (from == to) return 0
        if (from == book.opfPath || from == EpubBook.CONTAINER || from == EpubBook.MIMETYPE) throw IOException("This file cannot be renamed")
        if (!EpubPaths.isValidNewPath(to)) throw IOException("Not a valid file name: $to")
        if (to in book) throw IOException("${to.substringAfterLast('/')} already exists")
        if (from !in book) throw IOException("No such file: $from")
        val before = book.paths.associateWith { book.bytes(it)!! }
        book.move(from, to)
        book.manifestElementFor(from)?.let { item ->
            item.setAttribute("href", EpubPaths.relative(book.opfDir, to))
            val ext = to.substringAfterLast('.', "")
            if (ext != from.substringAfterLast('.', "")) item.setAttribute("media-type", EpubBook.mediaTypeFor(to).takeIf { it != "application/octet-stream" } ?: item.attr("media-type").orEmpty())
            book.opfChanged()
        }
        book.pkg.child("guide")?.children("reference")?.forEach { ref ->
            val href = ref.attr("href") ?: return@forEach
            if (EpubPaths.resolve(book.opfDir, href.substringBefore('#')) == from) {
                val frag = href.substringAfter('#', "")
                ref.setAttribute("href", EpubPaths.relative(book.opfDir, to) + if (frag.isEmpty()) "" else "#$frag")
                book.opfChanged()
            }
        }
        EpubReferences.updateAfterMoves(book, mapOf(from to to))
        return book.paths.count { p -> p != to && before[p] != null && !before[p]!!.contentEquals(book.bytes(p)!!) } +
            if (!before[from]!!.contentEquals(book.bytes(to)!!)) 1 else 0
    }

    /**
     * Deletes a file and its manifest entry, spine entries and cover reference. References to it
     * in other files are left as they are: [EpubReferences.referrers] lists them beforehand.
     */
    fun delete(book: EpubBook, path: String) {
        if (path == book.opfPath || path == EpubBook.CONTAINER || path == EpubBook.MIMETYPE) throw IOException("This file cannot be deleted")
        val item = book.manifestElementFor(path)
        val id = item?.attr("id")
        item?.parentNode?.removeChild(item)
        if (id != null) {
            book.pkg.child("spine")?.children("itemref")?.filter { it.attr("idref") == id }?.forEach { it.parentNode.removeChild(it) }
            book.metadata.children("meta").filter { it.attr("name") == "cover" && it.attr("content") == id }.forEach { it.parentNode.removeChild(it) }
            if (book.pkg.child("spine")?.attr("toc") == id) book.pkg.child("spine")?.removeAttribute("toc")
        }
        book.pkg.child("guide")?.children("reference")
            ?.filter { r -> r.attr("href")?.let { EpubPaths.resolve(book.opfDir, it.substringBefore('#')) } == path }
            ?.forEach { it.parentNode.removeChild(it) }
        book.opfChanged()
        book.remove(path)
    }
}
