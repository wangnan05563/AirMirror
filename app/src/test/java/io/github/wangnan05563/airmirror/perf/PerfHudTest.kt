package io.github.wangnan05563.airmirror.perf

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfHudTest {

    @Test
    fun emptySnapshotShowsDashesForAllFourMetrics() {
        assertEquals(
            "帧率 --\n首帧 --\n丢帧 --\n延迟 --",
            PerfHudText.render(PerfHudSnapshot()),
        )
    }

    @Test
    fun fourMetricsAreRenderedInFixedOrder() {
        val text = PerfHudText.render(
            PerfHudSnapshot(
                fpsX100 = 625,
                firstFrameAuthMs = 1_234,
                dropped = 3,
                received = 143,
                p90Ms = 45,
                p95Ms = 120,
            ),
        )
        assertEquals("帧率 6.25 fps\n首帧 1234 ms\n丢帧 3 / 收 143\n延迟 P90 45 ms", text)
    }

    @Test
    fun integerFrameRateDoesNotShowTrailingZero() {
        val text = PerfHudText.render(PerfHudSnapshot(fpsX100 = 600))
        assertEquals("帧率 6 fps\n首帧 --\n丢帧 --\n延迟 --", text)
    }

    @Test
    fun zeroFirstFrameIsValidNotUnknown() {
        val text = PerfHudText.render(PerfHudSnapshot(firstFrameAuthMs = 0))
        assertEquals("帧率 --\n首帧 0 ms\n丢帧 --\n延迟 --", text)
    }
}
