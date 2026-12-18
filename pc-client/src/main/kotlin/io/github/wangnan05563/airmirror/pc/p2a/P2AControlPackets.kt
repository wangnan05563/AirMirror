package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/**
 * PC 端 P2A 发包编码：授权请求、指针输入、停止。
 *
 * 事件语义与 Android `P2AGestureTranslator` 一一对应：TAP = DOWN+UP、DRAG = DOWN+MOVE*+UP、
 * LONG = DOWN+UP（手势时长按 600ms 落地）、SCROLL 只发 action=UP 并带 dy、GLOBAL 只带动作。
 * requestId 与 nonce 有最短长度要求（16 字节），调用方必须给 UUID 级别的随机串。
 */
object P2AControlPackets {

    fun request(requestId: String, nonce: String, from: String, sid: String): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.P2A,
            role = ControlPacketCodec.Role.CONTROLLER,
            from = from,
            sid = sid,
            requestId = requestId,
            nonce = nonce,
            controllerType = ControlPacketCodec.ControllerType.DESKTOP,
        ).encode()

    /** 单条输入事件：与 [ControlPacketCodec.Packet] 的输入字段一一对应。 */
    data class InputEvent(
        val seq: Long,
        val kind: ControlPacketCodec.InputKind,
        val action: ControlPacketCodec.InputAction,
        val x: Double? = null,
        val y: Double? = null,
        val dy: Int? = null,
        val atMs: Long? = null,
    )

    fun input(requestId: String, event: InputEvent): ByteArray = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_INPUT,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        seq = event.seq,
        kind = event.kind,
        action = event.action,
        x = event.x,
        y = event.y,
        dy = event.dy,
        t = event.atMs,
    ).encode()

    fun global(requestId: String, seq: Long, action: ControlPacketCodec.InputAction): ByteArray =
        input(requestId, InputEvent(seq = seq, kind = ControlPacketCodec.InputKind.GLOBAL, action = action))

    fun stop(requestId: String, reason: String = "user"): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_STOP,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            reason = reason,
        ).encode()

    /**
     * 四期可选 `sync_state`（FR-28 / PRD §6.2）：仅 Android 被控端声明 `MULTI_SYNC_V1`
     * 后才发送；停止同步只发 active=0，绝不发送 control_stop。
     */
    fun syncState(
        requestId: String,
        active: Boolean,
        mode: ControlPacketCodec.SyncStateMode,
        role: ControlPacketCodec.SyncRouteRole,
        group: Int,
        count: Int,
    ): ByteArray = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_SYNC_STATE,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        syncActive = active,
        syncMode = mode,
        syncRole = role,
        syncGroup = group,
        syncCount = count,
    ).encode()

    /** 与 `ControlPacketCodec` 的 requestId/nonce 长度约束同源，测试与生成器共用。 */
    const val MIN_REQUEST_ID_BYTES = 16
    const val MIN_NONCE_BYTES = 16

    fun newRequestId(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    fun newNonce(): String = java.util.UUID.randomUUID().toString().replace("-", "")
}
