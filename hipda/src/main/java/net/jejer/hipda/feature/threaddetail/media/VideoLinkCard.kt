package net.jejer.hipda.feature.threaddetail.media

import android.content.ClipData
import android.content.ClipboardManager
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import net.jejer.hipda.R
import net.jejer.hipda.ui.designsystem.HiShapeTokens

/**
 * 帖子正文中的视频链接卡片入口：哔哩哔哩走原生页内播放（星槎流程），YouTube 走应用内浏览器。
 */
@Composable
internal fun VideoLinkCard(
    videoUrl: String,
    slotKey: String,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    when {
        VideoLinkResolver.isBilibiliUrl(videoUrl) ->
            BilibiliVideoCard(videoUrl = videoUrl, slotKey = slotKey, onOpenExternal = onOpenExternal, modifier = modifier)
        VideoLinkResolver.isYouTubeUrl(videoUrl) ->
            YouTubeVideoCard(videoUrl = videoUrl, onOpenInAppBrowser = onOpenExternal, modifier = modifier)
    }
}

/**
 * 哔哩哔哩视频卡片，交互与界面与星槎一致：
 * 紧凑卡片 → 单击立即切换为播放态并后台解析直链 → 原生 MediaPlayer 页内播放；
 * 画面下方一行为进度条 + 播放/暂停 + 时间 + 复制链接 + 全屏 + 收起视频；解析成功后在卡片下方显示视频标题。
 *
 * 画面使用独立图层并强制顶置的 SurfaceView：不受正文液态玻璃离屏录制与 Compose 绘制层遮挡影响；
 * 必须等 Surface 创建完成后才调用播放器，避免无画面输出启动。
 */
