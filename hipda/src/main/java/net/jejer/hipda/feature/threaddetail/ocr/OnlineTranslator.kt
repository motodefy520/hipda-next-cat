package net.jejer.hipda.feature.threaddetail.ocr

import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.jejer.hipda.data.settings.TranslationService
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface TranslationOutcome {
    data class Success(val text: String, val provider: String) : TranslationOutcome
    data object Unavailable : TranslationOutcome
}

/**
 * Online translation of OCR-recognized text only (never image bytes, never forum cookies).
 *
 * Priority: selected primary service → its designated backup (Google defaults to Baidu) →
 * remaining free online services → domestic keyless services (Volcengine, iFlytek iFlyrec).
 * If every service fails, returns [TranslationOutcome.Unavailable].
 */
internal class OnlineTranslator(
    private val primary: TranslationService,
    private val httpClient: OkHttpClient = DEFAULT_CLIENT,
) {
    suspend fun translate(text: String): TranslationOutcome {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return TranslationOutcome.Unavailable
        for (provider in translationChain(primary)) {
            val translated = runCatching { provider.translate(trimmed, httpClient) }.getOrNull()
            if (!translated.isNullOrBlank() && translated.trim() != trimmed) {
                return TranslationOutcome.Success(translated.trim(), provider.name)
            }
        }
        return TranslationOutcome.Unavailable
    }

    internal enum class Provider {
        MICROSOFT {
            override fun translate(text: String, client: OkHttpClient): String {
                val body = buildJsonArray { add(JsonPrimitive(text)) }.toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url("https://edge.microsoft.com/translate/translatetext?to=zh-Hans&isEnterpriseClient=false")
                    .header("User-Agent", EDGE_UA)
                    .post(body)
                    .build()
                val response = execute(client, request)
                val root = parseJson(response).jsonArray
                val first = root.firstOrNull()?.jsonObject ?: throw IllegalStateException("empty response")
                return first["translations"]?.jsonArray?.firstOrNull()?.jsonObject?.get("text").stringOrNull()
                    ?: throw IllegalStateException("missing translation")
            }
        },
        GOOGLE {
            override fun translate(text: String, client: OkHttpClient): String {
                val encoded = "https://translate.googleapis.com/translate_a/single".toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("client", "gtx")
                    .addQueryParameter("sl", "auto")
                    .addQueryParameter("tl", "zh-CN")
                    .addQueryParameter("dt", "t")
                    .addQueryParameter("q", text)
                    .build()
                val result = runCatching {
                    val response = execute(client, Request.Builder().url(encoded).get().build())
                    parseGoogleGtx(response)
                }.getOrElse {
                    // Secondary Google web endpoint for regions where gtx is rate-limited.
                    val alt = "https://clients5.google.com/translate_a/t".toHttpUrl()
                        .newBuilder()
                        .addQueryParameter("client", "dict-chrome-ex")
                        .addQueryParameter("sl", "auto")
                        .addQueryParameter("tl", "zh-CN")
                        .addQueryParameter("q", text)
                        .build()
                    parseGoogleWeb(execute(client, Request.Builder().url(alt).get().build()))
                }
                if (result.isBlank()) throw IllegalStateException("empty Google translation")
                return result
            }
        },
        BAIDU {
            override fun translate(text: String, client: OkHttpClient): String {
                val body = FormBody.Builder()
                    .add("from", "auto")
                    .add("to", "zh")
                    .add("query", text)
                    .build()
                val request = Request.Builder()
                    .url("https://fanyi.baidu.com/transapi")
                    .header("Origin", "https://fanyi.baidu.com")
                    .header("Referer", "https://fanyi.baidu.com/")
                    .header("User-Agent", CHROME_UA)
                    .post(body)
                    .build()
                return parseBaiduTransApi(execute(client, request)).also {
                    if (it.isBlank()) throw IllegalStateException("empty Baidu translation")
                }
            }
        },
        VOLCENGINE {
            override fun translate(text: String, client: OkHttpClient): String {
                val body = buildJsonObject {
                    put("text", text)
                    put("source_language", "auto")
                    put("target_language", "zh")
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url("https://translate.volcengine.com/crx/translate/v1/")
                    .header("Origin", "https://translate.volcengine.com")
                    .header("Referer", "https://translate.volcengine.com/")
                    .header("User-Agent", CHROME_UA)
                    .post(body)
                    .build()
                val root = parseJson(execute(client, request)).jsonObject
                val status = root["base_resp"]?.jsonObject?.get("status_code").stringOrNull()
                if (status != null && status != "0") throw IllegalStateException("Volcengine status $status")
                return root["translation"].stringOrNull()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("missing Volcengine translation")
            }
        },
        IFLYREC {
            override fun translate(text: String, client: OkHttpClient): String {
                val ts = System.currentTimeMillis().toString()
                // Auto language detection; fallback to English (2) when detection is unavailable.
                val fromId = runCatching {
                    val detectBody = buildJsonObject { put("originalText", text.take(2000)) }
                        .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                    val detectReq = Request.Builder()
                        .url("https://fanyi.iflyrec.com/TranslationService/v1/languageDetection?t=$ts")
                        .header("User-Agent", CHROME_UA)
                        .post(detectBody)
                        .build()
                    val root = parseJson(execute(client, detectReq)).jsonObject
                    root["biz"]?.jsonArray?.firstOrNull()?.jsonObject?.get("detectionLanguage").stringOrNull()?.toIntOrNull()
                }.getOrNull() ?: 2
                if (fromId == 1) throw IllegalStateException("already Chinese")

                val contents = buildJsonArray {
                    text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(20).forEach { line ->
                        add(buildJsonObject {
                            put("text", line)
                            put("frontBlankLine", 0)
                        })
                    }
                }
                val body = buildJsonObject {
                    put("from", fromId)
                    put("to", 1)
                    put("openTerminology", "false")
                    put("contents", contents)
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
                val request = Request.Builder()
                    .url("https://fanyi.iflyrec.com/TranslationService/v1/textAutoTranslation?t=$ts")
                    .header("User-Agent", CHROME_UA)
                    .post(body)
                    .build()
                val root = parseJson(execute(client, request)).jsonObject
                if (root["code"].stringOrNull() != "000000") {
                    throw IllegalStateException("iFlyrec error")
                }
                val parts = root["biz"]?.jsonArray?.mapNotNull {
                    it.jsonObject["translateResult"].stringOrNull()
                }.orEmpty()
                return parts.joinToString("\n").trim().takeIf { it.isNotEmpty() }
                    ?: throw IllegalStateException("missing iFlyrec translation")
            }
        };

        abstract fun translate(text: String, client: OkHttpClient): String
    }

    companion object {
        private const val EDGE_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36 Edg/141.0.0.0"
        private const val CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        /** Independent client: never inherits the forum's cookies/headers. */
        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private val json = Json { ignoreUnknownKeys = true }

        /** Google primary uses Baidu as its designated backup, and vice versa. */
        internal fun translationChain(primary: TranslationService): List<Provider> = when (primary) {
            TranslationService.GOOGLE -> listOf(
                Provider.GOOGLE,
                Provider.BAIDU,
                Provider.MICROSOFT,
                Provider.VOLCENGINE,
                Provider.IFLYREC,
            )
            TranslationService.BAIDU -> listOf(
                Provider.BAIDU,
                Provider.GOOGLE,
                Provider.MICROSOFT,
                Provider.VOLCENGINE,
                Provider.IFLYREC,
            )
            TranslationService.MICROSOFT -> listOf(
                Provider.MICROSOFT,
                Provider.GOOGLE,
                Provider.BAIDU,
                Provider.VOLCENGINE,
                Provider.IFLYREC,
            )
        }

        private fun parseJson(body: String): JsonElement = json.parseToJsonElement(body)

        private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.content

        private fun execute(client: OkHttpClient, request: Request): String {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
                val body = response.body?.string() ?: throw IllegalStateException("empty body")
                if (body.length > 2_000_000) throw IllegalStateException("response too large")
                return body
            }
        }

        internal fun parseGoogleGtx(body: String): String {
            val segments = (parseJson(body) as? kotlinx.serialization.json.JsonArray)
                ?.firstOrNull() as? kotlinx.serialization.json.JsonArray ?: return ""
            return segments.mapNotNull { segment ->
                (segment as? kotlinx.serialization.json.JsonArray)?.firstOrNull().stringOrNull()
            }.joinToString("")
        }

        internal fun parseGoogleWeb(body: String): String {
            val items = parseJson(body) as? kotlinx.serialization.json.JsonArray ?: return ""
            return items.mapNotNull { item ->
                val obj = item as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                obj["trans"].stringOrNull()
                    ?: obj["translation"].stringOrNull()
            }.joinToString("")
        }

        internal fun parseBaiduTransApi(body: String): String {
            val root = parseJson(body) as? kotlinx.serialization.json.JsonObject ?: return ""
            if (root["error"].stringOrNull().let { it != null && it != "0" }) return ""
            val items = root["data"] as? kotlinx.serialization.json.JsonArray
                ?: root["trans_result"] as? kotlinx.serialization.json.JsonArray
                ?: return ""
            return items.mapNotNull { item ->
                item as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                item["dst"].stringOrNull() ?: item["translation"].stringOrNull()
            }.joinToString("")
        }
    }
}

/**
 * Heuristic: Simplified/Traditional Chinese dominates → no translation needed.
 * Kana / Hangul / non-CJK scripts clearly indicate a foreign language → translate.
 */
internal fun isChineseText(text: String): Boolean {
    if (text.any { it in '\u3040'..'\u30FF' || it in '\uAC00'..'\uD7AF' }) return false
    val cjk = text.count {
        it in '\u4E00'..'\u9FFF' || it in '\u3400'..'\u4DBF' || it in '\uF900'..'\uFAFF'
    }
    if (cjk < 2) return false
    val letters = text.count { it.isLetter() }
    return cjk * 5 >= letters * 2
}
