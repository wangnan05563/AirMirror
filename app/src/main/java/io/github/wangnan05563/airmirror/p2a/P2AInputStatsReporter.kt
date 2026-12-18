package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/**
 * Android 被控端 `input_stats` 上报器（四期 Q4 前置补齐 / FR-18、FR-27）。
 *
 * 口径：
 * - 每个 `input` 的 `seq` 回传一条 `input_stats`：中间事件（tap/drag/long 的 down/move/cancel）在受理后立即回 `injected=1, latencyMs=0`；
 * - 最终手势（up/scroll）在 `dispatchGesture` 完成/失败（含 1 次重试）后回传实际 `latencyMs` 与 `injected=1/0`；
 * - `global` 在 `performGlobalAction` 返回后回传；
 * - `dropped/badPayload/badEvent` 为本次请求生命周期内的累计诊断计数。
 */
class P2AInputStatsReporter(
    private val send: (ByteArray) -> Boolean,
    private val nowNs: () -> Long = System::nanoTime,
) {
    data class Counters(
        val dropped: Long,
        val badPayload: Long,
        val badEvent: Long,
    )

    private val lock = Any()
    private var dropped = 0L
    private var badPayload = 0L
    private var badEvent = 0L

    fun reportAccepted(requestId: String, seq: Long): Boolean =
        report(requestId, seq, injected = 1L, latencyMs = 0L)

    fun reportGlobal(requestId: String, seq: Long, receivedAtNs: Long, success: Boolean): Boolean =
        reportCompletion(requestId, seq, receivedAtNs, success)

    fun reportPath(requestId: String, seq: Long, receivedAtNs: Long, success: Boolean): Boolean =
        reportCompletion(requestId, seq, receivedAtNs, success)

    fun reportRejected(requestId: String, seq: Long): Boolean {
        synchronized(lock) { dropped++ }
        return report(requestId, seq, injected = 0L, latencyMs = 0L)
    }

    fun recordBadPayload() {
        synchronized(lock) { badPayload++ }
    }

    fun recordBadEvent() {
        synchronized(lock) { badEvent++ }
    }

    fun counters(): Counters = synchronized(lock) { Counters(dropped, badPayload, badEvent) }

    private fun reportCompletion(requestId: String, seq: Long, receivedAtNs: Long, success: Boolean): Boolean {
        val latencyMs = ((nowNs() - receivedAtNs) / 1_000_000L).coerceAtLeast(0L)
        if (!success) synchronized(lock) { dropped++ }
        return report(requestId, seq, injected = if (success) 1L else 0L, latencyMs = latencyMs)
    }

    private fun report(requestId: String, seq: Long, injected: Long, latencyMs: Long): Boolean {
        val snapshot = synchronized(lock) { Counters(dropped, badPayload, badEvent) }
        val payload = runCatching {
            ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STATS,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = requestId,
                seq = seq,
                injected = injected,
                latencyMs = latencyMs,
                dropped = snapshot.dropped,
                badPayload = snapshot.badPayload,
                badEvent = snapshot.badEvent,
            ).encode()
        }.getOrNull() ?: return false
        return runCatching { send(payload) }.getOrDefault(false)
    }
}