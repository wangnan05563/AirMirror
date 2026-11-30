package io.github.wangnan05563.airmirror.pc.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioTimestampMapperTest {
    @Test
    fun mapsQpcCaptureTimeOntoSessionTimeline() {
        val mapper = AudioTimestampMapper(
            epochNanos = 1_000_000_000L,
            qpcFrequency = 10_000_000L,
            qpcOffsetNanos = 500_000_000L,
        )

        assertEquals(1_500_000L, mapper.sessionUs(20_000_000L))
    }

    @Test
    fun advancesByCapturedSamplesInsteadOfEncoderStartupTime() {
        val mapper = AudioTimestampMapper(
            epochNanos = 0L,
            qpcFrequency = 48_000L,
            qpcOffsetNanos = 0L,
        )

        assertEquals(1_000_000L, mapper.sessionUs(48_000L))
        assertEquals(1_021_333L, mapper.sessionUs(48_000L + PcAudioFormat.SAMPLES_PER_FRAME))
    }

    @Test
    fun convertsLongUptimeWithoutOverflow() {
        val mapper = AudioTimestampMapper(
            epochNanos = 0L,
            qpcFrequency = 10_000_000L,
            qpcOffsetNanos = 0L,
        )

        assertEquals(900_000_000_000L, mapper.sessionUs(9_000_000_000_000L))
    }
}
