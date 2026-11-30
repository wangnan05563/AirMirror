package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameArrivalClockTest {

    @Test
    fun parsesRealShowInfoLines() {
        // 两行都是本机 FFmpeg 9.0.2 gdigrab 实测输出（含前置空格与整数 0）
        assertEquals(0L, FrameArrivalClock.parseShowInfo(
            "[Parsed_showinfo_0 @ 000002cb27e3c300] n:   0 pts:      0 pts_time:0       duration:      3    duration_time:0.100000 fmt:bgra cl:unspecified sar:1/1 s:1280x720 i:P iskey:1 type:I checksum:[00000000]",
        ))
        assertEquals(77_070L, FrameArrivalClock.parseShowInfo(
            "[Parsed_showinfo_0 @ 000001f8b0a1c400] n:   1 pts:   2312 pts_time:   0.07707 duration:   1800 duration_time:0.060000 fmt:bgra cl:unspecified sar:1/1 s:1280x720 i:P iskey:0 type:P checksum:[00000000]",
        ))
    }

    @Test
    fun ignoresNonFrameLines() {
        assertNull(FrameArrivalClock.parseShowInfo("Input #0, gdigrab, from 'desktop':"))
        assertNull(FrameArrivalClock.parseShowInfo("[Parsed_showinfo_0 @ 0x1] config in time_base: 1/30, frame_rate: 30/1"))
        assertNull(FrameArrivalClock.parseShowInfo("frame=  123 fps=30.0 q=28.0 size=N/A time=00:00:04.10"))
    }

    @Test
    fun mapsPtsOntoArrivalAxisInOrder() {
        val clock = FrameArrivalClock()
        val base = 1_000_000_000_000L
        clock.onFrameLogged(0L, base)
        clock.onFrameLogged(33_333L, base + 33_333_000L)
        clock.onFrameLogged(66_666L, base + 66_666_000L)
        assertEquals(base, clock.pollCaptureNanos())
        assertEquals(base + 33_333_000L, clock.pollCaptureNanos())
        assertEquals(base + 66_666_000L, clock.pollCaptureNanos())
        assertNull(clock.pollCaptureNanos())
    }

    @Test
    fun lateDeliveryDoesNotShiftAnchor() {
        val clock = FrameArrivalClock()
        val base = 5_000_000_000_000L
        // 前两行被管道缓冲压后 400ms 才读到，第三行准时到：锚点应取到最早的那个候选
        clock.onFrameLogged(0L, base + 400_000_000L)
        clock.onFrameLogged(100_000L, base + 500_000_000L)
        clock.onFrameLogged(200_000L, base + 200_000_000L)
        assertEquals(base, clock.pollCaptureNanos())
        assertEquals(base + 100_000_000L, clock.pollCaptureNanos())
        assertEquals(base + 200_000_000L, clock.pollCaptureNanos())
    }

    @Test
    fun ptsRegressionResetsStreamBaseline() {
        val clock = FrameArrivalClock()
        val base = 9_000_000_000_000L
        clock.onFrameLogged(1_000_000L, base + 1_000_000_000L)
        clock.onFrameLogged(2_000_000L, base + 2_000_000_000L)
        assertEquals(2, clock.queued())
        // 换采集后端/编码器重建后 pts 从 0 重新计，旧锚点必须作废
        clock.onFrameLogged(0L, base + 5_000_000_000L)
        assertEquals(1, clock.queued())
        assertEquals(base + 5_000_000_000L, clock.pollCaptureNanos())
    }

    @Test
    fun boundedQueueDropsOldestAndCounts() {
        val clock = FrameArrivalClock(maxQueued = 3)
        val base = 7_000_000_000_000L
        for (i in 0L until 5L) clock.onFrameLogged(i * 1_000_000L, base + i * 1_000_000_000L)
        assertEquals(3, clock.queued())
        assertEquals(2L, clock.truncated)
        assertEquals(base + 2_000_000_000L, clock.pollCaptureNanos())
    }

    @Test
    fun resetClearsEverything() {
        val clock = FrameArrivalClock()
        clock.onFrameLogged(0L, 1_000_000L)
        clock.reset()
        assertEquals(0, clock.queued())
        assertEquals(0L, clock.loggedFrames)
        assertNull(clock.pollCaptureNanos())
        clock.onFrameLogged(0L, 2_000_000L)
        assertEquals(2_000_000L, clock.pollCaptureNanos())
        assertTrue(clock.loggedFrames >= 1L)
    }

    @Test
    fun staleStreamTokenCannotPoisonNewStream() {
        val clock = FrameArrivalClock()
        val old = clock.newStream()
        val base = 11_000_000_000_000L
        clock.onFrameLogged(8_000_000L, base + 8_000_000_000L, old)
        // 重建编码器：新流从 0 重新计，旧进程迟到的尾帧必须整批作废
        val current = clock.newStream()
        clock.onFrameLogged(0L, base + 10_000_000_000L, current)
        clock.onFrameLogged(9_000_000L, base + 19_000_000_000L, old)
        clock.onFrameLogged(1_000_000L, base + 11_000_000_000L, current)
        assertEquals(2, clock.queued())
        assertEquals(2L, clock.loggedFrames)
        assertEquals(base + 10_000_000_000L, clock.pollCaptureNanos())
        assertEquals(base + 11_000_000_000L, clock.pollCaptureNanos())
    }
}
