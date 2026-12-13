package io.github.wangnan05563.airmirror.protocol

/**
 * A2P/P2A 授权拒绝后的冷却计时（T08769）。
 *
 * 只做时间窗，不做会话状态：调用方在用户拒绝/超时后 [recordDenied]，
 * 在收到对端 `rate_limited:<秒>` 时 [recordRateLimited]，允许后 [recordAllowed]。
 * PC 与 Android 共用同一套 60 秒/连续 3 次升级 10 分钟口径。
 */
class ControlCooldown(
    private val clock: () -> Long = System::currentTimeMillis,
    private val denialCooldownMs: Long = 60_000L,
    private val maxConsecutiveDenials: Int = 3,
    private val extendedCooldownMs: Long = 10 * 60_000L,
) {

    private var consecutiveDenials = 0
    private var untilMs = 0L

    @Synchronized
    fun remainingMs(now: Long = clock()): Long = (untilMs - now).coerceAtLeast(0L)

    /** 向上取整，避免剩余 1ms 时显示 0 秒却仍被拦截。 */
    @Synchronized
    fun remainingSeconds(now: Long = clock()): Int =
        ((remainingMs(now) + 999L) / 1000L).toInt()

    @Synchronized
    fun isCoolingDown(now: Long = clock()): Boolean = remainingMs(now) > 0L

    @Synchronized
    fun consecutiveDenials(): Int = consecutiveDenials

    @Synchronized
    fun recordDenied(now: Long = clock()) {
        consecutiveDenials += 1
        val duration = if (consecutiveDenials >= maxConsecutiveDenials) {
            extendedCooldownMs
        } else {
            denialCooldownMs
        }
        untilMs = maxOf(untilMs, now + duration)
    }

    /** 对端已判定冷却时，用对端剩余时间校准本地倒计时。 */
    @Synchronized
    fun recordRateLimited(retryAfterMs: Long, now: Long = clock()) {
        if (retryAfterMs <= 0L) return
        untilMs = maxOf(untilMs, now + retryAfterMs)
    }

    @Synchronized
    fun recordAllowed() {
        consecutiveDenials = 0
        untilMs = 0L
    }

    @Synchronized
    fun reset() = recordAllowed()

    companion object {
        const val RATE_LIMITED_PREFIX = "rate_limited"

        /** PC 端回包：`rate_limited:<剩余秒>`，总长度远小于协议 32 字节上限。 */
        fun rateLimitedReason(seconds: Int): String =
            "$RATE_LIMITED_PREFIX:${seconds.coerceAtLeast(1)}"

        /** 兼容旧端的裸 `rate_limited`：返回 null，由调用方按 60 秒兜底。 */
        fun parseRetryAfterMs(reason: String): Long? {
            if (!reason.startsWith("$RATE_LIMITED_PREFIX:")) return null
            val seconds = reason.removePrefix("$RATE_LIMITED_PREFIX:").toIntOrNull() ?: return null
            if (seconds <= 0) return null
            return seconds * 1000L
        }
    }
}
