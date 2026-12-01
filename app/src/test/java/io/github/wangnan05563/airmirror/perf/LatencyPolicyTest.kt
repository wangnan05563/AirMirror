package io.github.wangnan05563.airmirror.perf

import io.github.wangnan05563.airmirror.device.QualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyLadderTest {

    @Test
    fun `frame rate is halved before the resolution moves`() {
        val ladder = LatencyLadder(QualityTier.FHD60)
        assertEquals(
            listOf("1080p60@60", "1080p60@30", "1080p60@15", "720p30@15", "480p@15"),
            ladder.steps.map { it.text() },
        )
    }

    @Test
    fun `a tier already at the fps floor goes straight to resolution`() {
        val ladder = LatencyLadder(QualityTier.HD30)
        assertEquals(listOf("720p30@30", "720p30@15", "480p@15"), ladder.steps.map { it.text() })
    }

    @Test
    fun `4k ladder keeps resolution steps after the fps floor`() {
        val ladder = LatencyLadder(QualityTier.UHD60)
        assertEquals(7, ladder.steps.size)
        assertEquals(QualityTier.UHD60, ladder.steps[2].tier)
        assertEquals(QualityTier.QHD, ladder.steps[3].tier)
        assertEquals(15, ladder.steps[3].fps)
        assertEquals(QualityTier.SD480, ladder.steps.last().tier)
    }

    @Test
    fun `unusable base has a single step so nothing can be lowered further`() {
        assertEquals(1, LatencyLadder(QualityTier.OFF).steps.size)
    }

    @Test
    fun `index outside the ladder is clamped instead of throwing`() {
        val ladder = LatencyLadder(QualityTier.FHD60)
        assertEquals(ladder.step(0), ladder.step(-5))
        assertEquals(ladder.steps.last(), ladder.step(99))
    }

    @Test
    fun `the bandwidth jump lands on the first rung at or below the sustained tier`() {
        val ladder = LatencyLadder(QualityTier.FHD60)
        // 阶梯是 1080p60/60 → 1080p60/30 → 1080p60/15 → 720p30/15 → 480p/15
        assertEquals(3, ladder.indexOfTierAtOrBelow(QualityTier.HD30))
        assertEquals(4, ladder.indexOfTierAtOrBelow(QualityTier.SD480))
        assertEquals(0, ladder.indexOfTierAtOrBelow(QualityTier.FHD60))
        // 基线本身就已经不比目标档好：落在第 0 档，调用方按「不必跳」处理
        assertEquals(0, ladder.indexOfTierAtOrBelow(QualityTier.QHD))
        assertEquals(-1, ladder.indexOfTierAtOrBelow(QualityTier.OFF))
    }
}

class LatencyPolicyTest {

    private val fullLadder = LatencyLadder(QualityTier.FHD60)

    private fun window(p90: Long, frames: Long = 30L, clockSkew: Long = 0L, over: Long = 0L) =
        LatencyWindow(frames, p50Ms = p90 / 2, p90Ms = p90, averageMs = p90 / 2, maxMs = p90 + 10, overWindow = over, clockSkew = clockSkew)

    /** 策略每次判定都要拿到阶梯长度，测试统一按完整阶梯喂 */
    private fun LatencyPolicy.feed(window: LatencyWindow, ladder: LatencyLadder = fullLadder) = onWindow(window, ladder.steps.size)

    /** 降档要连两窗超标才表态，锁定的「只提示」同样要两窗，按一次超标周期喂 */
    private fun LatencyPolicy.badCycle(): LatencyDecision {
        feed(window(400))
        return feed(window(400))
    }

    @Test
    fun `one bad window is not enough to touch the picture`() {
        val policy = LatencyPolicy()
        assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        assertEquals(0, policy.stepIndex)
    }

