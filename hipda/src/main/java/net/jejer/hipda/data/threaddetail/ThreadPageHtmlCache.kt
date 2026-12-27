package net.jejer.hipda.data.threaddetail

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Android-facing thread page HTML cache backed by [ThreadPageHtmlCacheStore]. */
@Singleton
class ThreadPageHtmlCache @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val store = ThreadPageHtmlCacheStore(File(context.cacheDir, CACHE_DIR_NAME))

    fun key(uid: String?, forumServer: String, relativePath: String): String =
        store.key(uid, forumServer, relativePath)

    fun get(tid: String, key: String): ThreadPageHtmlCacheStore.Entry? = store.get(tid, key)

    fun put(
        tid: String,
        key: String,
        html: String,
        finalUrl: String,
        savedAtMs: Long,
    ) = store.put(tid, key, html, finalUrl, savedAtMs)

    fun markPrefetched(tid: String, nowMs: Long) = store.markPrefetched(tid, nowMs)

    fun lruTrackedThreadCount(): Int = store.lruTrackedThreadCount()

    fun invalidateThread(tid: String) = store.invalidateThread(tid)

    companion object {
        const val CACHE_DIR_NAME = "thread_page_cache"
    }
}
