package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import kotlin.math.roundToInt

/**
 * PC 端 `java.awt.Robot` 输入注入器（PRD v1.2 FR-05 / AC-04 / AC-09）。
 *
 * - 只在 `GRANTED/ACTIVE` 且 direction + requestId 匹配时注入；
 * - 只支持主显示器，坐标由 0..1 归一化映射到主屏；
 * - 左/右键 + 滚轮为 MVP；中键不提供入口；
 * - 停止/断线/异常统一 `releaseAll()`，避免卡键；
 * - 不记录轨迹、不读窗口文本。
 */
class PcInputInjector(
    private val session: ControlSessionStateMachine,
    private val backend: Backend = AwtRobotBackend(),
    private val desktopAvailable: () -> Boolean = { true },
    private val screenBounds: () -> Rectangle = {
        GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
    },
    private val onDesktopUnavailable: () -> Unit = {},
) {

    enum class Button { LEFT, RIGHT }

    enum class Result(val wire: String) {
        OK(""),
        NOT_AUTHORIZED("injection_not_authorized"),
        DESKTOP_UNAVAILABLE("desktop_locked"),
        BAD_EVENT("bad_event"),
        INJECTION_FAILED("injection_failed"),
    }

    interface Backend {
        fun move(x: Int, y: Int)
        fun press(button: Button)
        fun release(button: Button)
        fun wheel(notches: Int)
    }

    /** 归一化坐标 (0..1) 转主屏像素；边界取 width-1/height-1，避免越界到副屏。 */
    fun toPixel(x: Double, y: Double): Pair<Int, Int>? {
        if (x !in 0.0..1.0 || y !in 0.0..1.0) return null
        val bounds = screenBounds()
        if (bounds.width <= 0 || bounds.height <= 0) return null
        return (bounds.x + x * (bounds.width - 1)).roundToInt() to
            (bounds.y + y * (bounds.height - 1)).roundToInt()
    }

    fun mouseMove(
        direction: ControlPacketCodec.Direction,
        requestId: String,
        x: Int,
        y: Int,
    ): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.move(x, y) }
    }

    fun mouseMoveNormalized(
        direction: ControlPacketCodec.Direction,
        requestId: String,
        x: Double,
        y: Double,
    ): Result {
        if (!allowed(direction, requestId)) return gateResult()
        val pixel = toPixel(x, y) ?: return Result.BAD_EVENT
        return runInjection { backend.move(pixel.first, pixel.second) }
    }

    fun mousePress(direction: ControlPacketCodec.Direction, requestId: String, button: Button): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.press(button) }
    }

    fun mouseRelease(direction: ControlPacketCodec.Direction, requestId: String, button: Button): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.release(button) }
    }

    fun mouseWheel(direction: ControlPacketCodec.Direction, requestId: String, notches: Int): Result {
        if (!allowed(direction, requestId)) return gateResult()
        if (notches !in -10..10) return Result.BAD_EVENT
        return runInjection { backend.wheel(notches) }
    }

    /** 停止当前控制并释放全部按键；即使会话状态不匹配也先释放，避免卡键。 */
    fun stop(requestId: String, direction: ControlPacketCodec.Direction? = null): Boolean {
        val stopped = session.stop(requestId, direction).ok
        releaseAll()
        return stopped
    }

    /** 断线/异常/窗口关闭统一调用；左/右键都释放，重复调用安全。 */
    fun releaseAll() {
        runCatching { backend.release(Button.LEFT) }
        runCatching { backend.release(Button.RIGHT) }
    }

    private fun allowed(direction: ControlPacketCodec.Direction, requestId: String): Boolean {
        if (!desktopAvailable()) return false
        val snapshot = session.snapshot()
        val state = snapshot.state
        return (state == ControlSessionStateMachine.State.GRANTED ||
            state == ControlSessionStateMachine.State.ACTIVE) &&
            snapshot.direction == direction &&
            snapshot.requestId == requestId
    }

    private fun gateResult(): Result =
        if (!desktopAvailable()) {
            onDesktopUnavailable()
            Result.DESKTOP_UNAVAILABLE
        } else {
            Result.NOT_AUTHORIZED
        }

    private inline fun runInjection(block: () -> Unit): Result =
        try {
            block()
            Result.OK
        } catch (_: Throwable) {
            releaseAll()
            onDesktopUnavailable()
            Result.INJECTION_FAILED
        }

    class AwtRobotBackend : Backend {
        private val robot: Robot by lazy { Robot() }

        override fun move(x: Int, y: Int) = robot.mouseMove(x, y)

        override fun press(button: Button) = robot.mousePress(mask(button))

        override fun release(button: Button) = robot.mouseRelease(mask(button))

        override fun wheel(notches: Int) = robot.mouseWheel(notches)

        private fun mask(button: Button): Int = when (button) {
            Button.LEFT -> InputEvent.BUTTON1_DOWN_MASK
            Button.RIGHT -> InputEvent.BUTTON3_DOWN_MASK
        }
    }
}
