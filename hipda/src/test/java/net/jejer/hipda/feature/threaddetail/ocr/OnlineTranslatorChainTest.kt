package net.jejer.hipda.feature.threaddetail.ocr

import net.jejer.hipda.data.settings.AppSettings
import net.jejer.hipda.data.settings.TranslationService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTranslatorChainTest {

    @Test
    fun defaultsToGoogleWithBaiduBackup() {
        assertEquals(TranslationService.GOOGLE, AppSettings().translationService)
    }

    @Test
    fun googlePrimaryUsesBaiduAsFirstFallback() {
        val chain = OnlineTranslator.translationChain(TranslationService.GOOGLE)
        assertEquals(OnlineTranslator.Provider.GOOGLE, chain[0])
        assertEquals(OnlineTranslator.Provider.BAIDU, chain[1])
        assertTrue(OnlineTranslator.Provider.MICROSOFT in chain)
    }

    @Test
    fun baiduPrimaryUsesGoogleAsFirstFallback() {
        val chain = OnlineTranslator.translationChain(TranslationService.BAIDU)
        assertEquals(OnlineTranslator.Provider.BAIDU, chain[0])
        assertEquals(OnlineTranslator.Provider.GOOGLE, chain[1])
    }

    @Test
    fun microsoftPrimaryKeepsGoogleThenBaiduFallback() {
        val chain = OnlineTranslator.translationChain(TranslationService.MICROSOFT)
        assertEquals(OnlineTranslator.Provider.MICROSOFT, chain[0])
        assertEquals(OnlineTranslator.Provider.GOOGLE, chain[1])
        assertEquals(OnlineTranslator.Provider.BAIDU, chain[2])
    }

    @Test
    fun parsesBaiduTransApiDataArray() {
        val raw = """{"from":"en","to":"zh","domain":"all","type":2,"data":[{"dst":"你好世界","prefix":"","src":"hello world"}]}"""
        assertEquals("你好世界", OnlineTranslator.parseBaiduTransApi(raw))
    }

    @Test
    fun rejectsBaiduErrorPayload() {
        val raw = """{"error":997,"msg":"unknown error"}"""
        assertEquals("", OnlineTranslator.parseBaiduTransApi(raw))
    }
}
