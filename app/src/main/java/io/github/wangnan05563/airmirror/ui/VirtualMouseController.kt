package io.github.wangnan05563.airmirror.ui

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 手机远控 PC 的可选虚拟鼠标（T08614）。
 *
 * 与原有绝对触摸手势不同：指针按「手指相对位移」移动，默认一整屏滑动让指针走过一整块
 * 被控画面；精细模式把灵敏度降到 35%，便于点小图标。输出仍复用
 * [ControlGestureRecognizer.GestureEvent]，网络层不需要新增协议：
 * - 指针移动：TAP + MOVE（PC 端只移动、不按键）
 * - 左键单击：TAP + DOWN/UP
 * - 右键：长按产生 LONG + DOWN，抬起产生 LONG + UP；期间移动即右键拖拽
 * - 双指上下滑：SCROLL 事件，保留原控制模式的滚动习惯
 * - 双指捏合/张开：ZOOM 事件（PC 端映射 Ctrl+滚轮），张开放大、捏合缩小
 */
class VirtualMouseController(
    private val normalSensitivity: Float = 1f,
    private val fineSensitivity: Float = 0.35f,
    private val slopPx: Float = 8f,
    private val scrollNotchPx: Float = 40f,
) {

    var enabled = false
        private set
    var fine = false
        private set

    /** 归一化到被控 PC 画面左上角的指针位置。 */
    var x = 0.5f
        private set
    var y = 0.5f
        private set

    var press: ControlGestureRecognizer.Button? = null
        private set

    private var pointerActive = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var longFired = false
    /** 鼠标条左右键按住状态；与触摸手势的 [press] 共用 wire 语义但单独标记来源。 */
    private var barPress: ControlGestureRecognizer.Button? = null
    private var scrollMode = false
    private var zoomMode = false
    private var twoStartSpan = 0f
    /** 间距按像素计，低于 1px 视为两指重合。 */
    private val zoomAccumulator = PinchZoomAccumulator(minSpan = 1f)
    private var scrollLastY = 0f
    private var scrollAccum = 0f
    private var lastTime = 0L

    /** 开关只影响本机输入模式；关闭时若按着右键，先补一个 CANCEL 防止 PC 卡键。 */
    fun setEnabled(value: Boolean, timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (enabled == value) return emptyList()
        val release = if (!value) releaseEvents(timeMs) else emptyList()
        enabled = value
        resetGesture()
        fine = false
        press = null
        if (value) {
            x = 0.5f
            y = 0.5f
            lastTime = timeMs
            return listOf(moveEvent(timeMs))
        }
        return release
    }

    fun setFine(value: Boolean) {
        fine = value
    }

    fun onDown(rawX: Float, rawY: Float, timeMs: Long) {
        if (!enabled) return
        // 鼠标条按键按住期间忽略屏幕触摸：既不会清掉正在按住的键，也不会误起第二个触摸手势。
        if (barPress != null) return
        resetGesture()
        pointerActive = true
        downX = rawX
        downY = rawY
        lastX = rawX
        lastY = rawY
        moved = false
        lastTime = timeMs
    }

    /**
     * 长按到时由宿主调用。只有「按下后没移动、还没进入双指滚动」才触发右键；
     * 移动过的手指继续做指针移动，不误触右键。
     */
    fun onLongPress(timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || !pointerActive || scrollMode || zoomMode || longFired || moved) return emptyList()
        longFired = true
        press = ControlGestureRecognizer.Button.RIGHT
        lastTime = timeMs
        return listOf(
            ControlGestureRecognizer.GestureEvent(
                kind = ControlGestureRecognizer.Kind.LONG,
                action = ControlGestureRecognizer.Action.DOWN,
                x = x,
                y = y,
                button = ControlGestureRecognizer.Button.RIGHT,
                timeMs = timeMs,
            ),
        )
    }

    /**
     * 单指：相对移动指针；移动超过 slop 后不再触发点击。
     * 双指：切换到滚动，不再移动指针，避免一根手指继续拖光标。
     */
    fun onMove(
        pointers: List<ControlGestureRecognizer.Pointer>,
        widthPx: Int,
        heightPx: Int,
        timeMs: Long,
    ): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || widthPx <= 0 || heightPx <= 0) return emptyList()
        lastTime = timeMs
        if (barPress != null) return emptyList()
        if (pointers.size >= 2) return onScroll(pointers, timeMs)
        if (scrollMode || zoomMode || !pointerActive) return emptyList()

        val pointer = pointers.firstOrNull() ?: return emptyList()
        val dx = pointer.x - lastX
        val dy = pointer.y - lastY
        lastX = pointer.x
        lastY = pointer.y
        // 越过 slop 的那一帧要把按下以来的总位移补上，慢速小步拖动不能丢掉前几像素。
        val crossedSlop = !moved && distanceFromDown(pointer) > slopPx
        if (!moved && !crossedSlop) return emptyList()
        moved = true

        val factor = if (fine) fineSensitivity else normalSensitivity
        val moveDx = if (crossedSlop) pointer.x - downX else dx
        val moveDy = if (crossedSlop) pointer.y - downY else dy
        x = (x + moveDx / widthPx * factor).coerceIn(0f, 1f)
        y = (y + moveDy / heightPx * factor).coerceIn(0f, 1f)

        if (longFired) {
            press = ControlGestureRecognizer.Button.RIGHT
            return listOf(
                ControlGestureRecognizer.GestureEvent(
                    kind = ControlGestureRecognizer.Kind.LONG,
                    action = ControlGestureRecognizer.Action.MOVE,
                    x = x,
                    y = y,
                    button = ControlGestureRecognizer.Button.RIGHT,
                    timeMs = timeMs,
                ),
            )
        }
        press = null
        return listOf(moveEvent(timeMs))
    }

    /** 抬起：移动过只结束悬停；未移动则是一次左键单击；长按后抬起是右键释放。 */
    fun onUp(timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || barPress != null) return emptyList()
        lastTime = timeMs
        val result = when {
            zoomMode -> listOf(twoFingerEvent(ControlGestureRecognizer.Kind.ZOOM, ControlGestureRecognizer.Action.UP, timeMs = timeMs))
            scrollMode -> listOf(scrollEvent(ControlGestureRecognizer.Action.UP, timeMs = timeMs))
            longFired -> listOf(
                ControlGestureRecognizer.GestureEvent(
                    kind = ControlGestureRecognizer.Kind.LONG,
                    action = ControlGestureRecognizer.Action.UP,
                    x = x,
                    y = y,
                    button = ControlGestureRecognizer.Button.RIGHT,
                    timeMs = timeMs,
                ),
            )
            pointerActive && !moved -> listOf(
                ControlGestureRecognizer.GestureEvent(
                    kind = ControlGestureRecognizer.Kind.TAP,
                    action = ControlGestureRecognizer.Action.DOWN,
                    x = x,
                    y = y,
                    button = ControlGestureRecognizer.Button.LEFT,
                    timeMs = timeMs,
                ),
                ControlGestureRecognizer.GestureEvent(
                    kind = ControlGestureRecognizer.Kind.TAP,
                    action = ControlGestureRecognizer.Action.UP,
                    x = x,
                    y = y,
                    button = ControlGestureRecognizer.Button.LEFT,
                    timeMs = timeMs,
                ),
            )
            else -> emptyList()
        }
        resetGesture()
        return result
    }

    /** 双指抬起只在滚动结束；单指 CANCEL 按当前按键补释放。 */
    fun onPointerUp(timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || (!scrollMode && !zoomMode)) return emptyList()
        lastTime = timeMs
        val result = listOf(
            if (zoomMode) {
                twoFingerEvent(ControlGestureRecognizer.Kind.ZOOM, ControlGestureRecognizer.Action.UP, timeMs = timeMs)
            } else {
                scrollEvent(ControlGestureRecognizer.Action.UP, timeMs = timeMs)
            },
        )
        resetGesture()
        return result
    }

    fun onCancel(timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || barPress != null) return emptyList()
        lastTime = timeMs
        val result = releaseEvents(timeMs)
        resetGesture()
        return result
    }

    fun clearPress() {
        press = null
        barPress = null
    }

    /**
     * CrossDesk 三键鼠标条：按住左/右键并拖动时，不改触摸识别状态，直接移动指针并保持按键。
     * 左键走 TAP、右键走 LONG（与既有长按右键协议一致），PC 端无需新增鼠标协议。
     */
    fun beginButton(button: ControlGestureRecognizer.Button, timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled) return emptyList()
        // 先对已有的触摸按键/手势补 CANCEL，避免从长按右键或触摸拖动切到鼠标条时 PC 端卡键。
        val release = releaseEvents(timeMs)
        resetGesture()
        barPress = button
        press = button
        lastTime = timeMs
        return release + buttonEvent(button, ControlGestureRecognizer.Action.DOWN, timeMs)
    }

    fun moveButton(
        button: ControlGestureRecognizer.Button,
        dxPx: Float,
        dyPx: Float,
        widthPx: Int,
        heightPx: Int,
        timeMs: Long,
    ): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || barPress != button || widthPx <= 0 || heightPx <= 0) return emptyList()
        val factor = if (fine) fineSensitivity else normalSensitivity
        x = (x + dxPx / widthPx * factor).coerceIn(0f, 1f)
        y = (y + dyPx / heightPx * factor).coerceIn(0f, 1f)
        press = button
        lastTime = timeMs
        return listOf(buttonEvent(button, ControlGestureRecognizer.Action.MOVE, timeMs))
    }

    fun endButton(
        button: ControlGestureRecognizer.Button,
        timeMs: Long,
        cancelled: Boolean,
    ): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || barPress != button) return emptyList()
        barPress = null
        press = null
        lastTime = timeMs
        val action = if (cancelled) ControlGestureRecognizer.Action.CANCEL else ControlGestureRecognizer.Action.UP
        return listOf(buttonEvent(button, action, timeMs))
    }

    /** 鼠标条滚轮：正数向下滚、负数向上滚；协议单帧范围 -10..10。 */
    fun wheel(notches: Int, timeMs: Long): List<ControlGestureRecognizer.GestureEvent> {
        if (!enabled || notches == 0) return emptyList()
        lastTime = timeMs
        return listOf(
            ControlGestureRecognizer.GestureEvent(
                kind = ControlGestureRecognizer.Kind.SCROLL,
                action = ControlGestureRecognizer.Action.MOVE,
                dy = notches.coerceIn(-10, 10),
                timeMs = timeMs,
            ),
        )
    }

    private fun buttonEvent(
        button: ControlGestureRecognizer.Button,
        action: ControlGestureRecognizer.Action,
        timeMs: Long,
    ): ControlGestureRecognizer.GestureEvent = ControlGestureRecognizer.GestureEvent(
        kind = if (button == ControlGestureRecognizer.Button.RIGHT) {
            ControlGestureRecognizer.Kind.LONG
        } else {
            ControlGestureRecognizer.Kind.TAP
        },
        action = action,
        x = x,
        y = y,
        button = button,
        timeMs = timeMs,
    )

    private fun onScroll(
        pointers: List<ControlGestureRecognizer.Pointer>,
        timeMs: Long,
    ): List<ControlGestureRecognizer.GestureEvent> {
        if (!scrollMode && !zoomMode) {
            // 进入双指手势前释放所有仍按住的键（右键长按、鼠标条左/右键），避免后台残留按下状态。
            val releases = releaseEvents(timeMs)
            scrollMode = true
            pointerActive = false
            longFired = false
            moved = true
            press = null
            barPress = null
            scrollAccum = 0f
            scrollLastY = pointers.take(2).map { it.y }.average().toFloat()
            val points = pointers.take(2)
            twoStartSpan = span(points)
            zoomAccumulator.seed(twoStartSpan)
            return releases + scrollEvent(ControlGestureRecognizer.Action.DOWN, timeMs = timeMs)
        }
        // 双指间距变化超过阈值：从滚动切换为捏合缩放。
        val currentSpan = span(pointers.take(2))
        if (scrollMode && twoStartSpan > 0.01f && abs(currentSpan / twoStartSpan - 1f) > 0.12f &&
            abs(currentSpan - twoStartSpan) > 16f
        ) {
            scrollMode = false
            zoomMode = true
            zoomAccumulator.seed(currentSpan)
            return listOf(
                scrollEvent(ControlGestureRecognizer.Action.CANCEL, timeMs = timeMs),
                twoFingerEvent(ControlGestureRecognizer.Kind.ZOOM, ControlGestureRecognizer.Action.DOWN, timeMs = timeMs),
            ) + onZoom(pointers, timeMs)
        }
        if (zoomMode) return onZoom(pointers, timeMs)
        val averageY = pointers.take(2).map { it.y }.average().toFloat()
        // 手指上滑 = 内容下滚 = 滚轮正方向，和原触摸模式保持一致。
        scrollAccum += scrollLastY - averageY
        scrollLastY = averageY
        val notches = (scrollAccum / scrollNotchPx).roundToInt().coerceIn(-10, 10)
        if (notches == 0) return emptyList()
        scrollAccum -= notches * scrollNotchPx
        return listOf(
            ControlGestureRecognizer.GestureEvent(
                kind = ControlGestureRecognizer.Kind.SCROLL,
                action = ControlGestureRecognizer.Action.MOVE,
                dy = notches,
                timeMs = timeMs,
            ),
        )
    }

    private fun onZoom(
        pointers: List<ControlGestureRecognizer.Pointer>,
        timeMs: Long,
    ): List<ControlGestureRecognizer.GestureEvent> {
        if (pointers.size < 2) return emptyList()
        // 间距每变化约 12% 记一格；张开=放大（负 dy=Ctrl+滚轮向上），捏合=缩小。
        // 零间距/异常比例的复位由累加器统一处理，避免 ln(0) 持续输出极值格数。
        val notches = zoomAccumulator.consumeNotches(span(pointers.take(2)))
        if (notches == 0) return emptyList()
        return listOf(
            twoFingerEvent(ControlGestureRecognizer.Kind.ZOOM, ControlGestureRecognizer.Action.MOVE, dy = -notches, timeMs = timeMs),
        )
    }

    private fun span(points: List<ControlGestureRecognizer.Pointer>): Float {
        if (points.size < 2) return 0f
        val dx = points[0].x - points[1].x
        val dy = points[0].y - points[1].y
        return sqrt(dx * dx + dy * dy)
    }

    private fun twoFingerEvent(
        kind: ControlGestureRecognizer.Kind,
        action: ControlGestureRecognizer.Action,
        dy: Int = 0,
        timeMs: Long,
    ): ControlGestureRecognizer.GestureEvent =
        ControlGestureRecognizer.GestureEvent(kind = kind, action = action, dy = dy, timeMs = timeMs)

    private fun releaseEvents(timeMs: Long): List<ControlGestureRecognizer.GestureEvent> = when {
        zoomMode -> listOf(twoFingerEvent(ControlGestureRecognizer.Kind.ZOOM, ControlGestureRecognizer.Action.CANCEL, timeMs = timeMs))
        scrollMode -> listOf(scrollEvent(ControlGestureRecognizer.Action.CANCEL, timeMs = timeMs))
        longFired -> listOf(
            ControlGestureRecognizer.GestureEvent(
                kind = ControlGestureRecognizer.Kind.LONG,
                action = ControlGestureRecognizer.Action.CANCEL,
                x = x,
                y = y,
                button = ControlGestureRecognizer.Button.RIGHT,
                timeMs = timeMs,
            ),
        )
        else -> press?.let { listOf(buttonEvent(it, ControlGestureRecognizer.Action.CANCEL, timeMs)) } ?: emptyList()
    }

    private fun moveEvent(timeMs: Long): ControlGestureRecognizer.GestureEvent =
        ControlGestureRecognizer.GestureEvent(
            kind = ControlGestureRecognizer.Kind.TAP,
            action = ControlGestureRecognizer.Action.MOVE,
            x = x,
            y = y,
            timeMs = if (timeMs > 0L) timeMs else lastTime,
        )

    private fun scrollEvent(
        action: ControlGestureRecognizer.Action,
        dy: Int = 0,
        timeMs: Long,
    ): ControlGestureRecognizer.GestureEvent =
        ControlGestureRecognizer.GestureEvent(
            kind = ControlGestureRecognizer.Kind.SCROLL,
            action = action,
            dy = dy,
            timeMs = timeMs,
        )

    private fun distanceFromDown(pointer: ControlGestureRecognizer.Pointer): Float {
        val dx = pointer.x - downX
        val dy = pointer.y - downY
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun resetGesture() {
        pointerActive = false
        moved = false
        longFired = false
        scrollMode = false
        zoomMode = false
        scrollAccum = 0f
        twoStartSpan = 0f
        zoomAccumulator.reset()
        press = null
        barPress = null
    }
}
