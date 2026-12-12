package net.calibredroid.platform

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.calibredroid.local.LocalLibrary
import net.calibredroid.server.ContentServer
import net.calibredroid.server.ServerConfig
import net.calibredroid.server.StaticFiles
import net.calibredroid.local.fts.FullTextIndex
import net.calibredroid.server.TlsIdentityStore
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class ServerState(
    val running: Boolean = false,
    val starting: Boolean = false,
    /** e.g. http://192.168.1.20:8080/ */
    val urls: List<String> = emptyList(),
    val requiresLogin: Boolean = false,
    /** Uploads and KOReader progress sync are allowed. */
    val allowChanges: Boolean = false,
    /** SHA-256 fingerprint of the HTTPS certificate, when serving HTTPS. */
    val certificateFingerprint: String? = null,
    val error: String? = null,
)

/** Starts and stops the built-in content server (inside [ServerService]) and reports its state. */
class ServerController(
    private val context: Context,
    private val library: LocalLibrary,
    val settings: ShareSettingsStore,
    /** Full-text search for browsers and OPDS clients, when available. */
    private val fts: FullTextIndex? = null,
) {
    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    private var server: ContentServer? = null

    /**
     * Starting and stopping the server (making a certificate, binding and closing sockets,
     * waiting for connection threads) happen on this one thread, in the order asked,
     * never on the main thread.
     */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "content-server").apply { isDaemon = true }
    }

    /** Runs [block] on the server's own thread, after any start or stop asked for before. */
    internal fun onServerThread(block: () -> Unit) {
        worker.execute(block)
    }

    /** foliate-js and the reader's interface, from the APK's assets/reader folder. */
    private val readerFiles = StaticFiles { path ->
        try { context.assets.open("reader/$path") } catch (e: java.io.IOException) { null }
    }

    /** The self-signed HTTPS certificate, kept in app storage. */
    private val tls = TlsIdentityStore(File(context.filesDir, "tls"))

    /** Fingerprint of the current HTTPS certificate (made on first use), to show before starting. */
    fun certificateFingerprint(): String? = tls.load()?.sha256Fingerprint

    /** Makes a new certificate (e.g. for a new address); devices that trusted the old one must accept it again. */
    fun newCertificate(): String = tls.regenerate(localAddresses()).sha256Fingerprint

    fun start(config: ServerConfig) {
        settings.save(config)
        _state.value = ServerState(starting = true)
        ContextCompat.startForegroundService(context, Intent(context, ServerService::class.java))
    }

    fun stop() {
        context.stopService(Intent(context, ServerService::class.java))
    }

    /** Called by the service, on the server's thread (see [onServerThread]). */
    internal fun startServer(): ServerState {
        val config = settings.load()
        // Making a new key can take a while: do it before taking the lock, so nothing waits on it.
        val identity = if (config.https) tls.getOrCreate(localAddresses()) else null
        val s = ContentServer(library, config, tls = identity, readerFiles = readerFiles, fts = fts)
        synchronized(this) {
            server?.stop()
            server = null
            try {
                s.start(SOCKET_READ_TIMEOUT_MS, true)
            } catch (e: java.io.IOException) {
                val message = if (e is java.net.BindException) "Port ${config.port} is already in use" else (e.message ?: "Could not start the server")
                _state.value = ServerState(error = message)
                throw e
            }
            server = s
        }
        return ServerState(
            running = true,
            urls = localUrls(s.listeningPort, https = identity != null),
            requiresLogin = config.requiresLogin,
            allowChanges = config.allowChanges,
            certificateFingerprint = identity?.sha256Fingerprint,
        )
            .also { _state.value = it }
    }

    /** Called by the service, on the server's thread (see [onServerThread]). */
    @Synchronized
    internal fun stopServer() {
        server?.stop()
        server = null
        if (_state.value.error == null) _state.value = ServerState()
    }

    companion object {
        private const val SOCKET_READ_TIMEOUT_MS = 60_000

        /** http(s)://<address>:<port>/ for each IPv4 address on Wi-Fi, Ethernet or hotspot. */
        fun localUrls(port: Int, https: Boolean = false): List<String> =
            localAddresses().map { "${if (https) "https" else "http"}://$it:$port/" }

        /** The phone's private IPv4 addresses (Wi-Fi, Ethernet, hotspot). */
        fun localAddresses(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress }
                .mapNotNull { it.hostAddress }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }
}
