package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine

/** Android 被控端从 CONTROL 载荷解析出的 P2A 事件。 */
sealed class P2ARouteEvent {
    data class Request(
        val requestId: String,
        val nonce: String,
        val from: String,
        val sid: String,
        val controllerType: ControlPacketCodec.ControllerType,
    ) : P2ARouteEvent()

    data class Result(
        val requestId: String,
        val allow: Boolean,
        val reason: String,
    ) : P2ARouteEvent()

    data class Input(
        val requestId: String,
        val kind: ControlPacketCodec.InputKind,
        val action: ControlPacketCodec.InputAction,
        val x: Double?,
        val y: Double?,
        val pid: Int?,
        val btn: String,
        val dy: Int?,
        val seq: Long,
    ) : P2ARouteEvent()

    data class Stop(val requestId: String, val reason: String) : P2ARouteEvent()

    data class Stats(
        val requestId: String,
        val seq: Long,
        val injected: Long? = null,
        val latencyMs: Long? = null,
        val dropped: Long? = null,
        val badPayload: Long? = null,
        val badEvent: Long? = null,
    ) : P2ARouteEvent()
}

data class P2ARouteResult(
    val event: P2ARouteEvent? = null,
    val error: String = "",
) {
    val ok: Boolean get() = error.isEmpty()
}

/** 由 T06619 AccessibilityService 实现；手势动作在这里落到系统注入。 */
interface P2AInputSink {
    fun onRequest(event: P2ARouteEvent.Request)
    fun onResult(event: P2ARouteEvent.Result)
    fun onInput(event: P2ARouteEvent.Input)
    fun onStop(reason: String)
    fun onStats(event: P2ARouteEvent.Stats)
}

/**
 * P2A 反向控制路由：方向互斥、requestId 绑定、旧请求拒绝全部复用 ControlSessionStateMachine。
 * 只有 ACTIVE + P2A + requestId 匹配的 input 才会交给注入层。
 */
