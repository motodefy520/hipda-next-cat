package net.jejer.hipda.data.threaddetail

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadPageHtmlCacheStoreTest {

    private fun tempStore(maxEntries: Int = ThreadPageHtmlCacheStore.DEFAULT_MAX_ENTRIES): Pair<ThreadPageHtmlCacheStore, File> {
        val dir = Files.createTempDirectory("hipda-page-cache-test").toFile()
        return ThreadPageHtmlCacheStore(dir, maxEntries = maxEntries) to dir
    }

    @Test
    fun keyIsolatedByAccountAndForumServer() {
        val (store, _) = tempStore()
        val path = "viewthread.php?tid=12345&page=1"
        val guest = store.key(null, "https://www.hipda.org", path)
        val loggedIn = store.key("7788", "https://www.hipda.org", path)
        val otherServer = store.key(null, "https://hipda.org", path)
        assertNotEquals(guest, loggedIn)
        assertNotEquals(guest, otherServer)
        assertEquals(guest, store.key(null, "https://www.hipda.org", path))
    }

    @Test
    fun putGetRoundTripAndPerThreadInvalidation() {
        val (store, _) = tempStore()
        val keyA1 = store.key("100", "https://www.hipda.org", "viewthread.php?tid=111&page=1")
        val keyA2 = store.key("100", "https://www.hipda.org", "viewthread.php?tid=111&page=2")
        val keyB1 = store.key("100", "https://www.hipda.org", "viewthread.php?tid=222&page=1")
        store.put("111", keyA1, "<html>thread 111 page 1</html>", "https://www.hipda.org/forum/viewthread.php?tid=111&page=1", 1_000L)
        store.put("111", keyA2, "<html>thread 111 page 2</html>", "https://www.hipda.org/forum/viewthread.php?tid=111&page=2", 2_000L)
        store.put("222", keyB1, "<html>thread 222 page 1</html>", "https://www.hipda.org/forum/viewthread.php?tid=222&page=1", 3_000L)

        assertEquals("<html>thread 111 page 1</html>", store.get("111", keyA1)?.html)
        assertEquals(1_000L, store.get("111", keyA1)?.savedAtMs)
        assertEquals("<html>thread 222 page 1</html>", store.get("222", keyB1)?.html)

        store.invalidateThread("111")
        assertNull(store.get("111", keyA1))
        assertNull(store.get("111", keyA2))
        assertEquals("<html>thread 222 page 1</html>", store.get("222", keyB1)?.html)
    }

    @Test
    fun corruptEntryIsDroppedSafely() {
        val (store, dir) = tempStore()
        val key = store.key(null, "https://www.hipda.org", "viewthread.php?tid=333&page=1")
        val file = File(File(dir, "tid_333"), "$key.html")
        file.parentFile?.mkdirs()
        file.writeText("broken-content-without-header", Charsets.UTF_8)
        assertNull(store.get("333", key))
        assertTrue(!file.exists())
    }

    @Test
    fun trimKeepsBoundedEntryCount() {
        val (store, dir) = tempStore(maxEntries = 2)
        for (page in 1..3) {
            val path = "viewthread.php?tid=444&page=$page"
            store.put("444", store.key(null, "https://www.hipda.org", path), "<html>page $page</html>", "https://x/$path", page.toLong())
        }
        val files = dir.walkTopDown().filter { it.isFile && it.extension == "html" }.toList()
        assertTrue(files.size <= 2)
    }

    @Test
    fun lruEvictsEarliestPrefetchedThreadsBeyond256AndSurvivesReopen() {
        val dir = Files.createTempDirectory("hipda-lru-test").toFile()
        val store = ThreadPageHtmlCacheStore(dir, maxThreads = 256)
        for (i in 1..258) {
            val tid = i.toString()
            val key = store.key(null, "https://www.hipda.org", "viewthread.php?tid=$tid&page=1")
            store.put(tid, key, "<html>$i</html>", "https://x/$tid", i.toLong())
        }
        assertEquals(256, store.lruTrackedThreadCount())
        val oldestEvicted = store.key(null, "https://www.hipda.org", "viewthread.php?tid=1&page=1")
        val newestKept = store.key(null, "https://www.hipda.org", "viewthread.php?tid=258&page=1")
        assertNull(store.get("1", oldestEvicted))
        assertEquals("<html>258</html>", store.get("258", newestKept)?.html)

        // Touching an old thread moves it to the most-recently-used end.
        store.markPrefetched("200", 999_999L)
        assertEquals("3", store.oldestPrefetchedTid())
        val reopened = ThreadPageHtmlCacheStore(dir, maxThreads = 256)
        assertEquals(256, reopened.lruTrackedThreadCount())
        assertEquals("3", reopened.oldestPrefetchedTid())
        assertNull(reopened.get("1", oldestEvicted))
        assertEquals("<html>200</html>", reopened.get("200", store.key(null, "https://www.hipda.org", "viewthread.php?tid=200&page=1"))?.html)
    }
}
