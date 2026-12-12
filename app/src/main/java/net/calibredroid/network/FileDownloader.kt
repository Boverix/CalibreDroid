package net.calibredroid.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Streams a URL into [target] through a "<name>.part" file that is renamed on
 * success. On failure or cancellation the partial file is always deleted, and
 * cancellation aborts the HTTP call at once instead of waiting for the next
 * blocking read to return.
 */
object FileDownloader {

    const val PARTIAL_SUFFIX = ".part"

    suspend fun download(
        client: OkHttpClient,
        url: HttpUrl,
        target: File,
        errorMessage: (httpCode: Int) -> String = { "HTTP $it" },
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + PARTIAL_SUFFIX)
        val call = client.newCall(Request.Builder().url(url).build())
        try {
            coroutineScope {
                // Cancelling this coroutine cancels the OkHttp call, which makes a
                // read blocked on the socket throw immediately.
                val canceller = launch { try { awaitCancellation() } finally { call.cancel() } }
                try {
                    call.execute().use { response ->
                        if (!response.isSuccessful) throw IOException(errorMessage(response.code))
                        val body = response.body ?: throw IOException("Empty response")
                        val total = body.contentLength()
                        body.byteStream().use { input ->
                            tmp.outputStream().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    output.write(buffer, 0, n)
                                    done += n
                                    onProgress(if (total > 0) done.toFloat() / total else -1f)
                                }
                            }
                        }
                    }
                } finally {
                    canceller.cancel()
                }
            }
            if (!tmp.renameTo(target)) throw IOException("Could not save ${target.name}")
            target
        } catch (e: Throwable) {
            tmp.delete()
            // If we were cancelled, the aborted call surfaces as IOException("Canceled"):
            // rethrow it as the cancellation it really is.
            ensureActive()
            throw e
        }
    }

    /** Deletes leftovers of downloads interrupted by the app being killed. Returns how many were removed. */
    fun deleteStalePartials(dir: File): Int =
        dir.walkBottomUp()
            .filter { it.isFile && it.name.endsWith(PARTIAL_SUFFIX) }
            .count { it.delete() }
}
