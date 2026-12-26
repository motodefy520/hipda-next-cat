package net.jejer.hipda.feature.threaddetail.ocr

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.jejer.hipda.data.settings.OcrServiceProvider
import net.jejer.hipda.data.settings.TranslationService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Encrypted SiliconFlow credentials / editable model IDs + optional OCR.space free API key. */
data class SiliconFlowConfig(
    val apiKey: String = "",
    val ocrModel: String = DEFAULT_OCR_MODEL,
    val translateModel: String = DEFAULT_TRANSLATE_MODEL,
    val ocrSpaceKey: String = "",
) {
    companion object {
        const val DEFAULT_OCR_MODEL: String = "PaddlePaddle/PaddleOCR-VL-1.5"
        const val DEFAULT_TRANSLATE_MODEL: String = "tencent/Hunyuan-MT-7B"
        const val DEFAULT_OCR_SPACE_KEY: String = "helloworld"
    }
}

/** Backend that produced the OCR text; drives which translation service is used next. */
internal enum class OcrBackend {
    BILIBILI,
    OCR_SPACE,
    SILICONFLOW,
}

/** Result of the OCR-only stage: recognized text + backend that succeeded. */
internal data class CloudOcrRecognition(
    val original: String,
    val backend: OcrBackend,
)

/** Result of the translation-only stage. */
internal data class CloudTranslation(
    val translation: String? = null,
    val unavailable: Boolean = false,
)

/** Delimiter between distinct text blocks: exactly six ASCII spaces, never a newline. */
const val OCR_BLOCK_SEPARATOR: String = "      "

/**
 * Joins distinct OCR text blocks with six spaces and strips all line-break handling.
 * Output is a single continuous line; Compose may still wrap it at the pane edge.
 */
fun formatOcrBlocks(blocks: Collection<String?>): String = blocks
    .mapNotNull { raw -> raw?.replace('\r', ' ')?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() } }
    .joinToString(OCR_BLOCK_SEPARATOR)

/**
 * Keyless cloud OCR + translation pipeline with automatic fallback, split into two stages so the
 * UI can display the recognized text immediately and append the translation afterwards:
 * Stage 1 (OCR): Bilibili Index-Translate-9B → OCR.space → SiliconFlow PaddleOCR-VL-1.5
 * Stage 2 (translation, only when front-20-chars language check asks for it): backend-appropriate
 * Bilibili text translate / Baidu transapi / SiliconFlow Hunyuan-MT-7B.
 */
