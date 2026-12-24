package net.jejer.hipda.feature.app

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * 观察型双指张开手势：只读取 [PointerEventPass.Initial] 事件、绝不消费，
 * 因此第三栏的阅读滚动与图片缩放保持原逻辑不变。
 *
 * 双指从落定距离张开超过阈值时触发一次 [onSpread]（对应详情顶栏最右侧「全屏阅读」按钮）；
 * 触发条件要求横向与纵向综合距离明显增长，避免单指滚动或轻微抖动误触。
 */
internal fun Modifier.paneTwoFingerSpread(
    enabled: Boolean,
    onSpread: () -> Unit,
): Modifier = if (!enabled) this else pointerInput(onSpread) {
    val spreadThresholdPx = 72.dp.toPx()
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var initialDistance = 0f
        var pairLocked = false
        var triggered = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val pressed = event.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size < 2) {
                if (pairLocked) break
                continue
            }
            val first: PointerInputChange = pressed[0]
            val second: PointerInputChange = pressed[1]
            val distance = (second.position - first.position).let { (dx, dy) ->
                kotlin.math.sqrt(dx * dx + dy * dy)
            }
            if (!pairLocked) {
                pairLocked = true
                initialDistance = distance
                continue
            }
            if (!triggered && initialDistance > 0f &&
                distance - initialDistance >= spreadThresholdPx &&
                distance >= initialDistance * 1.4f &&
                abs(second.position.y - first.position.y) < distance * 0.9f
            ) {
                triggered = true
                onSpread()
                break
            }
        }
    }
}

/**
 * 观察型纵向滑动监听器：挂在第二栏容器上，仅在 [PointerEventPass.Initial] 观察、绝不消费事件，
 * 因此列表继续正常滚动；仅当纵向位移明显大于横向位移时触发一次 [onVerticalDrag]，
 * 横向切版块手势不会触发。
 */
internal fun Modifier.paneVerticalScrollObserver(
    enabled: Boolean,
    onVerticalDrag: () -> Unit,
): Modifier = if (!enabled) this else pointerInput(onVerticalDrag) {
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var triggered = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.none { it.pressed }) break
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!triggered) {
                val dx = abs(change.position.x - down.position.x)
                val dy = abs(change.position.y - down.position.y)
                if (dy > touchSlop && dy > dx * 1.5f) {
                    triggered = true
                    onVerticalDrag()
                }
            }
        }
    }
}
