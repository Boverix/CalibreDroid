package net.calibredroid

import android.content.Context
import coil.ImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import net.calibredroid.data.BookDownloads
import net.calibredroid.data.CalibreRepository
import net.calibredroid.data.LibraryRepository
import net.calibredroid.data.LibrarySource
import net.calibredroid.data.ServerSettings
import net.calibredroid.data.SettingsStore
import net.calibredroid.local.LocalBookImporter
import net.calibredroid.local.LocalLibrary
import net.calibredroid.local.LocalLibraryRepository
import net.calibredroid.local.calibre.LocalCalibreLibraryImporter
import net.calibredroid.local.fts.FullTextIndex
import net.calibredroid.local.fts.FullTextIndexer
import net.calibredroid.platform.AndroidFtsDatabase
import net.calibredroid.network.CalibreUrls
import net.calibredroid.platform.AndroidImageTools
import net.calibredroid.platform.KeystoreCipher
import net.calibredroid.platform.ServerController
import net.calibredroid.platform.ShareSettingsStore
import java.io.File

/** Minimal manual dependency container. */
class AppContainer(private val context: Context) {
    /** Lives as long as the process: work here outlives any screen. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Encrypts the saved passwords with a key in the Android Keystore. */
    private val secrets = KeystoreCipher()

    val settingsStore = SettingsStore(context, secrets)

    // ---- The library on this phone, and the server that shares it ----

    val localLibrary = LocalLibrary(File(context.filesDir, "library"), AndroidImageTools())
    private val localRepository = LocalLibraryRepository(localLibrary)
    val importer = LocalBookImporter(localLibrary)
    val calibreImporter = LocalCalibreLibraryImporter(localLibrary)

    /** Full-text search of the books' contents (calibre's full-text-search.db), indexed in the background. */
    // Creating it does no I/O: the database is opened by the indexer, on a background thread.
    val fullTextIndex: FullTextIndex? =
        FullTextIndex(localLibrary, AndroidFtsDatabase(File(localLibrary.root, FullTextIndex.FILE_NAME)))

    init {
        fullTextIndex?.let { FullTextIndexer(it, localLibrary.changes).start(appScope) }
    }

    val server = ServerController(context, localLibrary, ShareSettingsStore(context, secrets), fullTextIndex)

    /** Loads local cover files. */
    private val localImageLoader = ImageLoader.Builder(context).crossfade(true).build()

    // ---- A remote calibre server (optional) ----

    /** Downloads from a remote server; they outlive the book page. */
    val downloads = BookDownloads(appScope, staleDir = File(context.filesDir, "books"))

    private var cachedKey: ServerSettings? = null
    private var cached: CalibreRepository? = null

    @Synchronized
    private fun remoteRepository(): CalibreRepository? {
        val s = settingsStore.settings.value
        val key = s.copy(libraryId = null, source = LibrarySource.REMOTE)
        if (key != cachedKey) {
            cachedKey = key
            cached = CalibreUrls.normalizeBaseUrl(s.url)?.let {
                CalibreRepository(context, it, s.username, s.password, s.certificatePin)
            }
        }
        return cached
    }

    /** The library the screens show: this phone's, or the configured calibre server's. */
    fun repository(): LibraryRepository? = when (settingsStore.settings.value.source) {
        LibrarySource.LOCAL -> localRepository
        LibrarySource.REMOTE -> remoteRepository()
    }

    /** Loader for covers of the current library (the remote one sends login credentials). */
    fun imageLoader(): ImageLoader = when (val r = repository()) {
        is CalibreRepository -> r.imageLoader
        else -> localImageLoader
    }
}
