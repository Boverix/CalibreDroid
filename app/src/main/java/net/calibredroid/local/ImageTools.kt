package net.calibredroid.local

import java.io.File

/** Image work that needs the platform (Android Bitmap, PdfRenderer). Tests use a pass-through fake. */
interface ImageTools {
    /** Re-encodes [image] as JPEG fitting inside maxWidth x maxHeight; null if it cannot be decoded. */
    fun toJpeg(image: ByteArray, maxWidth: Int, maxHeight: Int): ByteArray?

    /** Renders the first page of a PDF as a JPEG cover, or null. */
    fun renderPdfCover(pdf: File): ByteArray? = null
}
