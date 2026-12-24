package net.jejer.hipda.feature.threaddetail.muse

import net.jejer.hipda.feature.common.SafeLinkPolicy
import net.jejer.hipda.parser.threaddetail.ContentBlock
import net.jejer.hipda.parser.threaddetail.InlineSpan
import net.jejer.hipda.parser.threaddetail.PostFloor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 纯 JVM 楼层纯文本提取（供 Muse 全帖导出与楼层复制共享，不引入 Compose 依赖）。 */
fun extractMuseFloorPlainText(floor: PostFloor): String = buildList {
    for (block in floor.blocks) {
        when (block) {
            is ContentBlock.Text -> buildString {
                for (span in block.spans) {
                    when (span) {
                        is InlineSpan.Plain -> append(span.text)
                        is InlineSpan.Link -> append(span.label)
                        is InlineSpan.Email -> append(span.email)
                        is InlineSpan.Emoji -> append("[${span.normalizedKey}]")
                        is InlineSpan.SmallImage -> Unit
                        InlineSpan.LineBreak -> append('\n')
                    }
                }
            }.trim().takeIf { it.isNotEmpty() }?.let(::add)
            is ContentBlock.Quote -> listOfNotNull(
                block.authorAndTime.trim().takeIf { it.isNotEmpty() },
                block.contentText.trim().takeIf { it.isNotEmpty() },
            ).joinToString("\n").takeIf { it.isNotEmpty() }?.let(::add)
            is ContentBlock.GoToFloor -> block.label.trim().takeIf { it.isNotEmpty() }?.let(::add)
            is ContentBlock.Attachment -> block.title.trim().takeIf { it.isNotEmpty() }?.let(::add)
            is ContentBlock.Notice -> block.message.trim().takeIf { it.isNotEmpty() }?.let(::add)
            is ContentBlock.Image -> Unit
        }
    }
}.joinToString("\n")

/** 经 [SafeLinkPolicy.sanitizeHttpUrl] 校验的主帖链接，供导出文本附带原帖地址。 */
fun buildMuseSafeThreadUrl(forumServer: String, tid: String): String? {
    val cleanTid = tid.trim()
    if (cleanTid.isEmpty() || !cleanTid.all { it in '0'..'9' }) return null
    val safeServer = SafeLinkPolicy.sanitizeHttpUrl(forumServer.trim()) ?: return null
    val parsed = safeServer.toHttpUrlOrNull() ?: return null
    if (parsed.query != null || parsed.fragment != null) return null
    val isLoopback = parsed.host.equals("localhost", ignoreCase = true) || parsed.host == "127.0.0.1" || parsed.host == "::1"
    val normalizedServer = if (parsed.scheme == "http" && !isLoopback) {
        parsed.newBuilder().scheme("https").apply { if (parsed.port == 80) port(443) }.build().toString()
    } else {
        parsed.toString()
    }.trimEnd('/')
    val forumBase = if (normalizedServer.endsWith("/forum", ignoreCase = true)) "$normalizedServer/" else "$normalizedServer/forum/"
    return SafeLinkPolicy.sanitizeHttpUrl("${forumBase}viewthread.php?tid=$cleanTid")
}
