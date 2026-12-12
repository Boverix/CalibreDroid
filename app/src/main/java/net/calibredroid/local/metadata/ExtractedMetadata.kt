package net.calibredroid.local.metadata

/** Metadata read from an e-book file. Everything is optional. */
data class ExtractedMetadata(
    val title: String? = null,
    val authors: List<String> = emptyList(),
    val series: String? = null,
    val seriesIndex: Double? = null,
    val tags: List<String> = emptyList(),
    /** HTML or plain text */
    val comments: String? = null,
    val publisher: String? = null,
    /** ISO date or year, as found in the file */
    val pubdate: String? = null,
    val languages: List<String> = emptyList(),
    /** 0..5 */
    val rating: Double? = null,
    val identifiers: Map<String, String> = emptyMap(),
    val cover: ByteArray? = null,
) {
    /** Values from [this] win; gaps are filled from [other]. */
    fun orElse(other: ExtractedMetadata) = ExtractedMetadata(
        title = title ?: other.title,
        authors = authors.ifEmpty { other.authors },
        series = series ?: other.series,
        seriesIndex = seriesIndex ?: other.seriesIndex,
        tags = tags.ifEmpty { other.tags },
        comments = comments ?: other.comments,
        publisher = publisher ?: other.publisher,
        pubdate = pubdate ?: other.pubdate,
        languages = languages.ifEmpty { other.languages },
        rating = rating ?: other.rating,
        identifiers = other.identifiers + identifiers,
        cover = cover ?: other.cover,
    )

}
