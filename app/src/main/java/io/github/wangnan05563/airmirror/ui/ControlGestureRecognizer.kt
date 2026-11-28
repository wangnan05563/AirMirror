package io.github.wangnan05563.airmirror.ui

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

    enum class Kind { TAP, DRAG, LONG, SCROLL }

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
    private var scrolling = false
    private var scrollBaseY = 0f
    private var scrollLastY = 0f
    private var scrollAccum = 0f

    fun onFrame(frame: TouchFrame): Output {
        if (frame.rotation !in 0..3) return Output(error = Error.INVALID_FRAME)

        if (frame.action == Action.DOWN) {
            if (frame.pointers.size > 2) {
                reset()
                return Output(error = Error.TOO_MANY_POINTERS)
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
            reset()
            return Output(error = Error.ORIENTATION_CHANGED)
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
        if (!active || dragStarted || scrolling || longFired) return Output()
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
        scrolling = false
        scrollAccum = 0f
    }

    private fun onMove(frame: TouchFrame): Output {
        if (frame.pointers.size >= 2) {
            if (!scrolling) {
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
            return Output(events = moveScroll(frame))
        }

        val pointer = frame.pointers.firstOrNull() ?: return Output()
        lastX = pointer.x
        lastY = pointer.y
        if (longFired || scrolling) return Output()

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
            scrolling -> Output(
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
            scrolling -> GestureEvent(Kind.SCROLL, Action.CANCEL, timeMs = time)
            longFired -> GestureEvent(Kind.LONG, Action.CANCEL, lastX, lastY, 0, Button.RIGHT, timeMs = time)
            dragStarted -> GestureEvent(Kind.DRAG, Action.CANCEL, lastX, lastY, 0, Button.LEFT, timeMs = time)
            else -> null
        }
        reset()
        return Output(events = listOfNotNull(event))
    }

    private fun onPointerDown(frame: TouchFrame): Output {
        if (frame.pointers.size > 2) {
            reset()
            return Output(error = Error.TOO_MANY_POINTERS)
        }
        if (frame.pointers.size < 2) return Output(error = Error.INVALID_FRAME)
        if (scrolling) return Output()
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
        if (!scrolling) return Output()
        reset()
        return Output(
            events = listOf(GestureEvent(Kind.SCROLL, Action.UP, timeMs = frame.timeMs)),
        )
    }

    private fun startScroll(frame: TouchFrame): GestureEvent {
        scrolling = true
        val points = frame.pointers.take(2)
        scrollBaseY = points.map { it.y }.average().toFloat()
        scrollLastY = scrollBaseY
        scrollAccum = 0f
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

    private fun distanceFromDown(pointer: Pointer): Float {
        val dx = pointer.x - downX
        val dy = pointer.y - downY
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}
