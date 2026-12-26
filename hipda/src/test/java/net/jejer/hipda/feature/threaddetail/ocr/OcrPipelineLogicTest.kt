package net.jejer.hipda.feature.threaddetail.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrPipelineLogicTest {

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
    fun formatOcrBlocks_joinsWithExactlySixSpacesAndNoNewlines() {
        assertEquals("A      B      C", formatOcrBlocks(listOf("A\n", "  B\r\n", "C")))
        assertEquals("Hello world", formatOcrBlocks(listOf("Hello\nworld")))
        assertEquals("", formatOcrBlocks(listOf("", "  ", null)))
    }

    @Test
    fun ocrCacheKeyChangesWhenProviderOrSiliconFlowModelsChange() {
        val baseConfig = SiliconFlowConfig(apiKey = "k", ocrModel = "ocr-a", translateModel = "mt-a")
        val keyBilibili = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.BILIBILI, baseConfig)
        val keyOcrSpace = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.OCR_SPACE_BAIDU, baseConfig)
        val keySilicon = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.SILICONFLOW, baseConfig)
        assertFalse(keyBilibili == keyOcrSpace)
        assertFalse(keyOcrSpace == keySilicon)
        val changedModel = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.SILICONFLOW, baseConfig.copy(ocrModel = "ocr-b"))
        assertFalse(keySilicon == changedModel)
        val changedTranslate = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.SILICONFLOW, baseConfig.copy(translateModel = "mt-b"))
        assertFalse(keySilicon == changedTranslate)
        assertEquals(keySilicon, ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.SILICONFLOW, baseConfig))
    }

    @Test
    fun parseBilibiliParagraphs_splitsOriginalAndTranslation() {
        val outcome = CloudOcrServices.parseBilibiliParagraphs("Hello world\n\n你好世界")
        assertEquals("Hello world", outcome.original)
        assertEquals("你好世界", outcome.translation)
        assertFalse(outcome.translationUnavailable)
        val single = CloudOcrServices.parseBilibiliParagraphs("这是一段中文")
        assertEquals("这是一段中文", single.original)
        assertNull(single.translation)
        assertTrue(single.translationUnavailable)
    }
}
