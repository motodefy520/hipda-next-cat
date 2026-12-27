package net.jejer.hipda.feature.threaddetail.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal const val BILI_API_UA: String =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
internal const val BILI_REFERER: String = "https://www.bilibili.com/"

/** 视频链接所属平台。 */
internal enum class VideoPlatform(val badge: String) {
    BILIBILI("哔哩哔哩视频"),
    YOUTUBE("YouTube 视频"),
}

/** 解析成功、可直接交给原生 MediaPlayer 播放的视频。 */
internal data class ResolvedVideo(
    val key: String,
    val platform: VideoPlatform,
    val pageUrl: String,
    val playUrl: String,
    val title: String,
)

/**
 * 帖子内视频链接识别与直链解析，流程与星槎 `o20` 保持一致：
 * 1. `b23.tv` / `bili2233.cn` 短链：跟随跳转得到真实地址；
 * 2. `BV…` / `av…` / `?p=N` / 番剧 `ep…`、`ss…`；
 * 3. `x/web-interface/view`（番剧走 `pgc/view/web/season`）取 cid 与标题；
 * 4. `x/player/playurl?…&qn=64&fnval=1`（番剧走 `pgc/player/web/playurl`）取 `durl[0].url` 单段 progressive 流。
 */
internal object VideoLinkResolver {
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val bvRegex = Regex("BV[0-9A-Za-z]{10}")
    private val avRegex = Regex("av(\\d+)")
    private val pageRegex = Regex("[?&]p=(\\d+)")
    private val epRegex = Regex("/bangumi/play/ep(\\d+)")
    private val ssRegex = Regex("/bangumi/play/ss(\\d+)")

    fun isBilibiliUrl(rawUrl: String?): Boolean {
        val url = rawUrl?.trim()?.toHttpUrlOrNull() ?: return false
        val host = url.host.lowercase()
        if (isShortHost(host)) return url.encodedPath.length > 1
        if (host == "bilibili.com" || host.endsWith(".bilibili.com")) {
            return url.encodedPath.startsWith("/video/") || url.encodedPath.startsWith("/bangumi/play/")
        }
        return false
    }

    private fun isShortHost(host: String): Boolean =
        host == "b23.tv" || host.endsWith(".b23.tv") || host == "bili2233.cn"

    /** 同一视频的稳定去重键（忽略查询参数差异），用于避免同一楼层重复出卡片。 */
    fun bilibiliKey(rawUrl: String): String? {
        val url = rawUrl.trim().toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        val path = url.encodedPath
        if (isShortHost(host)) return "short:" + path.trim('/').substringBefore('/').takeIf { it.isNotEmpty() }
        epRegex.find(path)?.let { return "ep:" + it.groupValues[1] }
        ssRegex.find(path)?.let { return "ss:" + it.groupValues[1] }
        bvRegex.find(path)?.let { return it.value }
        avRegex.find(path)?.let { return "av" + it.groupValues[1] }
        return null
    }

    fun isYouTubeUrl(rawUrl: String?): Boolean = youTubeId(rawUrl) != null

    fun youTubeKey(rawUrl: String): String? = youTubeId(rawUrl)?.let { "yt:" + it }

    private fun youTubeId(rawUrl: String?): String? {
        val url = rawUrl?.trim()?.toHttpUrlOrNull() ?: return null
        val host = url.host.lowercase()
        val segments = url.pathSegments
        val candidate = when {
            host == "youtu.be" -> segments.firstOrNull()
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtube-nocookie.com" ->
                when (segments.firstOrNull()) {
                    "watch" -> url.queryParameter("v")
                    "shorts", "live", "embed", "v" -> segments.getOrNull(1)
                    else -> null
                }
            else -> null
        }
        return candidate?.takeIf { it.length == 11 && it.all { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '-' } }
    }

