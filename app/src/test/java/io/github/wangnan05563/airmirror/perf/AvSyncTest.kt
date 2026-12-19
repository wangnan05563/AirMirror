package io.github.wangnan05563.airmirror.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音画同步口径（PRD FR-09 + FS-06「同步参数」）的数字都在这张表上钉住：
 * 缓冲区间的刹车、单次调整上限、硬对齐阈值与「连续三次降档」的计数。
 */
class AvSyncTest {

    @Test
    fun `a late sound track catches up within the single-step cap`() {
        val buffer = AvSync.correction(driftMs = 260, totalBufferMs = 60)
        assertEquals(AvSync.BufferMove.CATCH_UP, buffer.move)
        // 偏差 260ms 超容忍区 180ms，但单次最多只动 10ms，否则一听就是变速
        assertEquals(AvSync.MAX_ADJUST_MS, buffer.adjustMs)
    }

    @Test
    fun `catching up stops at the underrun guard`() {
        // 总缓冲已经压到防欠载刹车线，再抽帧就把声卡抽穿，声音出现空洞
        assertEquals(AvSync.BufferMove.HOLD, AvSync.correction(driftMs = 400, totalBufferMs = AvSync.UNDERRUN_GUARD_MS).move)
    }

    @Test
    fun `an early sound track is stretched only while the buffer has room`() {
        val stretch = AvSync.correction(driftMs = -120, totalBufferMs = 50)
        assertEquals(AvSync.BufferMove.STRETCH, stretch.move)
        assertEquals(AvSync.MAX_ADJUST_MS, stretch.adjustMs)
        // 总缓冲已到防加延迟刹车线就不再垫：垫静音本身就是在加延迟
        assertEquals(AvSync.BufferMove.HOLD, AvSync.correction(driftMs = -120, totalBufferMs = AvSync.LATENCY_GUARD_MS).move)
    }

    @Test
    fun `inside the tolerance band nothing moves`() {
        assertEquals(AvSync.BufferMove.HOLD, AvSync.correction(driftMs = 80, totalBufferMs = 60).move)
        assertEquals(AvSync.BufferMove.HOLD, AvSync.correction(driftMs = -80, totalBufferMs = 60).move)
    }

    @Test
    fun `sub-frame trims are banked until a whole frame is owed`() {
        val pacer = AvSync.Pacer()
        val buffer = AvSync.correction(driftMs = 90, totalBufferMs = 60)
        // 单次只让动 10ms，而一帧约 21ms：连着两拍都不该真丢帧
        assertEquals(AvSync.Pacer.Action.NONE, pacer.onBuffer(buffer).action)
        assertEquals(AvSync.Pacer.Action.NONE, pacer.onBuffer(buffer).action)
        // 第三拍攒够 30ms 才丢一个整帧，抽出来的不是「一串洞」
        val move = pacer.onBuffer(buffer)
        assertEquals(AvSync.Pacer.Action.SKIP, move.action)
        assertEquals(1, move.amount)
    }

    @Test
    fun `a hold clears the banked debt`() {
        val pacer = AvSync.Pacer()
        pacer.onBuffer(AvSync.correction(driftMs = 90, totalBufferMs = 60))
        pacer.onBuffer(AvSync.correction(driftMs = 90, totalBufferMs = 60))
        pacer.onBuffer(AvSync.Buffer(AvSync.BufferMove.HOLD, 0))
        // 已经回到容忍区，之前欠的不能在下一次超区时立刻兑现
        assertEquals(AvSync.Pacer.Action.NONE, pacer.onBuffer(AvSync.correction(driftMs = 90, totalBufferMs = 60)).action)
    }

    @Test
    fun `a late non key frame is dropped but a late key frame renders`() {
        val clock = 1_000_000L
        val late = clock - (AvSync.TOLERANCE_MS + 20) * 1_000L
        assertEquals(AvSync.VideoAction.DROP, AvSync.videoAction(late, clock, keyFrame = false))
        assertEquals(AvSync.VideoAction.RENDER, AvSync.videoAction(late, clock, keyFrame = true))
    }

    @Test
    fun `an early frame waits and an in-band frame renders`() {
        val clock = 1_000_000L
        assertEquals(
            AvSync.VideoAction.WAIT,
            AvSync.videoAction(clock + (AvSync.TOLERANCE_MS + 20) * 1_000L, clock, keyFrame = false),
        )
        assertEquals(AvSync.VideoAction.RENDER, AvSync.videoAction(clock + 50_000L, clock, keyFrame = false))
    }