@Composable
private fun BilibiliVideoCard(
    videoUrl: String,
    slotKey: String,
    onOpenExternal: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val playerState by VideoPlayerController.state.collectAsStateWithLifecycle()
    val isCurrent = playerState.key == slotKey
    var resolved by remember(slotKey) { mutableStateOf<ResolvedVideo?>(null) }
    var resolving by remember(slotKey) { mutableStateOf(false) }
    var retryToken by remember(slotKey) { mutableIntStateOf(0) }
    var inlineSurfaceReady by remember(slotKey) { mutableStateOf(false) }
    var fullscreen by remember(slotKey) { mutableStateOf(false) }
    var copied by remember(slotKey) { mutableStateOf(false) }

    val badgeLabel = stringResource(R.string.thread_detail_bili_badge)
    val parsingLabel = stringResource(R.string.thread_detail_bili_parsing)
    val failedLabel = stringResource(R.string.thread_detail_bili_failed)
    val browserLabel = stringResource(R.string.thread_detail_bili_open_browser)
    val retryLabel = stringResource(R.string.thread_detail_video_retry)
    val copyLabel = stringResource(R.string.thread_detail_more_copy_link)
    val copiedLabel = stringResource(R.string.thread_detail_video_copied)
    val fullscreenLabel = stringResource(R.string.thread_detail_video_fullscreen)
    val closeFullscreenLabel = stringResource(R.string.thread_detail_video_close_fullscreen)
    val collapseLabel = stringResource(R.string.thread_detail_bili_collapse)

    fun copyLink() {
        runCatching {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(copyLabel, videoUrl))
        }
        copied = true
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500L)
            copied = false
        }
    }

    // 点击卡片即占用播放键；直链解析在后台进行。
    LaunchedEffect(isCurrent, retryToken) {
        if (!isCurrent || resolving) return@LaunchedEffect
        resolving = true
        resolved = withContext(Dispatchers.IO) {
            runCatching { VideoLinkResolver.resolveBilibili(videoUrl) }.getOrNull()
        }
        resolving = false
        if (resolved == null) VideoPlayerController.fail(slotKey)
    }

    // 直链与画面 Surface 都就绪后才开始播放（全屏时由全屏 Surface 就绪触发）。
    LaunchedEffect(resolved, isCurrent, inlineSurfaceReady, fullscreen) {
        val video = resolved ?: return@LaunchedEffect
        if (!isCurrent || playerState.playing || playerState.failed) return@LaunchedEffect
        if (!fullscreen && !inlineSurfaceReady) return@LaunchedEffect
        VideoPlayerController.play(context, slotKey, video.playUrl)
    }

    DisposableEffect(slotKey) {
        onDispose { VideoPlayerController.stop(slotKey) }
    }

    if (!isCurrent) {
        CompactVideoCard(
            badge = badgeLabel,
            hint = stringResource(R.string.thread_detail_video_play_hint),
            accent = Color(0xFFFB7299),
            icon = Icons.Rounded.PlayArrow,
            onClick = {
                resolved = null
                fullscreen = false
                inlineSurfaceReady = false
                VideoPlayerController.claim(slotKey)
            },
            modifier = modifier,
        )
        return
    }

    val ratio = if (playerState.videoWidth > 0 && playerState.videoHeight > 0) {
        (playerState.videoWidth.toFloat() / playerState.videoHeight).coerceIn(0.5f, 2.4f)
    } else {
        16f / 9f
    }

    // 解析完成前显示状态块；解析完成后立即渲染视频图层，由 Surface 就绪触发播放。
    val showStatus = resolving || (resolved == null && playerState.preparing) || playerState.failed

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (!fullscreen) {
            VideoStage(
                ratio = ratio,
                preparing = !playerState.failed && showStatus,
                failed = playerState.failed,
                parsingLabel = parsingLabel,
                failedLabel = failedLabel,
                retryLabel = retryLabel,
                browserLabel = browserLabel,
                onSurfaceReady = {
                    inlineSurfaceReady = true
                    VideoPlayerController.attachSurface(slotKey, it, fullscreen = false)
                },
                onSurfaceDestroyed = {
                    inlineSurfaceReady = false
                    VideoPlayerController.detachSurface(slotKey, it, fullscreen = false)
                },
                onRetry = {
                    resolved = null
                    retryToken++
                    VideoPlayerController.claim(slotKey)
                },
                onOpenBrowser = { onOpenExternal(videoUrl) },
            )
            VideoBottomBar(
                dark = false,
                playing = playerState.playing,
                positionMs = playerState.positionMs,
                durationMs = playerState.durationMs,
                copyLabel = if (copied) copiedLabel else copyLabel,
                fullscreenLabel = fullscreenLabel,
                collapseLabel = collapseLabel,
                onTogglePlayPause = { VideoPlayerController.togglePlayPause() },
                onSeek = { VideoPlayerController.seekTo(it) },
                onCopy = ::copyLink,
                onFullscreen = { fullscreen = true },
                onCollapse = { VideoPlayerController.stop(slotKey) },
            )
        }
        val title = resolved?.title.orEmpty()
        if (title.isNotBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Column(
                Modifier.fillMaxSize().background(Color.Black),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                VideoStage(
                    ratio = ratio,
                    fullscreen = true,
                    preparing = !playerState.failed && showStatus,
                    failed = playerState.failed,
                    parsingLabel = parsingLabel,
                    failedLabel = failedLabel,
                    retryLabel = retryLabel,
                    browserLabel = browserLabel,
                    onSurfaceReady = { VideoPlayerController.attachSurface(slotKey, it, fullscreen = true) },
                    onSurfaceDestroyed = { VideoPlayerController.detachSurface(slotKey, it, fullscreen = true) },
                    onRetry = {
                        resolved = null
                        retryToken++
                        VideoPlayerController.claim(slotKey)
                    },
                    onOpenBrowser = { onOpenExternal(videoUrl) },
                )
                VideoBottomBar(
                    dark = true,
                    playing = playerState.playing,
                    positionMs = playerState.positionMs,
                    durationMs = playerState.durationMs,
                    copyLabel = if (copied) copiedLabel else copyLabel,
                    fullscreenLabel = closeFullscreenLabel,
                    collapseLabel = collapseLabel,
                    onTogglePlayPause = { VideoPlayerController.togglePlayPause() },
                    onSeek = { VideoPlayerController.seekTo(it) },
                    onCopy = ::copyLink,
                    onFullscreen = { fullscreen = false },
                    onCollapse = {
                        fullscreen = false
                        VideoPlayerController.stop(slotKey)
                    },
                )
            }
        }
    }
}

