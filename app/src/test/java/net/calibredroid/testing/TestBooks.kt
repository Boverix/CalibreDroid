package net.calibredroid.testing

import net.calibredroid.local.ImageTools
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Image tools that keep bytes as they are (no Android Bitmap on the JVM). */
class FakeImageTools : ImageTools {
    val pdfCover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 9, 9, 9, 9, 9, 9, 9, 9)
    var conversions = 0
    override fun toJpeg(image: ByteArray, maxWidth: Int, maxHeight: Int): ByteArray {
        conversions++
        return image + "@${maxWidth}x$maxHeight".toByteArray()
    }
    override fun renderPdfCover(pdf: File) = pdfCover
}

/** Small but valid e-book files for tests. */
object TestBooks {
    val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5, 6, 7, 8)

    fun epub(
        title: String = "Foundation",
        authors: List<String> = listOf("Isaac Asimov"),
        series: String? = "Foundation",
        seriesIndex: String? = "1",
        tags: List<String> = listOf("Science Fiction"),
        description: String? = "<p>Psychohistory &amp; the fall of an empire.</p>",
        cover: ByteArray? = JPEG,
        epub3Cover: Boolean = false,
    ): ByteArray = zip(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """<?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>""".toByteArray(),
        "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                <dc:title>${x(title)}</dc:title>
                ${authors.joinToString("") { "<dc:creator opf:role=\"aut\">${x(it)}</dc:creator>" }}
                <dc:creator opf:role="ill">Some Illustrator</dc:creator>
                ${tags.joinToString("") { "<dc:subject>${x(it)}</dc:subject>" }}
                ${description?.let { "<dc:description>${x(it)}</dc:description>" } ?: ""}
                <dc:publisher>Gnome Press</dc:publisher>
                <dc:date>1951-05-01</dc:date>
                <dc:language>en</dc:language>
                <dc:identifier id="uid">urn:uuid:1234</dc:identifier>
                <dc:identifier opf:scheme="ISBN">9780553293357</dc:identifier>
                ${series?.let { "<meta name=\"calibre:series\" content=\"${x(it)}\"/>" } ?: ""}
                ${seriesIndex?.let { "<meta name=\"calibre:series_index\" content=\"$it\"/>" } ?: ""}
                <meta name="calibre:rating" content="8"/>
                ${if (cover != null && !epub3Cover) "<meta name=\"cover\" content=\"cov\"/>" else ""}
              </metadata>
              <manifest>
                <item id="text" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                ${if (cover != null) "<item id=\"cov\" href=\"../images/my%20cover.jpg\" media-type=\"image/jpeg\"${if (epub3Cover) " properties=\"cover-image\"" else ""}/>" else ""}
              </manifest>
              <spine><itemref idref="text"/></spine>
            </package>""".toByteArray(),
        "OEBPS/text/ch1.xhtml" to "<html><body><p>Hi</p></body></html>".toByteArray(),
        *(if (cover != null) arrayOf("images/my cover.jpg" to cover) else emptyArray()),
    )

    fun fb2(): ByteArray = """<?xml version="1.0" encoding="utf-8"?>
        <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
          <description>
            <title-info>
              <genre>sf</genre><genre>adventure</genre>
              <author><first-name>Arkady</first-name><last-name>Strugatsky</last-name></author>
              <author><first-name>Boris</first-name><last-name>Strugatsky</last-name></author>
              <book-title>Roadside Picnic</book-title>
              <annotation><p>The Zone.</p><p>Stalkers &amp; artifacts.</p></annotation>
              <lang>ru</lang>
              <sequence name="Noon Universe" number="3"/>
              <coverpage><image l:href="#cover.jpg"/></coverpage>
            </title-info>
            <publish-info><publisher>Macmillan</publisher><year>1977</year><isbn>978-0-02-615170-0</isbn></publish-info>
          </description>
          <body><section><p>Text</p></section></body>
          <binary id="cover.jpg" content-type="image/jpeg">${Base64.getEncoder().encodeToString(JPEG)}</binary>
        </FictionBook>""".toByteArray()

    /** A minimal MOBI: PDB header, record 0 with MOBI + EXTH headers, a text record and a cover image record. */
    fun mobi(title: String = "Kindred", author: String = "Octavia E. Butler"): ByteArray {
        val exthRecords = listOf(
            100 to author.toByteArray(), 101 to "Doubleday".toByteArray(), 105 to "Fiction; Classics".toByteArray(),
            503 to title.toByteArray(), 524 to "en".toByteArray(), 201 to int(0),
        )
        val exthBody = ByteArrayOutputStream().apply {
            exthRecords.forEach { (t, d) -> write(int(t)); write(int(8 + d.size)); write(d) }
        }.toByteArray()
        val exth = "EXTH".toByteArray() + int(12 + exthBody.size) + int(exthRecords.size) + exthBody
        val mobiHeaderLength = 232
        val fullName = "Wrong Full Name".toByteArray()
        val r0 = ByteBuffer.allocate(16 + mobiHeaderLength + exth.size + fullName.size)
        r0.position(16); r0.put("MOBI".toByteArray()); r0.putInt(mobiHeaderLength)
        r0.putInt(24, 2); r0.putInt(28, 65001)
        r0.putInt(84, 16 + mobiHeaderLength + exth.size); r0.putInt(88, fullName.size)
        r0.putInt(108, 2) // first image record
        r0.putInt(128, 0x40) // has EXTH
        r0.position(16 + mobiHeaderLength); r0.put(exth); r0.put(fullName)
        val records = listOf(r0.array(), "text".toByteArray(), JPEG)

        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(78)
        header.put("test".toByteArray()); header.position(60); header.put("BOOKMOBI".toByteArray())
        header.putShort(76, records.size.toShort())
        out.write(header.array())
        var offset = 78 + records.size * 8 + 2
        records.forEachIndexed { i, r -> out.write(int(offset)); out.write(int(i * 2)); offset += r.size }
        out.write(byteArrayOf(0, 0))
        records.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun int(v: Int) = ByteBuffer.allocate(4).putInt(v).array()

    private fun x(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private const val FIXED_TIME = 1_600_000_000_000L

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        // A fixed time, so the same entries always give the same bytes.
        ZipOutputStream(bytes).use { z -> entries.forEach { (n, d) -> z.putNextEntry(ZipEntry(n).apply { time = FIXED_TIME }); z.write(d); z.closeEntry() } }
        return bytes.toByteArray()
    }
}
