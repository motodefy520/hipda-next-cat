package net.jejer.hipda.feature.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.ImageLoader
import dagger.hilt.android.AndroidEntryPoint
import java.util.Optional
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import net.jejer.hipda.data.auth.AuthRepository
import net.jejer.hipda.data.message.ForegroundUnreadPoller
import net.jejer.hipda.data.message.NotifyRepository
import net.jejer.hipda.data.settings.SettingsRepository
import net.jejer.hipda.data.threaddetail.ThreadWarmCacheController
import net.jejer.hipda.feature.common.AppIntentConstants
import net.jejer.hipda.feature.common.ImageViewerRenderer
import net.jejer.hipda.feature.common.LoginOverlayRenderer
import net.jejer.hipda.feature.common.MessagesPaneRenderer
import net.jejer.hipda.feature.common.SearchMinePaneRenderer
import net.jejer.hipda.feature.common.SettingsProfilePaneRenderer
import net.jejer.hipda.feature.forum.ForumViewModel
import net.jejer.hipda.feature.routing.AttachmentDownloader
import net.jejer.hipda.feature.routing.EXTRA_DEEP_LINK_URL
import net.jejer.hipda.feature.threaddetail.muse.MuseShareMemory
import net.jejer.hipda.ui.designsystem.applyHiEdgeToEdge
import net.jejer.hipda.ui.designsystem.isSystemNightModeActive