    fun resolveBilibili(rawUrl: String): ResolvedVideo? {
        var effective = rawUrl.trim()
        val parsed = effective.toHttpUrlOrNull() ?: return null
        if (isShortHost(parsed.host.lowercase())) {
            effective = followShortLink(effective) ?: return null
        }
        val url = effective.toHttpUrlOrNull() ?: return null
        val path = url.encodedPath
        epRegex.find(path)?.let { return resolveBangumi(epId = it.groupValues[1], seasonId = null, effective) }
        ssRegex.find(path)?.let { return resolveBangumi(epId = null, seasonId = it.groupValues[1], effective) }

        val bv = bvRegex.find(path)?.value
        val av = if (bv == null) avRegex.find(path)?.groupValues?.getOrNull(1) else null
        if (bv == null && av == null) return null
        val page = pageRegex.find(effective)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceAtLeast(1) ?: 1

        val viewQuery = if (bv != null) "bvid=$bv" else "aid=$av"
        val view = getJsonObject("https://api.bilibili.com/x/web-interface/view?$viewQuery") ?: return null
        val data = view.obj("data") ?: return null
        val cid = data.arr("pages")?.getOrNull(page - 1)?.obj()?.long("cid")
            ?: data.long("cid")
            ?: return null
        val resolvedBv = data.str("bvid")?.takeIf { it.isNotEmpty() } ?: bv.orEmpty()
        val title = data.str("title").orEmpty()

        val play = getJsonObject(
            "https://api.bilibili.com/x/player/playurl?bvid=$resolvedBv&cid=$cid&qn=64&fnval=1",
        ) ?: return null
        val playUrl = extractDurlUrl(play) ?: return null
        return ResolvedVideo(
            key = bilibiliKey(rawUrl) ?: effective,
            platform = VideoPlatform.BILIBILI,
            pageUrl = effective,
            playUrl = playUrl,
            title = title,
        )
    }

    /** 番剧：`pgc/view/web/season` 取 aid/cid，再走 `pgc/player/web/playurl`。 */
    private fun resolveBangumi(epId: String?, seasonId: String?, pageUrl: String): ResolvedVideo? {
        val query = if (epId != null) "ep_id=$epId" else "season_id=$seasonId"
        val season = getJsonObject("https://api.bilibili.com/pgc/view/web/season?$query") ?: return null
        val result = season.obj("result") ?: return null
        val episodes = result.arr("episodes") ?: return null
        val episode = episodes.firstOrNull()?.obj()?.let { first ->
            if (epId == null) first else episodes.mapNotNull { it.obj() }.firstOrNull { it.long("id")?.toString() == epId } ?: first
        } ?: return null
        val aid = episode.long("aid") ?: return null
        val cid = episode.long("cid") ?: return null
        val title = episode.str("title")?.takeIf { it.isNotEmpty() } ?: result.str("season_title").orEmpty()
        val play = getJsonObject(
            "https://api.bilibili.com/pgc/player/web/playurl?aid=$aid&cid=$cid&qn=64&fnval=1",
        ) ?: return null
        val playUrl = extractDurlUrl(play) ?: return null
        return ResolvedVideo(
            key = "bangumi:" + (epId?.let { "ep$it" } ?: "ss$seasonId"),
            platform = VideoPlatform.BILIBILI,
            pageUrl = pageUrl,
            playUrl = playUrl,
            title = title,
        )
    }

    private fun extractDurlUrl(root: JsonObject): String? {
        val data = root.obj("data") ?: root.obj("result") ?: return null
        return data.arr("durl")?.firstOrNull()?.obj()?.str("url")
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun followShortLink(shortUrl: String): String? {
        val request = Request.Builder().url(shortUrl).header("User-Agent", BILI_API_UA).build()
        return runCatching { client.newCall(request).execute().use { it.request.url.toString() } }.getOrNull()
    }

    private fun getJsonObject(url: String): JsonObject? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", BILI_API_UA)
            .header("Referer", BILI_REFERER)
            .header("Accept", "application/json, text/plain, */*")
            .build()
        val body = runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) null else response.body?.string()
            }
        }.getOrNull() ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        // `x/` 接口带 code 字段且须为 0；`pgc/` 接口无 code，仅以 result 是否存在判断。
        val code = root["code"]
        if (code != null && (code as? JsonPrimitive)?.contentOrNull != "0") return null
        return root
    }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement?.long(): Long? = (this as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    private fun JsonObject.obj(key: String): JsonObject? = get(key).obj()
    private fun JsonObject.arr(key: String): JsonArray? = get(key).arr()
    private fun JsonObject.str(key: String): String? = get(key).str()
    private fun JsonObject.long(key: String): Long? = get(key).long()
}
