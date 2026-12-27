package net.jejer.hipda.data.threadlist

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Disk cache of the first forum-list page so app startup shows the latest threads immediately. */
@Singleton
class ThreadListPreviewCache @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val rootDir = File(context.cacheDir, CACHE_DIR_NAME)

    fun key(query: ThreadListQuery, uid: String?, forumServer: String): String = sha256(
        "${uid ?: "guest"}\n$forumServer\n${query.fid}\n${query.sortByPostTime}\n${query.typeId.orEmpty()}\n1",
    )

    fun get(key: String): String? {
        val file = File(rootDir, "$key.html")
        if (!file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun put(key: String, html: String) {
        if (html.isBlank()) return
        if (!rootDir.exists() && !rootDir.mkdirs()) return
        val file = File(rootDir, "$key.html")
        val temp = File(rootDir, "${key}.${WRITE_SEQ.incrementAndGet()}.tmp")
        runCatching {
            temp.writeText(html, Charsets.UTF_8)
            if (!temp.renameTo(file)) temp.delete()
        }.onFailure { temp.delete() }
        trim()
    }

    private fun trim() {
        val files = rootDir.listFiles { f -> f.isFile && f.extension == "html" }?.toList().orEmpty()
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_FILES)
            .forEach { it.delete() }
    }

    companion object {
        const val STARTUP_PREVIEW_LIMIT: Int = 16
        private const val CACHE_DIR_NAME = "thread_list_cache"
        private const val MAX_FILES = 16
        private val WRITE_SEQ = AtomicLong(0L)

        private fun sha256(raw: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                digest.forEach { b -> append(HEX[(b.toInt() ushr 4) and 0xF]); append(HEX[b.toInt() and 0xF]) }
            }
        }
        private const val HEX = "0123456789abcdef"
    }
}
