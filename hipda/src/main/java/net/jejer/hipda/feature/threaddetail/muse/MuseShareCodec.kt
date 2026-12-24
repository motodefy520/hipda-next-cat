package net.jejer.hipda.feature.threaddetail.muse

import net.jejer.hipda.parser.threaddetail.PostFloor

/** 发给 Muse 的三种处理要求（用户长按菜单选择）。 */
enum class MuseTask(val label: String, val requirement: String) {
    SUMMARIZE("总结", "请总结这个帖子的核心内容、主要观点和关键结论"),
    DRAFT_REPLY("拟回复", "请结合帖子内容拟一条回复草稿，并严格按输出约定回填"),
    FACT_CHECK("核查事实", "请核查帖子中可验证的事实陈述，列出依据或存疑之处"),
}

/** 从 Muse 分享文本中解析出的原帖编号与拟回复草稿正文。 */
data class MuseDraftPayload(
    val tid: String,
    val draft: String,
    /** true=来自隐藏标记（精确提取标记内正文）；false=分享文本丢失标记时按帖子编号降级提取。 */
    val strictMarker: Boolean = true,
)

/**
 * Muse 拟回复时使用的隐藏标记（Markdown 渲染时不可见，分享原文中保留）：
 * `<!--HIPDA_MUSE_DRAFT tid=123456-->` + 草稿正文 + `<!--/HIPDA_MUSE_DRAFT-->`
 * 标记外允许保留解释文字，HiPDA 只提取标记内正文，绝不把说明文字填进快速回复。
 *
 * 兼容分享时注释被剥离、转义（&lt;!--）、被行内代码包裹、全角数字等情况：
 * - 标记仍可辨认但 TID 丢失/非法：严格拒绝，不猜测；
 * - 标记被完全剥离：仅当文本中出现明确的帖子编号（导出头 `帖子编号（TID）`、`TID=`、
 *   原帖链接 `tid=`、导出文件名、可见编号行 `〔HiPDA TID=123456〕`）时才降级提取，
 *   普通分享文本仍一律忽略（由宿主提示并让用户确认是否回填到刚导出的帖子）。
 */
private val MUSE_DRAFT_MARKER_REGEX =
    Regex(
        """<!--\s*HIPDA[\s_-]*MUSE[\s_-]*DRAFT\b[^>]*?-->([\s\S]*?)<!--\s*/[\s_-]*HIPDA[\s_-]*MUSE[\s_-]*DRAFT\s*-->""",
        RegexOption.IGNORE_CASE,
    )

private val MUSE_OPEN_MARKER_REGEX =
    Regex("""<!--\s*HIPDA[\s_-]*MUSE[\s_-]*DRAFT\b[^>]*?-->""", RegexOption.IGNORE_CASE)

private val MUSE_CLOSE_MARKER_REGEX =
    Regex("""<!--\s*/[\s_-]*HIPDA[\s_-]*MUSE[\s_-]*DRAFT\s*-->""", RegexOption.IGNORE_CASE)

private val MUSE_TID_ATTR_REGEX =
    Regex("""\btid\s*[:：=＝]\s*["']?\s*(\d+)""", RegexOption.IGNORE_CASE)

private val MUSE_TID_FALLBACK_REGEXES = listOf(
    Regex("""帖子编号\s*[（(]?\s*TID\s*[）)]?\s*[:：=＝]?\s*(\d+)""", RegexOption.IGNORE_CASE),
    Regex("""\bHiPDA\s*TID\s*[:：=#]?\s*(\d+)""", RegexOption.IGNORE_CASE),
    Regex("""\bTID\s*[:：=＝]?\s*["']?(\d+)["']?""", RegexOption.IGNORE_CASE),
    Regex("""帖子\s*(?:编号|ID|ID号|主题编号|tid)\s*(?:为|是|[:：=＝])\s*(\d+)""", RegexOption.IGNORE_CASE),
    Regex("""[?&]tid=(\d+)""", RegexOption.IGNORE_CASE),
    Regex("""hipda_tid_(\d+)""", RegexOption.IGNORE_CASE),
)

private val MUSE_DRAFT_SECTION_REGEX =
    Regex(
        """(?:【\s*拟回复草稿\s*】|===\s*拟回复草稿\s*===|\*\*\s*拟回复草稿\s*\*\*|草稿正文\s*[:：]|拟回复草稿\s*[:：])""",
        RegexOption.IGNORE_CASE,
    )

