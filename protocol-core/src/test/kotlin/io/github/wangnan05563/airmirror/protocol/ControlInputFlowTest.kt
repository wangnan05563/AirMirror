package io.github.wangnan05563.airmirror.protocol

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.InputAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlInputFlowTest {

    @Test
    fun sequenceGeneratorStartsAtZeroAndWrapsAtUint32() {
        val generator = ControlInputSequenceGenerator()
        assertEquals(0L, generator.next())
        assertEquals(1L, generator.next())
        assertTrue(generator.next() < 0x8000_0000L)

        val nearWrap = ControlInputSequenceGenerator(startAt = 0xFFFF_FFFEL)
        assertEquals(0xFFFF_FFFEL, nearWrap.next())
        assertEquals(0xFFFF_FFFFL, nearWrap.next())
        assertEquals(0L, nearWrap.next())

        generator.reset()
        assertEquals(0L, generator.next())
    }

    @Test
    fun sequencerRejectsDuplicateAndBackwardSeq() {
        val sequencer = ControlInputSequencer()
        assertTrue(sequencer.accept(7L))
        assertFalse(sequencer.accept(7L))
        assertFalse(sequencer.accept(6L))
        assertFalse(sequencer.accept(0L))
        assertTrue(sequencer.accept(8L))
    }

    @Test
    fun sequencerAcceptsUint32WrapAndRejectsHalfRangeJump() {
        val sequencer = ControlInputSequencer()
        assertTrue(sequencer.accept(0xFFFF_FFFEL))
        assertTrue(sequencer.accept(0xFFFF_FFFFL))
        assertTrue(sequencer.accept(0L))
        assertTrue(sequencer.accept(1L))

        assertFalse(sequencer.accept(0x8000_0001L))
        assertFalse(sequencer.accept(-1L))
        assertFalse(sequencer.accept(0x1_0000_0000L))
    }

    @Test
    fun sequencerResetAllowsLowSeqAfterReconnect() {
        val sequencer = ControlInputSequencer()
        assertTrue(sequencer.accept(100L))
        assertFalse(sequencer.accept(1L))
        sequencer.reset()
        assertTrue(sequencer.accept(1L))
    }

    @Test
    fun rateLimiterAllowsBurstThenDropsMoves() {
        val limiter = ControlInputRateLimiter(capacity = 120, refillPerSecond = 60)
        repeat(120) { assertTrue(limiter.allow(InputAction.MOVE, 0L)) }
        assertFalse(limiter.allow(InputAction.MOVE, 0L))
        assertFalse(limiter.allow(InputAction.MOVE, 0L))

        assertTrue(limiter.allow(InputAction.MOVE, 1000L))
    }

    @Test
    fun rateLimiterNeverDropsDownUpCancel() {
        val limiter = ControlInputRateLimiter(capacity = 2, refillPerSecond = 1)
        repeat(2) { assertTrue(limiter.allow(InputAction.MOVE, 0L)) }
        assertFalse(limiter.allow(InputAction.MOVE, 0L))

        assertTrue(limiter.allow(InputAction.DOWN, 0L))
        assertTrue(limiter.allow(InputAction.MOVE, 0L).not())
        assertTrue(limiter.allow(InputAction.UP, 0L))
        assertTrue(limiter.allow(InputAction.CANCEL, 0L))
    }

    @Test
    fun rateLimiterResetRestoresFullBurst() {
        val limiter = ControlInputRateLimiter(capacity = 3, refillPerSecond = 1)
        repeat(3) { assertTrue(limiter.allow(InputAction.MOVE, 0L)) }
        assertFalse(limiter.allow(InputAction.MOVE, 0L))

        limiter.reset()
        repeat(3) { assertTrue(limiter.allow(InputAction.MOVE, 0L)) }
    }
}