    @Test
    fun `two bad windows drop the first rung`() {
        val policy = LatencyPolicy()
        policy.feed(window(400))
        val decision = policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, decision.move)
        assertEquals(1, decision.stepIndex)
        assertEquals("1080p60@30", fullLadder.step(decision.stepIndex).text())
    }

    @Test
    fun `windows right after a move are ignored so the new pipeline can settle`() {
        val policy = LatencyPolicy()
        policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(400)).move)
        repeat(4) { assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move) }
        // 静默期过后再要两窗才动第二档
        assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        val second = policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, second.move)
        assertEquals(2, second.stepIndex)
    }

    @Test
    fun `the floor holds the picture instead of killing the stream`() {
        val policy = LatencyPolicy()
        var floorKept = 0
        var moves = 0
        repeat(40) {
            val decision = policy.feed(window(400))
            assertTrue(decision.reason, decision.stepIndex <= fullLadder.steps.size - 1)
            if (decision.move != LatencyMove.KEEP) moves++
            if (decision.reason.contains("保画面")) floorKept++
        }
        assertEquals(fullLadder.steps.size - 1, policy.stepIndex)
        assertEquals("只降到底为止", fullLadder.steps.size - 1, moves)
        assertTrue("最低档要反复表态保持", floorKept > 0)
    }

    @Test
    fun `samples that cannot be trusted never trigger a move`() {
        val policy = LatencyPolicy()
        repeat(20) {
            assertEquals(LatencyMove.KEEP, policy.feed(window(400, clockSkew = 30)).move)
            assertEquals(LatencyMove.KEEP, policy.feed(window(400, frames = 5)).move)
        }
        assertEquals(0, policy.stepIndex)
    }

    @Test
    fun `p90 inside the target but with most frames outside the histogram is still over`() {
        val policy = LatencyPolicy()
        assertEquals(LatencyMove.KEEP, policy.feed(window(100, over = 20)).move)
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(100, over = 20)).move)
    }

    @Test
    fun `recovery climbs one rung after a few comfortable windows`() {
        val policy = LatencyPolicy()
        policy.feed(window(400))
        policy.feed(window(400))
        assertEquals(1, policy.stepIndex)
        // 降档动作本身要静默，之后连续几个轻松达标窗就该升回来（T06820：12 窗在 15fps 下要 24 秒，永远回不来）
        repeat(LatencyPolicy.DEFAULT_SETTLE_WINDOWS + LatencyPolicy.DEFAULT_GOOD_WINDOWS - 1) {
            assertEquals(LatencyMove.KEEP, policy.feed(window(80)).move)
        }
        val up = policy.feed(window(80))
        assertEquals(LatencyMove.RECOVER, up.move)
        assertEquals(0, up.stepIndex)
    }

    @Test
    fun `a window inside the target but above the recovery line does not climb`() {
        val policy = LatencyPolicy()
        policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(400)).move)
        repeat(LatencyPolicy.DEFAULT_SETTLE_WINDOWS) { policy.feed(window(80)) }
        // 140ms 达标（<150）但高于回升线（150×0.8=120）：只保持，不攒回升计数
        repeat(10) {
            val decision = policy.feed(window(140))
            assertEquals(LatencyMove.KEEP, decision.move)
            assertTrue(decision.reason, decision.reason.contains("回升线"))
        }
        assertEquals(1, policy.stepIndex)
        // 回到回升线以下才继续累计，四窗一档
        repeat(LatencyPolicy.DEFAULT_GOOD_WINDOWS - 1) { policy.feed(window(80)) }
        assertEquals(LatencyMove.RECOVER, policy.feed(window(80)).move)
    }

    @Test
    fun `a pipeline change silences the rebuild transient so it cannot be read as an unusable tier`() {
        val policy = LatencyPolicy()
        // 会话刚开始就收到对端实际推流档位：阶梯重建，头几窗帧是成串到达的
        policy.notePipelineChange()
        repeat(LatencyPolicy.DEFAULT_CHANGE_WINDOWS) {
            assertEquals("重建瞬态不参与判决", LatencyMove.KEEP, policy.feed(window(400)).move)
        }
        // 静默期把「连续超标」的连击也断掉，之后仍需重新凑满两窗才降档
        assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        assertEquals(0, policy.stepIndex)
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(400)).move)
    }

    @Test
    fun `a pipeline change never overrides a longer settle window from its own move`() {
        val policy = LatencyPolicy()
        policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(400)).move)
        policy.notePipelineChange()
        repeat(LatencyPolicy.DEFAULT_SETTLE_WINDOWS) {
            assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        }
        assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        assertEquals(1, policy.stepIndex)
    }

    @Test
    fun `clean streak at the baseline does not pretend to recover`() {
        val policy = LatencyPolicy()
        repeat(30) { assertEquals(LatencyMove.KEEP, policy.feed(window(80)).move) }
        assertEquals(0, policy.stepIndex)
    }

    @Test
    fun `a shorter ladder pulls an over-deep step back`() {
        val policy = LatencyPolicy()
        repeat(8) { policy.feed(window(400)) }
        assertEquals(2, policy.stepIndex)
        // 本机上限被降过之后阶梯变短，当前档不能悬在序列外
        val short = LatencyLadder(QualityTier.SD480)
        assertEquals(2, short.steps.size)
        policy.feed(window(400), short)
        assertEquals(short.steps.size - 1, policy.stepIndex)
        policy.reset()
        assertEquals(0, policy.stepIndex)
    }

    @Test
    fun `rebuilding the ladder after a resolution drop keeps the remaining rungs`() {
        val policy = LatencyPolicy()
        repeat(14) { policy.feed(window(400)) }
        assertEquals("1080p60@60 → @30 → @15 → 720p30@15", 3, policy.stepIndex)
        // 对端按新的 720p 发来 CONFIG：阶梯以实际推流档位重建，当前档要落在同一档上
        val rebuilt = LatencyLadder(QualityTier.HD30)
        val current = fullLadder.step(policy.stepIndex)
        assertEquals(1, rebuilt.indexNearest(current.tier, current.fps))
        policy.anchorAt(rebuilt.indexNearest(current.tier, current.fps))
        // 生产路径 rebuildLadder 之后紧跟着下发上限，发送端要重建编码器：同样要静默
        policy.notePipelineChange()
        assertEquals(1, policy.stepIndex)
        repeat(LatencyPolicy.DEFAULT_CHANGE_WINDOWS) { policy.feed(window(400), rebuilt) }
        // 这样下一刀才是 480p，而不是「已经到底」
        policy.feed(window(400), rebuilt)
        val down = policy.feed(window(400), rebuilt)
        assertEquals(LatencyMove.DEGRADE, down.move)
        assertEquals(2, down.stepIndex)
        assertEquals("480p@15", rebuilt.step(2).text())
    }

    @Test
    fun `a ladder rebuilt above the current quality starts at its own baseline`() {
        val rebuilt = LatencyLadder(QualityTier.HD30)
        assertEquals(0, rebuilt.indexNearest(QualityTier.FHD60, 60))
        assertEquals(2, rebuilt.indexNearest(QualityTier.SD480, 15))
        assertEquals(1, rebuilt.indexNearest(QualityTier.HD30, 60))
    }

    @Test
    fun `target matches the 1080p60 requirement`() {
        assertEquals(150L, LatencyPolicy.DEFAULT_TARGET_P90_MS)
        val policy = LatencyPolicy()
        assertEquals(LatencyMove.KEEP, policy.feed(window(150)).move)
        assertEquals(LatencyMove.KEEP, policy.feed(window(151)).move)
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(151)).move)
    }

    @Test
    fun `a locked tier warns instead of moving the picture`() {
        val policy = LatencyPolicy()
        policy.locked = true
        assertEquals(LatencyMove.KEEP, policy.feed(window(400)).move)
        val decision = policy.feed(window(400))
        assertEquals(LatencyMove.NOTIFY, decision.move)
        assertEquals("锁定后画质一格都不能动", 0, policy.stepIndex)
        assertEquals(0, decision.stepIndex)
        assertTrue(decision.reason, decision.reason.contains("锁定"))
    }

    @Test
    fun `the lock warning goes quiet so the overlay is not retriggered every window`() {
        val policy = LatencyPolicy()
        policy.locked = true
        assertEquals(LatencyMove.NOTIFY, policy.badCycle().move)
        repeat(LatencyPolicy.NOTIFY_QUIET_WINDOWS) {
            assertEquals("静默期内只保持，不再提示", LatencyMove.KEEP, policy.badCycle().move)
        }
        assertEquals(LatencyMove.NOTIFY, policy.badCycle().move)
        assertEquals("锁定期间画质一格都没动", 0, policy.stepIndex)
    }

    @Test
    fun `a locked tier never climbs back on its own`() {
        val policy = LatencyPolicy()
        repeat(2) { policy.feed(window(400)) }
        assertEquals(1, policy.stepIndex)
        policy.locked = true
        repeat(4) { policy.feed(window(80)) }
        repeat(20) { assertEquals(LatencyMove.KEEP, policy.feed(window(80)).move) }
        assertEquals(1, policy.stepIndex)
        // 取消锁定后同一批达标窗口就该回升：锁的是动作，不是观察
        policy.locked = false
        repeat(2) { policy.feed(window(80)) }
        assertEquals(0, policy.stepIndex)
    }

    @Test
    fun `reaching the picture again clears the notify quiet`() {
        val policy = LatencyPolicy()
        policy.locked = true
        assertEquals(LatencyMove.NOTIFY, policy.badCycle().move)
        repeat(2) { policy.feed(window(80)) }
        // 达标一窗就拆掉静默：画面好转后再次卡住要立刻说，不能让用户等满静默期
        assertEquals(LatencyMove.NOTIFY, policy.badCycle().move)
        // 重新锚定（换档/带宽直跳之后）同样拆掉静默
        policy.anchorAt(0)
        assertEquals(LatencyMove.NOTIFY, policy.badCycle().move)
    }

    @Test
    fun `a growing hold never moves the ladder`() {
        // 扣帧等待是同步策略主动加的（画面等音频）。含等待口径涨到 420ms 也不该动画质，
        // 否则一次成功的对齐会被判成「这一档跑不动」，健康会话被钉死在帧率地板（T06823）。
        val policy = LatencyPolicy()
        val held = LatencyWindow(
            frames = 30L, p50Ms = 60L, p90Ms = 120L, averageMs = 70L, maxMs = 140L,
            p50WithHoldMs = 260L, p90WithHoldMs = 420L, maxWithHoldMs = 460L,
            holdFrames = 29L, holdP50Ms = 200L, holdP90Ms = 300L, holdAvgMs = 210L, holdMaxMs = 320L,
        )
        repeat(6) { assertEquals(LatencyMove.KEEP, policy.feed(held).move) }
        assertEquals(0, policy.stepIndex)
        // 管线口径自己超标才是降档的理由
        policy.feed(window(400))
        assertEquals(LatencyMove.DEGRADE, policy.feed(window(400)).move)
        assertEquals(1, policy.stepIndex)
    }

    @Test
    fun `window text names both views without disturbing the legacy keys`() {
        // 取证脚本靠 `n= p50= p90= max=` 这串锚点取数，新增口径只能追加不能改写
        assertEquals("n=30 p50=75ms p90=150ms max=160ms", window(150).text())
        val held = window(150).copy(holdFrames = 30L, p90WithHoldMs = 350L, holdP50Ms = 200L, holdP90Ms = 260L)
        assertTrue(held.text().startsWith("n=30 p50=75ms p90=150ms max=160ms"))
        assertTrue(held.text().contains("延迟(含扣帧)p90=350ms"))
        assertTrue(held.text().contains("扣帧p90=260ms"))
        assertEquals(1.0, held.heldRatio, 0.0)
        assertEquals(0.0, window(150).heldRatio, 0.0)
    }

    @Test
    fun `window text carries the pairing key and the p80 view`() {
        // 两条取证行只有带上同一个窗口序号，跨行配对才成立（T06869 的 53% 一致率是跨窗比出来的）
        val held = window(150).copy(
            holdFrames = 30L, p50WithHoldMs = 300L, p80WithHoldMs = 330L, p90WithHoldMs = 350L,
            holdP50Ms = 200L, holdP90Ms = 260L, p80Ms = 140L, seq = 7L,
        )
        assertTrue(
            held.text().endsWith("延迟(含扣帧)p50=300ms 延迟(含扣帧)p80=330ms 管线p80=140ms win=7"),
        )
        // 无扣帧的会话一个新字段都不许多出来，历史日志的解析形态必须保持不变
        assertFalse(window(150).text().contains("win="))
        assertFalse(window(150).text().contains("p80"))
        assertEquals(0L, window(150).seq)
    }
}