    @Test
    fun `micro adjust below the hard align threshold`() {
        val tracker = AvSync.Tracker()
        assertEquals(AvSync.Action.MICRO_ADJUST, tracker.onDrift(81, nowMs = 0L))
        assertEquals(AvSync.Action.NONE, tracker.onDrift(80, nowMs = 0L))
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(300, nowMs = 0L))
    }

    @Test
    fun `three consecutive hard aligns downgrade the tier`() {
        val tracker = AvSync.Tracker()
        // 每次跳变都要给足起效时间，「连续三次」数的是真试过三次
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(320, nowMs = 0L))
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(310, nowMs = 1_000L))
        assertEquals(AvSync.Action.DOWNGRADE, tracker.onDrift(305, nowMs = 2_000L))
        // 降档后重新起算，不能攒着次数下一次立刻再降
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(400, nowMs = 3_000L))
    }

    @Test
    fun `a hard align that has not had time to work does not fire again`() {
        val tracker = AvSync.Tracker()
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(320, nowMs = 0L))
        // 采样每 100ms 一拍，偏差不会一跳变就好；连着抽声音只会把声音切成卡顿
        assertEquals(AvSync.Action.NONE, tracker.onDrift(330, nowMs = 100L))
        assertEquals(AvSync.Action.NONE, tracker.onDrift(340, nowMs = 999L))
        assertEquals(1, tracker.hardAlignStreak)
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(340, nowMs = 1_000L))
        assertEquals(2, tracker.hardAlignStreak)
    }

    @Test
    fun `getting back in band breaks the hard align streak`() {
        val tracker = AvSync.Tracker()
        tracker.onDrift(320, nowMs = 0L)
        tracker.onDrift(20, nowMs = 200L)
        assertEquals(0, tracker.hardAlignStreak)
        assertEquals(AvSync.State.SYNCED, tracker.state)
        // 冷却跟着一起清零，回区后再掉出去不该多等一秒
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(320, nowMs = 300L))
        assertEquals(1, tracker.hardAlignStreak)
    }

    @Test
    fun `resync that misses the one second window is recorded`() {
        val tracker = AvSync.Tracker()
        tracker.onResync(nowMs = 1_000L)
        assertEquals(AvSync.State.RESYNC, tracker.state)
        tracker.onDrift(150, nowMs = 1_500L)
        assertFalse(tracker.resyncMissed)
        // 超出 1 秒仍未回到容忍区（PRD「恢复后 1 秒内回到容忍区」）
        tracker.onDrift(150, nowMs = 2_100L)
        assertTrue(tracker.resyncMissed)
        tracker.onDrift(10, nowMs = 2_200L)
        assertEquals(AvSync.State.SYNCED, tracker.state)
        assertTrue(tracker.resyncMissed)
    }

    @Test
    fun `a clock jump re-anchors silently`() {
        val tracker = AvSync.Tracker()
        tracker.onDrift(1_000, nowMs = 0L)
        tracker.onClockJump(nowMs = 100L)
        assertEquals(AvSync.State.RESYNC, tracker.state)
        // 重新对齐窗口从跳变那一刻起算 1 秒，且不打扰用户
        assertEquals(AvSync.RESYNC_WINDOW_MS.toLong(), tracker.resyncDeadlineMs - 100L)
    }

    @Test
    fun `only a recently rendered video frame can be compared with the audio clock`() {
        val frameAt = 1_000_000_000L
        // 30/15fps 的正常帧间隔都在有效窗口内
        assertTrue(AvSync.hasFreshVideo(frameAt + 33_000_000L, frameAt))
        assertTrue(AvSync.hasFreshVideo(frameAt + AvSync.VIDEO_FRESH_MS * 1_000_000L, frameAt))
        // 静止画面不再产出新帧：旧 pts 不能继续当作当前画面时间，否则音频时钟一直走会造出假偏差
        assertFalse(AvSync.hasFreshVideo(frameAt + (AvSync.VIDEO_FRESH_MS + 1) * 1_000_000L, frameAt))
        assertFalse(AvSync.hasFreshVideo(frameAt, 0L))
        // 新鲜窗口必须小于硬对齐阈值，旧帧最多只能带来微调，不能触发硬对齐或降档
        assertTrue(AvSync.VIDEO_FRESH_MS < AvSync.HARD_ALIGN_MS)
    }

    @Test
    fun `video idle pauses sampling without carrying hard align streak or cooldown`() {
        val tracker = AvSync.Tracker()
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(320, nowMs = 0L))
        assertEquals(1, tracker.hardAlignStreak)
        tracker.onVideoIdle()
        assertEquals(0, tracker.hardAlignStreak)
        assertEquals(AvSync.State.SYNCED, tracker.state)
        // 画面恢复后第一帧就直接重新计：不被静止前的一次硬对齐拼成连续降档，也不吃旧冷却
        assertEquals(AvSync.Action.HARD_ALIGN, tracker.onDrift(320, nowMs = 100L))
        assertEquals(1, tracker.hardAlignStreak)
    }

    @Test
    fun `one second of silence counts as an interrupted track`() {
        assertFalse(AvSync.audioInterrupted(lastAudioAtMs = 0L, nowMs = 10_000L))
        assertFalse(AvSync.audioInterrupted(1_000L, 1_999L))
        assertTrue(AvSync.audioInterrupted(1_000L, 2_001L))
    }

    @Test
    fun `the audible drift adds back what the master clock has not played yet`() {
        // 主时钟按 playbackHeadPosition 走，比真发声超前：画面偏 -25ms（滞后于送卡钟），
        // 声卡还有 60ms 没响出来，那对耳朵其实是超前 35ms
        assertEquals(35, AvSync.audibleDriftMs(-25, 60))
        assertEquals(-13, AvSync.audibleDriftMs(-25, 12))
        // 超前的量确实为 0 是合法读数（低延迟直通），不能被当成「读不到」
        assertEquals(-25, AvSync.audibleDriftMs(-25, 0))
    }

    @Test
    fun `an unmeasurable presentation timestamp is reported as unknown instead of zero`() {
        assertNull(AvSync.audibleDriftMs(-25, null))
        assertNull(AvSync.audibleDriftMs(-25, -1))
    }
}
