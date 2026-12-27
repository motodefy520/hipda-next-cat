package net.jejer.hipda.data.threaddetail

/**
 * Minimal thread-list row data needed for background page warm-up selection.
 * [isSticky] marks pinned/announcement threads which are excluded from warm-up.
 */
data class WarmCacheCandidate(
    val tid: String,
    val isSticky: Boolean,
)

/**
 * Pure selection rules for background thread page warm-up:
 * - On app launch: first [INITIAL_LIMIT] non-sticky threads of the current list.
 * - While reading a thread: [AROUND_LIMIT] non-sticky threads before and after it.
 */
object ThreadWarmCacheSelection {
    const val INITIAL_LIMIT: Int = 16
    const val FOLLOWING_LIMIT: Int = 16
    const val AROUND_LIMIT: Int = 16

    fun initialTids(
        items: List<WarmCacheCandidate>,
        limit: Int = INITIAL_LIMIT,
    ): List<String> = items.asSequence()
        .filter { !it.isSticky }
        .mapNotNull { normalizeTid(it.tid) }
        .distinct()
        .take(limit.coerceAtLeast(0))
        .toList()

    fun followingTids(
        items: List<WarmCacheCandidate>,
        currentTid: String,
        limit: Int = FOLLOWING_LIMIT,
    ): List<String> {
        val normalizedCurrent = normalizeTid(currentTid) ?: return emptyList()
        val index = items.indexOfFirst { normalizeTid(it.tid) == normalizedCurrent }
        if (index < 0) return emptyList()
        return items.asSequence()
            .drop(index + 1)
            .filter { !it.isSticky }
            .mapNotNull { normalizeTid(it.tid) }
            .distinct()
            .take(limit.coerceAtLeast(0))
            .toList()
    }

    /**
     * Returns up to [limit] non-sticky threads before and after [currentTid], nearest first
     * within each side. Threads already present in the page cache are skipped by the controller.
     */
    fun aroundTids(
        items: List<WarmCacheCandidate>,
        currentTid: String,
        limit: Int = AROUND_LIMIT,
    ): List<String> {
        val normalizedCurrent = normalizeTid(currentTid) ?: return emptyList()
        val index = items.indexOfFirst { normalizeTid(it.tid) == normalizedCurrent }
        if (index < 0) return emptyList()
        val safeLimit = limit.coerceAtLeast(0)
        val before = items.asSequence()
            .take(index)
            .toList()
            .asReversed()
            .asSequence()
            .filter { !it.isSticky }
            .mapNotNull { normalizeTid(it.tid) }
            .distinct()
            .take(safeLimit)
            .toList()
            .asReversed()
        val after = items.asSequence()
            .drop(index + 1)
            .filter { !it.isSticky }
            .mapNotNull { normalizeTid(it.tid) }
            .distinct()
            .take(safeLimit)
            .toList()
        return (before + after).distinct()
    }

    private fun normalizeTid(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty() || !trimmed.all { it in '0'..'9' }) return null
        val numeric = trimmed.toLongOrNull() ?: return null
        return if (numeric > 0L) trimmed else null
    }
}
