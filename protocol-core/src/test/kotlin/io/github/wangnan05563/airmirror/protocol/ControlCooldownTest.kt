package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCooldownTest {

    private var now = 1_000_000L
    private val cooldown = ControlCooldown(clock = { now })

    @Test
    fun denialStartsSixtySecondCooldown() {
        cooldown.recordDenied()
        assertTrue(cooldown.isCoolingDown())
        assertEquals(60, cooldown.remainingSeconds())

        now += 59_001
        assertEquals(1, cooldown.remainingSeconds())

        now += 1_000
        assertFalse(cooldown.isCoolingDown())
        assertEquals(0, cooldown.remainingSeconds())
    }

    @Test
    fun thirdConsecutiveDenialExtendsToTenMinutes() {
        repeat(3) {
            cooldown.recordDenied()
            if (it < 2) now += 60_001
        }
        assertEquals(600, cooldown.remainingSeconds())
        assertEquals(3, cooldown.consecutiveDenials())
    }

    @Test
    fun allowClearsDenialCountAndCooldown() {
        cooldown.recordDenied()
        cooldown.recordDenied()
        cooldown.recordAllowed()
        assertFalse(cooldown.isCoolingDown())
        assertEquals(0, cooldown.consecutiveDenials())
    }

    @Test
    fun serverRateLimitCalibratesWithoutCountingAsDenial() {
        cooldown.recordRateLimited(42_000L)
        assertEquals(42, cooldown.remainingSeconds())
        assertEquals(0, cooldown.consecutiveDenials())

        cooldown.recordRateLimited(10_000L)
        assertEquals(42, cooldown.remainingSeconds())
    }

    @Test
    fun protocolReasonRoundTripsSeconds() {
        assertEquals("rate_limited:59", ControlCooldown.rateLimitedReason(59))
        assertEquals(59_000L, ControlCooldown.parseRetryAfterMs("rate_limited:59"))
        assertNull(ControlCooldown.parseRetryAfterMs("rate_limited"))
        assertNull(ControlCooldown.parseRetryAfterMs("denied"))
    }
}
