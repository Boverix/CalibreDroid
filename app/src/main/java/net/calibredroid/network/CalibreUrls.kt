package net.calibredroid.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Builds URLs for the binary endpoints (`/get/...`) of the content server. */
class CalibreUrls(private val base: HttpUrl) {

    fun thumbnail(libraryId: String, bookId: Int, width: Int = 300, height: Int = 400): String =
        get("thumb", bookId, libraryId).newBuilder()
            .addQueryParameter("sz", "${width}x$height")
            .build().toString()

    fun cover(libraryId: String, bookId: Int): String = get("cover", bookId, libraryId).toString()

    fun format(libraryId: String, bookId: Int, format: String): HttpUrl =
        get(format.lowercase(), bookId, libraryId)

    private fun get(what: String, bookId: Int, libraryId: String): HttpUrl =
        base.newBuilder()
            .addPathSegment("get")
            .addPathSegment(what)
            .addPathSegment(bookId.toString())
            .addPathSegment(libraryId)
            .build()

    companion object {
        /**
         * Turns what the user typed ("192.168.1.42:8080", "https://host/calibre")
         * into a base URL ending in "/", or null if it is not a usable URL.
         */
        fun normalizeBaseUrl(input: String): HttpUrl? {
            var s = input.trim()
            if (s.isEmpty()) return null
            if (!s.contains("://")) s = "http://$s"
            if (!s.endsWith("/")) s = "$s/"
            val url = s.toHttpUrlOrNull() ?: return null
            // Drop any query/fragment the user may have pasted from a browser.
            return url.newBuilder().query(null).fragment(null).build()
        }
    }
}
