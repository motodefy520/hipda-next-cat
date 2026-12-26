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

/** 当前 OCR+翻译选项签名：服务提供方 + 硅基流动模型 ID + 是否已填 Key。 */
internal fun ocrOptionSignature(provider: OcrServiceProvider, config: SiliconFlowConfig): String {
    val keyState = if (config.apiKey.isBlank()) "nokey" else "key"
    val ocrSpaceKeyState = if (config.ocrSpaceKey.isBlank()) "sfree" else "skey"
    return "${provider.name}:${config.ocrModel.trim()}:${config.translateModel.trim()}:$keyState:$ocrSpaceKeyState"
}

/** 按 OCR 选项隔离的缓存键（同一图片在不同服务/模型下的结果互不复用）。 */
internal fun ocrCacheKeyFor(imageKey: String, provider: OcrServiceProvider, config: SiliconFlowConfig): String =
    "$imageKey@${ocrOptionSignature(provider, config)}"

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
    // v3: cloud results include both original and translated text (displayed on separate lines).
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

    /**
     * Explicitly request OCR for a long-pressed image.
     *
     * Always re-processes with the **current** OCR + translation option (provider, SiliconFlow
     * models/key) instead of returning a result cached under a previously selected option.
     */
    fun requestOcr(
        cacheKey: String,
        imageUrl: String,
        bitmapProvider: () -> Bitmap?,
    ) {
        if (!enabled) return
        val key = cacheKey.ifBlank { FloorOcrCache.keyFor(imageUrl) }
        synchronized(inFlight) {
            if (!inFlight.add(key)) return
        }
        publish(key, FloorOcrResult(recognizing = true))
        workScope.launch {
            try {
                if (!enabled) return@launch
                val source = runCatching { bitmapProvider() }.getOrNull()
                if (source == null || source.isRecycled) {
                    publish(key, FloorOcrResult(noText = true))
                    return@launch
                }
                val activeProvider = provider
                val activeConfig = _siliconFlowConfig.value
                val recognition = runCatching {
                    services.recognize(source, activeProvider, activeConfig)
                }.getOrNull()
                val original = recognition?.original.orEmpty()
                if (recognition == null || original.isBlank()) {
                    publish(key, FloorOcrResult(noText = true))
                    return@launch
                }
                val needsTranslation = ocrNeedsTranslation(original)
                // Stage 1 result is published immediately (before translation starts).
                publish(
                    key,
                    FloorOcrResult(
                        original = original,
                        translating = needsTranslation,
                    ),
                )
                if (!needsTranslation) {
                    cache.put(
                        ocrCacheKeyFor(key, activeProvider, activeConfig),
                        CachedOcrEntry(
                            original = original,
                            translationUnavailable = false,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                    return@launch
                }
                val translationResult = runCatching {
                    services.translate(original, recognition.backend, activeConfig)
                }.getOrNull()
                val translation = translationResult?.translation?.takeIf { it.isNotBlank() }
                val unavailable = translation == null
                cache.put(
                    ocrCacheKeyFor(key, activeProvider, activeConfig),
                    CachedOcrEntry(
                        original = original,
                        translation = translation,
                        translationUnavailable = unavailable,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                publish(
                    key,
                    FloorOcrResult(
                        original = original,
                        translation = translation,
                        translationUnavailable = unavailable,
                        translating = false,
                    ),
                )
            } finally {
                synchronized(inFlight) { inFlight.remove(key) }
            }
        }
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
