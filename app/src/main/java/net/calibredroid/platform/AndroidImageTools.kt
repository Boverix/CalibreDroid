package net.calibredroid.platform

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import net.calibredroid.local.ImageTools
import java.io.ByteArrayOutputStream
import java.io.File

/** Cover and thumbnail handling with Android's Bitmap and PdfRenderer. */
class AndroidImageTools : ImageTools {

    override fun toJpeg(image: ByteArray, maxWidth: Int, maxHeight: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Decode at the smallest power-of-two scale that still covers the target size.
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth && bounds.outHeight / (sample * 2) >= maxHeight) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(image, 0, image.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        return encode(fit(decoded, maxWidth, maxHeight))
    }

    override fun renderPdfCover(pdf: File): ByteArray? = try {
        ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { renderer ->
                if (renderer.pageCount == 0) return null
                renderer.openPage(0).use { page ->
                    val width = 800
                    val height = (width.toLong() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(1, 2400)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    Canvas(bitmap).drawColor(Color.WHITE) // PDF pages are transparent
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    encode(bitmap)
                }
            }
        }
    } catch (e: Exception) {
        null // encrypted or damaged PDF: no cover
    }

    private fun fit(src: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val scale = minOf(maxWidth.toFloat() / src.width, maxHeight.toFloat() / src.height, 1f)
        if (scale >= 1f) return src
        val out = Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
        if (out !== src) src.recycle()
        return out
    }

    private fun encode(b: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        // JPEG has no alpha: flatten transparent covers (PNG/GIF) onto white.
        val opaque = if (b.hasAlpha()) {
            Bitmap.createBitmap(b.width, b.height, Bitmap.Config.RGB_565).also { c ->
                Canvas(c).apply { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) }
            }
        } else b
        opaque.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (opaque !== b) opaque.recycle()
        b.recycle()
        return out.toByteArray()
    }
}
