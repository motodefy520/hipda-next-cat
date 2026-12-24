package net.jejer.hipda.feature.threaddetail.ocr

import android.content.Context
import android.graphics.Bitmap
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.jejer.hipda.data.settings.TranslationService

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
 * App-wide coordinator for on-device PP-OCRv5 recognition and online translation of recognized text.
 *
 * Recognition is explicitly triggered by long-pressing an image — never automatically on scroll.
 * Only the decoded bitmap is handed to the local ONNX engine; images are never uploaded.
 * Translation operates strictly on the recognized text (never the image), only when the recognized
 * text is not Simplified/Traditional Chinese, using the configured primary/backup online services
 * plus domestic keyless fallbacks.
 */
class ThreadOcrCoordinator private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val modelManager = PpOcrv5ModelManager(appContext)
    // v2: previous cache stored truncated English results from the unfixed crop/rec geometry.
    private val cache = FloorOcrCache(File(appContext.filesDir, "floor_ocr_cache_v2.json"))
    private val workScope = CoroutineScope(SupervisorJob() + Executors.newSingleThreadExecutor { r ->
        Thread(r, "hipda-ocr").apply { isDaemon = true }
    }.asCoroutineDispatcher())
    private val engineLock = Mutex()
    @Volatile
    private var engine: PpOcrv5Engine? = null

    @Volatile
    private var enabled = false
    @Volatile
    private var translationService: TranslationService = TranslationService.GOOGLE
    private val inFlight = HashSet<String>()
    private val pendingRequests = HashMap<String, () -> Unit>()

    val modelState: StateFlow<OcrModelState> = modelManager.state

    private val _results = MutableStateFlow<Map<String, FloorOcrResult>>(emptyMap())
    val results: StateFlow<Map<String, FloorOcrResult>> = _results.asStateFlow()

    init {
        // If the user long-pressed an image while the model was still downloading,
        // resume those requests automatically once the model becomes ready.
        workScope.launch {
            modelState.collect { state ->
                if (state.status == OcrModelStatus.READY) {
                    val queued = synchronized(pendingRequests) {
                        val copy = pendingRequests.values.toList()
                        pendingRequests.clear()
                        copy
                    }
                    queued.forEach { it() }
                }
            }
        }
    }

    fun setEnabled(value: Boolean) {
        enabled = value
        if (value && !modelManager.isReady() && modelState.value.status == OcrModelStatus.IDLE) {
            workScope.launch { modelManager.ensureDownloaded() }
        }
        if (!value) synchronized(pendingRequests) { pendingRequests.clear() }
    }

    fun retryModelDownload() {
        workScope.launch { modelManager.ensureDownloaded(force = true) }
    }

    fun setTranslationService(service: TranslationService) {
        translationService = service
    }

    fun isModelReady(): Boolean = modelManager.isReady()

    /**
     * Explicitly request OCR for a long-pressed image.
     * [bitmapProvider] is invoked on the OCR worker thread only when processing is actually needed.
     */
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
        if (!modelManager.isReady()) {
            publish(key, FloorOcrResult(recognizing = true, modelDownloading = true))
            synchronized(pendingRequests) {
                pendingRequests[key] = { requestOcr(key, imageUrl, bitmapProvider) }
            }
            if (modelManager.isReady()) {
                synchronized(pendingRequests) { pendingRequests.remove(key) }?.invoke()
                return
            }
            if (modelState.value.status == OcrModelStatus.IDLE) {
                workScope.launch { modelManager.ensureDownloaded() }
            }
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
                val activeEngine = getOrCreateEngine() ?: return@launch
                val source = runCatching { bitmapProvider() }.getOrNull() ?: return@launch
                val copy = try {
                    if (source.isRecycled) null
                    else if (source.config == Bitmap.Config.ARGB_8888) source
                    else source.copy(Bitmap.Config.ARGB_8888, false)
                } catch (_: Throwable) {
                    null
                } ?: return@launch
                val recognized = try {
                    activeEngine.recognize(copy).text.trim()
                } catch (_: Throwable) {
                    ""
                } finally {
                    if (copy !== source && !copy.isRecycled) copy.recycle()
                }
                if (recognized.isEmpty()) {
                    publish(key, FloorOcrResult(noText = true))
                    return@launch
                }

                val needsTranslation = !isChineseText(recognized)
                cache.put(key, CachedOcrEntry(original = recognized, updatedAt = System.currentTimeMillis()))
                publish(key, FloorOcrResult(original = recognized, translating = needsTranslation))
                if (!needsTranslation) return@launch

                when (val outcome = OnlineTranslator(translationService).translate(recognized)) {
                    is TranslationOutcome.Success -> {
                        cache.put(
                            key,
                            CachedOcrEntry(
                                original = recognized,
                                translation = outcome.text,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                        publish(key, FloorOcrResult(original = recognized, translation = outcome.text))
                    }
                    TranslationOutcome.Unavailable -> {
                        cache.put(
                            key,
                            CachedOcrEntry(
                                original = recognized,
                                translationUnavailable = true,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                        publish(key, FloorOcrResult(original = recognized, translationUnavailable = true))
                    }
                }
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

    private suspend fun getOrCreateEngine(): PpOcrv5Engine? = engineLock.withLock {
        engine?.let { return@withLock it }
        if (!withContext(Dispatchers.IO) { modelManager.isReady() }) return@withLock null
        val created = runCatching { PpOcrv5Engine(modelManager.modelDir) }.getOrNull()
        engine = created
        created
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
