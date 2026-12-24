package net.jejer.hipda.feature.common

/**
 * 新版统一 Intent Action 与 Extra 常量（脱离旧 `net.jejer.hipda.utils.Constants`）。
 *
 * - 快捷方式 4 个动作与 `res/xml/shortcuts.xml` 保持一致；
 * - 通知点击与 [net.jejer.hipda.feature.app.MainActivity] /
 *   [net.jejer.hipda.feature.routing.NextAppDeepLinkRouter] 共享。
 */
object AppIntentConstants {
    const val INTENT_NOTIFICATION: String = "notification"
    const val INTENT_SMS: String = "sms"
    const val INTENT_SEARCH: String = "search"
    const val INTENT_FAVORITE: String = "favorite"
    const val INTENT_NEW_POSTS: String = "new_posts"

    const val EXTRA_SMS_COUNT: String = "sms_count"
    const val EXTRA_THREAD_COUNT: String = "thread_count"
    const val EXTRA_UID: String = "uid"

    /** Muse 分享回传内部动作与清洗后纯文本 Extra（不保留外部 Intent 其余字段）。 */
    const val INTENT_MUSE_SHARE: String = "net.jejer.hipda.action.MUSE_SHARE"
    const val EXTRA_MUSE_SHARE_TEXT: String = "muse_share_text"

    /** 分享回传时由 MainActivity 附带「最近一次导出给 Muse 的帖子」信息，用于隐藏标记被应用剥离时兜底回填。 */
    const val EXTRA_MUSE_LAST_TID: String = "muse_last_export_tid"
    const val EXTRA_MUSE_LAST_TITLE: String = "muse_last_export_title"

    /**
     * 旧版遗留 Extra 键名：仅用于隐私边界剥离校验与测试，新代码严禁写入。
     */
    const val EXTRA_USERNAME: String = "username"
}