class P2AControlRouter(
    private val sessions: ControlSessionStateMachine,
    private val sink: P2AInputSink,
    private val requestAllowed: () -> Boolean = { true },
) {
    private var badPayloadErrors = 0L
    private var badEventErrors = 0L

    fun badPayloadErrors(): Long = badPayloadErrors

    fun badEventErrors(): Long = badEventErrors

    @Synchronized
    fun route(payload: ByteArray): P2ARouteResult {
        val packet = try {
            ControlPacketCodec.decode(payload)
        } catch (error: ControlPacketCodec.ControlPayloadException) {
            countError(error.code)
            val wire = if (error.code.startsWith("bad_event")) {
                ControlErrorCode.BAD_EVENT.wire
            } else {
                ControlErrorCode.BAD_PAYLOAD.wire
            }
            return P2ARouteResult(error = wire)
        } catch (_: Throwable) {
            badPayloadErrors++
            return P2ARouteResult(error = ControlErrorCode.BAD_PAYLOAD.wire)
        } ?: return P2ARouteResult(error = ControlErrorCode.BAD_PAYLOAD.wire)

        val direction = packet.direction ?: run {
            badPayloadErrors++
            return P2ARouteResult(error = ControlErrorCode.BAD_PAYLOAD.wire)
        }
        if (direction != ControlPacketCodec.Direction.P2A) {
            return P2ARouteResult(error = ControlErrorCode.CONTROL_DIRECTION_CONFLICT.wire)
        }
        return when (packet.op) {
            ControlPacketCodec.OP_REQUEST -> onRequest(packet)
            ControlPacketCodec.OP_RESULT -> onResult(packet)
            ControlPacketCodec.OP_INPUT -> onInput(packet)
            ControlPacketCodec.OP_STOP -> onStop(packet)
            ControlPacketCodec.OP_STATS -> {
                val event = P2ARouteEvent.Stats(
                    requestId = packet.requestId,
                    seq = packet.seq ?: 0,
                    injected = packet.injected,
                    latencyMs = packet.latencyMs,
                    dropped = packet.dropped,
                    badPayload = packet.badPayload,
                    badEvent = packet.badEvent,
                )
                sink.onStats(event)
                P2ARouteResult(event)
            }
            else -> {
                badEventErrors++
                P2ARouteResult(error = ControlErrorCode.BAD_EVENT.wire)
            }
        }
    }

    private fun countError(code: String) {
        if (code.startsWith("bad_event")) badEventErrors++ else badPayloadErrors++
    }

    /** Android 授权弹窗点“允许”后调用；只有 REQUESTED 的同 requestId 才能 grant+activate。 */
    @Synchronized
    fun authorize(requestId: String): Boolean {
        if (!requestAllowed()) return false
        val granted = sessions.grant(requestId)
        if (!granted.ok) return false
        return sessions.activate(requestId).ok
    }

    @Synchronized
    fun deny(requestId: String): Boolean = sessions.deny(requestId).ok

    @Synchronized
    fun stop(requestId: String, reason: String): Boolean {
        val stopped = sessions.stop(requestId, ControlPacketCodec.Direction.P2A)
        if (stopped.ok) sink.onStop(reason)
        return stopped.ok
    }

    private fun onRequest(packet: ControlPacketCodec.Packet): P2ARouteResult {
        if (!requestAllowed()) return P2ARouteResult(error = ControlErrorCode.CONTROL_DISABLED.wire)
        val requestId = packet.requestId
        val nonce = packet.nonce
        val decision = sessions.request(ControlPacketCodec.Direction.P2A, requestId, nonce)
        if (!decision.ok) return P2ARouteResult(error = decision.error?.wire ?: ControlErrorCode.BAD_PAYLOAD.wire)
        val event = P2ARouteEvent.Request(
            requestId = requestId,
            nonce = nonce,
            from = packet.from.orEmpty(),
            sid = packet.sid.orEmpty(),
            controllerType = packet.controllerType ?: ControlPacketCodec.ControllerType.DESKTOP,
        )
        sink.onRequest(event)
        return P2ARouteResult(event)
    }

    private fun onResult(packet: ControlPacketCodec.Packet): P2ARouteResult {
        val requestId = packet.requestId
        val snapshot = sessions.snapshot()
        if (snapshot.direction != ControlPacketCodec.Direction.P2A || snapshot.requestId != requestId) {
            return P2ARouteResult(error = ControlErrorCode.STALE_REQUEST.wire)
        }
        if (packet.allow == true) {
            sessions.grant(requestId)
            sessions.activate(requestId)
        } else {
            sessions.deny(requestId)
        }
        val event = P2ARouteEvent.Result(requestId, packet.allow == true, packet.reason.orEmpty())
        sink.onResult(event)
        return P2ARouteResult(event)
    }

    private fun onInput(packet: ControlPacketCodec.Packet): P2ARouteResult {
        if (!requestAllowed()) return P2ARouteResult(error = ControlErrorCode.CONTROL_DISABLED.wire)
        val requestId = packet.requestId
        if (!sessions.canInject(ControlPacketCodec.Direction.P2A, requestId)) {
            val snapshot = sessions.snapshot()
            return P2ARouteResult(
                error = when {
                    snapshot.direction != null && snapshot.direction != ControlPacketCodec.Direction.P2A ->
                        ControlErrorCode.CONTROL_DIRECTION_CONFLICT.wire
                    snapshot.state == ControlSessionStateMachine.State.ACTIVE ->
                        ControlErrorCode.STALE_REQUEST.wire
                    snapshot.state == ControlSessionStateMachine.State.IDLE ||
                        snapshot.state == ControlSessionStateMachine.State.STOPPED ||
                        snapshot.state == ControlSessionStateMachine.State.DENIED ||
                        snapshot.state == ControlSessionStateMachine.State.ERROR ->
                        ControlErrorCode.SESSION_ENDED.wire
                    else -> ControlErrorCode.CONTROL_BUSY.wire
                },
            )
        }
        val kind = packet.kind ?: run {
            badEventErrors++
            return P2ARouteResult(error = ControlErrorCode.BAD_EVENT.wire)
        }
        val action = packet.action ?: run {
            badEventErrors++
            return P2ARouteResult(error = ControlErrorCode.BAD_EVENT.wire)
        }
        val event = P2ARouteEvent.Input(
            requestId = requestId,
            kind = kind,
            action = action,
            x = packet.x,
            y = packet.y,
            pid = packet.pid,
            btn = packet.btn.orEmpty(),
            dy = packet.dy,
            seq = packet.seq ?: 0,
        )
        return try {
            sink.onInput(event)
            P2ARouteResult(event)
        } catch (_: Throwable) {
            P2ARouteResult(error = ControlErrorCode.INJECTION_FAILED.wire)
        }
    }

    private fun onStop(packet: ControlPacketCodec.Packet): P2ARouteResult {
        val requestId = packet.requestId
        val reason = packet.reason.orEmpty().ifEmpty { "user" }
        val stopped = sessions.stop(requestId, ControlPacketCodec.Direction.P2A)
        if (!stopped.ok) {
            return P2ARouteResult(error = stopped.error?.wire ?: ControlErrorCode.STALE_REQUEST.wire)
        }
        sink.onStop(reason)
        val event = P2ARouteEvent.Stop(requestId, reason)
        return P2ARouteResult(event)
    }
}
