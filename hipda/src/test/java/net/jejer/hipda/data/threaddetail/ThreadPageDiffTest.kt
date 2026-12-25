package net.jejer.hipda.data.threaddetail

import net.jejer.hipda.parser.threaddetail.PostFloor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadPageDiffTest {

    private fun floor(postId: String, page: Int = 1, author: String = "alice") = PostFloor(
        postId = postId,
        floor = postId.toInt(),
        page = page,
        uid = "100",
        author = author,
        avatarUrl = null,
        timePost = "2026-12-25 00:00",
        isWarned = false,
        postStatus = null,
        signature = null,
        poll = null,
        blocks = emptyList(),
    )

    @Test
    fun fingerprintIsStableAndSensitiveToSmallChanges() {
        val html = buildString { repeat(200) { append("<div id=\"post_$it\">你好 hello $it</div>") } }
        val first = ThreadPageDiff.htmlFingerprint(html)
        assertEquals(first, ThreadPageDiff.htmlFingerprint(html))
        assertNotEquals(first, ThreadPageDiff.htmlFingerprint("$html "))
        assertNotEquals(first, ThreadPageDiff.htmlFingerprint(html.replace("你好", "您好")))
    }

    @Test
    fun diffDetectsOnlyAddedAndModifiedFloors() {
        val old = listOf(floor("1"), floor("2"), floor("3"))
        val new = listOf(floor("1"), floor("2", author = "bob"), floor("3"), floor("4"))
        val diff = ThreadPageDiff.diffFloors(old, new)
        assertTrue(diff.hasChanges)
        assertEquals(listOf("4"), diff.added.map { it.postId })
        assertEquals(listOf("2"), diff.updated.map { it.postId })
    }

    @Test
    fun diffIgnoresFloorsMovedOffPageAndDeduplicatesPostIds() {
        val old = listOf(floor("1"), floor("2"), floor("3"))
        val new = listOf(floor("2"), floor("3"), floor("4"), floor("4"))
        val diff = ThreadPageDiff.diffFloors(old, new)
        assertEquals(listOf("4"), diff.added.map { it.postId })
        assertTrue(diff.updated.isEmpty())
    }

    @Test
    fun diffReportsNoChangesForIdenticalFloors() {
        val floors = listOf(floor("1"), floor("2"))
        val diff = ThreadPageDiff.diffFloors(floors, floors)
        assertFalse(diff.hasChanges)
        assertSame(floors, ThreadPageDiff.mergeFloorDiff(floors, diff))
    }

    @Test
    fun mergeInsertsAddedFloorsAtTheirPageTailAndUpdatesInPlace() {
        val current = listOf(floor("1", 1), floor("2", 1), floor("3", 2), floor("4", 2))
        val diff = ThreadPageDiff.FloorDiff(
            added = listOf(floor("5", 1), floor("6", 2)),
            updated = listOf(floor("2", 1, author = "bob")),
        )
        val merged = ThreadPageDiff.mergeFloorDiff(current, diff)
        assertEquals(listOf("1", "2", "5", "3", "4", "6"), merged.map { it.postId })
        assertEquals("bob", merged[1].author)
    }

    @Test
    fun mergeSkipsAddedFloorsAlreadyPresent() {
        val current = listOf(floor("1"), floor("2"))
        val diff = ThreadPageDiff.FloorDiff(added = listOf(floor("2"), floor("3")))
        assertEquals(listOf("1", "2", "3"), ThreadPageDiff.mergeFloorDiff(current, diff).map { it.postId })
    }
}