/**
 * 星槎式紧凑卡片：44dp 圆角色块内播放图标 + 平台名 + 提示。
 */
@Composable
private fun CompactVideoCard(
    badge: String,
    hint: String,
    accent: Color,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(HiShapeTokens.Medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), HiShapeTokens.Medium)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/**
 * 视频画面区。内联（非全屏）时画面用强制顶置的 SurfaceView，位于独立图层、不受正文液态玻璃离屏录制
 * 与 Compose 背景层遮挡；因此顶置期间画面区域内不再叠加任何 Compose 元素，
 * 解析中 / 失败态改为直接显示纯 Compose 状态块（此时不渲染 SurfaceView）。全屏为独立窗口，无需顶置。
 */
@Composable
private fun VideoStage(
    ratio: Float,
    preparing: Boolean,
    failed: Boolean,
    parsingLabel: String,
    failedLabel: String,
    retryLabel: String,
    browserLabel: String,
    onSurfaceReady: (Surface) -> Unit,
    onSurfaceDestroyed: (Surface) -> Unit,
    onRetry: () -> Unit,
    onOpenBrowser: () -> Unit,
    fullscreen: Boolean = false,
) {
    val configuration = LocalConfiguration.current
    val screenWidth = configuration.screenWidthDp.dp - 24.dp
    val screenHeight = configuration.screenHeightDp.dp
    val stageWidth: Dp
    val stageHeight: Dp
        if (fullscreen) {
            // 全屏：画面按比例居中，控制栏位于画面下方，不与顶置的视频图层重叠。
            val maxW = configuration.screenWidthDp.dp
            val maxH = screenHeight - 64.dp
            if (ratio >= 1f) {
                stageWidth = maxW
                stageHeight = minOf(maxW / ratio, maxH)
            } else {
                stageHeight = maxH
                stageWidth = minOf(maxH * ratio, maxW)
            }
        } else if (ratio >= 1f) {
        stageHeight = minOf(screenWidth / ratio, screenHeight * 0.72f)
        stageWidth = stageHeight * ratio
    } else {
        stageHeight = minOf(screenHeight * 0.62f, screenWidth / ratio)
        stageWidth = stageHeight * ratio
    }
    Box(modifier = Modifier.width(stageWidth).height(stageHeight).background(Color.Black)) {
        if (preparing || failed) {
            // 解析中 / 失败：纯 Compose 状态块，不渲染视频图层。
            Box(Modifier.fillMaxSize().background(Color(0xFF141414)), contentAlignment = Alignment.Center) {
                if (preparing) {
                    Text(parsingLabel, style = MaterialTheme.typography.bodyMedium, color = Color.White)
                } else {
                    Column(
                        modifier = Modifier
                            .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(failedLabel, style = MaterialTheme.typography.bodyMedium, color = Color.White, textAlign = TextAlign.Center)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.18f))
                                    .border(1.dp, Color.White.copy(alpha = 0.5f), CircleShape)
                                    .clickable(role = Role.Button, onClick = onRetry),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Refresh, retryLabel, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = browserLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier
                                    .background(Color.White.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                                    .clickable(role = Role.Button, onClick = onOpenBrowser)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }
        } else {
            VideoSurfaceView(
                modifier = Modifier.fillMaxSize(),
                onTop = true,
                onSurfaceReady = onSurfaceReady,
                onSurfaceDestroyed = onSurfaceDestroyed,
            )
        }
    }
}

/**
 * 画面下方控制栏（星槎 `e20.h`）：细进度条 + 播放/暂停、时间、复制链接、全屏、收起视频。
 */
@Composable
private fun VideoBottomBar(
    dark: Boolean,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    copyLabel: String,
    fullscreenLabel: String,
    collapseLabel: String,
    onTogglePlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onCopy: () -> Unit,
    onFullscreen: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentColor = if (dark) Color.White else MaterialTheme.colorScheme.onSurface
    val secondaryColor = if (dark) Color.White.copy(alpha = 0.78f) else MaterialTheme.colorScheme.onSurfaceVariant
    val actionColor = if (dark) Color.White else MaterialTheme.colorScheme.primary
    val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (dark) Color.Black.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (durationMs > 0 && size.width > 0) onSeek((durationMs * (offset.x / size.width)).toLong())
                    }
                },
            trackColor = contentColor.copy(alpha = 0.25f),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button, onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center,
            ) {
                if (playing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Box(Modifier.size(3.dp, 14.dp).background(contentColor))
                        Box(Modifier.size(3.dp, 14.dp).background(contentColor))
                    }
                } else {
                    Icon(Icons.Rounded.PlayArrow, null, tint = contentColor, modifier = Modifier.size(20.dp))
                }
            }
            Text(
                text = formatTime(positionMs) + " / " + formatTime(durationMs),
                style = MaterialTheme.typography.labelSmall,
                color = secondaryColor,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            BarAction(copyLabel, actionColor, onCopy)
            BarAction(fullscreenLabel, actionColor, onFullscreen)
            BarAction(collapseLabel, actionColor, onCollapse)
        }
    }
}

