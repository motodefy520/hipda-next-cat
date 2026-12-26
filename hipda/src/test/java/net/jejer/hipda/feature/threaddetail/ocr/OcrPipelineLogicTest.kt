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
        val ocrSpaceBlankKey = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.OCR_SPACE_BAIDU, baseConfig)
        val ocrSpaceOwnKey = ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.OCR_SPACE_BAIDU, baseConfig.copy(ocrSpaceKey = "my-free-key"))
        assertFalse(ocrSpaceBlankKey == ocrSpaceOwnKey)
        assertEquals(keySilicon, ocrCacheKeyFor("img", net.jejer.hipda.data.settings.OcrServiceProvider.SILICONFLOW, baseConfig))
    }

    @Test
    fun parseBilibiliOcrContent_flattensParagraphsWithSixSpacesAndNoNewlines() {
        assertEquals("Hello world      你好世界", CloudOcrServices.parseBilibiliOcrContent("Hello world\n\n你好世界"))
        assertEquals("这是一段中文", CloudOcrServices.parseBilibiliOcrContent("这是一段中文"))
        assertEquals("First line second line", CloudOcrServices.parseBilibiliOcrContent("First line\nsecond line"))
    }

    @Test
    fun ocrNeedsTranslation_front20CharactersRule() {
        // 简体/繁体中文、数字、常见符号与空白：不需要翻译
        assertFalse(ocrNeedsTranslation("这是一段简体中文说明 2026-12-26 19:49，价格 ¥99.00！"))
        assertFalse(ocrNeedsTranslation("這是一段繁體中文說明文字"))
        assertFalse(ocrNeedsTranslation("1234567890 ！@#￥%……&*（）——+{}"))
        assertFalse(ocrNeedsTranslation("中文 😀👍 表情符号"))
        // 外文（拉丁/日文假名/韩文等）出现在前 20 个有效字符内：需要翻译
        assertTrue(ocrNeedsTranslation("Hello world, this is an English sentence."))
        assertTrue(ocrNeedsTranslation("こんにちは、日本語のテキストです"))
        assertTrue(ocrNeedsTranslation("日本語の漢字が多い文章、これは翻訳が必要です"))
        assertTrue(ocrNeedsTranslation("안녕하세요 한국어 문장입니다"))
        assertTrue(ocrNeedsTranslation("iPhone 16 Pro 使用体验"))
        // URL / 邮箱不参与判定
        assertFalse(ocrNeedsTranslation("https://www.example.com/path/to/page"))
        assertFalse(ocrNeedsTranslation("联系 test@example.com 获取"))
        // 仅检查前 20 个有效字符：前 20 个全部为数字/符号时不触发
        assertFalse(ocrNeedsTranslation("12345678901234567890 Hello"))
        // 第 20 个字符开始出现外文字母则触发
        assertTrue(ocrNeedsTranslation("1234567890123456789 Hello"))
        // 忽略空白计数
        assertTrue(ocrNeedsTranslation("1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 H"))
    }
}
