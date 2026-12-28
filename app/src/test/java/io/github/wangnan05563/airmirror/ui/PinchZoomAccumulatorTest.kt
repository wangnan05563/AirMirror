package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinchZoomAccumulatorTest {

    @Test
    fun `span collapsing to zero resets baseline and never emits extreme notches`() {
        val acc = PinchZoomAccumulator(minSpan = 0.01f)
        acc.seed(1f)
        assertEquals("间距跌到 0 不得输出格数", 0, acc.consumeNotches(0f))
        // 旧实现 ln(0) = -Infinity 会被夹成 -10，且后续每一帧都持续输出极值。
        repeat(8) { assertEquals(0, acc.consumeNotches(0f)) }
        assertEquals("间距恢复首帧只重建基准", 0, acc.consumeNotches(1f))
        assertTrue("恢复后正常张应放大", acc.consumeNotches(2f) > 0)
    }

    @Test
    fun `below min span is treated as invalid and does not accumulate garbage`() {
        val acc = PinchZoomAccumulator(minSpan = 1f)
        acc.seed(100f)
        assertEquals(0, acc.consumeNotches(0.5f))
        assertEquals(0, acc.consumeNotches(0.5f))
        assertEquals("脱离非法区间后的第一帧不能凭空出格数", 0, acc.consumeNotches(40f))
    }

    @Test
    fun `single frame jump is rate limited to avoid burst zoom`() {
        val acc = PinchZoomAccumulator(minSpan = 1f)
        acc.seed(100f)
        // 单帧 1000 倍突变被限幅到 4x：ln(4)/ln(1.12)≈12.2，仍再夹到最多 10 格。
        assertEquals(10, acc.consumeNotches(100_000f))
        acc.seed(100_000f)
        // 单帧骤缩限幅到 0.25x，同样最多 10 格。
        assertEquals(-10, acc.consumeNotches(1f))
    }

    @Test
    fun `spread yields positive notches and pinch yields negative notches`() {
        val acc = PinchZoomAccumulator(minSpan = 1f)
        acc.seed(100f)
        assertTrue(acc.consumeNotches(180f) > 0)
        acc.seed(180f)
        assertTrue(acc.consumeNotches(100f) < 0)
    }
}