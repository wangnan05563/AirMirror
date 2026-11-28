package io.github.wangnan05563.airmirror.protocol

/**
 * 控制会话的本地硬门禁（PRD v1.2 FR-08 / AC-26）。
 *
 * 顺序固定：AUTH_RESULT 已接受 → 非访客 → 安全会话 → 本地总开关 → 双方能力位交集。
 * 任一步失败都在进入状态机之前返回，不创建授权记录、不消耗 requestId/nonce。
 */
class ControlSessionGate(
    private val machine: ControlSessionStateMachine = ControlSessionStateMachine(),
) {

    data class Context(
        val authAccepted: Boolean,
        val guest: Boolean,
        val secure: Boolean,
        val localControlEnabled: Boolean,
        val localCapabilities: Int,
        val peerCapabilities: Int,
        val direction: ControlPacketCodec.Direction,
    )

    data class Decision(
        val ok: Boolean,
        val reason: String = "",
        val state: ControlSessionStateMachine.State = ControlSessionStateMachine.State.IDLE,
    )

    fun denyReason(context: Context): String? = when {
        !context.authAccepted -> "insecure_session"
        context.guest -> "guest_forbidden"
        !context.secure -> "insecure_session"
        !context.localControlEnabled -> "control_disabled"
        context.localCapabilities and context.peerCapabilities and context.direction.capabilityBit == 0 ->
            "unsupported"
        else -> null
    }

    fun request(context: Context, requestId: String, nonce: String): Decision {
        val reason = denyReason(context)
        if (reason != null) {
            return Decision(ok = false, reason = reason, state = machine.snapshot().state)
        }
        val result = machine.request(context.direction, requestId, nonce)
        return Decision(
            ok = result.ok,
            reason = result.error?.wire.orEmpty(),
            state = result.state,
        )
    }

    fun canInject(context: Context, requestId: String): Boolean =
        denyReason(context) == null && machine.canInject(context.direction, requestId)

    fun grant(requestId: String): Decision = machine.grant(requestId).toGateDecision()

    fun activate(requestId: String): Decision = machine.activate(requestId).toGateDecision()

    fun stop(requestId: String, direction: ControlPacketCodec.Direction? = null): Decision =
        machine.stop(requestId, direction).toGateDecision()

    fun snapshot(): ControlSessionStateMachine.Snapshot = machine.snapshot()

    private fun ControlSessionStateMachine.Decision.toGateDecision(): Decision =
        Decision(ok = ok, reason = error?.wire.orEmpty(), state = state)
}
