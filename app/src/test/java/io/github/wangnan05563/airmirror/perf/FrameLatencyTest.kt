package io.github.wangnan05563.airmirror.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameLatencyTest {

    @Test
    fun `snapshot describes only the current window`() {
        val latency = FrameLatency()
        // 起播的高延迟只进累计直方图，不能污染降级策略用的窗口
        latency.record(4_000L)
        latency.record(-5L)
        latency.reset()
        for (value in 1L..30L) latency.record(value)
        val window = latency.snapshot()
        assertEquals(30L, window.frames)
        assertEquals(27L, window.p90Ms)
        assertEquals(30L, window.maxMs)
        assertEquals(15L, window.p50Ms)
        assertEquals("换流水线前的坏点不该留在新窗口", 0L, window.clockSkew)
        assertEquals(0L, window.overWindow)
        assertTrue(window.isTrustworthy)
        latency.reset()
        assertEquals(0L, latency.snapshot().frames)
        assertFalse(latency.snapshot().isTrustworthy)
    }

    @Test
    fun `超大正延迟只记成超窗口 不会把桶下标撑爆`() {
        val latency = FrameLatency()
        // 两端 uptime 差几十天时，pts 与渲染时刻相减就是这个量级；
        // 先 toInt 截成负下标会在 counts[负] 处直接抛 ArrayIndexOutOfBoundsException
        latency.record(3_000_000_000L)
        latency.record(Long.MAX_VALUE)
        assertEquals(2L, latency.samples)
        assertEquals(2L, latency.overCount)
        assertEquals(Long.MAX_VALUE, latency.maxMs())
        assertEquals(0L, latency.clockSkewCount)
    }

    @Test
    fun `samples skewed by the clock make the window untrustworthy`() {
        val latency = FrameLatency()
        repeat(10) { latency.record(it + 1L) }
        repeat(25) { latency.record(-1L) }
        val window = latency.snapshot()
        assertEquals(10L, window.frames)
        assertEquals(25L, window.clockSkew)
        assertFalse(window.isTrustworthy)
    }

    @Test
    fun `no samples reports zeros`() {
        val latency = FrameLatency()
        assertEquals(0L, latency.samples)
        assertEquals(0L, latency.percentile(50))
        assertEquals(0L, latency.percentile(90))
        assertEquals(0L, latency.averageMs())
        assertEquals(0L, latency.maxMs())
        assertEquals("n=0 p50=0ms p90=0ms p99=0ms avg=0ms max=0ms", latency.summary())
    }

    @Test
    fun `percentiles land on the recorded value when one millisecond per bucket`() {
        val latency = FrameLatency()
        for (value in 1L..100L) latency.record(value)
        assertEquals(100L, latency.samples)
        assertEquals(1L, latency.percentile(0))
        assertEquals(50L, latency.percentile(50))
        assertEquals(90L, latency.percentile(90))
        assertEquals(99L, latency.percentile(99))
        assertEquals(100L, latency.percentile(100))
        assertEquals(50L, latency.averageMs())
        assertEquals(100L, latency.maxMs())
    }

    @Test
    fun `p90 ignores the slow tail the way the budget is written`() {
        val latency = FrameLatency()
        // 90 帧 40ms + 10 帧 300ms：P90 仍应卡在预算内，P99 才暴露长尾
        repeat(90) { latency.record(40) }
        repeat(10) { latency.record(300) }
        assertEquals(40L, latency.percentile(50))
        assertEquals(40L, latency.percentile(90))
        assertEquals(300L, latency.percentile(99))
        assertEquals(300L, latency.maxMs())
    }

    @Test
    fun `coarser buckets report the lower edge of the bucket`() {
        val latency = FrameLatency(bucketMs = 5, bucketCount = 10)
        latency.record(12)
        assertEquals(10L, latency.percentile(50))
        assertEquals(12L, latency.maxMs())
    }

    @Test
    fun `samples beyond the window are counted separately`() {
        val latency = FrameLatency(bucketMs = 1, bucketCount = 100)
        repeat(99) { latency.record(30) }
        latency.record(6_000)
        assertEquals(1L, latency.overCount)
        assertEquals(6_000L, latency.maxMs())
        // 超窗样本压到窗口下沿，摘要必须点名，否则会把 6 秒的卡顿说成 99ms
        assertEquals(99L, latency.percentile(100))
        assertEquals("n=100 p50=30ms p90=30ms p99=30ms avg=89ms max=6000ms over=1", latency.summary())
    }

    @Test
    fun `negative samples mean the clocks disagree`() {
        val latency = FrameLatency()
        latency.record(-1)
        latency.record(-800)
        assertEquals(0L, latency.samples)
        assertEquals(2L, latency.clockSkewCount)
        assertEquals(0L, latency.percentile(90))
        assertEquals("n=0 p50=0ms p90=0ms p99=0ms avg=0ms max=0ms skew=2", latency.summary())
    }

    @Test
    fun `reset clears buckets counters and extremes`() {
        val latency = FrameLatency()
        repeat(50) { latency.record(120) }
        latency.record(-5)
        latency.reset()
        assertEquals(0L, latency.samples)
        assertEquals(0L, latency.clockSkewCount)
        assertEquals(0L, latency.maxMs())
        latency.record(10)
        assertEquals(10L, latency.percentile(50))
    }

    @Test
    fun `hold time only inflates the hold-inclusive view`() {
        val latency = FrameLatency()
        repeat(90) { latency.record(30L, 200L) }
        repeat(10) { latency.record(40L, 200L) }
        // 阶梯判决口径：扣帧是我们自己选的等待，不能算成档位跑不动
        assertEquals(30L, latency.percentile(90))
        // 对外口径：用户看到的画面确实被推迟了 200ms
        assertEquals(230L, latency.percentileWithHold(90))
        assertEquals(200L, latency.holdPercentile(90))
        assertEquals(200L, latency.holdMaxMs())
        assertEquals(100L, latency.samples)
        assertEquals(100L, latency.heldFrameCount())
    }

    @Test
    fun `summary keeps legacy keys first and appends the hold view`() {
        val latency = FrameLatency()
        repeat(100) { latency.record(20L, 50L) }
        val text = latency.summary()
        // 取证脚本按前缀解析管线口径，键名与顺序一旦变动就会静默读到旧数
        assertTrue(text.startsWith("n=100 p50=20ms p90=20ms p99=20ms avg=20ms max=20ms"))
        assertTrue(text.contains("延迟(含扣帧)p90=70ms"))
        assertTrue(text.contains("扣帧p90=50ms"))
        assertTrue(text.contains("holdN=100"))
    }

    @Test
    fun `a session without hold logs exactly the old summary`() {
        val latency = FrameLatency()
        repeat(10) { latency.record(25L) }
        assertEquals("n=10 p50=25ms p90=25ms p99=25ms avg=25ms max=25ms", latency.summary())
        assertEquals(0L, latency.heldFrameCount())
    }

    @Test
    fun `untrustworthy samples never become a plausible hold reading`() {
        val latency = FrameLatency()
        latency.record(-1L, 300L)
        latency.record(-800L, 300L)
        assertEquals(2L, latency.clockSkewCount)
        // 时钟对不上的帧连等待时长一起丢：-1 + 300 看着像 299ms 的正常延迟，实际没有观测支撑
        assertEquals(0L, latency.percentileWithHold(90))
        assertEquals(0L, latency.holdMaxMs())
        assertEquals(0L, latency.holdPercentile(90))
        assertEquals("n=0 p50=0ms p90=0ms p99=0ms avg=0ms max=0ms skew=2", latency.summary())
    }

    @Test
    fun `reset wipes all three views`() {
        val latency = FrameLatency()
        repeat(40) { latency.record(30L, 180L) }
        latency.reset()
        assertEquals(0L, latency.percentileWithHold(90))
        assertEquals(0L, latency.holdMaxMs())
        assertEquals(0L, latency.holdPercentile(50))
        latency.record(12L)
        assertEquals(12L, latency.percentile(90))
        assertEquals(12L, latency.percentileWithHold(90))
        assertEquals(0L, latency.heldFrameCount())
    }

    @Test
    fun `snapshot carries both views so the gate can name its subject`() {
        val latency = FrameLatency()
        repeat(30) { latency.record(40L, 210L) }
        val window = latency.snapshot()
        assertEquals(40L, window.p90Ms)
        assertEquals(250L, window.p90WithHoldMs)
        assertEquals(210L, window.holdP90Ms)
        assertEquals(30L, window.holdFrames)
        assertEquals(1.0, window.heldRatio, 0.0)
        assertTrue(window.text().contains("延迟(含扣帧)p90=250ms"))
    }

    @Test
    fun `each closed window carries a unique sequence number`() {
        val latency = FrameLatency()
        repeat(30) { latency.record(40L, 210L) }
        val first = latency.snapshot()
        latency.reset()
        repeat(30) { latency.record(45L, 60L) }
        val second = latency.snapshot()
        // 取证行按 win 序号配对；reset 只清桶、编号继续往前，否则重连前后会出现两个 win=1
        assertTrue(first.seq > 0L)
        assertTrue(second.seq > first.seq)
        assertTrue(first.text().endsWith("win=${first.seq}"))
        assertTrue(second.text().endsWith("win=${second.seq}"))
        latency.reset()
        assertTrue(latency.snapshot().seq > second.seq)
    }

    @Test
    fun `p80 view stays monotonic and inside the hold bound`() {
        val latency = FrameLatency()
        // 混合分布：前 40 帧延迟递增、扣帧 20/60ms 交替，后 40 帧固定 60ms 延迟 + 180ms 扣帧，
        // 让 p50/p80/p90 真的落在不同桶里——全同值的分布证不了分位数口径
        repeat(40) { latency.record((10 + it).toLong(), if (it % 2 == 0) 20L else 60L) }
        repeat(40) { latency.record(60L, 180L) }
        val w = latency.snapshot()
        assertTrue(w.p50Ms <= w.p80Ms && w.p80Ms <= w.p90Ms)
        assertTrue(w.p50WithHoldMs <= w.p80WithHoldMs && w.p80WithHoldMs <= w.p90WithHoldMs)
        // 同一分位上「含扣帧」不可能比「管线」更快
        assertTrue(w.p50WithHoldMs >= w.p50Ms)
        assertTrue(w.p80WithHoldMs >= w.p80Ms)
        // 上界：p80(含扣帧) ≤ p90(管线)+p90(扣帧)+2×桶宽，越界说明两个口径不是同一批帧
        assertTrue("${w.p80WithHoldMs} vs ${w.p90Ms + w.holdP90Ms + 2}", w.p80WithHoldMs <= w.p90Ms + w.holdP90Ms + 2)
        assertTrue(w.text().contains("管线p80=${w.p80Ms}ms"))
        assertTrue(w.text().contains("延迟(含扣帧)p80=${w.p80WithHoldMs}ms"))
        assertTrue(latency.summary().contains("管线p80=${latency.percentile(80)}ms"))
    }
}
