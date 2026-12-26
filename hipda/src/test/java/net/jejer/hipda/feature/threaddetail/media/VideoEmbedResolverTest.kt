package net.jejer.hipda.feature.threaddetail.media

import net.jejer.hipda.parser.threaddetail.InlineSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEmbedResolverTest {

    @Test
    fun bilibiliUrlsResolveToPlayerEmbeds() {
        val bv = resolveVideoEmbed("https://www.bilibili.com/video/BV1xx411c7mD/?p=2&spm_id_from=333.999")
        assertNotNull(bv)
        assertEquals(VideoPlatform.BILIBILI, bv!!.platform)
        assertTrue(bv.embedUrl.startsWith("https://player.bilibili.com/player.html?"))
        assertTrue(bv.embedUrl.contains("bvid=BV1xx411c7mD"))
        assertTrue(bv.embedUrl.contains("page=2"))

        val av = resolveVideoEmbed("https://m.bilibili.com/video/av170001")
        assertNotNull(av)
        assertTrue(av!!.embedUrl.contains("aid=170001"))

        val short = resolveVideoEmbed("https://b23.tv/AbCdEfG")
        assertNotNull(short)
        assertEquals("https://b23.tv/AbCdEfG", short!!.embedUrl)

        assertNull(resolveVideoEmbed("https://space.bilibili.com/12345"))
    }

    @Test
    fun youtubeUrlsResolveToEmbed() {
        val watch = resolveVideoEmbed("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10s")
        assertEquals(VideoPlatform.YOUTUBE, watch?.platform)
        assertTrue(watch!!.embedUrl.startsWith("https://www.youtube.com/embed/dQw4w9WgXcQ?"))

        val short = resolveVideoEmbed("https://youtu.be/dQw4w9WgXcQ")
        assertTrue(short!!.embedUrl.startsWith("https://www.youtube.com/embed/dQw4w9WgXcQ?"))

        val shorts = resolveVideoEmbed("https://www.youtube.com/shorts/dQw4w9WgXcQ")
        assertTrue(shorts!!.embedUrl.startsWith("https://www.youtube.com/embed/dQw4w9WgXcQ?"))

        val live = resolveVideoEmbed("https://m.youtube.com/live/dQw4w9WgXcQ")
        assertTrue(live!!.embedUrl.startsWith("https://www.youtube.com/embed/dQw4w9WgXcQ?"))

        assertNull(resolveVideoEmbed("https://www.youtube.com/@somechannel"))
        assertNull(resolveVideoEmbed("https://www.youtube.com/watch?v=short"))
    }

    @Test
    fun domesticAndInternationalPlayersResolve() {
        assertEquals(
            "https://player.youku.com/embed/XNDc1MjM0NTY3OA",
            resolveVideoEmbed("https://v.youku.com/v_show/id_XNDc1MjM0NTY3OA.html")?.embedUrl,
        )
        assertTrue(
            resolveVideoEmbed("https://v.qq.com/x/page/a1234567890.html")?.embedUrl
                ?.startsWith("https://v.qq.com/txp/iframe/player.html?vid=a1234567890") == true,
        )
        assertEquals(
            "https://player.vimeo.com/video/123456789?autoplay=0",
            resolveVideoEmbed("https://vimeo.com/123456789")?.embedUrl,
        )
        assertEquals(
            "https://www.dailymotion.com/embed/video/x7abcdef?autoplay=0",
            resolveVideoEmbed("https://www.dailymotion.com/video/x7abcdef")?.embedUrl,
        )
        assertTrue(
            resolveVideoEmbed("https://www.acfun.cn/v/ac12345678")?.embedUrl
                ?.startsWith("https://www.acfun.cn/player/ac12345678") == true,
        )
        assertTrue(
            resolveVideoEmbed("https://www.ixigua.com/7123456789012345678")?.embedUrl
                ?.startsWith("https://www.ixigua.com/iframe/7123456789012345678") == true,
        )
        assertNull(resolveVideoEmbed("https://example.com/video/BV1xx411c7mD"))
    }

    @Test
    fun extractDedupesAndDetectsVideoOnlyBlocks() {
        val spans = listOf(
            InlineSpan.Link("bili", "https://www.bilibili.com/video/BV1xx411c7mD"),
            InlineSpan.LineBreak,
            InlineSpan.Link("same", "https://www.bilibili.com/video/BV1xx411c7mD?p=1"),
            InlineSpan.Link("bili2", "https://www.bilibili.com/video/BV1xx411c7mD"),
        )
        val embeds = extractVideoEmbeds(spans)
        assertEquals(1, embeds.size)
        assertTrue(isVideoOnlyTextBlock(spans))

        val mixed = listOf(InlineSpan.Plain("看这个视频 "), InlineSpan.Link("bili", "https://www.bilibili.com/video/BV1xx411c7mD"))
        assertEquals(1, extractVideoEmbeds(mixed).size)
        assertFalse(isVideoOnlyTextBlock(mixed))

        val normalLink = listOf(InlineSpan.Link("example", "https://example.com/page"))
        assertTrue(extractVideoEmbeds(normalLink).isEmpty())
        assertFalse(isVideoOnlyTextBlock(normalLink))
    }
}
