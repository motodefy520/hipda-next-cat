package net.jejer.hipda.feature.app

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

private const val TRIPLE_TAP_MAX_GAP_MS: Long = 350L
private const val TRIPLE_TAP_WINDOW_MS: Long = 800L

/**
 * 第三栏空占位页（「选一篇帖子开始阅读」）上的快速三连击检测：
 * 3 次点击之间间隔 ≤ 350ms 且总跨度 ≤ 800ms 触发 [onTripleTap]，用于切换左右手镜像排布。
 */
@Composable
internal fun rememberTripleTapModifier(
    enabled: Boolean,
    onTripleTap: () -> Unit,
): Modifier {
    val latestOnTripleTap by rememberUpdatedState(onTripleTap)
    if (!enabled) return Modifier
    return Modifier.pointerInput(Unit) {
        var lastTapAt = 0L
        var tapsInWindow = 0
        var windowStart = 0L
        detectTapGestures(onTap = {
            val now = SystemClock.uptimeMillis()
            if (tapsInWindow == 0 || now - lastTapAt > TRIPLE_TAP_MAX_GAP_MS) {
                windowStart = now
                tapsInWindow = 1
            } else {
                tapsInWindow += 1
            }
            lastTapAt = now
            if (tapsInWindow >= 3 && now - windowStart <= TRIPLE_TAP_WINDOW_MS) {
                tapsInWindow = 0
                latestOnTripleTap()
            }
        })
    }
}
