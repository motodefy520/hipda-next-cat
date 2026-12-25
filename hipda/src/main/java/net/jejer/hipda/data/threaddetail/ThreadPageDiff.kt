package net.jejer.hipda.data.threaddetail

import net.jejer.hipda.parser.threaddetail.PostFloor

/**
 * Fast, allocation-free change detection for cached thread detail HTML pages.
 *
 * Two-stage strategy:
 * 1. [htmlFingerprint] scans UTF-16 code units once with 64-bit FNV-1a. Identical HTML means
 *    zero Jsoup parsing and zero UI work; the cost is a single linear pass over the string.
 * 2. When HTML changed, [diffFloors] compares floors by stable `postId` to produce only newly
 *    added and modified floors, so the UI can merge incrementally without resetting scroll state.
 *
 * Removed floors are intentionally ignored: on Discuz a post can move to the next page when new
 * replies push it off page 1, which is not a deletion and must not disturb the user's reading list.
 */
object ThreadPageDiff {

    data class FloorDiff(
        val added: List<PostFloor> = emptyList(),
        val updated: List<PostFloor> = emptyList(),
    ) {
        val hasChanges: Boolean get() = added.isNotEmpty() || updated.isNotEmpty()
    }

    fun htmlFingerprint(html: String): Long {
        var hash = FNV_OFFSET_BASIS
        for (char in html) {
            hash = (hash xor char.code.toLong()) * FNV_PRIME
        }
        return hash
    }

    fun diffFloors(oldFloors: List<PostFloor>, newFloors: List<PostFloor>): FloorDiff {
        if (oldFloors.isEmpty()) {
            return FloorDiff(added = newFloors.distinctBy { it.postId }, updated = emptyList())
        }
        val oldById = HashMap<String, PostFloor>(oldFloors.size * 2 + 1)
        for (floor in oldFloors) {
            oldById[floor.postId] = floor
        }
        val seen = HashSet<String>(newFloors.size * 2 + 1)
        val added = ArrayList<PostFloor>()
        val updated = ArrayList<PostFloor>()
        for (floor in newFloors) {
            if (!seen.add(floor.postId)) continue
            val previous = oldById[floor.postId]
            when {
                previous == null -> added.add(floor)
                previous != floor -> updated.add(floor)
            }
        }
        return FloorDiff(added = added, updated = updated)
    }

    /**
     * Merges [diff] into [current] while preserving floor order and page grouping.
     * Added floors are inserted right after the last existing floor of the same page, so
     * appended replies land at the tail of the loaded range without shifting earlier items.
     */
    fun mergeFloorDiff(current: List<PostFloor>, diff: FloorDiff): List<PostFloor> {
        if (!diff.hasChanges) return current
        val updatedById = diff.updated.associateByTo(HashMap(diff.updated.size * 2 + 1)) { it.postId }
        val existingIds = HashSet<String>(current.size * 2 + 1)
        for (floor in current) existingIds.add(floor.postId)
        val trulyAdded = diff.added.filter { existingIds.add(it.postId) }
        if (trulyAdded.isEmpty() && updatedById.isEmpty()) return current

        val merged = ArrayList<PostFloor>(current.size + trulyAdded.size)
        for (floor in current) {
            merged.add(updatedById[floor.postId] ?: floor)
        }
        // Stable sort by page so multi-page insertions keep their relative order.
        val additions = trulyAdded.sortedBy { it.page }
        for (floor in additions) {
            val insertAt = insertionIndexForPage(merged, floor.page)
            merged.add(insertAt, floor)
        }
        return merged
    }

    private fun insertionIndexForPage(floors: List<PostFloor>, page: Int): Int {
        var lastOfPage = -1
        for (index in floors.indices) {
            val floorPage = floors[index].page
            if (floorPage == page) {
                lastOfPage = index
            } else if (floorPage > page) {
                return if (lastOfPage >= 0) lastOfPage + 1 else index
            }
        }
        return lastOfPage + 1
    }

    private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L
    private const val FNV_PRIME: Long = 1099511628211L
}
