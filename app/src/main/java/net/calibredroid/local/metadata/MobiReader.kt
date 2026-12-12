package net.calibredroid.local.metadata

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset

/**
 * Reads metadata from MOBI / AZW / AZW3 (KF8) / PRC files: the Palm database
 * record table, the MOBI header in record 0 and its EXTH metadata block.
 */
object MobiReader {

    private const val EXTH_AUTHOR = 100
    private const val EXTH_PUBLISHER = 101
    private const val EXTH_DESCRIPTION = 103
    private const val EXTH_ISBN = 104
    private const val EXTH_SUBJECT = 105
    private const val EXTH_PUBDATE = 106
    private const val EXTH_COVER_OFFSET = 201
    private const val EXTH_THUMB_OFFSET = 202
    private const val EXTH_TITLE = 503
    private const val EXTH_LANGUAGE = 524
    private const val NO_IMAGE = 0xFFFFFFFFL

    fun read(file: File): ExtractedMetadata = RandomAccessFile(file, "r").use { raf ->
        val header = ByteArray(78)
        raf.readFully(header)
        val type = String(header, 60, 8, Charsets.ISO_8859_1)
        require(type == "BOOKMOBI" || type == "TEXtREAd") { "Not a MOBI file" }
        val count = ByteBuffer.wrap(header, 76, 2).short.toInt() and 0xFFFF
        require(count > 0) { "Empty MOBI file" }
        val offsets = LongArray(count + 1)
        val table = ByteArray(count * 8)
        raf.readFully(table)
        val tb = ByteBuffer.wrap(table)
        for (i in 0 until count) offsets[i] = tb.getInt(i * 8).toLong() and 0xFFFFFFFFL
        offsets[count] = raf.length()

        fun record(i: Int): ByteArray {
            val start = offsets[i]
            val end = offsets.drop(i + 1).firstOrNull { it > start } ?: raf.length()
            require(end - start in 0..50_000_000) { "Bad record size" }
            raf.seek(start)
            return ByteArray((end - start).toInt()).also { raf.readFully(it) }
        }

        val r0 = record(0)
        if (r0.size < 24 || String(r0, 16, 4, Charsets.ISO_8859_1) != "MOBI") {
            return@use ExtractedMetadata() // plain PalmDOC: no metadata beyond the name
        }
        val b = ByteBuffer.wrap(r0)
        val mobiHeaderLength = b.getInt(20)
        val charset = if (b.getInt(28) == 65001) Charsets.UTF_8 else Charset.forName("windows-1252")
        val fullNameOffset = b.getInt(84)
        val fullNameLength = b.getInt(88)
        val firstImage = if (r0.size >= 112) b.getInt(108).toLong() and 0xFFFFFFFFL else NO_IMAGE
        val hasExth = r0.size >= 132 && (b.getInt(128) and 0x40) != 0

        val exth = HashMap<Int, MutableList<ByteArray>>()
        val exthStart = 16 + mobiHeaderLength
        if (hasExth && exthStart + 12 <= r0.size && String(r0, exthStart, 4, Charsets.ISO_8859_1) == "EXTH") {
            val n = b.getInt(exthStart + 8)
            var p = exthStart + 12
            repeat(n) {
                if (p + 8 > r0.size) return@repeat
                val recType = b.getInt(p)
                val len = b.getInt(p + 4)
                if (len < 8 || p + len > r0.size) return@repeat
                exth.getOrPut(recType) { mutableListOf() } += r0.copyOfRange(p + 8, p + len)
                p += len
            }
        }
        fun str(t: Int) = exth[t]?.map { String(it, charset).trim() }?.filter { it.isNotEmpty() }.orEmpty()
        fun int(t: Int) = exth[t]?.firstOrNull()?.takeIf { it.size >= 4 }?.let { ByteBuffer.wrap(it).int.toLong() and 0xFFFFFFFFL }

        val fullName = if (fullNameOffset > 0 && fullNameLength > 0 && fullNameOffset + fullNameLength <= r0.size)
            String(r0, fullNameOffset, fullNameLength, charset).trim() else null

        val coverIndex = (int(EXTH_COVER_OFFSET) ?: int(EXTH_THUMB_OFFSET))
            ?.takeIf { it != NO_IMAGE && firstImage != NO_IMAGE }
            ?.let { firstImage + it }
            ?.takeIf { it in 1 until count.toLong() }
        val cover = coverIndex?.let { record(it.toInt()) }?.takeIf { looksLikeImage(it) }

        ExtractedMetadata(
            title = str(EXTH_TITLE).firstOrNull() ?: fullName?.takeIf { it.isNotEmpty() },
            // EXTH authors are often "Last, First"; keep them as they are
            authors = str(EXTH_AUTHOR).flatMap { it.split(" & ", ";") }.map { it.trim() }.filter { it.isNotEmpty() },
            tags = str(EXTH_SUBJECT).flatMap { it.split(";") }.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            comments = str(EXTH_DESCRIPTION).firstOrNull(),
            publisher = str(EXTH_PUBLISHER).firstOrNull(),
            pubdate = str(EXTH_PUBDATE).firstOrNull(),
            languages = str(EXTH_LANGUAGE),
            identifiers = str(EXTH_ISBN).firstOrNull()?.let { mapOf("isbn" to it) }.orEmpty(),
            cover = cover,
        )
    }

    private fun looksLikeImage(b: ByteArray) = b.size > 8 && (
        (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) ||               // JPEG
            (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) ||        // PNG
            (b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte()))      // GIF
}
