package net.jejer.hipda.data.threaddetail

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Serial background warm-up of thread page 1 into [ThreadPageHtmlCache].
 *
 * - Launch: first [ThreadWarmCacheSelection.INITIAL_LIMIT] non-sticky threads of the current list.
 * - While reading: waits for the opened thread's silent refresh to finish, then warms
 *   [ThreadWarmCacheSelection.AROUND_LIMIT] non-sticky threads before and after it.
 * - Threads already present in the page cache are skipped with zero network requests, even when
 *   their cached content is stale; stale pages are only refreshed when the user opens them.
 * - Runs on any network (Wi-Fi / mobile data / data saver), one request at a time with a small gap,
 *   so foreground taps and list scrolling never compete for bandwidth.
 */
@Singleton
class ThreadWarmCacheController internal constructor(
    private val threadDetailRepository: ThreadDetailRepository,
    private val pageHtmlCache: ThreadPageHtmlCache,
    private val clockMs: () -> Long,
) {
    @Inject
    constructor(
        threadDetailRepository: ThreadDetailRepository,
        pageHtmlCache: ThreadPageHtmlCache,
    ) : this(threadDetailRepository, pageHtmlCache, System::currentTimeMillis)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val queue = ArrayDeque<String>()
    private val queued = HashSet<String>()
    private val confirmedCached = HashSet<String>()
    private val retryAfter = HashMap<String, Long>()
    private var pausedUntilMs = 0L
    private var worker: Job? = null
    private var consecutiveFailures = 0
    @Volatile private var detailScrolling = false

    /** Called when the forum list first becomes visible after launch. */
    fun warmInitial(items: List<WarmCacheCandidate>) {
        enqueue(ThreadWarmCacheSelection.initialTids(items), delayFirst = true)
    }

    /**
     * Called when the user opens [currentTid]. Waits for the opened thread's background refresh
     * (bounded by [REFRESH_WAIT_TIMEOUT_MS]) before queueing the threads around it, so neighbour
     * warm-up never competes with refreshing the thread being read.
     */
    fun warmAround(items: List<WarmCacheCandidate>, currentTid: String) {
        val tids = ThreadWarmCacheSelection.aroundTids(items, currentTid)
        if (tids.isEmpty()) return
        scope.launch {
            // Give the detail loader a brief moment to register its in-flight refresh signal
            // before we await it, avoiding a race where warm-up starts concurrently.
            delay(REFRESH_SIGNAL_GRACE_MS)
            try {
                withTimeoutOrNull(REFRESH_WAIT_TIMEOUT_MS) {
                    threadDetailRepository.awaitBackgroundRefresh(currentTid)
                }
            } catch (_: Exception) {
                // Proceed with warm-up even if waiting was interrupted.
            }
            // Only warm neighbours while the third pane is idle (not scrolling).
            var waited = 0L
            while (detailScrolling && waited < DETAIL_IDLE_WAIT_TIMEOUT_MS) {
                delay(DETAIL_IDLE_POLL_MS)
                waited += DETAIL_IDLE_POLL_MS
            }
            if (!detailScrolling) enqueue(tids, delayFirst = false)
        }
    }

    /** Called when the detail pane starts/stops scrolling; scrolling cancels pending warm-ups. */
    fun setDetailScrolling(scrolling: Boolean) {
        detailScrolling = scrolling
        if (scrolling) {
            synchronized(lock) {
                queue.clear()
                queued.clear()
            }
        } else {
            synchronized(lock) { pausedUntilMs = 0L }
        }
    }

    /** Cancels pending warm-ups and forgets per-session state (e.g. account switch). */
    fun reset() {
        synchronized(lock) {
            queue.clear()
            queued.clear()
            confirmedCached.clear()
            retryAfter.clear()
            pausedUntilMs = 0L
            consecutiveFailures = 0
            worker?.cancel()
            worker = null
        }
    }

    internal fun queuedCount(): Int = synchronized(lock) { queue.size }

    private fun enqueue(tids: List<String>, delayFirst: Boolean) {
        if (tids.isEmpty()) return
        synchronized(lock) {
            val now = clockMs()
            if (now < pausedUntilMs) return
            var added = false
            for (tid in tids) {
                if (tid in queued || tid in confirmedCached) continue
                val until = retryAfter[tid] ?: 0L
                if (now < until) continue
                retryAfter.remove(tid)
                queue.addLast(tid)
                queued.add(tid)
                added = true
            }
            if (added && worker == null) {
                val job = scope.launch(start = CoroutineStart.LAZY) { runWorker(delayFirst) }
                worker = job
                job.start()
            }
        }
    }

    private suspend fun runWorker(delayFirst: Boolean) {
        val myJob = currentCoroutineContext()[Job]
        try {
            if (delayFirst) delay(FIRST_ITEM_DELAY_MS)
            while (true) {
                val tid = synchronized(lock) {
                    val next = queue.removeFirstOrNull()
                    if (next == null && worker === myJob) worker = null
                    next
                } ?: break
                var requested = false
                var shouldPause = false
                try {
                    if (threadDetailRepository.hasCachedFirstPage(tid)) {
                        synchronized(lock) {
                            queued.remove(tid)
                            confirmedCached.add(tid)
                        }
                        pageHtmlCache.markPrefetched(tid, clockMs())
                        continue
                    }
                    if (detailScrolling) {
                        synchronized(lock) { queued.remove(tid) }
                        break
                    }
                    requested = true
                    val warmed = threadDetailRepository.warmFirstPage(tid)
                    if (warmed) pageHtmlCache.markPrefetched(tid, clockMs())
                    shouldPause = recordResult(tid, warmed)
                } catch (e: CancellationException) {
                    synchronized(lock) { queued.remove(tid) }
                    throw e
                } catch (_: Exception) {
                    shouldPause = recordResult(tid, false)
                }
                if (shouldPause) break
                if (requested) delay(ITEM_GAP_MS)
            }
        } finally {
            synchronized(lock) {
                if (worker === myJob) worker = null
            }
        }
    }

    /** Records the outcome for [tid]; returns true when the current round should pause. */
    private fun recordResult(tid: String, success: Boolean): Boolean {
        synchronized(lock) {
            queued.remove(tid)
            if (success) {
                confirmedCached.add(tid)
                consecutiveFailures = 0
                return false
            }
            retryAfter[tid] = clockMs() + FAILED_RETRY_COOLDOWN_MS
            consecutiveFailures += 1
            if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                queue.clear()
                queued.clear()
                consecutiveFailures = 0
                pausedUntilMs = clockMs() + FAILED_RETRY_COOLDOWN_MS
                return true
            }
            return false
        }
    }

    companion object {
        internal const val FIRST_ITEM_DELAY_MS: Long = 1_200L
        internal const val ITEM_GAP_MS: Long = 350L
        internal const val FAILED_RETRY_COOLDOWN_MS: Long = 120_000L
        internal const val MAX_CONSECUTIVE_FAILURES: Int = 2
        internal const val REFRESH_WAIT_TIMEOUT_MS: Long = 30_000L
        internal const val REFRESH_SIGNAL_GRACE_MS: Long = 200L
        internal const val DETAIL_IDLE_POLL_MS: Long = 150L
        internal const val DETAIL_IDLE_WAIT_TIMEOUT_MS: Long = 30_000L
    }
}