/** 草稿里单独成行的编号备注（例如导出约定要求的可见 `〔HiPDA TID=123456〕`）回填时自动去掉。 */
private val TID_NOTE_LINE_REGEX =
    Regex(
        """^[\s〔\[（(【—–\-]*\s*(?:HiPDA\s*)?(?:TID|帖子\s*(?:编号|ID|主题编号|原帖编号))\s*[:：=#]?\s*\d+\s*[〕\]）)】—–\-]*\s*$""",
        RegexOption.IGNORE_CASE,
    )

/** 仅由反引号组成的代码围栏行（Muse 可能把标记包成行内代码/代码块）。 */
private val CODE_FENCE_LINE_REGEX = Regex("""^\s*`{1,3}\s*$""")
private val CODE_FENCE_OPEN_REGEX = Regex("""^\s*`{3}[A-Za-z0-9_-]*\s*$""")

private val INVISIBLE_CHARS_REGEX = Regex("[\u200B-\u200D\u2060\uFEFF]")
private val HTML_LT_REGEX = Regex("""&(?:lt|#0*60|#x0*3c);""", RegexOption.IGNORE_CASE)
private val HTML_GT_REGEX = Regex("""&(?:gt|#0*62|#x0*3e);""", RegexOption.IGNORE_CASE)
private val HTML_QUOT_REGEX = Regex("""&(?:quot|#0*34|#x0*22);""", RegexOption.IGNORE_CASE)
private val HTML_APOS_REGEX = Regex("""&(?:apos|#0*39|#x0*27);""", RegexOption.IGNORE_CASE)
private val HTML_AMP_REGEX = Regex("""&amp;""", RegexOption.IGNORE_CASE)

private const val EXPORT_MARKER = "HiPDA 帖子全文导出（供 Muse 处理）"
private const val EXPORT_BODY_MARKER = "========== 帖子全文"
private const val PLACEHOLDER_DRAFT = "<草稿正文>"
private const val MAX_TID_LENGTH = 18
private const val MAX_DRAFT_LENGTH = 100_000
private const val MAX_SCAN_CHARS = 240_000

fun buildMuseDraftMarker(tid: String): String = "<!--HIPDA_MUSE_DRAFT tid=$tid-->"

/** 解析分享文本：优先严格隐藏标记；标记丢失但有明确 TID 时降级提取。无 TID 或空草稿返回 null。 */
fun parseMuseSharedDraft(rawText: CharSequence?): MuseDraftPayload? {
    if (rawText.isNullOrBlank()) return null
    val text = normalizeSharedText(rawText.toString()).take(MAX_SCAN_CHARS)
    val markerMatch = MUSE_DRAFT_MARKER_REGEX.find(text)

    if (markerMatch != null) {
        val fullMarker = markerMatch.value
        val body = markerMatch.groupValues[1]
        // 原样转发出帖导出文本时，命中只是「输出约定」里的示例标记，不能把 <草稿正文> 填进回复框。
        if (isExportEcho(text, body)) return null
        val tid = MUSE_TID_ATTR_REGEX.find(fullMarker)?.groupValues?.get(1)
            ?: MUSE_TID_ATTR_REGEX.find(body.take(200))?.groupValues?.get(1)
        // 标记存在但编号非法：保持严格拒绝，不猜测。
        val validTid = tid?.takeIf(::isValidMuseTid) ?: return null
        val cleanBody = cleanDraftBody(body, validTid)
        if (cleanBody.isEmpty() || cleanBody == PLACEHOLDER_DRAFT) return null
        return MuseDraftPayload(tid = validTid, draft = cleanBody, strictMarker = true)
    }

    // 降级路径：标记不完整（例如分享时 HTML 注释被剥离），只有明确带 TID 才接受。
    val openMarker = MUSE_OPEN_MARKER_REGEX.find(text)
    val tid = openMarker?.value?.let { MUSE_TID_ATTR_REGEX.find(it)?.groupValues?.get(1) }
        ?: findFallbackTid(text)
        ?: return null
    if (!isValidMuseTid(tid)) return null

    val afterMarker = openMarker?.let { text.substring(minOf(it.range.last + 1, text.length)) } ?: text
    val section = MUSE_DRAFT_SECTION_REGEX.find(afterMarker)
    val candidate = if (section != null) {
        afterMarker.substring(minOf(section.range.last + 1, afterMarker.length))
    } else if (text.contains(EXPORT_MARKER) || text.contains(EXPORT_BODY_MARKER)) {
        // 导出全文被原样分享回来，没有明确草稿段：不把整帖正文误填进回复框。
        return null
    } else {
        afterMarker
    }
    val draft = cleanDraftBody(candidate, tid)
    if (draft.isEmpty() || draft == PLACEHOLDER_DRAFT || draft.contains(EXPORT_BODY_MARKER)) return null
    return MuseDraftPayload(tid = tid, draft = draft, strictMarker = false)
}

