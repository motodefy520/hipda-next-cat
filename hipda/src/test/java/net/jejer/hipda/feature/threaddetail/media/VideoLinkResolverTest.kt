package net.jejer.hipda.feature.threaddetail.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoLinkResolverTest {

    @Test
    fun `recognises bilibili video, short and bangumi links`() {
        assertTrue(VideoLinkResolver.isBilibiliUrl("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertTrue(VideoLinkResolver.isBilibiliUrl("https://b23.tv/AbCdEfG"))
        assertTrue(VideoLinkResolver.isBilibiliUrl("https://www.bilibili.com/bangumi/play/ep123456"))
        assertFalse(VideoLinkResolver.isBilibiliUrl("https://www.bilibili.com/read/cv123"))
        assertFalse(VideoLinkResolver.isBilibiliUrl("https://example.com/video/BV1xx411c7mD"))
    }

    @Test
    fun `bilibili key ignores query and page parameter`() {
        val a = VideoLinkResolver.bilibiliKey("https://www.bilibili.com/video/BV1xx411c7mD/?p=2&share_source=copy")
        val b = VideoLinkResolver.bilibiliKey("https://m.bilibili.com/video/BV1xx411c7mD")
        assertEquals(a, b)
        assertEquals("av170001", VideoLinkResolver.bilibiliKey("https://www.bilibili.com/video/av170001"))
        assertEquals("ep:123", VideoLinkResolver.bilibiliKey("https://www.bilibili.com/bangumi/play/ep123"))
        assertNull(VideoLinkResolver.bilibiliKey("https://www.bilibili.com/"))
    }

    @Test
    fun `recognises youtube links and ids`() {
        assertEquals("yt:dQw4w9WgXcQ", VideoLinkResolver.youTubeKey("https://youtu.be/dQw4w9WgXcQ?t=1"))
        assertEquals("yt:dQw4w9WgXcQ", VideoLinkResolver.youTubeKey("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("yt:dQw4w9WgXcQ", VideoLinkResolver.youTubeKey("https://www.youtube.com/shorts/dQw4w9WgXcQ"))
        assertTrue(VideoLinkResolver.isYouTubeUrl("https://m.youtube.com/live/dQw4w9WgXcQ"))
        assertFalse(VideoLinkResolver.isYouTubeUrl("https://www.youtube.com/"))
        assertFalse(VideoLinkResolver.isYouTubeUrl("https://example.com/watch?v=dQw4w9WgXcQ"))
    }
}
