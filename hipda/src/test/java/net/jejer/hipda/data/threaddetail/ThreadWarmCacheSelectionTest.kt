package net.jejer.hipda.data.threaddetail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadWarmCacheSelectionTest {

    private fun candidates(range: IntRange, stickyTids: Set<String> = emptySet()) =
        range.map { WarmCacheCandidate(tid = it.toString(), isSticky = it.toString() in stickyTids) }

    @Test
    fun initialSkipsStickyThreadsAndKeepsFirstSixteen() {
        val items = candidates(1..30, stickyTids = setOf("1", "3", "5"))
        val tids = ThreadWarmCacheSelection.initialTids(items)
        assertEquals(16, tids.size)
        assertTrue(tids.none { it in setOf("1", "3", "5") })
        assertEquals("2", tids.first())
        assertEquals("19", tids.last())

        // 16 non-sticky threads remain even if many sticky threads sit on top.
        val manySticky = candidates(1..40, stickyTids = (1..10).map(Int::toString).toSet())
        val withSticky = ThreadWarmCacheSelection.initialTids(manySticky)
        assertEquals(16, withSticky.size)
        assertEquals("11", withSticky.first())
        assertTrue(withSticky.none { it.toInt() <= 10 })
    }

    @Test
    fun initialReturnsEmptyForOnlyStickyOrInvalidTids() {
        val items = listOf(
            WarmCacheCandidate("100", isSticky = true),
            WarmCacheCandidate("abc", isSticky = false),
            WarmCacheCandidate("-5", isSticky = false),
            WarmCacheCandidate("0", isSticky = false),
            WarmCacheCandidate("200", isSticky = true),
        )
        assertTrue(ThreadWarmCacheSelection.initialTids(items).isEmpty())
    }

    @Test
    fun initialDoesNotDuplicateRepeatedTids() {
        val items = listOf(
            WarmCacheCandidate("10", false),
            WarmCacheCandidate("10", false),
            WarmCacheCandidate("11", false),
        )
        assertEquals(listOf("10", "11"), ThreadWarmCacheSelection.initialTids(items))
    }

    @Test
    fun followingReturnsNextSixteenNonStickyThreadsAfterCurrent() {
        val items = candidates(1..40, stickyTids = setOf("6"))
        val tids = ThreadWarmCacheSelection.followingTids(items, currentTid = "4")
        assertEquals(16, tids.size)
        assertEquals("5", tids.first())
        assertTrue("6" !in tids)
        assertEquals("21", tids.last())
    }

    @Test
    fun followingReturnsEmptyWhenCurrentNotInListOrAtTail() {
        val items = candidates(1..12)
        assertTrue(ThreadWarmCacheSelection.followingTids(items, "999").isEmpty())
        // Only one thread follows "11", less than the limit is fine; "12" has none.
        assertEquals(listOf("12"), ThreadWarmCacheSelection.followingTids(items, "11"))
        assertTrue(ThreadWarmCacheSelection.followingTids(items, "12").isEmpty())
    }

    @Test
    fun followingHandlesStickyAfterCurrentAndSkipsDuplicates() {
        val items = listOf(
            WarmCacheCandidate("1", false),
            WarmCacheCandidate("2", false),
            WarmCacheCandidate("3", true),
            WarmCacheCandidate("4", false),
            WarmCacheCandidate("4", false),
            WarmCacheCandidate("5", false),
        )
        assertEquals(listOf("2", "4", "5"), ThreadWarmCacheSelection.followingTids(items, "1"))
    }

    @Test
    fun aroundTidsTakesSixteenBeforeAndAfterCurrentNearestFirst() {
        val items = candidates(1..60)
        val tids = ThreadWarmCacheSelection.aroundTids(items, "35")
        assertEquals(32, tids.size)
        assertEquals((19..34).map(Int::toString), tids.take(16))
        assertEquals((36..51).map(Int::toString), tids.drop(16))
    }

    @Test
    fun aroundTidsSkipsStickyAndDeduplicatesAndHandlesEdges() {
        val items = candidates(1..10, stickyTids = setOf("2", "4", "7", "9"))
        val tids = ThreadWarmCacheSelection.aroundTids(items, "5", limit = 2)
        assertEquals(listOf("1", "3", "6", "8"), tids)
        assertEquals(emptyList<String>(), ThreadWarmCacheSelection.aroundTids(items, "999"))
        assertEquals(listOf("1", "3", "6", "8", "10"), ThreadWarmCacheSelection.aroundTids(items, "5", limit = 20))
    }
}
