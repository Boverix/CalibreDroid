package net.calibredroid.local.metadata

import net.calibredroid.local.BookFormats
import net.calibredroid.local.ImageTools
import java.io.File

/** Picks the reader for a file's format and falls back to the file name for anything missing. */
class MetadataExtractor(private val images: ImageTools) {

    /** Never throws for a damaged file: it then returns what the file name gives. */
    fun extract(file: File, originalName: String): ExtractedMetadata {
        val fromName = FilenameParser.parse(originalName)
        val fromFile = try {
            when (BookFormats.extensionOf(originalName)) {
                "epub", "kepub" -> EpubReader.read(file)
                "mobi", "azw", "azw3", "prc" -> MobiReader.read(file)
                "fb2" -> Fb2Reader.read(file)
                "pdf" -> ExtractedMetadata(cover = images.renderPdfCover(file))
                else -> ExtractedMetadata()
            }
        } catch (e: Exception) {
            ExtractedMetadata()
        }
        return fromFile.orElse(fromName)
    }
}
