package io.github.wangnan05563.airmirror.ui

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Android A2P 触控手势识别（PRD v1.2 FR-03 / FR-06 / AC-04~AC-07）。
 *
 * 输入坐标为相对视频内容矩形的 0..1 归一化值；输出 [GestureEvent] 由网络层编码成
 * `input` 帧。识别器不持有 View，长按由宿主每帧调用 [onTick] 驱动，便于单测。
 */
class ControlGestureRecognizer(
    private val touchSlop: Float = 0.01f,
    private val longPressMs: Long = 500,
    private val scrollNotch: Float = 0.05f,
) {

    enum class Action { DOWN, MOVE, UP, CANCEL, POINTER_DOWN, POINTER_UP }

    enum class Kind { TAP, DRAG, LONG, SCROLL, ZOOM }

    enum class Button(val wire: String) { LEFT("left"), RIGHT("right") }

    enum class Error { ORIENTATION_CHANGED, TOO_MANY_POINTERS, INVALID_FRAME }

    data class Pointer(val id: Int, val x: Float, val y: Float)

    data class TouchFrame(
        val action: Action,
        val pointers: List<Pointer>,
        val timeMs: Long,
        val rotation: Int,
    )

    data class GestureEvent(
        val kind: Kind,
        val action: Action,
        val x: Float? = null,
        val y: Float? = null,
        val pid: Int = 0,
        val button: Button? = null,
        /** SCROLL/ZOOM 的滚轮格数；ZOOM 负数放大、正数缩小（映射 PC Ctrl+滚轮）。 */
        val dy: Int? = null,
        val timeMs: Long,
    )

    data class Output(val events: List<GestureEvent> = emptyList(), val error: Error? = null)

    private var active = false
    private var rotationAtDown = 0
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragStarted = false
    private var longFired = false
    private enum class TwoFingerMode { NONE, SCROLL, ZOOM }
    private var twoFingerMode = TwoFingerMode.NONE
    private var scrollLastY = 0f
    private var scrollAccum = 0f
    private var twoStartSpan = 0f
    /** 缩放格数累加器：间距按归一化坐标（0..1）计算，0.01 以下视为两指重合。 */
    private val zoomAccumulator = PinchZoomAccumulator(minSpan = MIN_SPAN)

    fun onFrame(frame: TouchFrame): Output {
        if (frame.rotation !in 0..3) return Output(error = Error.INVALID_FRAME)

        if (frame.action == Action.DOWN) {
            if (frame.pointers.size > 2) {
                val cancelled = cancelActiveEvents(frame.timeMs)
                reset()
                return Output(cancelled, Error.TOO_MANY_POINTERS)
            }
            if (frame.pointers.isEmpty()) return Output(error = Error.INVALID_FRAME)
            reset()
            active = true
            rotationAtDown = frame.rotation
            downTime = frame.timeMs
            downX = frame.pointers[0].x
            downY = frame.pointers[0].y
            lastX = downX
            lastY = downY
            return Output()
        }

        if (!active) return Output()
        if (frame.rotation != rotationAtDown) {
            val cancelled = cancelActiveEvents(frame.timeMs)
            reset()
            return Output(cancelled, Error.ORIENTATION_CHANGED)
        }

        return when (frame.action) {
            Action.MOVE -> onMove(frame)
            Action.UP -> onUp(frame)
            Action.CANCEL -> onCancel(frame)
            Action.POINTER_DOWN -> onPointerDown(frame)
            Action.POINTER_UP -> onPointerUp(frame)
            Action.DOWN -> Output()
        }
    }

    /** 宿主在长按计时器到点时调用；返回 long/right down 事件或空。 */
    fun onTick(nowMs: Long): Output {
        if (!active || dragStarted || twoFingerMode != TwoFingerMode.NONE || longFired) return Output()
        if (nowMs - downTime < longPressMs) return Output()
        longFired = true
        return Output(
            events = listOf(
                GestureEvent(
                    kind = Kind.LONG,
                    action = Action.DOWN,
                    x = downX,
                    y = downY,
                    pid = 0,
                    button = Button.RIGHT,
                    timeMs = nowMs,
                ),
            ),
        )
    }

    fun reset() {
        active = false
        dragStarted = false
        longFired = false
        twoFingerMode = TwoFingerMode.NONE
        scrollAccum = 0f
        twoStartSpan = 0f
        zoomAccumulator.reset()
    }

    private fun onMove(frame: TouchFrame): Output {
        if (frame.pointers.size >= 2) {
            if (twoFingerMode == TwoFingerMode.NONE) {
                if (dragStarted) {
                    dragStarted = false
                    return Output(
                        events = listOf(
                            GestureEvent(Kind.DRAG, Action.CANCEL, lastX, lastY, 0, Button.LEFT, timeMs = frame.timeMs),
                            startScroll(frame),
                        ),
                    )
                }
                return Output(events = listOf(startScroll(frame)))
            }
            if (twoFingerMode == TwoFingerMode.SCROLL && shouldSwitchToZoom(frame)) {
                twoFingerMode = TwoFingerMode.ZOOM
                zoomAccumulator.seed(span(frame.pointers.take(2)))
                val events = mutableListOf(
                    GestureEvent(Kind.SCROLL, Action.CANCEL, timeMs = frame.timeMs),
                    GestureEvent(Kind.ZOOM, Action.DOWN, timeMs = frame.timeMs),
                )
                events += moveZoom(frame)
                return Output(events = events)
            }
            if (twoFingerMode == TwoFingerMode.ZOOM) return Output(events = moveZoom(frame))
            return Output(events = moveScroll(frame))
        }

        val pointer = frame.pointers.firstOrNull() ?: return Output()
        lastX = pointer.x
        lastY = pointer.y
        if (longFired || twoFingerMode != TwoFingerMode.NONE) return Output()

        if (!dragStarted) {
            if (distanceFromDown(pointer) > touchSlop) {
                dragStarted = true
                return Output(
                    events = listOf(
                        GestureEvent(Kind.DRAG, Action.DOWN, downX, downY, 0, Button.LEFT, timeMs = downTime),
                        GestureEvent(Kind.DRAG, Action.MOVE, pointer.x, pointer.y, 0, Button.LEFT, timeMs = frame.timeMs),
                    ),
                )
            }
            return Output()
        }
        return Output(
            events = listOf(
                GestureEvent(Kind.DRAG, Action.MOVE, pointer.x, pointer.y, 0, Button.LEFT, timeMs = frame.timeMs),
            ),
        )
    }

    private fun onUp(frame: TouchFrame): Output {
        val pointer = frame.pointers.firstOrNull()
        if (pointer != null) {
            lastX = pointer.x
            lastY = pointer.y
        }
        val time = frame.timeMs
        val result = when {
            twoFingerMode == TwoFingerMode.ZOOM -> Output(
                events = listOf(GestureEvent(Kind.ZOOM, Action.UP, timeMs = time)),
            )
            twoFingerMode == TwoFingerMode.SCROLL -> Output(
                events = listOf(GestureEvent(Kind.SCROLL, Action.UP, timeMs = time)),
            )
            longFired -> Output(
                events = listOf(
                    GestureEvent(Kind.LONG, Action.UP, lastX, lastY, 0, Button.RIGHT, timeMs = time),
                ),
            )
            dragStarted -> Output(
                events = listOf(
                    GestureEvent(Kind.DRAG, Action.UP, lastX, lastY, 0, Button.LEFT, timeMs = time),
                ),
            )
            distanceFromDown(pointer ?: Pointer(0, lastX, lastY)) <= touchSlop -> Output(
                events = listOf(
                    GestureEvent(Kind.TAP, Action.DOWN, downX, downY, 0, Button.LEFT, timeMs = time),
                    GestureEvent(Kind.TAP, Action.UP, lastX, lastY, 0, Button.LEFT, timeMs = time),
                ),
            )
            else -> Output()
        }
        reset()
        return result
    }

    private fun onCancel(frame: TouchFrame): Output {
        val time = frame.timeMs
        val event = when {
            twoFingerMode == TwoFingerMode.ZOOM -> GestureEvent(Kind.ZOOM, Action.CANCEL, timeMs = time)
            twoFingerMode == TwoFingerMode.SCROLL -> GestureEvent(Kind.SCROLL, Action.CANCEL, timeMs = time)
            longFired -> GestureEvent(Kind.LONG, Action.CANCEL, lastX, lastY, 0, Button.RIGHT, timeMs = time)
            dragStarted -> GestureEvent(Kind.DRAG, Action.CANCEL, lastX, lastY, 0, Button.LEFT, timeMs = time)
            else -> null
        }
        reset()
        return Output(events = listOfNotNull(event))
    }

    /** 异常中断（旋转变化/多指）前按当前状态生成对应的 CANCEL，避免 PC 端按键或手势状态卡住。 */
    private fun cancelActiveEvents(timeMs: Long): List<GestureEvent> = listOfNotNull(
        when {
            twoFingerMode == TwoFingerMode.ZOOM -> GestureEvent(Kind.ZOOM, Action.CANCEL, timeMs = timeMs)
            twoFingerMode == TwoFingerMode.SCROLL -> GestureEvent(Kind.SCROLL, Action.CANCEL, timeMs = timeMs)
            longFired -> GestureEvent(Kind.LONG, Action.CANCEL, lastX, lastY, 0, Button.RIGHT, timeMs = timeMs)
            dragStarted -> GestureEvent(Kind.DRAG, Action.CANCEL, lastX, lastY, 0, Button.LEFT, timeMs = timeMs)
            else -> null
        },
    )

    private fun onPointerDown(frame: TouchFrame): Output {
        if (frame.pointers.size > 2) {
            val cancelled = cancelActiveEvents(frame.timeMs)
            reset()
            return Output(cancelled, Error.TOO_MANY_POINTERS)
        }
        if (frame.pointers.size < 2) return Output(error = Error.INVALID_FRAME)
        if (twoFingerMode != TwoFingerMode.NONE) return Output()
        val events = mutableListOf<GestureEvent>()
        if (longFired) {
            longFired = false
            events += GestureEvent(Kind.LONG, Action.CANCEL, lastX, lastY, 0, Button.RIGHT, timeMs = frame.timeMs)
        }
        if (dragStarted) {
            dragStarted = false
            events += GestureEvent(Kind.DRAG, Action.CANCEL, lastX, lastY, 0, Button.LEFT, timeMs = frame.timeMs)
        }
        events += startScroll(frame)
        return Output(events = events)
    }

    private fun onPointerUp(frame: TouchFrame): Output {
        if (twoFingerMode == TwoFingerMode.NONE) return Output()
        val kind = if (twoFingerMode == TwoFingerMode.ZOOM) Kind.ZOOM else Kind.SCROLL
        reset()
        return Output(
            events = listOf(GestureEvent(kind, Action.UP, timeMs = frame.timeMs)),
        )
    }

    private fun startScroll(frame: TouchFrame): GestureEvent {
        twoFingerMode = TwoFingerMode.SCROLL
        val points = frame.pointers.take(2)
        scrollLastY = points.map { it.y }.average().toFloat()
        scrollAccum = 0f
        twoStartSpan = span(points)
        return GestureEvent(Kind.SCROLL, Action.DOWN, timeMs = frame.timeMs)
    }

    private fun moveScroll(frame: TouchFrame): List<GestureEvent> {
        val points = frame.pointers.take(2)
        if (points.size < 2) return emptyList()
        val averageY = points.map { it.y }.average().toFloat()
        // 手指上滑 = 内容下滚 = 滚轮正方向。
        scrollAccum += scrollLastY - averageY
        scrollLastY = averageY
        val notches = (scrollAccum / scrollNotch).roundToInt().coerceIn(-10, 10)
        if (notches == 0) return emptyList()
        scrollAccum -= notches * scrollNotch
        return listOf(
            GestureEvent(Kind.SCROLL, Action.MOVE, dy = notches, timeMs = frame.timeMs),
        )
    }

    /** 双指张开/捏合超过阈值即从滚动切成缩放；平行滑动不改变两指间距，仍保持滚动。 */
    private fun shouldSwitchToZoom(frame: TouchFrame): Boolean {
        val points = frame.pointers.take(2)
        if (twoStartSpan < 0.02f) return false
        val current = span(points)
        val ratio = current / twoStartSpan
        return abs(ratio - 1f) > 0.12f && abs(current - twoStartSpan) > 0.03f
    }

    private fun moveZoom(frame: TouchFrame): List<GestureEvent> {
        val points = frame.pointers.take(2)
        if (points.size < 2) return emptyList()
        // 张开=放大（滚轮向上=负 dy），捏合=缩小；零间距/异常比例的复位由累加器统一处理。
        val notches = zoomAccumulator.consumeNotches(span(points))
        if (notches == 0) return emptyList()
        return listOf(
            GestureEvent(Kind.ZOOM, Action.MOVE, dy = -notches, timeMs = frame.timeMs),
        )
    }

    private fun span(points: List<Pointer>): Float {
        val dx = points[0].x - points[1].x
        val dy = points[0].y - points[1].y
        return sqrt(dx * dx + dy * dy)
    }

    private fun distanceFromDown(pointer: Pointer): Float {
        val dx = pointer.x - downX
        val dy = pointer.y - downY
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private companion object {
        /** 归一化坐标下两指间距低于该值视为重合（约屏幕短边的 1%）。 */
        const val MIN_SPAN = 0.01f
    }
}
