package net.jejer.hipda.feature.threaddetail.muse

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

/**
 * Muse 回传内容可能只是一个分享链接；先读取该链接页面的文本内容，
 * 再交给 [parseMuseSharedDraft] 提取草稿注入回复框。
 */
class MuseShareLinkResolver(
    private val client: OkHttpClient = DEFAULT_CLIENT,
    private val allowPrivateHost: Boolean = false,
) {
    suspend fun fetchLinkText(url: String): String? = withContext(Dispatchers.IO) {
        val safe = extractHttpUrls(url).firstOrNull()
            ?.takeIf { allowPrivateHost || isPublicHttpUrl(it) } ?: return@withContext null
        runCatching {
            val request = Request.Builder().url(safe).header("User-Agent", USER_AGENT).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val stream = response.body?.byteStream() ?: return@use null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                var total = 0
                while (total < MAX_RESPONSE_BYTES) {
                    val read = stream.read(buffer, 0, minOf(buffer.size, MAX_RESPONSE_BYTES - total))
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                val raw = out.toByteArray().toString(Charsets.UTF_8)
                extractTextFromSharePage(raw)
            }
        }.getOrNull()
    }

    /** 分享文本可能包含说明文字与多个链接，逐个尝试直到取到可用的页面文本。 */
    suspend fun fetchSharedText(rawText: String?): String? {
        for (url in extractHttpUrls(rawText)) {
            val text = fetchLinkText(url)?.takeIf { it.isNotBlank() } ?: continue
            return text
        }
        return null
    }

    /** 从分享页 HTML / JSON / 纯文本中提取可读文本，便于复用现有草稿解析。 */
    internal fun extractTextFromSharePage(raw: String): String? {
        val rawText = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        val text = if (rawText.startsWith("{") || rawText.startsWith("[")) decodeJsonEscapes(rawText) else rawText
        if (!text.contains('<')) return text.take(MAX_TEXT_CHARS)
        val doc = Jsoup.parse(text)
        val metaParts = doc.select("meta[property=og:description],meta[name=description]")
            .mapNotNull { it.attr("content").trim().takeIf(String::isNotEmpty) }
        val bodyText = doc.body()?.text().orEmpty().trim()
        // Jsoup 的 text() 会丢弃 HTML 注释，而隐藏标记正是注释；从原始 HTML 单独保留整段标记内容，
        // 否则回传页面里的 TID 与草稿边界都会丢失。
        val hiddenMarkerBlocks = MUSE_DRAFT_MARKER_REGEX.findAll(text)
            .map { it.value }
            .toList()
        val combined = (hiddenMarkerBlocks + metaParts + bodyText).distinct().joinToString("\n").trim()
        return combined.takeIf { it.isNotEmpty() }?.take(MAX_TEXT_CHARS)
    }

    companion object {
        private val JSON_ESCAPE_REGEX = Regex("""\\(u[0-9a-fA-F]{4}|["\\/bfnrt])""")

        private fun decodeJsonEscapes(raw: String): String =
            JSON_ESCAPE_REGEX.replace(raw) { match ->
                when (val escape = match.groupValues[1]) {
                    "n" -> "\n"
                    "r" -> "\r"
                    "t" -> "\t"
                    "b" -> "\b"
                    "f" -> "\u000C"
                    "\"" -> "\""
                    "\\" -> "\\"
                    "/" -> "/"
                    else -> if (escape.startsWith("u")) escape.substring(1).toInt(16).toChar().toString() else escape
                }
            }

        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        private const val MAX_TEXT_CHARS = 200_000

        val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        internal fun isPublicHttpUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            val host = parsed.host.lowercase()
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local")) return false
            if (host.startsWith("10.") || host.startsWith("192.168.")) return false
            if (host.startsWith("172.")) {
                val second = host.substringAfter("172.").substringBefore('.').toIntOrNull()
                if (second != null && second in 16..31) return false
            }
            return true
        }
    }
}