/**
 * 分享文本里完全找不到帖子编号时的兜底草稿提取：
 * 只负责把「像草稿的那段文字」取出来交给宿主弹窗预览，**必须由用户确认**后才回填到最近导出的帖子。
 * 原样转发导出全文时返回 null，避免把整帖内容当草稿。
 */
fun extractMuseFallbackDraft(rawText: CharSequence?): String? {
    if (rawText.isNullOrBlank()) return null
    val text = normalizeSharedText(rawText.toString()).take(MAX_SCAN_CHARS)
    if (text.contains(EXPORT_MARKER) || text.contains(EXPORT_BODY_MARKER)) return null

    val markerMatch = MUSE_DRAFT_MARKER_REGEX.find(text)
    val openMarker = MUSE_OPEN_MARKER_REGEX.find(text)
    val candidate = when {
        markerMatch != null -> markerMatch.groupValues[1]
        openMarker != null -> {
            val after = text.substring(minOf(openMarker.range.last + 1, text.length))
            val close = MUSE_CLOSE_MARKER_REGEX.find(after)
            after.substring(0, close?.range?.first ?: after.length)
        }
        else -> {
            val section = MUSE_DRAFT_SECTION_REGEX.find(text)
            if (section != null) text.substring(minOf(section.range.last + 1, text.length)) else text
        }
    }
    val draft = cleanDraftBody(candidate, tid = null)
    if (draft.isEmpty() || draft == PLACEHOLDER_DRAFT) return null
    return draft
}

private fun isValidMuseTid(tid: String): Boolean =
    tid.length <= MAX_TID_LENGTH && tid.all { it in '0'..'9' } && tid.toLongOrNull()?.let { it > 0L } == true

private fun findFallbackTid(text: String): String? {
    for (regex in MUSE_TID_FALLBACK_REGEXES) {
        val hit = regex.find(text)?.groupValues?.get(1)?.takeIf(::isValidMuseTid)
        if (hit != null) return hit
    }
    return null
}

private fun normalizeSharedText(raw: String): String {
    var text = raw.replace("\r\n", "\n").replace('\r', '\n')
    text = INVISIBLE_CHARS_REGEX.replace(text, "")
    // HTML 转义（Muse 把标记渲染成文本时可能变成 &lt;!--...--&gt;）与 Markdown 反斜杠转义
    text = HTML_LT_REGEX.replace(text, "<")
    text = HTML_GT_REGEX.replace(text, ">")
    text = HTML_QUOT_REGEX.replace(text, "\"")
    text = HTML_APOS_REGEX.replace(text, "'")
    text = HTML_AMP_REGEX.replace(text, "&")
    text = text.replace("\\<", "<").replace("\\>", ">")
    if (text.none { it in '０'..'９' }) return text
    val sb = StringBuilder(text.length)
    for (ch in text) sb.append(if (ch in '０'..'９') '0' + (ch - '０') else ch)
    return sb.toString()
}

private fun isExportEcho(text: String, body: String): Boolean {
    if (body.trim() == PLACEHOLDER_DRAFT) return true
    return text.contains(EXPORT_MARKER) && body.contains(EXPORT_BODY_MARKER)
}

/** 清理草稿正文：去标记残片、代码围栏、编号备注行；保留正文原有排版与空行。 */
private fun cleanDraftBody(raw: String, tid: String?): String {
    var body = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
    body = MUSE_OPEN_MARKER_REGEX.replace(body, "")
    body = MUSE_CLOSE_MARKER_REGEX.replace(body, "")
    body = stripCodeFences(body)
    if (tid != null) body = stripTidHeaderLine(body, tid)
    body = stripTidNoteLines(body)
    return body.trim().take(MAX_DRAFT_LENGTH)
}