@Composable
private fun BarAction(label: String, color: Color, onClick: () -> Unit) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 4.dp),
        maxLines = 1,
    )
}

/**
 * 强制顶置的 SurfaceView：画面位于独立图层、始终压在窗口内容之上，
 * 不受正文液态玻璃离屏录制与 Compose 背景层遮挡。
 */
@Composable
private fun VideoSurfaceView(
    modifier: Modifier = Modifier,
    onTop: Boolean,
    onSurfaceReady: (Surface) -> Unit,
    onSurfaceDestroyed: (Surface) -> Unit,
) {
    val callbacks = remember { SurfaceCallbacks() }
    callbacks.onReady = onSurfaceReady
    callbacks.onDestroyed = onSurfaceDestroyed
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            SurfaceView(ctx).apply {
                if (onTop) setZOrderOnTop(true)
                getHolder().addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) {
                        callbacks.onReady?.invoke(h.surface)
                    }

                    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                        callbacks.onReady?.invoke(h.surface)
                    }

                    override fun surfaceDestroyed(h: SurfaceHolder) {
                        callbacks.onDestroyed?.invoke(h.surface)
                    }
                })
            }
        },
    )
}

private class SurfaceCallbacks {
    var onReady: ((Surface) -> Unit)? = null
    var onDestroyed: ((Surface) -> Unit)? = null
}

/** YouTube 卡片：星槎未对 YouTube 做页内播放，这里保持同款卡片，单击用应用内浏览器打开。 */
@Composable
private fun YouTubeVideoCard(
    videoUrl: String,
    onOpenInAppBrowser: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    CompactVideoCard(
        badge = stringResource(R.string.thread_detail_youtube_badge),
        hint = stringResource(R.string.thread_detail_youtube_play_hint),
        accent = Color(0xFFFF0033),
        icon = Icons.Rounded.PlayArrow,
        onClick = { onOpenInAppBrowser(videoUrl) },
        modifier = modifier,
    )
}

private fun formatTime(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    return "%02d:%02d".format(total / 60L, total % 60L)
}
