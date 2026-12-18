package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlCooldown
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine

/**
 * PC 被控端 A2P 路由（T08579）：只做状态机与报文决策，不碰 socket / Swing，便于单测。
 *
 * 授权弹窗必须异步：`onRequest` 返回 [Decision.Prompt]，调用方在用户决策后调 [complete]；
 * 未决期间状态机停在 REQUESTED，输入帧一律不注入。
 */
class PcControlRouter(
    val session: ControlSessionStateMachine = ControlSessionStateMachine(),
    private val cooldown: ControlCooldown = ControlCooldown(),
) {

    sealed class Decision {
        /** 已有会话、方向冲突、重放或明文会话：直接回绝，不弹窗。 */
        data class Rejected(val reply: ControlPacketCodec.Packet) : Decision()

        /** 需要被控端确认；调用方决策后必须调 [complete]。 */
        data class Prompt(
            val requestId: String,
            val nonce: String,
            val requesterName: String,
            val controllerType: ControlPacketCodec.ControllerType,
        ) : Decision()
    }

    data class Completed(
        val reply: ControlPacketCodec.Packet,
        val activated: Boolean,
    )

    /** 只接受 A2P；只有已有 A2P 会话时才把 P2A 请求判为方向冲突，其余 P2A 仍按非法载荷回绝。 */
    @Synchronized
    fun onRequest(packet: ControlPacketCodec.Packet, secure: Boolean): Decision {
        if (packet.op != ControlPacketCodec.OP_REQUEST) {
            return Decision.Rejected(result(packet.requestId, packet.nonce, false, "bad_payload"))
        }
        if (packet.direction != ControlPacketCodec.Direction.A2P) {
            val snapshot = session.snapshot()
            val occupied = snapshot.state == ControlSessionStateMachine.State.REQUESTED ||
                snapshot.state == ControlSessionStateMachine.State.GRANTED ||
                snapshot.state == ControlSessionStateMachine.State.ACTIVE
            val conflict = occupied &&
                snapshot.direction != null &&
                packet.direction != null &&
                snapshot.direction != packet.direction
            val reason = if (conflict) "control_direction_conflict" else "bad_payload"
            val direction = if (conflict) packet.direction ?: ControlPacketCodec.Direction.A2P else ControlPacketCodec.Direction.A2P
            return Decision.Rejected(result(packet.requestId, packet.nonce, false, reason, direction))
        }
        if (!secure) {
            return Decision.Rejected(result(packet.requestId, packet.nonce, false, "insecure_session"))
        }
        // 重放的单号仍按 stale_request 处理；只有新的请求才受拒绝冷却拦截。
        if (cooldown.isCoolingDown() && !session.isKnown(packet.requestId, packet.nonce)) {
            return Decision.Rejected(
                result(
                    packet.requestId,
                    packet.nonce,
                    false,
                    ControlCooldown.rateLimitedReason(cooldown.remainingSeconds()),
                ),
            )
        }
        val outcome = session.request(
            ControlPacketCodec.Direction.A2P,
            packet.requestId,
            packet.nonce,
        )
        if (!outcome.ok) {
            return Decision.Rejected(
                result(packet.requestId, packet.nonce, false, outcome.error?.wire ?: "denied"),
            )
        }
        return Decision.Prompt(
            requestId = packet.requestId,
            nonce = packet.nonce,
            requesterName = packet.from,
            controllerType = packet.controllerType ?: ControlPacketCodec.ControllerType.PHONE,
        )
    }

    /**
     * 用户决策落地：允许时先 GRANTED 再 ACTIVE，拒绝回对应原因。
     * 重复决策或请求已被停止都返回 `stale_request`。
     */
    @Synchronized
    fun complete(requestId: String, nonce: String, allow: Boolean, reason: String = ""): Completed {
        if (!allow) {
            if (session.deny(requestId).ok) cooldown.recordDenied()
            return Completed(
                reply = result(requestId, nonce, false, reason.ifEmpty { "denied" }),
                activated = false,
            )
        }
        if (!session.grant(requestId).ok) {
            return Completed(reply = result(requestId, nonce, false, "stale_request"), activated = false)
        }
        session.activate(requestId)
        cooldown.recordAllowed()
        return Completed(reply = result(requestId, nonce, true, "ok"), activated = true)
    }

    /** 当前拒绝冷却剩余秒数；0 表示可以再次弹窗。 */
    fun cooldownRemainingSeconds(): Int = cooldown.remainingSeconds()

    /** 只有 ACTIVE 且 direction/requestId 都匹配才放行；其余帧由调用方丢弃，不注入。 */
    @Synchronized
    fun acceptInput(packet: ControlPacketCodec.Packet): Boolean =
        packet.op == ControlPacketCodec.OP_INPUT &&
            packet.direction == ControlPacketCodec.Direction.A2P &&
            session.canInject(ControlPacketCodec.Direction.A2P, packet.requestId)

    /** 返回被停止的 requestId；已经停止或不属于本方向时返回空串。 */
    @Synchronized
    fun onStop(packet: ControlPacketCodec.Packet): String {
        if (packet.op != ControlPacketCodec.OP_STOP ||
            packet.direction != ControlPacketCodec.Direction.A2P
        ) {
            return ""
        }
        val stopped = session.stop(packet.requestId, ControlPacketCodec.Direction.A2P)
        return if (stopped.ok) packet.requestId else ""
    }

    /** 断线/结束会话：返回仍占用的 requestId，供调用方释放输入与隐藏指示条。 */
    @Synchronized
    fun release(reason: String = "error"): String {
        val snapshot = session.snapshot()
        if (snapshot.state == ControlSessionStateMachine.State.IDLE) return ""
        val stopped = session.stop(snapshot.requestId, snapshot.direction)
        return if (stopped.ok) snapshot.requestId else ""
    }

    @Synchronized
    fun hasActiveControl(): Boolean = when (session.snapshot().state) {
        ControlSessionStateMachine.State.REQUESTED,
        ControlSessionStateMachine.State.GRANTED,
        ControlSessionStateMachine.State.ACTIVE,
        -> true
        else -> false
    }

    /** 明文/访客/开关关闭等本地硬拒绝也走同一报文构造，避免两端原因口径分叉。 */
    fun reject(requestId: String, nonce: String, reason: String): ControlPacketCodec.Packet =
        result(requestId, nonce, false, reason)

    private fun result(
        requestId: String,
        nonce: String,
        allow: Boolean,
        reason: String,
        direction: ControlPacketCodec.Direction = ControlPacketCodec.Direction.A2P,
    ): ControlPacketCodec.Packet = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_RESULT,
        direction = direction,
        requestId = requestId,
        nonce = nonce,
        allow = allow,
        reason = reason,
    )
}
