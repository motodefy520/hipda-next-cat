package net.jejer.hipda.feature.threaddetail.tts

import net.jejer.hipda.parser.threaddetail.ContentBlock
import net.jejer.hipda.parser.threaddetail.InlineSpan
import net.jejer.hipda.parser.threaddetail.PostFloor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadTtsSpeechTest {

    private fun floor(
        floorNumber: Int,
        postId: String,
        author: String,
        blocks: List<ContentBlock>,
    ): PostFloor = PostFloor(
        postId = postId,
        floor = floorNumber,
        page = 1,
        uid = "uid-$postId",
        author = author,
        avatarUrl = null,
        timePost = "",
        isWarned = false,
        postStatus = null,
        signature = null,
        poll = null,
        blocks = blocks,
    )

    @Test
    fun buildFloorSpeechText_readsFloorAuthorThenBody() {
        val floor = floor(
            floorNumber = 3,
            postId = "3003",
            author = "HelloNeo",
            blocks = listOf(ContentBlock.Text(listOf(InlineSpan.Plain("很好很好")))),
        )
        assertEquals(
            "3楼 HelloNeo 说 很好很好",
            buildFloorSpeechText(floor, mapOf("3003" to 3)),
        )
    }

    @Test
    fun buildFloorSpeechText_replacesQuoteAndGoToFloorContentWithShortAnnouncement() {
        val floor = floor(
            floorNumber = 9,
            postId = "9009",
            author = "Alpha",
            blocks = listOf(
                ContentBlock.GoToFloor(
                    label = "回复 2# Bob",
                    targetTid = "123",
                    targetPid = "2002",
                    floor = 2,
                    author = "Bob",
                ),
                ContentBlock.Quote(
                    authorAndTime = "Carol 发表于 2026-01-01",
                    contentHtml = "<p>被引用的长内容不该朗读</p>",
                    contentText = "被引用的长内容不该朗读",
                    targetTid = "123",
                    targetPid = "3003",
                ),
                ContentBlock.Text(listOf(InlineSpan.Plain("同意"), InlineSpan.LineBreak, InlineSpan.Plain("顶一下"))),
                ContentBlock.Image(fullUrl = "https://example.com/a.png", thumbUrl = null, fileSizeBytes = 0),
            ),
        )
        val floorNumbers = mapOf("9009" to 9, "2002" to 2, "3003" to 3)
        val speech = buildFloorSpeechText(floor, floorNumbers)
        assertEquals("9楼 Alpha 说 回复 2楼 Bob 发言 引用 3楼 Carol 发言 同意 顶一下", speech)
        assertTrue(!speech.contains("被引用的长内容不该朗读"))
        assertTrue(!speech.contains("回复 2# Bob"))
    }

    @Test
    fun buildThreadTitleSpeechText_announcesTitleFirst() {
        assertEquals("本贴标题是测试主题", buildThreadTitleSpeechText("测试主题"))
        assertEquals("本贴标题是测试主题", buildThreadTitleSpeechText("  测试主题  "))
        assertEquals("", buildThreadTitleSpeechText("  "))
    }

    @Test
    fun splitSpeechChunks_keepsEveryChunkWithinLimit() {
        val text = " Testing ".repeat(600)
        val chunks = splitSpeechChunks(text, limit = 200)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 200 })
        assertTrue(chunks.joinToString("").replace(" ", "").length >= text.replace(" ", "").length * 0.95)
    }
}
