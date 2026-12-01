package io.github.wangnan05563.airmirror.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 早到帧等待（PRD FR-09「早到的帧等待」）的口径：扣多久、按什么顺序放行、积压到顶怎么办。
 * 队列只做延后，不做丢弃——丢帧是 [AvSync.VideoAction.DROP] 的活，混在一起会花屏。
 */
class VideoHoldTest {

    private fun us(millis: Long) = millis * 1_000L

    @Test
    fun `frames inside the tolerance window are not held`() {
        assertEquals(0, AvSync.holdMs(us(1_000), us(1_040)))
        assertEquals(0, AvSync.holdMs(us(1_000), us(1_080)))
    }

    @Test
    fun `ahead frames wait only for the part beyond tolerance`() {
        // 画面比主时钟早 300ms，容忍区 80ms，那就扣 220ms
        assertEquals(220, AvSync.holdMs(us(1_300), us(1_000)))
    }

    @Test
    fun `an unanchored master clock never holds the picture`() {
        // 主时钟还没锚定（回 0）时拿 0 当基准会把整段画面凭空压住
        assertEquals(0, AvSync.holdMs(us(30_000), 0L))
    }

    @Test
    fun `a broken baseline cannot stall the picture past the cap`() {
        assertEquals(AvSync.MAX_HOLD_MS, AvSync.holdMs(us(60_000), us(1_000)))
    }

    @Test
    fun `held frames leave in order and only when due`() {
        val hold = VideoHold<String>(maxHeld = 4)
        hold.add("a", 100L)
        hold.add("b", 140L)
        hold.add("c", 180L)
        assertEquals(3, hold.size())
        assertTrue(hold.takeDue(90L).isEmpty())
        assertEquals(listOf("a", "b"), hold.takeDue(140L))
        assertEquals(listOf("c"), hold.takeDue(200L))
        assertTrue(hold.isEmpty())
        assertEquals(3, hold.peak)
    }

    @Test
    fun `backlog beyond the cap releases the oldest instead of stacking delay`() {
        val hold = VideoHold<String>(maxHeld = 2)
        hold.add("a", 900L)
        hold.add("b", 900L)
        hold.add("c", 900L)
        // 还没到点，但队列超上限：先把最旧的放到上限以内，等待不再往上叠
        assertEquals(listOf("a"), hold.takeDue(100L))
        assertEquals(1L, hold.forced)
        assertTrue(hold.takeDue(100L).isEmpty())
        assertEquals(listOf("b", "c"), hold.takeDue(900L))
    }

    @Test
    fun `the cap is a wall-clock budget converted at the current tier fps`() {
        // 200ms 的积压预算：15fps 折 3 帧、30fps 折 6 帧、60fps 折 12 帧，墙钟时长对每一档都一样
        assertEquals(3, VideoHold.heldCapFor(15))
        assertEquals(6, VideoHold.heldCapFor(30))
        assertEquals(12, VideoHold.heldCapFor(60))
        assertEquals(1, VideoHold.heldCapFor(0))
    }

    @Test
    fun `raising the tier fps widens the backlog without changing its duration`() {
        val hold = VideoHold<String>()
        // 默认按 30fps 的预算＝6 帧：第 7 帧还没到点就先放行最旧那帧
        for (name in listOf("a", "b", "c", "d", "e", "f", "g")) hold.add(name, 9_000L)
        assertEquals(listOf("a"), hold.takeDue(100L))
        assertEquals(1L, hold.forced)
        // 升到 60fps：同样 200ms 变成 12 帧，队列回到「等到点才放」
        hold.capFps(60)
        assertTrue(hold.takeDue(100L).isEmpty())
        assertEquals(1L, hold.forced)
    }

    @Test
    fun `draining for a new baseline keeps the original order`() {
        val hold = VideoHold<String>()
        hold.add("x", 500L)
        hold.add("y", 600L)
        assertEquals(listOf("x", "y"), hold.drain())
        assertTrue(hold.isEmpty())
        assertTrue(hold.drain().isEmpty())
    }
}
