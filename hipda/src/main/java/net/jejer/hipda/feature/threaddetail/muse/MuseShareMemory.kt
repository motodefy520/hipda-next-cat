package net.jejer.hipda.feature.threaddetail.muse

import android.content.Context

/** 最近一次「发给 Muse」的帖子信息，用于分享回传丢失隐藏标记时兜底确认回填目标。 */
data class MuseExportTarget(
    val tid: String,
    val title: String,
    val exportedAtMs: Long,
)

/**
 * 本地轻量记忆（SharedPreferences）：不联网、不上传，仅保存最近一次导出的帖子编号/标题/时间，
 * 供 Muse 分享回来的文本里找不到 TID 时，在用户确认后回填到刚导出的帖子。
 */
object MuseShareMemory {
    private const val PREFS_NAME = "muse_share_memory"
    private const val KEY_TID = "last_export_tid"
    private const val KEY_TITLE = "last_export_title"
    private const val KEY_AT = "last_export_at"

    /** 超过该时长的导出不再作为兜底回填目标，避免很久以前分享的普通文本被误回填。 */
    const val MAX_FALLBACK_AGE_MS: Long = 12 * 60 * 60 * 1000L

    fun rememberExport(
        context: Context,
        tid: String,
        title: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cleanTid = tid.trim()
        if (cleanTid.isEmpty() || !cleanTid.all { it in '0'..'9' }) return
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TID, cleanTid)
                .putString(KEY_TITLE, title.trim().take(200))
                .putLong(KEY_AT, nowMs)
                .apply()
        }
    }

    fun lastExport(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
    ): MuseExportTarget? {
        val prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return null
        val tid = prefs.getString(KEY_TID, null)?.trim().orEmpty()
        if (tid.isEmpty() || !tid.all { it in '0'..'9' }) return null
        val at = prefs.getLong(KEY_AT, 0L)
        if (at <= 0L || nowMs - at > MAX_FALLBACK_AGE_MS) return null
        val title = prefs.getString(KEY_TITLE, null).orEmpty()
        return MuseExportTarget(tid = tid, title = title, exportedAtMs = at)
    }

    fun clearExport(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TID)
                .remove(KEY_TITLE)
                .remove(KEY_AT)
                .apply()
        }
    }
}
