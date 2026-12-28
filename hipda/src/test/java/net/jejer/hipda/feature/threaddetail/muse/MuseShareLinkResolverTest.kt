package net.jejer.hipda.feature.threaddetail.muse

import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuseShareLinkResolverTest {

    private val resolver = MuseShareLinkResolver()

    @Test
    fun extractTextFromSharePage_readsMetaAndBody() {
        val html = """
            <html><head>
            <meta property="og:description" content="支持楼主，补充一点实测数据。〔HiPDA TID=123456〕" />
            </head><body><p>支持楼主，补充一点实测数据。〔HiPDA TID=123456〕</p></body></html>
        """.trimIndent()
        assertEquals("支持楼主，补充一点实测数据。〔HiPDA TID=123456〕", resolver.extractTextFromSharePage(html))
        assertEquals("纯文本草稿", resolver.extractTextFromSharePage("纯文本草稿"))
        assertNull(resolver.extractTextFromSharePage("   "))
    }

    @Test
    fun linkContentCanBeParsedIntoDraft() {
        val page = "<html><head><meta name=\"description\" content=\"帖子编号（TID）：778899 【拟回复草稿】建议先备份配置\"></head><body></body></html>"
        val content = resolver.extractTextFromSharePage(page)
        val parsed = parseMuseSharedDraft(content)
        assertEquals("778899", parsed?.tid)
        assertEquals("建议先备份配置", parsed?.draft)
    }

    @Test
    fun extractTextFromSharePage_preservesHiddenDraftMarkerInHtmlComment() {
        val html = """
            <html><body>
            <div>分享页导航</div>
            <!--HIPDA_MUSE_DRAFT tid=123456-->支持楼主，补充一点实测数据。<!--/HIPDA_MUSE_DRAFT-->
            <p>〔HiPDA TID=123456〕</p>
            </body></html>
        """.trimIndent()
        val content = resolver.extractTextFromSharePage(html)
        val parsed = parseMuseSharedDraft(content)
        assertEquals("123456", parsed?.tid)
        assertEquals("支持楼主，补充一点实测数据。", parsed?.draft)
    }

    @Test
    fun extractTextFromSharePage_readsJsonEscapedContent() {
        val json = """{"content":"<!--HIPDA_MUSE_DRAFT tid=778899-->\n建议先备份配置\n<!--/HIPDA_MUSE_DRAFT-->"}"""
        val content = resolver.extractTextFromSharePage(json)
        val parsed = parseMuseSharedDraft(content)
        assertEquals("778899", parsed?.tid)
        assertEquals("建议先备份配置", parsed?.draft)
    }

    @Test
    fun fetchSharedText_resolvesEmbeddedUrlAndParsesDraft() = runBlocking {
        val server = MockWebServer()
        server.use {
            server.enqueue(
                MockResponse.Builder().body(
                    "<html><body><!--HIPDA_MUSE_DRAFT tid=556677-->实测之后再下结论<!--/HIPDA_MUSE_DRAFT--></body></html>",
                ).build(),
            )
            server.start()
            val localResolver = MuseShareLinkResolver(allowPrivateHost = true)
            val content = localResolver.fetchSharedText("Muse 分享：${server.url("/share/abc")}")
            val parsed = parseMuseSharedDraft(content)
            assertEquals("556677", parsed?.tid)
            assertEquals("实测之后再下结论", parsed?.draft)
        }
    }

    @Test
    fun isPublicHttpUrl_blocksLocalAndPrivateAddresses() {
        assertTrue(MuseShareLinkResolver.isPublicHttpUrl("https://muse.example.com/share/abc"))
        assertFalse(MuseShareLinkResolver.isPublicHttpUrl("http://localhost/share/abc"))
        assertFalse(MuseShareLinkResolver.isPublicHttpUrl("http://127.0.0.1/share/abc"))
        assertFalse(MuseShareLinkResolver.isPublicHttpUrl("http://192.168.1.10/share/abc"))
        assertFalse(MuseShareLinkResolver.isPublicHttpUrl("http://10.0.0.1/share/abc"))
        assertFalse(MuseShareLinkResolver.isPublicHttpUrl("http://172.20.1.2/share/abc"))
    }
}
