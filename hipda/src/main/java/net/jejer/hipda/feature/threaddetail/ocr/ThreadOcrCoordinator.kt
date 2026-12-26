package net.jejer.hipda.feature.threaddetail.ocr

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.jejer.hipda.data.security.TinkAeadProvider
import net.jejer.hipda.data.settings.OcrServiceProvider
import net.jejer.hipda.data.settings.createSiliconFlowConfigStore

data class FloorOcrResult(
    val original: String = "",
    val translation: String? = null,
    val translationUnavailable: Boolean = false,
    val translating: Boolean = false,
    val recognizing: Boolean = false,
    val modelDownloading: Boolean = false,
    val noText: Boolean = false,
)

/**
 * App-wide coordinator for cloud OCR + translation of long-pressed post images.
 *
 * Recognition is explicitly triggered by long-pressing an image — never automatically on scroll.
 * The selected cloud service (Bilibili / OCR.space+Baidu / SiliconFlow) receives the compressed
 * image; results are cached per image key and merged into the floor below that image.
 */
class ThreadOcrCoordinator private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val services = CloudOcrServices()
    private val configStore = createSiliconFlowConfigStore(appContext, TinkAeadProvider(appContext))
    // v3: cloud results include both original and translated text, joined without hard line breaks.
    private val cache = FloorOcrCache(File(appContext.filesDir, "floor_ocr_cache_v3.json"))
    private val workScope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { r ->
        Thread(r, "hipda-ocr").apply { isDaemon = true }
    }.asCoroutineDispatcher())

    @Volatile
    private var enabled = false
    @Volatile
    private var provider: OcrServiceProvider = OcrServiceProvider.BILIBILI
    private val inFlight = HashSet<String>()

    private val _siliconFlowConfig = MutableStateFlow(SiliconFlowConfig())
    val siliconFlowConfig: StateFlow<SiliconFlowConfig> = _siliconFlowConfig.asStateFlow()

    private val _results = MutableStateFlow<Map<String, FloorOcrResult>>(emptyMap())
    val results: StateFlow<Map<String, FloorOcrResult>> = _results.asStateFlow()

    init {
        workScope.launch {
            configStore.config.collect { config -> _siliconFlowConfig.value = config }
        }
    }

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun configure(provider: OcrServiceProvider) {
        this.provider = provider
    }

    fun saveSiliconFlowConfig(config: SiliconFlowConfig) {
        workScope.launch { configStore.save(config) }
    }

    /** Explicitly request OCR for a long-pressed image. */
    fun requestOcr(
        cacheKey: String,
        imageUrl: String,
        bitmapProvider: () -> Bitmap?,
    ) {
        if (!enabled) return
        val key = cacheKey.ifBlank { FloorOcrCache.keyFor(imageUrl) }
        val cached = cache.get(key)
        if (cached != null) {
            publishCached(key, cached)
            return
        }
        synchronized(inFlight) {
            if (!inFlight.add(key)) return
        }
        publish(key, FloorOcrResult(recognizing = true))
        workScope.launch {
            try {
                if (!enabled) return@launch
                val current = cache.get(key)
                if (current != null && current.original.isNotBlank()) {
                    publishCached(key, current)
                    return@launch
                }
                val source = runCatching { bitmapProvider() }.getOrNull()
                if (source == null || source.isRecycled) {
                    publish(key, FloorOcrResult(noText = true))
                    return@launch
                }
                val outcome = runCatching {
                    services.recognizeAndTranslate(source, provider, _siliconFlowConfig.value)
                }.getOrNull()
                if (outcome == null || outcome.original.isBlank()) {
                    publish(key, FloorOcrResult(noText = true))
                    return@launch
                }
                cache.put(
                    key,
                    CachedOcrEntry(
                        original = outcome.original,
                        translation = outcome.translation,
                        translationUnavailable = outcome.translationUnavailable,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                publish(
                    key,
                    FloorOcrResult(
                        original = outcome.original,
                        translation = outcome.translation,
                        translationUnavailable = outcome.translationUnavailable,
                    ),
                )
            } finally {
                synchronized(inFlight) { inFlight.remove(key) }
            }
        }
    }

    private fun publishCached(key: String, cached: CachedOcrEntry) {
        publish(
            key,
            FloorOcrResult(
                original = cached.original,
                translation = cached.translation,
                translationUnavailable = cached.translationUnavailable,
            ),
        )
    }

    private fun publish(key: String, result: FloorOcrResult) {
        _results.update { current ->
            if (current[key] == result) current else current + (key to result)
        }
    }

    companion object {
        @Volatile
        private var instance: ThreadOcrCoordinator? = null

        fun get(context: Context): ThreadOcrCoordinator =
            instance ?: synchronized(this) {
                instance ?: ThreadOcrCoordinator(context).also { instance = it }
            }
    }
}
