package io.github.wangnan05563.airmirror.protocol

/**
 * 发送端 seq 生成器：uint32 单调递增，溢出后回绕到 0。
 * 仅由控制端单线程持有，不在多线程间共享。
 */
class ControlInputSequenceGenerator(startAt: Long = 0L) {
    private var current: Long = startAt

    init {
        require(startAt in 0L..UINT32_MASK) { "seq must be uint32" }
    }

    fun next(): Long {
        val value = current
        current = (current + 1L) and UINT32_MASK
        return value
    }

    fun reset() {
        current = 0L
    }

    private companion object {
        const val UINT32_MASK = 0xFFFF_FFFFL
    }
}

/**
 * 接收端 seq 去重器：只接受严格前进的 uint32。
 * 重复、倒退、超出 uint32 或单步前进超过半圈的序号全部丢弃；回绕（0xFFFFFFFF -> 0）视为前进 1。
 */
class ControlInputSequencer {
    private var last: Long? = null

    fun accept(seq: Long): Boolean {
        if (seq < 0L || seq > UINT32_MASK) return false
        val previous = last
        if (previous == null) {
            last = seq
            return true
        }
        val delta = (seq - previous) and UINT32_MASK
        if (delta == 0L || delta >= HALF_RANGE) return false
        last = seq
        return true
    }

    fun reset() {
        last = null
    }

    private companion object {
        const val UINT32_MASK = 0xFFFF_FFFFL
        const val HALF_RANGE = 0x8000_0000L
    }
}

/**
 * 发送端令牌桶限流：默认 60 事件/秒、突发 120。
 * 超限时只丢弃 MOVE；DOWN/UP/CANCEL 永远放行，保证不出现卡键/卡鼠标。
 */
class ControlInputRateLimiter(
    private val capacity: Int = 120,
    private val refillPerSecond: Int = 60,
) {
    private var tokens: Double = capacity.toDouble()
    private var lastRefillMs: Long? = null

    fun allow(action: ControlPacketCodec.InputAction, nowMs: Long): Boolean {
        require(capacity > 0 && refillPerSecond > 0) { "rate limiter config must be positive" }
        refill(nowMs)
        if (action != ControlPacketCodec.InputAction.MOVE) return true
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }

    fun reset() {
        tokens = capacity.toDouble()
        lastRefillMs = null
    }

    private fun refill(nowMs: Long) {
        val previous = lastRefillMs
        if (previous == null || nowMs < previous) {
            lastRefillMs = nowMs
            return
        }
        val elapsedMs = nowMs - previous
        if (elapsedMs <= 0L) return
        tokens = (tokens + elapsedMs * refillPerSecond / 1000.0).coerceAtMost(capacity.toDouble())
        lastRefillMs = nowMs
    }
}