private fun stripCodeFences(text: String): String {
    val lines = text.lines().toMutableList()
    while (lines.isNotEmpty() && (CODE_FENCE_LINE_REGEX.matches(lines.first()) || CODE_FENCE_OPEN_REGEX.matches(lines.first()))) {
        lines.removeAt(0)
    }
    while (lines.isNotEmpty() && CODE_FENCE_LINE_REGEX.matches(lines.last())) {
        lines.removeAt(lines.lastIndex)
    }
    return lines.joinToString("\n")
}

private fun stripTidNoteLines(text: String): String {
    if (text.isEmpty()) return text
    val kept = text.lines().filterNot { line ->
        val trimmed = line.trim()
        trimmed.length <= 60 && TID_NOTE_LINE_REGEX.matches(trimmed)
    }
    return kept.joinToString("\n")
}

/** 标记内第一行若只是 `tid=123456` 说明，从草稿正文中去掉，避免重复。 */
private fun stripTidHeaderLine(body: String, tid: String): String {
    val firstLine = body.lineSequence().firstOrNull()?.trim() ?: return body
    if (MUSE_TID_ATTR_REGEX.find(firstLine)?.groupValues?.get(1) == tid &&
        firstLine.length <= 40 &&
        !firstLine.contains('。') && !firstLine.contains('，')
    ) {
        return body.substringAfter('\n', "")
    }
    return body
}

/** 导出文件名，便于在 Muse 中辨认帖子与任务。 */
fun buildMuseShareFileName(tid: String, task: MuseTask): String =
    "hipda_tid_${tid}_${task.name.lowercase()}.txt"

/**
 * 把全帖楼层（复用朗读的全楼补页与排序去重结果）拼成纯文本，随分享发给 Muse。
 * 包含帖子编号、任务要求、输出约定（隐藏标记 + 可见编号行）与逐楼正文；不上传服务器。
 */
fun buildThreadExportText(
    tid: String,
    floors: List<PostFloor>,
    task: MuseTask,
    fid: Int = 0,
    title: String = "",
    forumServer: String = "",
): String {
    val sorted = floors.distinctBy { it.postId }.sortedBy { it.floor }
    return buildString {
        append("HiPDA 帖子全文导出（供 Muse 处理）\n")
        append("帖子编号（TID）：$tid\n")
        if (fid > 0) append("版块编号（FID）：$fid\n")
        if (title.isNotBlank()) append("标题：${title.trim()}\n")
        buildMuseSafeThreadUrl(forumServer, tid)?.let { append("原帖链接：$it\n") }
        append("任务要求：${task.requirement}\n")
        append("\n输出约定（请严格遵守）：\n")
        append("1. 分析与解释可以写在标记之外，HiPDA 不会把它们填入回复框。\n")
        append("2. 拟回复草稿必须用隐藏标记包裹，且标记内只放最终要发布的草稿正文：\n")
        append(museDraftExample(tid)).append('\n')
        append("3. 拟回复草稿末尾请再另起一行写可见的编号：〔HiPDA TID=$tid〕（HiPDA 回填时会自动去掉这一行）。\n")
        append("4. 分享回 HiPDA 时请分享原始回复文本（不要截图）；若分享时隐藏标记被应用剥离，HiPDA 会凭这行可见编号回填；\n")
        append("   若连编号行也丢失，可另起一行写「帖子编号（TID）：$tid」和「【拟回复草稿】」，或由 HiPDA 提示后确认回填到刚导出的帖子。\n")
        append("\n========== 帖子全文（共 ${sorted.size} 楼）==========\n")
        for (floor in sorted) {
            append("\n【${floor.floor}楼】${floor.author}：\n")
            val plain = extractMuseFloorPlainText(floor).trim()
            if (plain.isEmpty()) append("（无文字内容）\n") else append(plain).append('\n')
        }
    }
}

private fun museDraftExample(tid: String): String =
    "${buildMuseDraftMarker(tid)}\n<草稿正文>\n<!--/HIPDA_MUSE_DRAFT-->\n〔HiPDA TID=$tid〕"
