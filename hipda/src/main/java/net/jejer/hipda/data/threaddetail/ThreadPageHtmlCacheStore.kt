package net.jejer.hipda.data.threaddetail

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Pure-JVM disk cache for decoded thread detail HTML pages.
 *
 * Files are grouped by numeric `tid`, so invalidating a thread after a write operation
 * is a single directory delete. Cache keys include the acting account uid and forum
 * server, preventing guest/logged-in and cross-account content leakage.
 */
class ThreadPageHtmlCacheStore(
    private val rootDir: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxThreads: Int = DEFAULT_MAX_LRU_THREADS,
) {
    data class Entry(
        val html: String,
        val finalUrl: String,
        val savedAtMs: Long,
    )

    /** Last prefetch/access time per tid, persisted so LRU survives process restarts. */
    private val prefetchedAt = LinkedHashMap<String, Long>()
    private val indexFile: File get() = File(rootDir, LRU_INDEX_NAME)

    init {
        loadLruIndex()
    }

    fun key(uid: String?, forumServer: String, relativePath: String): String =
        sha256("${uid ?: GUEST_UID}\n$forumServer\n$relativePath")

    @Synchronized
    fun get(tid: String, key: String): Entry? {
        val file = entryFile(tid, key)
        if (!file.isFile) return null
        val entry = try {
            parseEntry(file.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
        if (entry == null) file.delete()
        else touch(tid, maxOf(entry.savedAtMs, prefetchedAt[tid] ?: 0L))
        return entry
    }

    @Synchronized
    fun put(
        tid: String,
        key: String,
        html: String,
        finalUrl: String,
        savedAtMs: Long,
    ) {
        if (html.isBlank()) return
        val dir = threadDir(tid)
        if (!dir.exists() && !dir.mkdirs()) return
        val file = entryFile(tid, key)
        val temp = File(dir, "${file.name}.${WRITE_SEQ.incrementAndGet()}.tmp")
        try {
            temp.writeText("$savedAtMs\t$finalUrl\n$html", Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                temp.delete()
            }
        } catch (_: Exception) {
            temp.delete()
        }
        touch(tid, savedAtMs)
        trim()
        trimLruThreads()
    }

    /** Records the prefetch/access timestamp of [tid] for LRU eviction. */
    @Synchronized
    fun markPrefetched(tid: String, nowMs: Long) {
        touch(tid, nowMs)
        trimLruThreads()
    }

    @Synchronized
    fun lruTrackedThreadCount(): Int = prefetchedAt.size

    @Synchronized
    fun oldestPrefetchedTid(): String? = prefetchedAt.entries.minByOrNull { it.value }?.key

    @Synchronized
    fun invalidateThread(tid: String) {
        deleteRecursively(threadDir(tid))
        prefetchedAt.remove(tid)
        saveLruIndex()
    }

    @Synchronized
    fun invalidateAll() {
        deleteRecursively(rootDir)
        prefetchedAt.clear()
    }

    /** Updates timestamp and moves [tid] to the most-recently-used end. */
    private fun touch(tid: String, nowMs: Long) {
        prefetchedAt.remove(tid)
        prefetchedAt[tid] = nowMs
        saveLruIndex()
    }

    /** Evicts the earliest prefetched thread directories once more than [maxThreads] are tracked. */
    private fun trimLruThreads() {
        if (maxThreads <= 0) return
        while (prefetchedAt.size > maxThreads) {
            val oldest = prefetchedAt.entries.minByOrNull { it.value } ?: break
            prefetchedAt.remove(oldest.key)
            deleteRecursively(threadDir(oldest.key))
        }
        saveLruIndex()
    }

    private fun loadLruIndex() {
        val file = indexFile
        if (!file.isFile) return
        runCatching {
            file.readLines(Charsets.UTF_8).forEach { line ->
                val parts = line.split('\t')
                if (parts.size == 2) {
                    val tid = parts[0].trim()
                    val at = parts[1].trim().toLongOrNull()
                    if (tid.isNotEmpty() && at != null && threadDir(tid).isDirectory) {
                        prefetchedAt[tid] = at
                    }
                }
            }
        }
    }

    private fun saveLruIndex() {
        runCatching {
            val content = buildString {
                for ((tid, at) in prefetchedAt) append(tid).append('\t').append(at).append('\n')
            }
            indexFile.writeText(content, Charsets.UTF_8)
        }
    }

    private fun parseEntry(raw: String): Entry? {
        val newline = raw.indexOf('\n')
        if (newline <= 0) return null
        val header = raw.substring(0, newline).split('\t')
        if (header.size != 2) return null
        val savedAtMs = header[0].toLongOrNull() ?: return null
        return Entry(html = raw.substring(newline + 1), finalUrl = header[1], savedAtMs = savedAtMs)
    }

    private fun threadDir(tid: String): File = File(rootDir, "tid_$tid")

    private fun entryFile(tid: String, key: String): File = File(threadDir(tid), "$key.html")

    private fun trim() {
        if (maxEntries <= 0) return
        val files = rootDir.listFiles()?.flatMap { dir ->
            if (dir.isDirectory) dir.listFiles()?.toList().orEmpty() else emptyList()
        }.orEmpty()
        if (files.size <= maxEntries) return
        files.sortedBy { it.lastModified() }
            .take(max(0, files.size - maxEntries))
            .forEach { it.delete() }
    }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        val children = file.listFiles()
        if (children != null) {
            children.forEach(::deleteRecursively)
        }
        file.delete()
    }

    companion object {
        const val GUEST_UID: String = "guest"
        const val DEFAULT_MAX_ENTRIES: Int = 1024
        const val DEFAULT_MAX_LRU_THREADS: Int = 256
        const val LRU_INDEX_NAME: String = "lru_index.tsv"
        private val WRITE_SEQ = AtomicLong(0L)
        const val FRESH_TTL_MS: Long = 5L * 60L * 1000L
        const val STALE_TTL_MS: Long = 24L * 60L * 60L * 1000L
        const val FALLBACK_TTL_MS: Long = 7L * 24L * 60L * 60L * 1000L

        private fun sha256(raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                digest.forEach { byte ->
                    append(HEX[(byte.toInt() ushr 4) and 0xF])
                    append(HEX[byte.toInt() and 0xF])
                }
            }
        }

        private const val HEX = "0123456789abcdef"
    }
}
