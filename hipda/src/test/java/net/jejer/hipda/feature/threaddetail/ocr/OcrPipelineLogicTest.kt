package net.jejer.hipda.feature.threaddetail.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPipelineLogicTest {

    @Test
    fun connectedComponentsAndMinimumRectRecoverTextLine() {
        val width = 64
        val height = 24
        val mask = ByteArray(width * height)
        for (y in 6..14) {
            for (x in 8..54) mask[y * width + x] = 1
        }
        val components = labelBinaryMask(mask, width, height)
        assertEquals(1, components.size)
        val hull = convexHull(components[0].boundary)
        val rect = minimumAreaRect(hull)!!
        val bb = quadBoundingBox(rect)
        assertEquals(8f, bb[0], 1.5f)
        assertEquals(6f, bb[1], 1.5f)
        assertEquals(54f, bb[2], 1.5f)
        assertEquals(14f, bb[3], 1.5f)
    }

    @Test
    fun unclipExpandsQuadOutward() {
        val quad = listOf(
            OcrPoint(10f, 10f), OcrPoint(50f, 10f),
            OcrPoint(50f, 20f), OcrPoint(10f, 20f),
        )
        val expanded = unclipQuad(quad, 3f)
        val bb = quadBoundingBox(expanded)
        assertTrue(bb[0] < 10f)
        assertTrue(bb[1] < 10f)
        assertTrue(bb[2] > 50f)
        assertTrue(bb[3] > 20f)
    }

    @Test
    fun sortBoxesInReadingOrderGroupsVisualLines() {
        val boxes = listOf(
            OcrBox(listOf(OcrPoint(40f, 40f), OcrPoint(80f, 40f), OcrPoint(80f, 60f), OcrPoint(40f, 60f)), 0.9f),
            OcrBox(listOf(OcrPoint(10f, 10f), OcrPoint(30f, 10f), OcrPoint(30f, 30f), OcrPoint(10f, 30f)), 0.9f),
            OcrBox(listOf(OcrPoint(5f, 12f), OcrPoint(8f, 12f), OcrPoint(8f, 28f), OcrPoint(5f, 28f)), 0.8f),
        )
        val sorted = sortBoxesInReadingOrder(boxes)
        assertEquals(5f, sorted[0].quad.minOf { it.x }, 0.01f)
        assertEquals(10f, sorted[1].quad.minOf { it.x }, 0.01f)
        assertEquals(40f, sorted[2].quad.minOf { it.x }, 0.01f)
    }

    @Test
    fun googleResponseParsersExtractTranslatedSegments() {
        assertEquals("你好世界", OnlineTranslator.parseGoogleGtx("[[[\"你好\",\"Hello\",null,null,10],[\"世界\",\"world\",null,null,10]],null,\"en\"]"))
        assertEquals("你好世界", OnlineTranslator.parseGoogleWeb("[{\"trans\":\"你好\"},{\"trans\":\"世界\"}]"))
    }

    @Test
    fun chineseDetectionDistinguishesChineseAndForeignText() {
        assertTrue(isChineseText("这是一段简体中文说明文字"))
        assertTrue(isChineseText("這是一段繁體中文說明文字"))
        assertTrue(isChineseText("中文 Hello 混合，但中文为主"))
        assertFalse(isChineseText("Hello world, this is an English sentence."))
        assertFalse(isChineseText("こんにちは、日本語のテキストです"))
        assertFalse(isChineseText("日本語の漢字が多い文章、これは翻訳が必要です"))
        assertFalse(isChineseText("안녕하세요 한국어 문장입니다"))
    }

    @Test
    fun cacheKeyIsStableForSameUrl() {
        assertEquals(FloorOcrCache.keyFor("https://example.com/a.png"), FloorOcrCache.keyFor("https://example.com/a.png"))
        assertFalse(FloorOcrCache.keyFor("https://example.com/a.png") == FloorOcrCache.keyFor("https://example.com/b.png"))
    }

    @Test
    fun cropPaddingFollowsShortSideForLongTextLines() {
        // A 1400x24 English line must not gain 42px of vertical padding from its width.
        assertEquals(2f, computeCropPadding(1400f, 24f), 0.01f)
        assertEquals(2.4f, computeCropPadding(1400f, 80f), 0.01f)
        // Square boxes are unchanged by taking the min side.
        assertEquals(3f, computeCropPadding(100f, 100f), 0.01f)
    }

    @Test
    fun recognitionResizePreservesAspectRatioForLongEnglishLines() {
        // Long line (1400x62 -> desired width 1084) stays at full height 48, no horizontal squash.
        val normal = computeOcrRecResize(1400, 62)
        assertEquals(1084, normal.width)
        assertEquals(48, normal.height)
        assertEquals(1084, normal.inputWidth)
        assertEquals(0, normal.yOffset)

        // Extremely wide line: cap width by scaling height down and center-padding vertically.
        val extreme = computeOcrRecResize(4000, 62)
        assertEquals(2048, extreme.width)
        assertEquals(32, extreme.height)
        assertEquals(2048, extreme.inputWidth)
        assertEquals(8, extreme.yOffset)

        // Short line: right-pad to the 320-column minimum.
        val short = computeOcrRecResize(200, 62)
        assertEquals(155, short.width)
        assertEquals(48, short.height)
        assertEquals(320, short.inputWidth)
    }
}
