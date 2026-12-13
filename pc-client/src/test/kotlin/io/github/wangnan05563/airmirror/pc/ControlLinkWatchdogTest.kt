package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlLinkWatchdogTest {
    @Test
    fun releasesOnlyAfterEightHundredMillisecondsWithoutLivenessResponse() {
        val last = 10_000_000_000L
        assertFalse(ControlLinkWatchdog.shouldRelease(last + 799_000_000L, last))
        assertTrue(ControlLinkWatchdog.shouldRelease(last + 800_000_000L, last))
        assertTrue(ControlLinkWatchdog.shouldRelease(last + 3_000_000_000L, last))
    }

    @Test
    fun ignoresUninitializedOrBackwardClock() {
        assertFalse(ControlLinkWatchdog.shouldRelease(5_000_000_000L, 0L))
        assertFalse(ControlLinkWatchdog.shouldRelease(1_000_000_000L, 2_000_000_000L))
    }
}