/**
 * 正式主入口 Activity：承载新版 Compose 外壳 [NextAppRoot]，统一接管桌面图标启动、
 * `.ng.IntentActivity` 外部深链、桌面快捷方式与系统通知点击，并在配置变更与历史重建时避免重放旧 Intent。
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var authRepository: AuthRepository

    @Inject
    lateinit var notifyRepository: NotifyRepository

    @Inject
    lateinit var threadWarmCacheController: ThreadWarmCacheController

    @Inject
    lateinit var foregroundUnreadPoller: ForegroundUnreadPoller

    @Inject
    lateinit var imageLoader: ImageLoader

    @Inject
    lateinit var attachmentDownloader: AttachmentDownloader

    @Inject lateinit var loginOverlayRenderer: Optional<LoginOverlayRenderer>
    @Inject lateinit var messagesPaneRenderer: Optional<MessagesPaneRenderer>
    @Inject lateinit var searchMinePaneRenderer: Optional<SearchMinePaneRenderer>
    @Inject lateinit var settingsProfilePaneRenderer: Optional<SettingsProfilePaneRenderer>
    @Inject lateinit var imageViewerRenderer: Optional<ImageViewerRenderer>

    private val hostViewModel: NextAppHostViewModel by lazy(LazyThreadSafetyMode.NONE) {
        ViewModelProvider(this)[NextAppHostViewModel::class.java]
    }

    /** 最近一次已投递分享的指纹（文本哈希 + 文本长度）与时间，用于过滤系统重复投递同一 Intent。 */
    private var lastDeliveredShare: Pair<String, Long>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyHiEdgeToEdge(darkTheme = isSystemNightModeActive())
        // 普通启动（桌面/深链/通知）只在首次创建消费一次，避免旋转与历史重建重放；
        // 分享回传即使 Activity 因进程被杀后重建而带着 savedInstanceState 回来，只要尚未消费也要补处理。
        val fromHistory = isLaunchedFromHistory(intent)
        val shareIntent = isShareIntent(intent)
        val shareAlreadyHandled = savedInstanceState?.getBoolean(KEY_SHARE_INTENT_HANDLED, false) == true
        if (!fromHistory && (savedInstanceState == null || (shareIntent && !shareAlreadyHandled))) {
            deliverIncomingIntent(intent)
        }
        bindForegroundUnreadPolling(authRepository, hostViewModel, foregroundUnreadPoller)
        setContent {
            NextAppRoot(
                settingsFlow = settingsRepository.settings,
                currentAccountFlow = authRepository.currentAccount,
                smsUnreadCountFlow = notifyRepository.smsUnreadCount,
                notifyUnreadCountFlow = notifyRepository.notifyUnreadCount,
                imageLoader = imageLoader,
                loginOverlayRenderer = loginOverlayRenderer.orElse(null),
                messagesPaneRenderer = messagesPaneRenderer.orElse(null),
                searchMinePaneRenderer = searchMinePaneRenderer.orElse(null),
                settingsProfilePaneRenderer = settingsProfilePaneRenderer.orElse(null),
                imageViewerRenderer = imageViewerRenderer.orElse(null),
                attachmentDownloader = attachmentDownloader,
                hostViewModel = hostViewModel,
                forumViewModel = hiltViewModel<ForumViewModel>(),
                threadWarmCacheController = threadWarmCacheController,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deliverIncomingIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHARE_INTENT_HANDLED, true)
    }

    private fun deliverIncomingIntent(raw: Intent?) {
        val sanitized = sanitizeIncomingIntent(raw, this) ?: return
        if (sanitized.action == AppIntentConstants.INTENT_MUSE_SHARE) {
            val text = sanitized.getStringExtra(AppIntentConstants.EXTRA_MUSE_SHARE_TEXT).orEmpty()
            val fingerprint = "${text.length}:${text.hashCode()}"
            val now = SystemClock.elapsedRealtime()
            val prev = lastDeliveredShare
            if (prev != null && prev.first == fingerprint && now - prev.second < SHARE_DEDUPE_WINDOW_MS) return
            lastDeliveredShare = fingerprint to now
        }
        hostViewModel.submitIncomingIntent(sanitized)
    }

    companion object {
        private const val KEY_SHARE_INTENT_HANDLED = "hi_share_intent_handled"
        private const val SHARE_DEDUPE_WINDOW_MS = 2_000L

        fun createNotificationIntent(
            context: Context,
            smsCount: Int = 0,
            threadCount: Int = 0,
            uid: String? = null,
        ): Intent = Intent(AppIntentConstants.INTENT_NOTIFICATION).setClass(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(AppIntentConstants.EXTRA_SMS_COUNT, smsCount)
            putExtra(AppIntentConstants.EXTRA_THREAD_COUNT, threadCount)
            if (!uid.isNullOrBlank()) putExtra(AppIntentConstants.EXTRA_UID, uid)
        }

        private const val MAX_MUSE_SHARE_CHARS = 200_000

        internal fun isLaunchedFromHistory(intent: Intent?): Boolean =
            intent != null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0

        /**
         * 导出入口安全边界：只提取已知字段构造干净 Intent，免疫不可反序列化 Extra 导致的 `BadParcelableException`，
         * 并显式丢弃 [AppIntentConstants.EXTRA_USERNAME] 等不信任字段。
         */
        internal fun sanitizeIncomingIntent(raw: Intent?, context: Context? = null): Intent? {
            if (raw == null) return null
            val action = raw.action
            val data = raw.data
            // 分享接收：只提取纯文本，剔除其他 Extra 与 Uri 权限，防止不可信数据进入宿主。
            // 兼容 ACTION_SEND / ACTION_SEND_MULTIPLE，以及正文放在 EXTRA_TEXT、ClipData 或文本流中的各种分享方式。
            if (isShareAction(action)) {
                val sharedText = extractActionSendText(raw, context)
                return Intent(AppIntentConstants.INTENT_MUSE_SHARE).apply {
                    if (!sharedText.isNullOrBlank()) {
                        putExtra(
                            AppIntentConstants.EXTRA_MUSE_SHARE_TEXT,
                            sharedText.take(MAX_MUSE_SHARE_CHARS),
                        )
                    }
                    // 附上最近一次导出给 Muse 的帖子：分享文本丢失隐藏标记/TID 时，用户确认后仍可回填到原帖。
                    if (context != null) {
                        MuseShareMemory.lastExport(context)?.let { last ->
                            putExtra(AppIntentConstants.EXTRA_MUSE_LAST_TID, last.tid)
                            putExtra(AppIntentConstants.EXTRA_MUSE_LAST_TITLE, last.title)
                        }
                    }
                }
            }
            val explicitUrl = runCatching { raw.getStringExtra(EXTRA_DEEP_LINK_URL) }.getOrNull()
            val smsCount = runCatching { raw.getIntExtra(AppIntentConstants.EXTRA_SMS_COUNT, 0) }.getOrDefault(0)
            val threadCount = runCatching { raw.getIntExtra(AppIntentConstants.EXTRA_THREAD_COUNT, 0) }.getOrDefault(0)
            val uid = runCatching { raw.getStringExtra(AppIntentConstants.EXTRA_UID) }.getOrNull()
            return Intent(action).apply {
                if (data != null) this.data = data
                if (explicitUrl != null) putExtra(EXTRA_DEEP_LINK_URL, explicitUrl)
                if (action == AppIntentConstants.INTENT_NOTIFICATION) {
                    putExtra(AppIntentConstants.EXTRA_SMS_COUNT, smsCount)
                    putExtra(AppIntentConstants.EXTRA_THREAD_COUNT, threadCount)
                    if (!uid.isNullOrBlank()) putExtra(AppIntentConstants.EXTRA_UID, uid)
                }
            }
        }

        internal fun isShareIntent(intent: Intent?): Boolean = isShareAction(intent?.action)

        internal fun isShareAction(action: String?): Boolean =
            action == Intent.ACTION_SEND || action == Intent.ACTION_SEND_MULTIPLE

        /** 兼容 EXTRA_TEXT（含 ACTION_SEND_MULTIPLE 的列表）、ClipData 文本项与文本 MIME 内容流三种分享载体。 */
        private fun extractActionSendText(raw: Intent, context: Context?): String? {
            val chunks = ArrayList<String>()
            fun collect(value: Any?) {
                when (value) {
                    null -> Unit
                    is CharSequence -> value.toString().takeIf { it.isNotBlank() }?.let(chunks::add)
                    is Iterable<*> -> value.forEach(::collect)
                    is Array<*> -> value.forEach(::collect)
                }
            }
            collect(runCatching { raw.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull())
            collect(runCatching { raw.getCharSequenceExtra(AppIntentConstants.EXTRA_MUSE_SHARE_TEXT) }.getOrNull())
            // ACTION_SEND_MULTIPLE 时 EXTRA_TEXT 可能是 ArrayList<CharSequence>，getCharSequenceExtra 取不到。
            collect(runCatching { raw.extras?.get(Intent.EXTRA_TEXT) }.getOrNull())

            val streamUris = ArrayList<Uri>()
            fun collectUris(value: Any?) {
                when (value) {
                    is Uri -> streamUris.add(value)
                    is Iterable<*> -> value.forEach(::collectUris)
                    is Array<*> -> value.forEach(::collectUris)
                }
            }
            val clip = runCatching { raw.clipData }.getOrNull()
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    val item = runCatching { clip.getItemAt(i) }.getOrNull() ?: continue
                    collect(runCatching { item.text }.getOrNull())
                    collectUris(runCatching { item.uri }.getOrNull())
                }
            }
            collectUris(runCatching { raw.extras?.get(Intent.EXTRA_STREAM) }.getOrNull())
            val dataUri = raw.data
            if (dataUri != null && (dataUri.scheme == "content" || dataUri.scheme == "file")) collectUris(dataUri)

            if (chunks.isEmpty() && streamUris.isNotEmpty() && context != null) {
                for (uri in streamUris.distinct()) {
                    val mime = runCatching { raw.type }.getOrNull()?.takeIf { it.startsWith("text/", ignoreCase = true) }
                        ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    if (mime != null && !mime.startsWith("text/", ignoreCase = true)) continue
                    val text = runCatching {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            stream.bufferedReader(Charsets.UTF_8).readText()
                        }
                    }.getOrNull()
                    if (!text.isNullOrBlank()) collect(text)
                }
            }
            return chunks.distinct().joinToString("\n").takeIf { it.isNotBlank() }
        }
    }
}

internal fun LifecycleOwner.bindForegroundUnreadPolling(
    authRepository: AuthRepository,
    hostViewModel: NextAppHostViewModel,
    foregroundUnreadPoller: ForegroundUnreadPoller,
) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.RESUMED) {
            combine(
                authRepository.currentAccount.map { it?.uid }.distinctUntilChanged(),
                hostViewModel.state.map { it.selectedDestination to it.selectedSidebarEntry }.distinctUntilChanged(),
            ) { _, _ -> }.collect { launch { foregroundUnreadPoller.pollIfDue() } }
        }
    }
}
