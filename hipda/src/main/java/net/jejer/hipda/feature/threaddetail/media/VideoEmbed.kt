package net.jejer.hipda.feature.threaddetail.media

import net.jejer.hipda.parser.threaddetail.InlineSpan
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class VideoPlatform(val displayName: String) {
    BILIBILI("哔哩哔哩"),
    YOUTUBE("YouTube"),
    YOUKU("优酷"),
    TENCENT("腾讯视频"),
    VIMEO("Vimeo"),
    DAILYMOTION("Dailymotion"),
    ACFUN("AcFun"),
    XIGUA("西瓜视频"),
}

/** Resolved inline-playable video link. [embedUrl] is always an https player/embed endpoint. */
data class VideoEmbed(
    val platform: VideoPlatform,
    val originalUrl: String,
    val embedUrl: String,
    val title: String? = null,
)

private val BILIBILI_BV_REGEX = Regex("^[Bb][Vv]([0-9A-Za-z]{10})$")
private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")
private val NUMERIC_ID_REGEX = Regex("^\\d+$")
private val AC_VIDEO_REGEX = Regex("^ac(\\d+)$", RegexOption.IGNORE_CASE)

/**
 * Resolves Bilibili / YouTube / Youku / Tencent Video / Vimeo / Dailymotion / AcFun / Xigua
 * video page URLs to their embeddable player URL. Returns `null` for non-video links.
 */
