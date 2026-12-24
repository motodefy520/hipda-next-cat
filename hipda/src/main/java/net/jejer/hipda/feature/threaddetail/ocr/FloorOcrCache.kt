package net.jejer.hipda.feature.threaddetail.ocr

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CachedOcrEntry(
    val original: String,
    val translation: String? = null,
    val translationUnavailable: Boolean = false,
    val updatedAt: Long = 0L,
)

/** Persistent, bounded LRU cache of OCR results keyed by canonical image URL. */
internal class FloorOcrCache(private val cacheFile: File) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }
    private var entries: LinkedHashMap<String, CachedOcrEntry> = load()

    fun get(key: String): CachedOcrEntry? = synchronized(lock) {
        val value = entries.remove(key) ?: return@synchronized null
        entries[key] = value
        value
    }

    fun put(key: String, entry: CachedOcrEntry) {
        synchronized(lock) {
            entries.remove(key)
            entries[key] = entry
            while (entries.size > MAX_ENTRIES) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
            saveLocked()
        }
    }

    private fun load(): LinkedHashMap<String, CachedOcrEntry> {
        if (!cacheFile.isFile) return LinkedHashMap()
        return runCatching {
            val parsed = json.decodeFromString<Map<String, CachedOcrEntry>>(cacheFile.readText(Charsets.UTF_8))
            LinkedHashMap<String, CachedOcrEntry>().apply {
                parsed.entries.sortedBy { it.value.updatedAt }.takeLast(MAX_ENTRIES).forEach { (k, v) -> put(k, v) }
            }
        }.getOrDefault(LinkedHashMap())
    }

    private fun saveLocked() {
        val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
        runCatching {
            val snapshot: Map<String, CachedOcrEntry> = entries.toMap()
            tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
            if (cacheFile.exists()) cacheFile.delete()
            tmp.renameTo(cacheFile)
        }
    }

    companion object {
        private const val MAX_ENTRIES = 600

        fun keyFor(imageUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(imageUrl.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }
}
