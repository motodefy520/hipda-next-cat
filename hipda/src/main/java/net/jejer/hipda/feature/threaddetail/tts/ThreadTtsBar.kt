package net.jejer.hipda.feature.threaddetail.tts

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.jejer.hipda.R
import net.jejer.hipda.feature.threaddetail.chrome.resolveReplySlotBackground
import net.jejer.hipda.ui.designsystem.HiShapeTokens
import net.jejer.hipda.ui.designsystem.HiTheme
import net.jejer.hipda.ui.designsystem.feedback.hiPressScale
import net.jejer.hipda.ui.designsystem.glass.HiGlassRegion
import net.jejer.hipda.ui.designsystem.glass.HiGlassState
import net.jejer.hipda.ui.designsystem.glass.HiGlassStyle
import net.jejer.hipda.ui.designsystem.glass.HiGlassSurface
import kotlin.math.abs

internal val THREAD_TTS_SPEEDS = listOf(0.8f, 1f, 1.25f, 1.5f)

private val TtsBarHorizontalMargin: Dp = 16.dp
private val TtsBarBottomGap: Dp = 8.dp
private val TtsBarControlHeight: Dp = 36.dp
private val TtsControlLightBlue: Color = Color(0xFFB3E0FF)
private val TtsControlLightBlueContent: Color = Color(0xFF123A56)

/**
 * 底部朗读控制条（与帖子底部工具条同一套液态玻璃语言）：
 * - 外层 [HiGlassRegion] + [HiGlassSurface]（[HiGlassStyle.Toolbar]，与正文 LazyColumn 的 `hiGlassSource` 严格兄弟节点），
 *   沿用工具条同款悬浮胶囊位置与圆角；朗读时工具条卸载、玻璃数量不增；
 * - 第一行：状态图标 +「第 N / 总数 楼」+ 关闭退出；
 * - 第二行：播放/暂停主按钮 + 语音选择胶囊（长名称省略）+ 单个语速胶囊图标（显示当前语速，点按向上弹出 0.8x / 1x / 1.25x / 1.5x 菜单）。
 */