internal class CloudOcrServices(
    private val httpClient: OkHttpClient = DEFAULT_CLIENT,
) {
    /** OCR-only stage with automatic fallback chain. */
    suspend fun recognize(
        bitmap: Bitmap,
        provider: OcrServiceProvider,
        siliconFlowConfig: SiliconFlowConfig,
    ): CloudOcrRecognition? = when (provider) {
        OcrServiceProvider.BILIBILI -> {
            val primary = runCatching { bilibiliOcr(bitmap) }.getOrNull()?.takeIf { it.isNotBlank() }
            if (primary != null) {
                CloudOcrRecognition(primary, OcrBackend.BILIBILI)
            } else {
                val fallback1 = runCatching { ocrSpaceOcr(bitmap, siliconFlowConfig.ocrSpaceKey) }
                    .getOrNull()?.takeIf { it.isNotBlank() }
                if (fallback1 != null) {
                    CloudOcrRecognition(fallback1, OcrBackend.OCR_SPACE)
                } else if (siliconFlowConfig.apiKey.isNotBlank()) {
                    runCatching { siliconFlowOcr(bitmap, siliconFlowConfig) }
                        .getOrNull()?.takeIf { it.isNotBlank() }
                        ?.let { CloudOcrRecognition(it, OcrBackend.SILICONFLOW) }
                } else null
            }
        }
        OcrServiceProvider.OCR_SPACE_BAIDU -> runCatching { ocrSpaceOcr(bitmap, siliconFlowConfig.ocrSpaceKey) }
            .getOrNull()?.takeIf { it.isNotBlank() }
            ?.let { CloudOcrRecognition(it, OcrBackend.OCR_SPACE) }
        OcrServiceProvider.SILICONFLOW -> if (siliconFlowConfig.apiKey.isNotBlank()) {
            runCatching { siliconFlowOcr(bitmap, siliconFlowConfig) }
                .getOrNull()?.takeIf { it.isNotBlank() }
                ?.let { CloudOcrRecognition(it, OcrBackend.SILICONFLOW) }
        } else null
    }

    /** Translation-only stage; picks provider chain according to the backend that performed OCR. */
    suspend fun translate(
        original: String,
        backend: OcrBackend,
        siliconFlowConfig: SiliconFlowConfig,
    ): CloudTranslation {
        if (original.isBlank()) return CloudTranslation(unavailable = true)
        val candidates: List<suspend () -> String?> = when (backend) {
            OcrBackend.BILIBILI -> listOf(
                { runCatching { bilibiliTranslateText(original) }.getOrNull() },
                { runCatching { baiduTranslate(original) }.getOrNull() },
                { if (siliconFlowConfig.apiKey.isNotBlank()) runCatching { siliconFlowTranslateText(original, siliconFlowConfig) }.getOrNull() else null },
            )
            OcrBackend.OCR_SPACE -> listOf(
                { runCatching { baiduTranslate(original) }.getOrNull() },
                { if (siliconFlowConfig.apiKey.isNotBlank()) runCatching { siliconFlowTranslateText(original, siliconFlowConfig) }.getOrNull() else null },
            )
            OcrBackend.SILICONFLOW -> listOf(
                { if (siliconFlowConfig.apiKey.isNotBlank()) runCatching { siliconFlowTranslateText(original, siliconFlowConfig) }.getOrNull() else null },
            )
        }
        for (candidate in candidates) {
            val translated = candidate()?.let { formatOcrBlocks(listOf(it)) }?.takeIf { it.isNotEmpty() && it != original }
            if (translated != null) return CloudTranslation(translation = translated)
        }
        return CloudTranslation(unavailable = true)
    }

    /** Bilibili free public API (vision): OCR only, no translation, so text can be shown immediately. */
    internal fun bilibiliOcr(bitmap: Bitmap): String {
        val body = buildJsonObject {
            put("model", BILIBILI_MODEL)
            put("temperature", 0.0)
            put("max_tokens", 2048)
            put("chat_template_kwargs", buildJsonObject { put("enable_thinking", false) })
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", BILIBILI_OCR_PROMPT)
                        })
                        add(buildJsonObject {
                            put("type", "image_url")
                            put("image_url", buildJsonObject { put("url", bitmap.toDataUrl()) })
                        })
                    })
                })
            })
        }.toString().toRequestBody(JSON_MEDIA)
        return parseBilibiliOcrContent(execute(bilibiliRequest(body)))
    }

    /** Bilibili same model, text-only translation pass into Simplified Chinese. */
    internal fun bilibiliTranslateText(original: String): String {
        val body = buildJsonObject {
            put("model", BILIBILI_MODEL)
            put("temperature", 0.0)
            put("max_tokens", 2048)
            put("chat_template_kwargs", buildJsonObject { put("enable_thinking", false) })
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", "将以下文本翻译成简体中文，只输出译文，不要解释。\n\n$original")
                })
            })
        }.toString().toRequestBody(JSON_MEDIA)
        val translated = formatOcrBlocks(listOf(extractChoiceContent(execute(bilibiliRequest(body)))))
        if (translated.isEmpty()) throw IllegalStateException("empty Bilibili translation")
        return translated
    }

    private fun bilibiliRequest(body: okhttp3.RequestBody): Request = Request.Builder()
        .url(BILIBILI_URL)
        .header("Content-Type", "application/json")
        .header("User-Agent", BILIBILI_UA)
        .post(body)
        .build()

    /** OCR.space (Engine 2) with user free key or `helloworld` fallback — OCR only. */
    internal fun ocrSpaceOcr(bitmap: Bitmap, ocrSpaceKey: String = ""): String {
        val jpeg = bitmap.toJpegBytes(MAX_UPLOAD_IMAGE_BYTES - 8_192)
        val effectiveKey = ocrSpaceKey.trim().ifEmpty { SiliconFlowConfig.DEFAULT_OCR_SPACE_KEY }
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("apikey", effectiveKey)
            .addFormDataPart("language", "auto")
            .addFormDataPart("isOverlayRequired", "false")
            .addFormDataPart("OCREngine", "2")
            .addFormDataPart("scale", "true")
            .addFormDataPart("file", "image.jpg", jpeg.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url("https://api.ocr.space/parse/image")
            .header("User-Agent", CHROME_UA)
            .post(multipart)
            .build()
        val root = parseJson(execute(request)).jsonObject
        if (root["IsErroredOnProcessing"].jsonPrimitiveOrNull()?.content == "true") {
            throw IllegalStateException("OCR.space processing failed")
        }
        val blocks = (root["ParsedResults"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonObject)?.get("ParsedText")?.jsonPrimitiveOrNull()?.content }
        val original = formatOcrBlocks(blocks)
        if (original.isEmpty()) throw IllegalStateException("empty OCR.space result")
        return original
    }

    /** SiliconFlow PaddleOCR-VL-1.5 — OCR only. */
    internal fun siliconFlowOcr(bitmap: Bitmap, config: SiliconFlowConfig): String {
        val key = config.apiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("missing SiliconFlow API key")
        val ocrModel = config.ocrModel.trim().ifEmpty { SiliconFlowConfig.DEFAULT_OCR_MODEL }
        val ocrBody = buildSiliconFlowBody(ocrModel, buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", "只原样提取图片中的全部文字，按阅读顺序输出。不要翻译，不要解释。")
            })
            add(buildJsonObject {
                put("type", "image_url")
                put("image_url", buildJsonObject { put("url", bitmap.toDataUrl()) })
            })
        })
        val ocrRequest = Request.Builder()
            .url(SILICONFLOW_URL)
            .header("Authorization", "Bearer $key")
            .post(ocrBody)
            .build()
        val original = formatOcrBlocks(listOf(extractChoiceContent(execute(ocrRequest))))
        if (original.isEmpty()) throw IllegalStateException("empty SiliconFlow OCR result")
        return original
    }

    /** SiliconFlow Hunyuan-MT-7B — translation only. */
    internal fun siliconFlowTranslateText(original: String, config: SiliconFlowConfig): String {
        val key = config.apiKey.trim()
        if (key.isEmpty()) throw IllegalStateException("missing SiliconFlow API key")
        val translateModel = config.translateModel.trim().ifEmpty { SiliconFlowConfig.DEFAULT_TRANSLATE_MODEL }
        val translateBody = buildSiliconFlowBody(translateModel, buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", "将以下文本翻译成简体中文，只输出译文，不要解释。\n\n$original")
            })
        })
        val translateRequest = Request.Builder()
            .url(SILICONFLOW_URL)
            .header("Authorization", "Bearer $key")
            .post(translateBody)
            .build()
        val translated = formatOcrBlocks(listOf(extractChoiceContent(execute(translateRequest))))
        if (translated.isEmpty()) throw IllegalStateException("empty SiliconFlow translation")
        return translated
    }

    private suspend fun baiduTranslate(original: String): String? =
        when (val outcome = OnlineTranslator(TranslationService.BAIDU, httpClient).translate(original)) {
            is TranslationOutcome.Success -> formatOcrBlocks(listOf(outcome.text))
            TranslationOutcome.Unavailable -> null
        }

    private fun buildSiliconFlowBody(model: String, content: JsonArray) = buildJsonObject {
        put("model", model)
        put("temperature", 0.0)
        put("max_tokens", 2048)
        put("messages", buildJsonArray {
            add(buildJsonObject { put("role", "user"); put("content", content) })
        })
    }.toString().toRequestBody(JSON_MEDIA)

    private fun execute(request: Request): String {
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            return response.body?.string() ?: throw IllegalStateException("empty body")
        }
    }

    companion object {
        private const val BILIBILI_MODEL = "Index-Translate-9B"
        private const val BILIBILI_UA = "Index-Translate-Client/1.0"
        private const val BILIBILI_URL = "https://index-translate.bilibili.com/v1/chat/completions"
        private const val BILIBILI_OCR_PROMPT =
            "只原样提取图片中的全部文字，按阅读顺序输出。不要翻译，不要解释，不要补充。"
        private const val OCR_SPACE_PUBLIC_KEY = SiliconFlowConfig.DEFAULT_OCR_SPACE_KEY
        private const val SILICONFLOW_URL = "https://api.siliconflow.cn/v1/chat/completions"
        private const val MAX_IMAGE_LONG_EDGE = 1600
        private const val MIN_IMAGE_LONG_EDGE = 480
        private const val MAX_UPLOAD_IMAGE_BYTES = 200_000
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        /** Independent client: never inherits forum cookies/headers. 35s read covers Bilibili 9B cold start. */
        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(40, TimeUnit.SECONDS)
                .build()
        }

        private val json = Json { ignoreUnknownKeys = true }

        internal fun parseJson(body: String): JsonObject = json.parseToJsonElement(body).jsonObject

        private fun JsonElement?.jsonPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

        internal fun extractChoiceContent(body: String): String {
            val root = parseJson(body)
            val choices = root["choices"] as? JsonArray ?: throw IllegalStateException("missing choices")
            val message = choices.firstOrNull()?.jsonObject?.get("message")?.jsonObject
                ?: throw IllegalStateException("missing message")
            return (message["content"] as? JsonPrimitive)?.content.orEmpty()
                .replace("<think>", "")
                .let { raw ->
                    val closeIdx = raw.indexOf("</think>")
                    if (closeIdx >= 0) raw.substring(closeIdx + "</think>".length) else raw
                }.trim()
        }

        /** Flatten the OCR-only Bilibili response: paragraphs join with six spaces, no line breaks. */
        internal fun parseBilibiliOcrContent(content: String): String {
            val paragraphs = content.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.isNotEmpty() }
            val original = formatOcrBlocks(paragraphs.ifEmpty { listOf(content) })
            if (original.isEmpty()) throw IllegalStateException("empty Bilibili OCR result")
            return original
        }

        /**
         * Compress the upload image to <= 200KB (200,000 bytes) JPEG before sending to cloud OCR:
         * starts at <=1600px long edge / q82, lowers JPEG quality first, then progressively shrinks
         * the long edge down to 480px until the payload fits the 200KB budget.
         */
        internal fun Bitmap.toJpegBytes(maxBytes: Int = MAX_UPLOAD_IMAGE_BYTES): ByteArray {
            var edge = MAX_IMAGE_LONG_EDGE
            while (true) {
                val longEdge = maxOf(width, height)
                val scaled = if (longEdge > edge) {
                    val ratio = edge.toFloat() / longEdge.toFloat()
                    Bitmap.createScaledBitmap(
                        this,
                        (width * ratio).roundToInt().coerceAtLeast(1),
                        (height * ratio).roundToInt().coerceAtLeast(1),
                        true,
                    )
                } else this
                var quality = 82
                var bytes = compressJpeg(scaled, quality)
                while (bytes.size > maxBytes && quality > 32) {
                    quality -= 6
                    bytes = compressJpeg(scaled, quality)
                }
                if (scaled !== this) scaled.recycle()
                if (bytes.size <= maxBytes || edge <= MIN_IMAGE_LONG_EDGE) return bytes
                edge = if (edge > MIN_IMAGE_LONG_EDGE * 2) edge * 3 / 4 else MIN_IMAGE_LONG_EDGE
            }
        }

        private fun compressJpeg(bitmap: Bitmap, quality: Int): ByteArray {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            return out.toByteArray()
        }

        internal fun Bitmap.toDataUrl(): String =
            "data:image/jpeg;base64,${android.util.Base64.encodeToString(toJpegBytes(), android.util.Base64.NO_WRAP)}"

        private fun Float.roundToInt(): Int = kotlin.math.round(this).toInt()
    }
}
