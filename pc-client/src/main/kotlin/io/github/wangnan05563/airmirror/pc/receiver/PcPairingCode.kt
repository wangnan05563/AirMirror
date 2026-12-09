package io.github.wangnan05563.airmirror.pc.receiver

import java.security.SecureRandom

/**
 * PC 作为接收端时自己mint的投屏码：6 位数字，与 Android `pairing/CastCode` 同口径
 * （60 秒轮换、上一枚有 10 秒宽限、连续 5 次错则锁定）。
 *
 * 手机端在「远程 PC」里手输这枚码；口令错误必须在这里被拒，而不是留给上层判断，
 * 否则未授权对端就已经完成了一次可用的密钥协商。
 */
class PcPairingCode(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val graceMs: Long = DEFAULT_GRACE_MS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Outcome { ACCEPTED, WRONG_CODE, LOCKED, EMPTY }

    class Entry(val code: String, val issuedAt: Long)

    private val random = SecureRandom()
    @Volatile
    private var current: Entry? = null
    @Volatile
    private var previous: Entry? = null
    @Volatile
    private var lockUntil: Long = NO_LOCK
    @Volatile
    private var failures: MutableList<Long> = mutableListOf()

    /** 当前可口述/可展示的码；过期就顺手轮换，避免调用方拿到一枚已经失效的码。 */
    fun code(): String = ensure(clock()).code

    fun secondsUntilRotation(): Int {
        val entry = current ?: return (ttlMs / 1000).toInt()
        val left = entry.issuedAt + ttlMs - clock()
        return if (left <= 0) 0 else ((left + 999) / 1000).toInt()
    }

    /** 宽限期内的上一枚也算有效：轮换瞬间正在输入的用户不该被硬拒。 */
    fun candidates(): List<String> {
        val now = clock()
        return listOfNotNull(current, previous)
            .filter { it.issuedAt + ttlMs + graceMs > now }
            .map { it.code }
            .distinct()
    }

    fun isLocked(): Boolean = clock() < lockUntil

    fun submit(input: String): Outcome {
        val value = input.trim()
        if (isLocked()) return Outcome.LOCKED
        if (value.isEmpty() || value.length != CODE_LENGTH || value.any { !it.isDigit() }) return Outcome.EMPTY
        val now = clock()
        val entry = ensure(now)
        if (value == entry.code || previous?.takeIf { value == it.code && it.issuedAt + ttlMs + graceMs > now } != null) {
            failures = mutableListOf()
            return Outcome.ACCEPTED
        }
        recordFailure(now)
        return Outcome.WRONG_CODE
    }

    /**
     * 握手阶段的身份锚不匹配也算一次失败尝试：爆破投屏码的人是在 HELLO 上被挡下的，
     * 如果只有 AUTH 计数，锁定阈值就永远打不到他。
     */
    fun noteFailure() = recordFailure(clock())

    private fun recordFailure(now: Long) {
        failures = (failures + now).filter { it + ttlMs > now }.toMutableList()
        if (failures.size >= maxAttempts) lockUntil = now + ttlMs
    }

    /** 会话结束或用户主动刷新时立刻换码。 */
    fun rotate(): String {
        val now = clock()
        val entry = newEntry(now)
        previous = current
        current = entry
        return entry.code
    }

    private fun ensure(now: Long): Entry {
        val existing = current
        if (existing != null && existing.issuedAt + ttlMs > now) return existing
        return newEntry(now).also {
            previous = existing
            current = it
        }
    }

    private fun newEntry(now: Long) = Entry(formatCode(random.nextInt(CODE_SPACE)), now)

    companion object {
        const val CODE_LENGTH = 6
        const val CODE_SPACE = 1_000_000
        const val DEFAULT_TTL_MS = 60_000L
        const val DEFAULT_GRACE_MS = 10_000L
        const val DEFAULT_MAX_ATTEMPTS = 5
        private const val NO_LOCK = Long.MIN_VALUE

        fun formatCode(value: Int): String = value.toString().padStart(CODE_LENGTH, '0')
    }
}
