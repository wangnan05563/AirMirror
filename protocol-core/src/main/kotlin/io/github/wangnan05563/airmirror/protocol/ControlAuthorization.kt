package io.github.wangnan05563.airmirror.protocol

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Base64

/**
 * 控制授权的服务端（被控端）侧防刷与一次性 nonce/requestId 策略（PRD v1.2 FR-02/FR-08）。
 *
 * 纯内存、时钟可注入，供 PC（A2P）与 Android（P2A）共用。它只负责授权门禁，
 * 不负责弹窗/UI：调用方先 [newChallenge]，收到 control_request 后调 [checkRequest]，
 * 用户允许/拒绝后调 [recordResult]，停止控制时调 [stop]。
 */
class ControlAuthorizationGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    private val nonceGenerator: () -> String = { randomNonce() },
    private val challengeTtlMs: Long = 30_000,
    private val requestWindowMs: Long = 60_000,
    private val maxRequestsPerWindow: Int = 3,
    private val denialCooldownMs: Long = 60_000,
    private val maxConsecutiveDenials: Int = 3,
    private val extendedCooldownMs: Long = 10 * 60_000,
    private val snoozeMs: Long = 10 * 60_000,
) {
    object Error {
        const val RATE_LIMITED = "rate_limited"
        const val STALE_REQUEST = "stale_request"
        const val BUSY = "control_busy"
        const val GRANT_TIMEOUT = "grant_timeout"
        const val DENIED = "denied"
        const val OK = "ok"
    }

    data class Challenge(val nonce: String, val issuedAtMs: Long, val expiresAtMs: Long)

    data class Decision(val allowed: Boolean, val error: String = "") {
        val ok: Boolean get() = allowed
    }

    data class ResultDecision(val accepted: Boolean, val error: String = "") {
        val ok: Boolean get() = accepted
    }

    private data class Pending(val requestId: String, val nonce: String, val atMs: Long)

    private class Session {
        var challenge: Challenge? = null
        val requestTimes = ArrayDeque<Long>()
        val usedRequestIds = HashSet<String>()
        var pending: Pending? = null
        var consecutiveDenials: Int = 0
        var deniedUntilMs: Long = 0L
        var snoozedUntilMs: Long = 0L
    }

    private val sessions = HashMap<String, Session>()

    /** 会话建立/接入后发一次性 nonce；旧 challenge 立即作废。 */
    @Synchronized
    fun newChallenge(sessionId: String, now: Long = clock()): Challenge {
        val nonce = nonceGenerator()
        require(nonce.length in 16..32) { "nonce must be 16-32 chars" }
        val challenge = Challenge(nonce, now, now + challengeTtlMs)
        session(sessionId).challenge = challenge
        return challenge
    }

    /**
     * 校验 control_request 的 requestId/nonce 并占用本次授权窗口。
     * 通过后进入 pending，调用方必须再 [recordResult] 才能授权/拒绝；重复 requestId 或旧 nonce 返回 stale_request。
     */
    @Synchronized
    fun checkRequest(
        sessionId: String,
        requestId: String,
        nonce: String,
        now: Long = clock(),
    ): Decision {
        val session = session(sessionId)
        trimRequests(session, now)
        if (session.snoozedUntilMs > now) return Decision(false, Error.RATE_LIMITED)
        if (session.deniedUntilMs > now) return Decision(false, Error.RATE_LIMITED)
        if (session.pending != null) return Decision(false, Error.BUSY)
        if (session.requestTimes.size >= maxRequestsPerWindow) return Decision(false, Error.RATE_LIMITED)
        session.requestTimes.addLast(now)

        val challenge = session.challenge
        if (challenge == null || now > challenge.expiresAtMs) {
            session.challenge = null
            return Decision(false, Error.STALE_REQUEST)
        }
        if (!MessageDigest.isEqual(nonce.toByteArray(), challenge.nonce.toByteArray())) {
            return Decision(false, Error.STALE_REQUEST)
        }
        if (requestId in session.usedRequestIds) {
            return Decision(false, Error.STALE_REQUEST)
        }
        // 校验通过即作废 nonce，授权完成后 requestId 也不能再复用。
        session.challenge = null
        session.usedRequestIds.add(requestId)
        session.pending = Pending(requestId, nonce, now)
        return Decision(true)
    }

    /** 记录用户允许/拒绝；超时、错 requestId 返回 grant_timeout/stale_request。 */
    @Synchronized
    fun recordResult(
        sessionId: String,
        requestId: String,
        allow: Boolean,
        now: Long = clock(),
    ): ResultDecision {
        val session = session(sessionId)
        val pending = session.pending
        if (pending == null || pending.requestId != requestId) {
            return ResultDecision(false, Error.STALE_REQUEST)
        }
        if (now - pending.atMs > challengeTtlMs) {
            session.pending = null
            return ResultDecision(false, Error.GRANT_TIMEOUT)
        }
        session.pending = null
        if (allow) {
            session.consecutiveDenials = 0
            session.deniedUntilMs = 0L
            return ResultDecision(true)
        }
        session.consecutiveDenials += 1
        session.deniedUntilMs = now + if (session.consecutiveDenials >= maxConsecutiveDenials) {
            extendedCooldownMs
        } else {
            denialCooldownMs
        }
        return ResultDecision(false, Error.DENIED)
    }

    /** 用户主动停止/断线时清 pending 与 challenge；旧 requestId 仍不可复用。 */
    @Synchronized
    fun stop(sessionId: String) {
        session(sessionId).apply {
            pending = null
            challenge = null
        }
    }

    /** PC/Android 设置里的“该设备 10 分钟内不再询问”。 */
    @Synchronized
    fun snooze(sessionId: String, now: Long = clock()) {
        session(sessionId).snoozedUntilMs = now + snoozeMs
    }

    @Synchronized
    fun canPrompt(sessionId: String, now: Long = clock()): Boolean {
        val session = sessions[sessionId] ?: return true
        return session.snoozedUntilMs <= now && session.deniedUntilMs <= now && session.pending == null
    }

    @Synchronized
    fun cooldownRemainingMs(sessionId: String, now: Long = clock()): Long {
        val session = sessions[sessionId] ?: return 0L
        return maxOf(session.deniedUntilMs, session.snoozedUntilMs).coerceAtLeast(now) - now
    }

    @Synchronized
    fun resetSession(sessionId: String) {
        sessions.remove(sessionId)
    }

    private fun session(sessionId: String): Session =
        sessions.getOrPut(sessionId) { Session() }

    private fun trimRequests(session: Session, now: Long) {
        while (session.requestTimes.isNotEmpty() && now - session.requestTimes.first > requestWindowMs) {
            session.requestTimes.removeFirst()
        }
    }

    companion object {
        private val random = SecureRandom()

        /** 24 random bytes -> 32-char base64url，满足 nonce 16–32B 约束。 */
        fun randomNonce(): String {
            val bytes = ByteArray(24)
            random.nextBytes(bytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }
}
