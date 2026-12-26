package net.jejer.hipda.data.settings

/**
 * Light/dark theme mode preference.
 */
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * Light-mode eye-care background surface preset.
 */
enum class LightBackground {
    STANDARD,
    PURE_WHITE,
    WARM_PAPER,
    PALE_GREEN,
}

/**
 * Thread list row layout mode.
 */
enum class ThreadListLayout {
    STANDARD,
    AVATAR,
}

/**
 * 多栏左右排布模式：
 * - [LEFT_HAND] 左手（默认）：第一栏/第二栏/第三栏自左向右排列；
 * - [RIGHT_HAND] 右手：三栏整体从右到左镜像排列（第三栏在左、第一栏在右）。
 */
enum class PaneOrder {
    LEFT_HAND,
    RIGHT_HAND,
}

/**
 * Reading body line spacing presets.
 */
enum class LineSpacing(val multiplier: Float) {
    COMPACT(1.5f),
    STANDARD(1.65f),
    LOOSE(1.8f),
}

/**
 * Narrow-screen forum switching style preference.
 */
enum class ForumSwitchStyle {
    TABS,
    SIDEBAR,
}

/**
 * Remembered list/detail split snap position per orientation.
 */
enum class PaneSplit {
    COLLAPSED,
    DEFAULT,
    BALANCED,
}

/**
 * Preferred primary online translation service for OCR text.
 * Google defaults to Baidu as its fallback; other selections keep Google/Baidu in the chain,
 * followed by domestic keyless services if needed.
 */
enum class TranslationService {
    GOOGLE,
    BAIDU,
    MICROSOFT,
}

/** Selected cloud OCR + translation service (Bilibili / OCR.space+Baidu / SiliconFlow). */
enum class OcrServiceProvider {
    BILIBILI,
    OCR_SPACE_BAIDU,
    SILICONFLOW,
}

/**
 * Immutable snapshot of all user settings and persisted pane split states.
 */
data class AppSettings(
    // 外观与阅读
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val pureBlack: Boolean = false,
    val lightBackground: LightBackground = LightBackground.STANDARD,
    val themeSeed: String = THEME_SEED_WALLPAPER,
    val threadListLayout: ThreadListLayout = ThreadListLayout.STANDARD,
    val threadListZebra: Boolean = true,
    val fontStep: Int = DEFAULT_FONT_STEP,
    val lineSpacing: LineSpacing = LineSpacing.STANDARD,
    val swipeBackEnabled: Boolean = true,
    // 论坛与发帖
    val followedForums: List<Int> = DEFAULT_FOLLOWED_FORUMS,
    val forumSwitchStyle: ForumSwitchStyle = ForumSwitchStyle.TABS,
    val showStickyThreads: Boolean = true,
    val sortByPostTime: Map<Int, Boolean> = emptyMap(),
    val tailEnabled: Boolean = false,
    val tailText: String = "",
    val tailUrl: String = "",
    // 通知与免打扰
    val notificationsEnabled: Boolean = true,
    val silentModeEnabled: Boolean = false,
    val silentBeginMinutes: Int = DEFAULT_SILENT_BEGIN_MINUTES,
    val silentEndMinutes: Int = DEFAULT_SILENT_END_MINUTES,
    // 网络与缓存
    val forumServer: String = DEFAULT_FORUM_SERVER,
    val imageCacheLimitMb: Int = DEFAULT_IMAGE_CACHE_LIMIT_MB,
    // 更新
    val updateCheckEnabled: Boolean = false,
    // 图片文字识别与云端 OCR+翻译（默认关闭）
    val imageOcrEnabled: Boolean = false,
    val translationService: TranslationService = TranslationService.GOOGLE,
    val ocrServiceProvider: OcrServiceProvider = OcrServiceProvider.BILIBILI,

    // 界面状态
    val paneSplitPortrait: PaneSplit = PaneSplit.DEFAULT,
    val paneSplitLandscape: PaneSplit = PaneSplit.DEFAULT,
    val paneOrder: PaneOrder = PaneOrder.LEFT_HAND,
    val paneMiddleWidthPortraitDp: Int? = null,
    val paneMiddleWidthLandscapeDp: Int? = null,
    val sidebarCollapsedPortrait: Boolean = false,
    val sidebarCollapsedLandscape: Boolean = false,
    val threePaneSidebarHidden: Boolean = true,
    val paneAutoResizeAnimation: Boolean = true,
) {
    fun isSortByPostTime(fid: Int): Boolean = sortByPostTime[fid] == true

    companion object {
        const val THEME_SEED_WALLPAPER: String = "WALLPAPER"

        /** 0-based 字号档位索引：0..11 对应 14–30sp 共 12 档（新增 19sp/21sp）。 */
        const val MIN_FONT_STEP: Int = 0
        const val MAX_FONT_STEP: Int = 11
        const val DEFAULT_FONT_STEP: Int = 2

        /**
         * Legacy default followed forums: Discovery (2), Buy & Sell (6), Geek Talks (7).
         * Source: `HiUtils.java:81-82,110` (`DEFAULT_FORUMS`) and `HiSettingsHelper.java:671`.
         */
        val DEFAULT_FOLLOWED_FORUMS: List<Int> = listOf(2, 6, 7)

        const val MIN_MINUTES_OF_DAY: Int = 0
        const val MAX_MINUTES_OF_DAY: Int = 24 * 60 - 1

        /**
         * Default quiet hours window: 22:00 - 08:00.
         * Matches legacy `NotiHelper.java:49-50`.
         */
        const val DEFAULT_SILENT_BEGIN_MINUTES: Int = 22 * 60
        const val DEFAULT_SILENT_END_MINUTES: Int = 8 * 60

        /**
         * Legacy default forum server URL.
         * Source: `HiUtils.java:20` (`ForumServer`) and `HiSettingsHelper.java:1003`.
         */
        const val DEFAULT_FORUM_SERVER: String = "https://www.4d4y.com"

        /**
         * Legacy default image disk cache limit in MB.
         * Source: `MyGlideModule.java:46,52` (`DEFAULT_CACHE_SIZE`) and `pref_network.xml:29`.
         */
        const val DEFAULT_IMAGE_CACHE_LIMIT_MB: Int = 500
    }
}