internal fun resolveVideoEmbed(rawUrl: String?, label: String? = null): VideoEmbed? {
    val raw = rawUrl?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    val host = url.host.lowercase()
    val segments = url.pathSegments.filter { it.isNotBlank() }
    val title = label?.trim()?.takeIf { it.isNotEmpty() && it != raw }

    fun hostMatches(domain: String): Boolean = host == domain || host.endsWith(".$domain")

    // Bilibili: BV/av video pages or b23.tv short links.
    if (hostMatches("bilibili.com") || hostMatches("bilibili.tv")) {
        val bvSegment = segments.firstOrNull { BILIBILI_BV_REGEX.matches(it) }?.let { it.substring(2) }
        val bvid = bvSegment ?: url.queryParameter("bvid")?.takeIf { BILIBILI_BV_REGEX.matches(it) }?.substring(2)
        val aidFromPath = segments.firstOrNull { it.startsWith("av", ignoreCase = true) && it.drop(2).all { ch -> ch.isDigit() } }?.drop(2)
        val aid = aidFromPath ?: url.queryParameter("aid")?.takeIf { value -> value.all { ch -> ch.isDigit() } }
        if (bvid != null) {
            val page = url.queryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            return VideoEmbed(
                platform = VideoPlatform.BILIBILI,
                originalUrl = raw,
                embedUrl = "https://player.bilibili.com/player.html?bvid=BV$bvid&page=$page&autoplay=0&danmaku=0&high_quality=1",
                title = title,
            )
        }
        if (!aid.isNullOrEmpty()) {
            val page = url.queryParameter("p")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            return VideoEmbed(
                platform = VideoPlatform.BILIBILI,
                originalUrl = raw,
                embedUrl = "https://player.bilibili.com/player.html?aid=$aid&page=$page&autoplay=0&danmaku=0&high_quality=1",
                title = title,
            )
        }
    }
    if (hostMatches("b23.tv")) {
        val shortPath = segments.firstOrNull() ?: return null
        return VideoEmbed(
            platform = VideoPlatform.BILIBILI,
            originalUrl = raw,
            embedUrl = "https://b23.tv/$shortPath",
            title = title,
        )
    }

    // YouTube: watch?v= / youtu.be / shorts / live / embed.
    if (hostMatches("youtube.com") || hostMatches("youtube-nocookie.com") || hostMatches("youtu.be")) {
        val id = when {
            hostMatches("youtu.be") -> segments.firstOrNull()
            segments.firstOrNull() == "watch" -> url.queryParameter("v")
            segments.firstOrNull() in setOf("shorts", "live", "embed", "v") -> segments.getOrNull(1)
            else -> null
        }?.takeIf { YOUTUBE_ID_REGEX.matches(it) }
        if (id != null) {
            return VideoEmbed(
                platform = VideoPlatform.YOUTUBE,
                originalUrl = raw,
                embedUrl = "https://www.youtube.com/embed/$id?autoplay=0&playsinline=1&rel=0",
                title = title,
            )
        }
    }

    // Youku: v.youku.com/v_show/id_X...html or player.youku.com/player.php/sid/X...
    if (hostMatches("youku.com")) {
        val id = segments.firstOrNull { it.startsWith("id_") }?.removePrefix("id_")?.removeSuffix(".html")
            ?: url.queryParameter("sid")
        if (!id.isNullOrBlank() && id.none { it.isWhitespace() }) {
            return VideoEmbed(
                platform = VideoPlatform.YOUKU,
                originalUrl = raw,
                embedUrl = "https://player.youku.com/embed/$id",
                title = title,
            )
        }
    }

    // Tencent Video: v.qq.com/x/page/{vid}.html or v.qq.com/x/cover/{cid}/{vid}.html
    if (hostMatches("qq.com") && host.startsWith("v.")) {
        val vid = segments.lastOrNull { it.endsWith(".html") }?.removeSuffix(".html")
            ?.takeIf { id -> id.isNotBlank() && id.none { it.isWhitespace() } }
        if (vid != null) {
            return VideoEmbed(
                platform = VideoPlatform.TENCENT,
                originalUrl = raw,
                embedUrl = "https://v.qq.com/txp/iframe/player.html?vid=$vid&autoplay=0",
                title = title,
            )
        }
    }

    // Vimeo: vimeo.com/{id}
    if (hostMatches("vimeo.com")) {
        val id = segments.firstOrNull { NUMERIC_ID_REGEX.matches(it) }
        if (id != null) {
            return VideoEmbed(
                platform = VideoPlatform.VIMEO,
                originalUrl = raw,
                embedUrl = "https://player.vimeo.com/video/$id?autoplay=0",
                title = title,
            )
        }
    }

    // Dailymotion: dailymotion.com/video/{id} or dai.ly/{id}
    if (hostMatches("dailymotion.com") || hostMatches("dai.ly")) {
        val id = if (hostMatches("dai.ly")) {
            segments.firstOrNull()
        } else {
            segments.indexOf("video").takeIf { it >= 0 }?.let { segments.getOrNull(it + 1) }
        }?.takeIf { it.matches(Regex("[A-Za-z0-9]+")) }
        if (id != null) {
            return VideoEmbed(
                platform = VideoPlatform.DAILYMOTION,
                originalUrl = raw,
                embedUrl = "https://www.dailymotion.com/embed/video/$id?autoplay=0",
                title = title,
            )
        }
    }

    // AcFun: acfun.cn/v/ac{id}
    if (hostMatches("acfun.cn")) {
        val id = segments.firstNotNullOfOrNull { AC_VIDEO_REGEX.matchEntire(it)?.groupValues?.get(1) }
        if (id != null) {
            return VideoEmbed(
                platform = VideoPlatform.ACFUN,
                originalUrl = raw,
                embedUrl = "https://www.acfun.cn/player/ac$id?autoplay=0",
                title = title,
            )
        }
    }

    // Xigua: ixigua.com/{id}
    if (hostMatches("ixigua.com")) {
        val id = segments.firstOrNull { NUMERIC_ID_REGEX.matches(it) }
        if (id != null) {
            return VideoEmbed(
                platform = VideoPlatform.XIGUA,
                originalUrl = raw,
                embedUrl = "https://www.ixigua.com/iframe/$id?autoplay=0",
                title = title,
            )
        }
    }

    return null
}

internal fun extractVideoEmbeds(spans: List<InlineSpan>): List<VideoEmbed> {
    val seen = LinkedHashSet<String>()
    val result = ArrayList<VideoEmbed>()
    for (span in spans) {
        if (span is InlineSpan.Link) {
            val embed = resolveVideoEmbed(span.url, span.label) ?: continue
            if (seen.add(embed.embedUrl)) result += embed
        }
    }
    return result
}

/** True when the text block contains only video link(s) / whitespace, so the raw URL line can be hidden. */
internal fun isVideoOnlyTextBlock(spans: List<InlineSpan>): Boolean {
    var sawVideo = false
    for (span in spans) {
        when (span) {
            is InlineSpan.Link -> if (resolveVideoEmbed(span.url) != null) sawVideo = true else return false
            is InlineSpan.Plain -> if (span.text.any { !it.isWhitespace() }) return false
            InlineSpan.LineBreak -> Unit
            else -> return false
        }
    }
    return sawVideo
}
