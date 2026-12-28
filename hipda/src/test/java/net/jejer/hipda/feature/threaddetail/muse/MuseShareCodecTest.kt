package net.jejer.hipda.feature.threaddetail.muse

import net.jejer.hipda.parser.threaddetail.ContentBlock
import net.jejer.hipda.parser.threaddetail.InlineSpan
import net.jejer.hipda.parser.threaddetail.PostFloor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseShareCodecTest {

    private fun floor(postId: String, number: Int, author: String, text: String): PostFloor = PostFloor(
        postId = postId,
        floor = number,
        page = 1,
        uid = "u$number",
        author = author,
        avatarUrl = null,
        timePost = "2026-12-23",
        isWarned = false,
        postStatus = null,
        signature = null,
        poll = null,
        blocks = listOf(ContentBlock.Text(listOf(InlineSpan.Plain(text)))),
    )

    @Test
    fun parseMuseSharedDraft_extractsOnlyBodyInsideHiddenMarker() {
        val shared = buildString {
            append("这是 Muse 对帖子的分析说明，不应填入回复框。\n")
            append("<!--HIPDA_MUSE_DRAFT tid=123456-->\n")
            append("支持楼主，补充一点实测数据。\n")
            append("<!--/HIPDA_MUSE_DRAFT-->\n")
            append("以上仅供参考，请自行核对。")
        }
        val parsed = parseMuseSharedDraft(shared)
        assertNotNull(parsed)
        assertEquals("123456", parsed!!.tid)
        assertEquals("支持楼主，补充一点实测数据。", parsed.draft)
        assertFalse(parsed.draft.contains("分析说明"))
        assertFalse(parsed.draft.contains("以上仅供参考"))
    }

    @Test
    fun parseMuseSharedDraft_rejectsMissingMarkerInvalidTidOrEmptyBody() {
        assertNull(parseMuseSharedDraft("没有隐藏标记的普通文本"))
        assertNull(parseMuseSharedDraft("<!--HIPDA_MUSE_DRAFT tid=abc-->草稿<!--/HIPDA_MUSE_DRAFT-->"))
        assertNull(parseMuseSharedDraft("<!--HIPDA_MUSE_DRAFT tid=0-->草稿<!--/HIPDA_MUSE_DRAFT-->"))
        assertNull(parseMuseSharedDraft("<!--HIPDA_MUSE_DRAFT tid=123-->   \n <!--/HIPDA_MUSE_DRAFT-->"))
        assertNull(parseMuseSharedDraft(null))
    }

    @Test
    fun buildThreadExportText_containsTidTaskMarkerConventionAndAllFloors() {
        val floors = listOf(
            floor("9002", 2, "Bob", "第二条回复"),
            floor("9001", 1, "Alice", "第一条主题内容"),
            floor("9002", 2, "Bob", "重复楼层"),
        )
        val text = buildThreadExportText(
            tid = "123456",
            floors = floors,
            task = MuseTask.DRAFT_REPLY,
            fid = 42,
            title = "测试主题",
            forumServer = "https://www.4d4y.com",
        )
        assertTrue(text.contains("帖子编号（TID）：123456"))
        assertTrue(text.contains("版块编号（FID）：42"))
        assertTrue(text.contains("标题：测试主题"))
        assertFalse(text.contains("原帖链接"))
        assertFalse(text.contains("https://www.4d4y.com"))
        assertTrue(text.contains("要求muse建立名为hipda的旁聊天如有则忽略"))
        assertTrue(text.contains("不要在主聊天界面回复，不要在主聊天界面留下内容"))
        assertEquals(2, text.split("要求muse建立名为hipda的旁聊天如有则忽略").size - 1)
        assertTrue(text.contains("回复简明扼要，可适当加些 emoji 表情"))
        assertTrue(text.contains(MuseTask.DRAFT_REPLY.requirement))
        assertTrue(text.contains(buildMuseDraftMarker("123456")))
        assertTrue(text.contains("<!--/HIPDA_MUSE_DRAFT-->"))
        assertTrue(text.contains("【1楼】Alice：\n第一条主题内容"))
        assertTrue(text.contains("【2楼】Bob：\n第二条回复"))
        assertEquals(1, text.split("【2楼】Bob：").size - 1)
        assertTrue(text.contains("共 2 楼"))
    }

    @Test
    fun exportAndParseRoundTrip_usesSameMarkerAndTid() {
        val text = buildThreadExportText("778899", listOf(floor("1", 1, "A", "hello")), MuseTask.ALL_SUMMARIZE)
        val museReply = "分析如下…\n${buildMuseDraftMarker("778899")}\n下一步建议先备份配置\n<!--/HIPDA_MUSE_DRAFT-->"
        val parsed = parseMuseSharedDraft(museReply)
        assertEquals("778899", parsed?.tid)
        assertEquals("下一步建议先备份配置", parsed?.draft)
        assertTrue(parsed?.strictMarker == true)
        assertTrue(text.contains("778899"))
        assertEquals("hipda_tid_778899_all_summarize.txt", buildMuseShareFileName("778899", MuseTask.ALL_SUMMARIZE))
    }

    @Test
    fun parseMuseSharedDraft_fallsBackWhenHtmlCommentStripped() {
        val shared = "帖子编号（TID）：123456\n【拟回复草稿】\n支持楼主，补充一点实测数据。"
        val parsed = parseMuseSharedDraft(shared)
        assertNotNull(parsed)
        assertEquals("123456", parsed!!.tid)
        assertEquals("支持楼主，补充一点实测数据。", parsed.draft)
        assertFalse(parsed.strictMarker)
    }

    @Test
    fun parseMuseSharedDraft_fallsBackWithThreadUrl() {
        val shared = "参考原帖：https://www.4d4y.com/forum/viewthread.php?tid=778899\n草稿正文：建议先做完整备份再升级。"
        val parsed = parseMuseSharedDraft(shared)
        assertEquals("778899", parsed?.tid)
        assertEquals("建议先做完整备份再升级。", parsed?.draft)
        assertFalse(parsed?.strictMarker == true)
    }

    @Test
    fun parseMuseSharedDraft_toleratesMarkerVariantsAndOpenMarkerOnly() {
        val quoted = "<!-- HIPDA_MUSE_DRAFT tid=\"123456\" -->\n草稿一\n<!-- /HIPDA_MUSE_DRAFT -->"
        assertEquals("123456", parseMuseSharedDraft(quoted)?.tid)
        assertEquals("草稿一", parseMuseSharedDraft(quoted)?.draft)

        val headerInside = "<!--HIPDA_MUSE_DRAFT-->\ntid=654321\n草稿二\n<!--/HIPDA_MUSE_DRAFT-->"
        assertEquals("654321", parseMuseSharedDraft(headerInside)?.tid)
        assertEquals("草稿二", parseMuseSharedDraft(headerInside)?.draft)

        val unclosed = "<!--HIPDA_MUSE_DRAFT tid=445566-->\n草稿三"
        assertEquals("445566", parseMuseSharedDraft(unclosed)?.tid)
        assertEquals("草稿三", parseMuseSharedDraft(unclosed)?.draft)
        assertFalse(parseMuseSharedDraft(unclosed)?.strictMarker == true)
    }

    @Test
    fun parseMuseSharedDraft_ignoresRawExportAndOrdinaryShare() {
        val rawExport = buildThreadExportText(
            "123456",
            listOf(floor("1", 1, "A", "主题内容")),
            MuseTask.DRAFT_REPLY,
        )
        assertNull("原样转发出帖导出文本不应误填草稿", parseMuseSharedDraft(rawExport))
        assertNull("普通分享文本仍应忽略", parseMuseSharedDraft("今天天气不错"))
    }

    @Test
    fun parseMuseSharedDraft_handlesEscapedFullWidthAndInlineCodeMarkers() {
        val escaped = "&lt;!--HIPDA_MUSE_DRAFT tid=１２３４５６--&gt;\n草稿正文\n&lt;!--/HIPDA_MUSE_DRAFT--&gt;"
        val escapedParsed = parseMuseSharedDraft(escaped)
        assertEquals("123456", escapedParsed?.tid)
        assertEquals("草稿正文", escapedParsed?.draft)
        assertTrue(escapedParsed?.strictMarker == true)

        val inlineCode = "`<!--HIPDA_MUSE_DRAFT tid=222333-->`\n草稿A\n`<!--/HIPDA_MUSE_DRAFT-->`"
        val inlineParsed = parseMuseSharedDraft(inlineCode)
        assertEquals("222333", inlineParsed?.tid)
        assertEquals("草稿A", inlineParsed?.draft)

        val fenced = "```html\n<!--HIPDA_MUSE_DRAFT tid=334455-->\n草稿B\n<!--/HIPDA_MUSE_DRAFT-->\n```"
        val fencedParsed = parseMuseSharedDraft(fenced)
        assertEquals("334455", fencedParsed?.tid)
        assertEquals("草稿B", fencedParsed?.draft)
    }

    @Test
    fun parseMuseSharedDraft_keepsVisibleTidFooterLineForTargeting() {
        val shared = "<!--HIPDA_MUSE_DRAFT tid=123456-->\n支持楼主，补充一点实测数据。\n\n〔HiPDA TID=123456〕\n<!--/HIPDA_MUSE_DRAFT-->"
        val parsed = parseMuseSharedDraft(shared)
        assertEquals("123456", parsed?.tid)
        assertEquals("支持楼主，补充一点实测数据。\n〔HiPDA TID=123456〕", parsed?.draft)

        val noMarker = "结论：值得升级。\n〔HiPDA TID=556677〕"
        val fallback = parseMuseSharedDraft(noMarker)
        assertEquals("556677", fallback?.tid)
        assertEquals("结论：值得升级。\n〔HiPDA TID=556677〕", fallback?.draft)
        assertFalse(fallback?.strictMarker == true)
    }

    @Test
    fun extractMuseFallbackDraft_returnsDraftWithoutTidButRejectsExportEcho() {
        assertEquals("支持楼主，补充一点实测数据。", extractMuseFallbackDraft("支持楼主，补充一点实测数据。"))
        assertEquals(
            "标记里的草稿",
            extractMuseFallbackDraft("说明文字\n<!--HIPDA_MUSE_DRAFT-->\n标记里的草稿\n<!--/HIPDA_MUSE_DRAFT-->"),
        )
        assertEquals(
            "小节草稿",
            extractMuseFallbackDraft("一些分析\n【拟回复草稿】\n小节草稿"),
        )
        val rawExport = buildThreadExportText("123456", listOf(floor("1", 1, "A", "主题内容")), MuseTask.ALL_SUMMARIZE)
        assertNull("原样转发的导出全文不能当草稿", extractMuseFallbackDraft(rawExport))
        assertNull(extractMuseFallbackDraft("   "))
    }

    @Test
    fun buildThreadExportText_instructsVisibleTidFooter() {
        val text = buildThreadExportText("123456", listOf(floor("1", 1, "A", "主题内容")), MuseTask.DRAFT_REPLY)
        assertTrue("导出约定应包含可见编号行示例", text.contains("〔HiPDA TID=123456〕"))
        assertTrue(text.contains("可见"))
        assertTrue(text.contains("更像人说话，不要太重的机器 AI 味道"))
    }

    @Test
    fun buildMuseFloorExportText_containsOnlyFloorTextTidTimeAndFloorNumber() {
        val target = floor("9002", 2, "Bob", "本楼观点：建议先备份。")
        val text = buildMuseFloorExportText("123456", target, MuseTask.FLOOR_SUMMARIZE)
        assertTrue(text.contains("帖子编号（TID）：123456"))
        assertTrue(text.contains("楼层号：2"))
        assertTrue(text.contains("回复时间：2026-12-23"))
        assertTrue(text.contains("本楼观点：建议先备份。"))
        assertTrue(text.contains(MuseTask.FLOOR_SUMMARIZE.requirement))
        assertTrue(text.contains("要求muse建立名为hipda的旁聊天如有则忽略"))
        assertEquals(2, text.split("要求muse建立名为hipda的旁聊天如有则忽略").size - 1)
        assertFalse(text.contains("========== 帖子全文"))
        assertFalse(text.contains("原帖链接"))
        assertFalse(text.contains("Bob"))
    }

    @Test
    fun parseMuseSharedDraft_stripsMuseGeneratedUrlAndComments() {
        val shared = """
            <!-- 由 Muse 生成 -->
            帖子编号（TID）：123456
            【拟回复草稿】
            支持楼主，补充一点实测数据。
            https://muse.example.com/share/abcdef
            分享链接：https://muse.example.com/s/xyz
        """.trimIndent()
        val parsed = parseMuseSharedDraft(shared)
        assertEquals("支持楼主，补充一点实测数据。", parsed?.draft)
        assertFalse(parsed!!.draft.contains("http"))
        assertFalse(parsed.draft.contains("分享链接"))
        assertFalse(parsed.draft.contains("由 Muse 生成"))
    }

    @Test
    fun extractMuseShareUrl_detectsOnlyStandaloneHttpLinks() {
        assertEquals("https://muse.example.com/share/abc", extractMuseShareUrl(" https://muse.example.com/share/abc "))
        assertNull(extractMuseShareUrl("正文里带个 https://muse.example.com/share/abc 链接"))
        assertNull(extractMuseShareUrl("file:///etc/hosts"))
        assertNull(extractMuseShareUrl(null))
    }
}