@Composable
internal fun ThreadTtsBar(
    state: ThreadTtsUiState,
    glassState: HiGlassState,
    onTogglePause: () -> Unit,
    onSelectVoice: (String) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onStop: () -> Unit,
    onHeightChanged: (Dp) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val darkTheme = HiTheme.state.darkTheme
    val density = LocalDensity.current
    var showVoiceDialog by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    val closeLabel = stringResource(R.string.thread_detail_action_close)
    val status = when {
        state.preparing -> stringResource(R.string.thread_detail_tts_preparing)
        state.finished -> stringResource(R.string.thread_detail_tts_finished, state.totalFloors)
        state.playing && state.currentFloor <= 0 -> stringResource(R.string.thread_detail_tts_title)
        state.playing -> stringResource(R.string.thread_detail_tts_playing, state.currentFloor, state.totalFloors)
        state.currentFloor <= 0 -> stringResource(R.string.thread_detail_tts_title)
        else -> stringResource(R.string.thread_detail_tts_paused, state.currentFloor, state.totalFloors)
    }
    val pauseLabel = when {
        state.finished -> stringResource(R.string.thread_detail_tts_replay)
        state.playing -> stringResource(R.string.thread_detail_tts_pause)
        else -> stringResource(R.string.thread_detail_tts_resume)
    }
    val stopLabel = stringResource(R.string.thread_detail_tts_stop)
    val voiceLabel = stringResource(R.string.thread_detail_tts_voice)
    val speedLabel = stringResource(R.string.thread_detail_tts_speed)
    val rateLabel = formatRate(state.speechRate)
    val pillBg = resolveReplySlotBackground(cs, darkTheme)
    val rateTextStyle = MaterialTheme.typography.labelLarge.let { style ->
        remember(style) { style.copy(fontFeatureSettings = "tnum") }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .onSizeChanged { onHeightChanged(with(density) { it.height.toDp() }) }
            .padding(horizontal = TtsBarHorizontalMargin)
            .padding(bottom = TtsBarBottomGap),
        contentAlignment = Alignment.BottomCenter,
    ) {
        HiGlassRegion(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            // 悬浮液态玻璃胶囊：与底部工具条一致（Toolbar 档、floating 外阴影、20dp 圆角）
            HiGlassSurface(
                state = glassState,
                style = HiGlassStyle.Toolbar,
                shape = HiShapeTokens.Large,
                floating = true,
                contentColor = cs.onSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // 第一行：状态 + 关闭
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Icon(
                            imageVector = if (state.finished) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = status,
                            style = MaterialTheme.typography.titleSmall,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onStop,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = stopLabel,
                                tint = cs.onSurface,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // 第二行：主控（播放/暂停）+ 语音 + 单个语速胶囊
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                    ) {
                        val playInteraction = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .height(TtsBarControlHeight)
                                .hiPressScale(playInteraction)
                                .clip(HiShapeTokens.Full)
                                .background(if (state.preparing) TtsControlLightBlue.copy(alpha = 0.45f) else TtsControlLightBlue)
                                .clickable(
                                    playInteraction,
                                    LocalIndication.current,
                                    enabled = !state.preparing,
                                    role = Role.Button,
                                    onClick = onTogglePause,
                                )
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.playing) {
                                PauseGlyph(color = TtsControlLightBlueContent)
                            } else {
                                Icon(
                                    imageVector = if (state.finished) Icons.Outlined.Refresh else Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    tint = TtsControlLightBlueContent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Text(
                                text = pauseLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = TtsControlLightBlueContent,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }

                        val voiceInteraction = remember { MutableInteractionSource() }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(TtsBarControlHeight)
                                .hiPressScale(voiceInteraction)
                                .clip(HiShapeTokens.Full)
                                .background(pillBg)
                                .clickable(voiceInteraction, LocalIndication.current, role = Role.Button) { showVoiceDialog = true }
                                .padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                TtsVectorIcons.Voice,
                                contentDescription = null,
                                tint = cs.onSurface,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = state.selectedVoiceName?.let { "$voiceLabel：$it" } ?: voiceLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        // 语速：全部档位收进单个胶囊图标（显示当前值），点按向上弹出菜单选择
                        val speedInteraction = remember { MutableInteractionSource() }
                        Box {
                            Row(
                                modifier = Modifier
                                    .height(TtsBarControlHeight)
                                    .hiPressScale(speedInteraction)
                                    .clip(HiShapeTokens.Full)
                                    .background(pillBg)
                                    .clickable(speedInteraction, LocalIndication.current, role = Role.Button) { showSpeedMenu = true }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    TtsVectorIcons.Speed,
                                    contentDescription = speedLabel,
                                    tint = cs.onSurface,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = rateLabel,
                                    style = rateTextStyle,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            // 锚点在屏幕底部：Material3 下方空间不足时自动在锚点上方弹出
                            DropdownMenu(
                                expanded = showSpeedMenu,
                                onDismissRequest = { showSpeedMenu = false },
                            ) {
                                Text(
                                    text = speedLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                                THREAD_TTS_SPEEDS.forEach { rate ->
                                    val selected = abs(state.speechRate - rate) < 0.01f
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = formatRate(rate),
                                                style = rateTextStyle,
                                                color = if (selected) cs.primary else cs.onSurface,
                                            )
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = cs.primary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            showSpeedMenu = false
                                            onSelectSpeed(rate)
                                        },
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showVoiceDialog) {
        AlertDialog(
            onDismissRequest = { showVoiceDialog = false },
            title = { Text(stringResource(R.string.thread_detail_tts_voice_title)) },
            text = {
                if (state.voices.isEmpty()) {
                    Text(stringResource(R.string.thread_detail_tts_voice_empty))
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        state.voices.forEach { voice ->
                            val selected = voice.name == state.selectedVoiceName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectVoice(voice.name)
                                        showVoiceDialog = false
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = {
                                    onSelectVoice(voice.name)
                                    showVoiceDialog = false
                                })
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = voice.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVoiceDialog = false }) { Text(closeLabel) }
            },
        )
    }
}

@Composable
private fun PauseGlyph(color: Color) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 3.dp, height = 14.dp).background(color, RoundedCornerShape(1.dp)))
        Box(Modifier.size(width = 3.dp, height = 14.dp).background(color, RoundedCornerShape(1.dp)))
    }
}

/** 语音选择（喇叭 + 声波）与语速（表盘 + 指针）自绘矢量图标，避免依赖扩展图标库。 */
private object TtsVectorIcons {
    private val brush = SolidColor(Color.Black)

    val Voice: ImageVector = ImageVector.Builder("Tts.Voice", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = brush) {
            moveTo(4f, 9.2f); lineTo(8f, 9.2f); lineTo(13f, 5.2f)
            lineTo(13f, 18.8f); lineTo(8f, 14.8f); lineTo(4f, 14.8f); close()
        }
        path(stroke = brush, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(16f, 9f); curveTo(18.2f, 10.3f, 18.2f, 13.7f, 16f, 15f)
            moveTo(18.6f, 6.6f); curveTo(22.2f, 8.8f, 22.2f, 15.2f, 18.6f, 17.4f)
        }
    }.build()

    val Speed: ImageVector = ImageVector.Builder("Tts.Speed", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = brush, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(4.4f, 16.6f)
            curveTo(2.4f, 11.2f, 5.9f, 5.6f, 12f, 5.2f)
            curveTo(18.1f, 5.6f, 21.6f, 11.2f, 19.6f, 16.6f)
        }
        path(stroke = brush, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
            moveTo(12f, 13.9f); lineTo(16.3f, 9.7f)
        }
        path(fill = brush) {
            moveTo(12f, 12.3f)
            curveTo(12.9f, 12.3f, 13.6f, 13f, 13.6f, 13.9f)
            curveTo(13.6f, 14.8f, 12.9f, 15.5f, 12f, 15.5f)
            curveTo(11.1f, 15.5f, 10.4f, 14.8f, 10.4f, 13.9f)
            curveTo(10.4f, 13f, 11.1f, 12.3f, 12f, 12.3f); close()
        }
    }.build()
}

private fun formatRate(rate: Float): String = when (rate) {
    1f -> "1x"
    0.8f -> "0.8x"
    1.25f -> "1.25x"
    1.5f -> "1.5x"
    else -> "${rate}x"
}
