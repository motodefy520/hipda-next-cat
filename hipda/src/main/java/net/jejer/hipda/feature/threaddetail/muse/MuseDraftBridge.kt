package net.jejer.hipda.feature.threaddetail.muse

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

/** 从 Muse 分享回传、等待对应帖子详情页消费的草稿请求（seq 防重复消费）。 */
@Immutable
data class MuseDraftRequest(
    val tid: String,
    val draft: String,
    val seq: Long,
    val strictMarker: Boolean = true,
)

/**
 * 分享回传里找不到帖子编号时的确认请求：
 * 若最近导出过帖子（[targetTid] 非空）且能提取出候选草稿（[draft] 非空），由用户确认后回填到该帖；
 * 否则仅展示收到的内容片段，避免静默无反应。
 */
@Immutable
data class MuseSharePrompt(
    val seq: Long,
    val rawText: String,
    val draft: String?,
    val targetTid: String?,
    val targetTitle: String,
)

@Immutable
data class MuseDraftBridge(
    val incomingDraft: StateFlow<MuseDraftRequest?>,
    val consume: (Long) -> Unit,
)

/** 由 NextAppRoot 提供，供当前挂载的帖子详情页一次性取出草稿并预填快速回复框。 */
val LocalMuseDraftBridge = staticCompositionLocalOf<MuseDraftBridge?> { null }
