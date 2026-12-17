package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import kotlin.math.sign

data class P2APoint(val x: Float, val y: Float)

sealed class P2AGestureCommand {
    data class Path(
        val points: List<P2APoint>,
        val durationMs: Long,
        val kind: ControlPacketCodec.InputKind,
    ) : P2AGestureCommand()

    data class Global(val action: ControlPacketCodec.InputAction) : P2AGestureCommand()
}

/** 把 P2A 离散 input 事件翻译成系统手势；坐标先按屏幕像素换算，越界直接拒绝。 */
class P2AGestureTranslator(
    private val screenWidth: Int,
    private val screenHeight: Int,
) {
    private var kind: ControlPacketCodec.InputKind? = null
    private var points = ArrayList<P2APoint>()

    fun translate(event: P2ARouteEvent.Input): P2AGestureCommand? {
        if (event.kind == ControlPacketCodec.InputKind.GLOBAL || event.kind == ControlPacketCodec.InputKind.BUTTON) {
            return globalCommand(event.action)
        }
        if (event.kind == ControlPacketCodec.InputKind.SCROLL) {
            return scrollCommand(event)
        }
        if (event.action == ControlPacketCodec.InputAction.CANCEL) {
            reset()
            return null
        }
        val point = pixel(event) ?: throw IllegalArgumentException("coordinate_out_of_bounds")
        return pointerCommand(event, point)
    }

    private fun globalCommand(action: ControlPacketCodec.InputAction): P2AGestureCommand? =
        when (action) {
            ControlPacketCodec.InputAction.BACK,
            ControlPacketCodec.InputAction.HOME,
            ControlPacketCodec.InputAction.RECENTS,
            -> P2AGestureCommand.Global(action)
            else -> null
        }

    private fun scrollCommand(event: P2ARouteEvent.Input): P2AGestureCommand? {
        if (event.action != ControlPacketCodec.InputAction.UP) return null
        val dy = event.dy ?: return null
        if (dy == 0) return null
        val x = screenWidth / 2f
        val midY = screenHeight / 2f
        val travel = screenHeight * 0.22f * sign(dy.toFloat())
        return P2AGestureCommand.Path(
            points = listOf(P2APoint(x, midY + travel), P2APoint(x, midY - travel)),
            durationMs = 280,
            kind = ControlPacketCodec.InputKind.SCROLL,
        )
    }

    private fun pointerCommand(event: P2ARouteEvent.Input, point: P2APoint): P2AGestureCommand? {
        if (event.kind != ControlPacketCodec.InputKind.TAP &&
            event.kind != ControlPacketCodec.InputKind.DRAG &&
            event.kind != ControlPacketCodec.InputKind.LONG
        ) {
            return null
        }
        if (kind != event.kind) {
            reset()
            kind = event.kind
        }
        return when (event.action) {
            ControlPacketCodec.InputAction.DOWN -> {
                points.clear()
                points += point
                null
            }
            ControlPacketCodec.InputAction.MOVE -> {
                if (event.kind == ControlPacketCodec.InputKind.DRAG && points.isNotEmpty() && points.size < MAX_POINTS) points += point
                null
            }
            ControlPacketCodec.InputAction.UP -> finishPointer(event, point)
            else -> null
        }
    }

    private fun finishPointer(event: P2ARouteEvent.Input, point: P2APoint): P2AGestureCommand? {
        if (points.isEmpty()) return null
        points += point
        val duration: Long = when (event.kind) {
            ControlPacketCodec.InputKind.DRAG -> 200L
            ControlPacketCodec.InputKind.LONG -> 600L
            else -> 80L
        }
        val command = P2AGestureCommand.Path(
            points = points.toList(),
            durationMs = duration,
            kind = event.kind,
        )
        reset()
        return command
    }

    fun reset() {
        kind = null
        points.clear()
    }

    private fun pixel(event: P2ARouteEvent.Input): P2APoint? {
        val nx = event.x ?: return null
        val ny = event.y ?: return null
        if (nx !in 0.0..1.0 || ny !in 0.0..1.0) return null
        return P2APoint(
            (nx * (screenWidth - 1)).toFloat().coerceIn(0f, (screenWidth - 1).toFloat()),
            (ny * (screenHeight - 1)).toFloat().coerceIn(0f, (screenHeight - 1).toFloat()),
        )
    }

    private companion object {
        const val MAX_POINTS = 10
    }
}
