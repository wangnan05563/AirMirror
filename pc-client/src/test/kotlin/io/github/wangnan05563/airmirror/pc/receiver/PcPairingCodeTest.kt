package io.github.wangnan05563.airmirror.pc.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcPairingCodeTest {

    @Test
    fun codeIsSixDigitsAndRotatesAfterTtl() {
        var now = 1_000_000L
        val codes = PcPairingCode(ttlMs = 60_000L, graceMs = 10_000L, clock = { now })
        val first = codes.code()
        assertEquals(6, first.length)
        assertTrue(first.all { it.isDigit() })
        assertEquals(first, codes.code())
        assertEquals(60, codes.secondsUntilRotation())

        now += 59_000L
        assertEquals(first, codes.code())
        now += 1_000L
        val second = codes.code()
        assertNotEquals(first, second)
        assertTrue(codes.candidates().contains(second))
    }

    @Test
    fun previousCodeStaysUsableOnlyDuringGrace() {
        var now = 2_000_000L
        val codes = PcPairingCode(ttlMs = 1_000L, graceMs = 500L, clock = { now })
        val first = codes.code()
        now += 1_000L
        val second = codes.code()
        assertNotEquals(first, second)
        assertEquals(PcPairingCode.Outcome.ACCEPTED, codes.submit(first))

        now += 501L
        assertFalse(codes.candidates().contains(first))
        assertEquals(PcPairingCode.Outcome.WRONG_CODE, codes.submit(first))
        assertEquals(PcPairingCode.Outcome.ACCEPTED, codes.submit(second))
    }

    @Test
    fun fiveWrongCodesLockForOneTtlThenClear() {
        var now = 3_000_000L
        val codes = PcPairingCode(ttlMs = 1_000L, graceMs = 100L, maxAttempts = 5, clock = { now })
        val good = codes.code()
        repeat(5) { assertEquals(PcPairingCode.Outcome.WRONG_CODE, codes.submit("000000")) }
        assertTrue(codes.isLocked())
        assertEquals(PcPairingCode.Outcome.LOCKED, codes.submit(good))

        now += 1_000L
        assertFalse(codes.isLocked())
        assertEquals(PcPairingCode.Outcome.ACCEPTED, codes.submit(codes.code()))
    }

    @Test
    fun handshakeFailureCountsTowardLockout() {
        var now = 4_000_000L
        val codes = PcPairingCode(ttlMs = 1_000L, graceMs = 100L, maxAttempts = 3, clock = { now })
        codes.noteFailure()
        codes.noteFailure()
        assertFalse(codes.isLocked())
        codes.noteFailure()
        assertTrue(codes.isLocked())
    }

    @Test
    fun acceptsClearsFailureWindow() {
        var now = 5_000_000L
        val codes = PcPairingCode(ttlMs = 1_000L, graceMs = 100L, maxAttempts = 3, clock = { now })
        val good = codes.code()
        codes.noteFailure()
        codes.noteFailure()
        assertEquals(PcPairingCode.Outcome.ACCEPTED, codes.submit(good))
        codes.noteFailure()
        codes.noteFailure()
        assertFalse("成功后失败窗口应重新计数", codes.isLocked())
        codes.noteFailure()
        assertTrue(codes.isLocked())
    }

    @Test
    fun malformedInputIsNotConsumedAsAttempt() {
        val codes = PcPairingCode(ttlMs = 1_000L, graceMs = 100L, maxAttempts = 2, clock = { 6_000_000L })
        assertEquals(PcPairingCode.Outcome.EMPTY, codes.submit(""))
        assertEquals(PcPairingCode.Outcome.EMPTY, codes.submit("12345"))
        assertEquals(PcPairingCode.Outcome.EMPTY, codes.submit("12a456"))
        assertFalse(codes.isLocked())
    }

    @Test
    fun formatPadsLeadingZeros() {
        assertEquals("000000", PcPairingCode.formatCode(0))
        assertEquals("001234", PcPairingCode.formatCode(1234))
        assertEquals("999999", PcPairingCode.formatCode(999_999))
    }
}
