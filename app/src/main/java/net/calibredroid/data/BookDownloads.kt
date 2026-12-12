package net.calibredroid.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.calibredroid.network.FileDownloader
import java.io.File

data class DownloadKey(val libraryId: String, val bookId: Int, val format: String)

sealed interface DownloadResult {
    val key: DownloadKey
    data class Finished(override val key: DownloadKey, val file: File) : DownloadResult
    data class Failed(override val key: DownloadKey, val message: String) : DownloadResult
}

/**
 * Runs book downloads in an app-wide scope, so a download keeps going when the
 * user leaves the book page (whose ViewModel is then cleared). Screens observe
 * [progress] and [results] for the books they show.
 *
 * Downloads live as long as the app process. If Android kills the process the
 * download is lost, and its partial file is removed the next time the app starts.
 */
class BookDownloads(
    private val scope: CoroutineScope,
    /** Directory to clear of partial files left by an earlier, killed process. */
    staleDir: File? = null,
) {
    private val _progress = MutableStateFlow<Map<DownloadKey, Float>>(emptyMap())
    /** Running downloads -> progress 0..1, or -1 when the size is unknown. */
    val progress: StateFlow<Map<DownloadKey, Float>> = _progress.asStateFlow()

    private val _results = MutableSharedFlow<DownloadResult>(extraBufferCapacity = 16)
    /** Finished and failed downloads. Cancelled ones just disappear from [progress]. */
    val results: SharedFlow<DownloadResult> = _results.asSharedFlow()

    private val lock = Any()
    private val jobs = HashMap<DownloadKey, Job>()

    // Downloads wait for this so the startup cleanup cannot delete a new download's .part file.
    private val cleanup: Job? = staleDir?.let { dir ->
        scope.launch(Dispatchers.IO) { FileDownloader.deleteStalePartials(dir) }
    }

    /** Starts a download unless the same one is already running. Returns false if it was. */
    fun start(repository: LibraryRepository, book: Book, key: DownloadKey): Boolean {
        synchronized(lock) {
            if (key in jobs) return false
            _progress.update { it + (key to -1f) }
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val result = try {
                    cleanup?.join()
                    val file = repository.download(key.libraryId, book, key.format) { p ->
                        _progress.update { if (key in it) it + (key to p) else it }
                    }
                    DownloadResult.Finished(key, file)
                } catch (e: CancellationException) {
                    finish(key)
                    throw e
                } catch (e: Exception) {
                    DownloadResult.Failed(key, e.message ?: e.javaClass.simpleName)
                }
                finish(key)
                _results.emit(result)
            }
            jobs[key] = job
            job.start()
            return true
        }
    }

    fun cancel(key: DownloadKey) {
        synchronized(lock) { jobs[key] }?.cancel()
    }

    private fun finish(key: DownloadKey) {
        synchronized(lock) {
            jobs.remove(key)
            _progress.update { it - key }
        }
    }
}
