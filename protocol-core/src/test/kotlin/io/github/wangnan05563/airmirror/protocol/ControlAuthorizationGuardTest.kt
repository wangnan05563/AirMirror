package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlAuthorizationGuardTest {

    private var now = 1_000_000L
    private var nonceCounter = 0

    private fun guard(): ControlAuthorizationGuard = ControlAuthorizationGuard(
        clock = { now },
        nonceGenerator = { "nonce-${(++nonceCounter).toString().padStart(16, '0')}" },
    )

    private fun requestId(n: Int): String = "req-${n.toString().padStart(16, '0')}"

    @Test
    fun challengeIsUrlSafeAndExpires() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        assertEquals(22, challenge.nonce.length)
        assertTrue(challenge.nonce.matches(Regex("[A-Za-z0-9_-]+")))
        assertEquals(now + 30_000, challenge.expiresAtMs)

        now += 30_001
        val decision = guard.checkRequest("s1", requestId(1), challenge.nonce, now)
        assertFalse(decision.ok)
        assertEquals(ControlAuthorizationGuard.Error.STALE_REQUEST, decision.error)
    }

    @Test
    fun oneNonceAndOneRequestIdOnlyAuthorizeOnce() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        val request = requestId(1)
        assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)
        assertTrue(guard.recordResult("s1", request, allow = true, now = now).ok)

        val next = guard.newChallenge("s1", now)
        assertEquals(
            ControlAuthorizationGuard.Error.STALE_REQUEST,
            guard.checkRequest("s1", request, next.nonce, now).error,
        )
        // 旧 nonce 也不能再通过：新 challenge 已替换。
        assertEquals(
            ControlAuthorizationGuard.Error.STALE_REQUEST,
            guard.checkRequest("s1", requestId(2), challenge.nonce, now).error,
        )
    }

    @Test
    fun wrongNonceDoesNotConsumeTheLiveChallenge() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        assertEquals(
            ControlAuthorizationGuard.Error.STALE_REQUEST,
            guard.checkRequest("s1", requestId(1), "not-the-nonce-0000", now).error,
        )
        assertTrue(guard.checkRequest("s1", requestId(1), challenge.nonce, now).ok)
    }

    @Test
    fun fourthRequestInOneMinuteIsRateLimited() {
        val guard = guard()
        repeat(3) { index ->
            val challenge = guard.newChallenge("s1", now)
            assertEquals(
                ControlAuthorizationGuard.Error.STALE_REQUEST,
                guard.checkRequest("s1", requestId(index + 1), "bad-nonce-000000000", now).error,
            )
            assertTrue(challenge.nonce.isNotEmpty())
        }
        val fourth = guard.checkRequest("s1", requestId(4), "bad-nonce-000000000", now)
        assertFalse(fourth.ok)
        assertEquals(ControlAuthorizationGuard.Error.RATE_LIMITED, fourth.error)
    }

    @Test
    fun denialStartsSixtySecondCooldown() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        val request = requestId(1)
        assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)
        assertFalse(guard.recordResult("s1", request, allow = false, now = now).accepted)

        now += 1_000
        val blocked = guard.checkRequest("s1", requestId(2), "bad-nonce-000000000", now)
        assertEquals(ControlAuthorizationGuard.Error.RATE_LIMITED, blocked.error)

        now += 61_000
        val next = guard.newChallenge("s1", now)
        assertTrue(guard.checkRequest("s1", requestId(3), next.nonce, now).ok)
    }

    @Test
    fun threeConsecutiveDenialsTriggerTenMinuteCooldown() {
        val guard = guard()
        repeat(3) { index ->
            val challenge = guard.newChallenge("s1", now)
            val request = requestId(index + 1)
            assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)
            assertFalse(guard.recordResult("s1", request, allow = false, now = now).accepted)
            now += 61_000
        }
        val blocked = guard.checkRequest("s1", requestId(4), "bad-nonce-000000000", now)
        assertEquals(ControlAuthorizationGuard.Error.RATE_LIMITED, blocked.error)

        now += 10 * 60_000
        val challenge = guard.newChallenge("s1", now)
        assertTrue(guard.checkRequest("s1", requestId(5), challenge.nonce, now).ok)
    }

    @Test
    fun grantTimeoutIsRejected() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        val request = requestId(1)
        assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)

        now += 30_001
        val result = guard.recordResult("s1", request, allow = true, now = now)
        assertFalse(result.accepted)
        assertEquals(ControlAuthorizationGuard.Error.GRANT_TIMEOUT, result.error)

        val next = guard.newChallenge("s1", now)
        assertEquals(
            ControlAuthorizationGuard.Error.STALE_REQUEST,
            guard.checkRequest("s1", request, next.nonce, now).error,
        )
    }

    @Test
    fun pendingRequestReturnsBusy() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        val request = requestId(1)
        assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)

        val second = guard.checkRequest("s1", requestId(2), "bad-nonce-000000000", now)
        assertEquals(ControlAuthorizationGuard.Error.BUSY, second.error)
    }

    @Test
    fun snoozeSuppressesPromptsForTenMinutes() {
        val guard = guard()
        guard.snooze("s1", now)
        val challenge = guard.newChallenge("s1", now)
        assertEquals(
            ControlAuthorizationGuard.Error.RATE_LIMITED,
            guard.checkRequest("s1", requestId(1), challenge.nonce, now).error,
        )
        assertFalse(guard.canPrompt("s1", now))

        now += 10 * 60_000 + 1
        assertTrue(guard.canPrompt("s1", now))
        val next = guard.newChallenge("s1", now)
        assertTrue(guard.checkRequest("s1", requestId(2), next.nonce, now).ok)
    }

    @Test
    fun recordResultWithUnknownRequestIdIsStale() {
        val guard = guard()
        val challenge = guard.newChallenge("s1", now)
        val request = requestId(1)
        assertTrue(guard.checkRequest("s1", request, challenge.nonce, now).ok)
        assertEquals(
            ControlAuthorizationGuard.Error.STALE_REQUEST,
            guard.recordResult("s1", requestId(9), allow = true, now = now).error,
        )
    }

    @Test
    fun invalidNonceGeneratorFailsFast() {
        assertThrows(IllegalArgumentException::class.java) {
            ControlAuthorizationGuard(nonceGenerator = { "short" }).newChallenge("s1", now)
        }
    }
}
