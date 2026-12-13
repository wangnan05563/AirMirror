package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlLinkWatchdogTest {
    @Test
    fun releasesOnlyAfterOneSecondWithoutSuccessfulFrame() {
        val last = 10_000_000_000L
        assertFalse(ControlLinkWatchdog.shouldRelease(last + 999_000_000L, last))
        assertTrue(ControlLinkWatchdog.shouldRelease(last + 1_000_000_000L, last))
        assertTrue(ControlLinkWatchdog.shouldRelease(last + 3_000_000_000L, last))
    }

    @Test
    fun ignoresUninitializedOrBackwardClock() {
        assertFalse(ControlLinkWatchdog.shouldRelease(5_000_000_000L, 0L))
        assertFalse(ControlLinkWatchdog.shouldRelease(1_000_000_000L, 2_000_000_000L))
    }
}
