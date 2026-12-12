package net.calibredroid.server

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.calibredroid.data.CalibreJson
import java.io.File

/** A reading position synced by KOReader (its progress sync protocol). */
@Serializable
data class KoSyncProgress(
    val document: String,
    val progress: String,
    val percentage: Double,
    val device: String,
    @SerialName("device_id") val deviceId: String? = null,
    val timestamp: Long,
)

@Serializable
private data class KoSyncData(val positions: Map<String, KoSyncProgress> = emptyMap())

/**
 * Stores KOReader reading positions per user and document (KOReader's checksum of the
 * book file), in a JSON file, like calibre keeps them in its user database. At most
 * [maxDocuments] positions are kept; the oldest are dropped first.
 */
class KoSyncStore(private val file: File, private val maxDocuments: Int = 10_000) {
    private val lock = Any()
    @Volatile private var data: KoSyncData? = null

    private fun key(user: String, document: String) = "$user\u0000$document"

    private fun load(): KoSyncData = data ?: synchronized(lock) {
        data ?: (try {
            if (file.isFile) CalibreJson.decodeFromString(KoSyncData.serializer(), file.readText()) else KoSyncData()
        } catch (e: Exception) {
            KoSyncData() // Reading positions are not worth failing over.
        }).also { data = it }
    }

    fun get(user: String, document: String): KoSyncProgress? = load().positions[key(user, document)]

    fun put(user: String, p: KoSyncProgress) = synchronized(lock) {
        var positions = load().positions + (key(user, p.document) to p)
        if (positions.size > maxDocuments) {
            positions = positions.entries.sortedByDescending { it.value.timestamp }.take(maxDocuments).associate { it.key to it.value }
        }
        val updated = KoSyncData(positions)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(CalibreJson.encodeToString(KoSyncData.serializer(), updated))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        data = updated
    }
}
