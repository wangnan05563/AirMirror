package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/**
 * PC 端 P2A 控制器：发授权请求、按授权状态门禁输入、把 Android 的 result/stop 落回状态。
 *
 * 输入只走一条 seq 序列（鼠标与工具条共用），保证被控端看到单调递增；状态非 ACTIVE 时一个包都不发。
 */
class P2AController(
    val requestId: String,
    val nonce: String,
    private val from: String,
    private val sid: String,
    private val send: (ByteArray) -> Unit,
    private val metrics: P2AMetrics,
    private val nowNs: () -> Long = System::nanoTime,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onState: (State, String) -> Unit = { _, _ -> },
    private val onInputStat: (P2AMetrics.InputStat) -> Unit = {},
) {
    enum class State(val label: String) {
        IDLE("idle"),
        REQUESTING("requesting"),
        ACTIVE("active"),
        DENIED("denied"),
        STOPPED("stopped"),
        TIMEOUT("timeout"),
    }

    @Volatile
    var state: State = State.IDLE
        private set

    private var seq = 0L
    private var requestedAtMs = 0L

    /** FR-24/FR-28：流式拖动已下发 DOWN 但尚未 UP/CANCEL 时记录末点，供停止时 releaseAll 补 CANCEL。 */
    private data class ActiveDrag(val x: Double, val y: Double)

    private var activeDrag: ActiveDrag? = null

    val isActive: Boolean get() = state == State.ACTIVE

    /** FR-18：当前已发出的最后一条 input seq；批量任务据此等待对应 seq 的 input_stats。 */
    @Synchronized
    fun currentInputSeq(): Long = seq

    /** 发 control_request；被拒/超时前输入一律不发。 */
    @Synchronized
    fun start(): Boolean {
        if (state != State.IDLE) return false
        activeDrag = null
        requestedAtMs = nowMs()
        val sent = emit(P2AControlPackets.request(requestId, nonce, from, sid))
        transition(if (sent) State.REQUESTING else State.DENIED, if (sent) "已发送控制请求" else "控制请求发送失败")
        return sent
    }

    /**
     * 处理对端 CONTROL 载荷；返回 true 表示是本请求的 P2A 事件（已消费）。
     * 非 P2A / 非本 requestId 的载荷原样放行，不改变状态。
     */
    @Synchronized
    fun onControlPayload(payload: ByteArray): Boolean {
        val packet = runCatching { ControlPacketCodec.decode(payload) }.getOrNull() ?: return false
        if (packet.direction != ControlPacketCodec.Direction.P2A) return false
        if (packet.requestId != requestId) return false
        return when (packet.op) {
            ControlPacketCodec.OP_RESULT -> {
                // control_result 必须同时匹配 requestId 与 nonce，缺一不可激活；错误 nonce 静默忽略（仍算本请求帧）。
                if (packet.nonce != nonce) return true
                // 请求超时/已停止后迟到的 allow 不得把状态机重新拉回 ACTIVE。
                if (state != State.REQUESTING) return true
                if (packet.allow == true) {
                    transition(State.ACTIVE, "已授权 · ${packet.reason.ifEmpty { "ok" }}")
                } else {
                    transition(State.DENIED, "被拒绝 · ${packet.reason.ifEmpty { "denied" }}")
                }
                true
            }
            ControlPacketCodec.OP_STOP -> {
                activeDrag = null
                if (state == State.REQUESTING || state == State.ACTIVE) {
                    transition(State.STOPPED, "被控端已停止 · ${packet.reason.ifEmpty { "user" }}")
                }
                true
            }
            ControlPacketCodec.OP_STATS -> {
                val statSeq = packet.seq ?: return true
                val stat = metrics.recordInputStat(
                    seq = statSeq,
                    injected = packet.injected ?: 0L,
                    latencyMs = packet.latencyMs ?: 0L,
                    dropped = packet.dropped ?: 0L,
                    badPayload = packet.badPayload ?: 0L,
                    badEvent = packet.badEvent ?: 0L,
                    receivedAtMs = nowMs(),
                )
                onInputStat(stat)
                true
            }
            else -> false
        }
    }

    /** 请求超过 35 秒没有任何回应（Android 授权浮层 30 秒超时 + 链路余量）时收口，避免永久挂在 REQUESTING。 */
    @Synchronized
    fun checkTimeout(nowMs: Long = this.nowMs()): Boolean {
        if (state != State.REQUESTING) return false
        if (nowMs - requestedAtMs < REQUEST_TIMEOUT_MS) return false
        transition(State.TIMEOUT, "控制请求超时")
        return true
    }

    fun tap(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val okDown = emitInput(ControlPacketCodec.InputKind.TAP, ControlPacketCodec.InputAction.DOWN, x, y, null, atNs)
        return emitInput(ControlPacketCodec.InputKind.TAP, ControlPacketCodec.InputAction.UP, x, y, null, atNs) && okDown
    }

    /** 按下—移动—抬起；points 至少两个（起点与终点），中间点由窗口按采样率给。 */
    fun drag(points: List<Pair<Double, Double>>, atNs: Long = nowNs()): Boolean {
        if (!isActive || points.size < 2) return false
        val (sx, sy) = points.first()
        if (!emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.DOWN, sx, sy, null, atNs)) return false
        points.drop(1).dropLast(1).forEach { (x, y) ->
            emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.MOVE, x, y, null, atNs)
        }
        val (ex, ey) = points.last()
        return emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.UP, ex, ey, null, atNs)
    }

    /** 长按：DOWN + UP 两个事件，Android 侧按 600ms 手势落地。 */
    fun longPress(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val okDown = emitInput(ControlPacketCodec.InputKind.LONG, ControlPacketCodec.InputAction.DOWN, x, y, null, atNs)
        return emitInput(ControlPacketCodec.InputKind.LONG, ControlPacketCodec.InputAction.UP, x, y, null, atNs) && okDown
    }

    /** FR-24 流式拖动：越过阈值后立即下发 DOWN，后续 MOVE 与抬手 UP 实时续发。 */
    @Synchronized
    fun dragBegin(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val sent = emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.DOWN, x, y, null, atNs)
        activeDrag = if (sent) ActiveDrag(x, y) else null
        return sent
    }

    @Synchronized
    fun dragMove(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val sent = emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.MOVE, x, y, null, atNs)
        if (sent) activeDrag = ActiveDrag(x, y)
        return sent
    }

    @Synchronized
    fun dragEnd(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val sent = emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.UP, x, y, null, atNs)
        activeDrag = null
        return sent
    }

    @Synchronized
    fun dragCancel(x: Double, y: Double, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        val sent = emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.CANCEL, x, y, null, atNs)
        activeDrag = null
        return sent
    }

    /**
     * FR-28：停止同步/全部停止/异常时的本地手势释放；仅当存在已下发 DOWN 的流式拖动时补一帧 CANCEL。
     * 完整 tap/long/scroll/drag() 手势同调用内已闭合，不产生额外帧。
     */
    @Synchronized
    fun releaseAll(): Boolean {
        val drag = activeDrag ?: return false
        activeDrag = null
        if (!isActive) return false
        return emitInput(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.CANCEL, drag.x, drag.y, null, nowNs())
    }

    /**
     * 四期可选 `sync_state` 上报：不改变控制状态机，仅受控端声明能力位时由会话层调用。
     */
    @Synchronized
    fun sendSyncState(
        active: Boolean,
        mode: ControlPacketCodec.SyncStateMode,
        role: ControlPacketCodec.SyncRouteRole,
        group: Int,
        count: Int,
    ): Boolean {
        if (!isActive) return false
        return emit(P2AControlPackets.syncState(requestId, active, mode, role, group, count))
    }

    fun scroll(dy: Int, atNs: Long = nowNs()): Boolean {
        if (!isActive || dy == 0) return false
        return emitInput(ControlPacketCodec.InputKind.SCROLL, ControlPacketCodec.InputAction.UP, null, null, dy, atNs)
    }

    fun global(action: ControlPacketCodec.InputAction, atNs: Long = nowNs()): Boolean {
        if (!isActive) return false
        return emitInput(ControlPacketCodec.InputKind.GLOBAL, action, null, null, null, atNs)
    }

    /** 主动停止：只在请求中/已授权时发一次 control_stop，状态先收口再发包，避免网络阻塞拖住终态与输入门禁。 */
    fun stop(reason: String = "user"): Boolean {
        val packet = synchronized(this) {
            activeDrag = null
            if (state != State.REQUESTING && state != State.ACTIVE) return false
            val bytes = P2AControlPackets.stop(requestId, reason)
            transition(State.STOPPED, "已停止 · $reason")
            bytes
        }
        return emit(packet)
    }

    /**
     * 对端连接已断开（进程被杀、MediaProjection 系统回收等来不及发 control_stop 的情况）：
     * 不再发包，只把进行中的请求/授权状态收口为 STOPPED，保证 PC 窗口与指标不残留 active。
     */
    @Synchronized
    fun onPeerDisconnected(reason: String = "disconnected"): Boolean {
        activeDrag = null
        if (state != State.REQUESTING && state != State.ACTIVE) return false
        transition(State.STOPPED, "被控端已停止 · ${reason.ifEmpty { "disconnected" }}")
        return true
    }

    private fun emitInput(
        kind: ControlPacketCodec.InputKind,
        action: ControlPacketCodec.InputAction,
        x: Double?,
        y: Double?,
        dy: Int?,
        atNs: Long,
    ): Boolean {
        synchronized(this) {
            if (state != State.ACTIVE) return false
            seq = (seq + 1).coerceAtMost(0xFFFFFFFFL)
            // 协议 t 字段为 uint32 毫秒；真实纪元毫秒超过 0xFFFFFFFF 时按低 32 位截断，
            // 否则编出的包会在对端 decodeInput(uint32) 时被判非法丢弃。
            val eventTimeMs = (atNs / 1_000_000L) and 0xFFFF_FFFFL
            val bytes = runCatching {
                P2AControlPackets.input(
                    requestId,
                    P2AControlPackets.InputEvent(seq, kind, action, x, y, dy, eventTimeMs),
                )
            }.getOrNull() ?: return false
            val sent = emit(bytes)
            metrics.recordInputLatency(((nowNs() - atNs) / 1_000_000L).coerceAtLeast(0L))
            if (sent) metrics.recordInputSent(seq, nowMs())
            return sent
        }
    }

    private fun emit(bytes: ByteArray): Boolean = runCatching { send(bytes); true }.getOrDefault(false)

    private fun transition(next: State, message: String) {
        state = next
        onState(next, message)
    }

    companion object {
        const val REQUEST_TIMEOUT_MS = 35_000L
    }
}
