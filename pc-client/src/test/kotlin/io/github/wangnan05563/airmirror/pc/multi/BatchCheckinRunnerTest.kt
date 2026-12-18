package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** FR-18 / FR-19 / AC-11：内置签到动作序列执行、input_stats 成功口径、失败/超时跳过专项测试。 */
class BatchCheckinRunnerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }
        override fun close() = Unit
    }

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
    )

    private class Fixture(
        val pool: TerminalPoolModel,
        val manager: TerminalSessionManager,
        val transports: Map<String, FakeTransport>,
        val requestIds: MutableMap<String, String>,
    ) {
        fun authorize(deviceId: String) {
            assertTrue(manager.requestControl(deviceId))
            val sent = transports.getValue(deviceId).sent
            val request = ControlPacketCodec.decode(sent.last())!!
            assertEquals(ControlPacketCodec.OP_REQUEST, request.op)
            requestIds[deviceId] = request.requestId
            val allow = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = "nonce-0123456789ab",
                allow = true,
                reason = "ok",
            ).encode()
            assertTrue(manager.handleControlPayload(deviceId, allow))
            assertEquals(TerminalSessionState.ACTIVE, pool.get(deviceId)?.sessionState)
        }

        fun inputPackets(deviceId: String): List<ControlPacketCodec.Packet> =
            transports.getValue(deviceId).sent
                .mapNotNull { runCatching { ControlPacketCodec.decode(it) }.getOrNull() }
                .filter { it.op == ControlPacketCodec.OP_INPUT }

        fun sendStat(deviceId: String, seq: Long, injected: Long = 1L) {
            val payload = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STATS,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = requestIds.getValue(deviceId),
                seq = seq,
                injected = injected,
                latencyMs = 5L,
            ).encode()
            assertTrue(manager.handleControlPayload(deviceId, payload))
        }

        fun ackLastTap(deviceId: String, injected: Long = 1L): List<Long> {
            val tapPackets = inputPackets(deviceId).takeLast(2)
            assertEquals("一次点击应产生 DOWN+UP 两个 INPUT 包", 2, tapPackets.size)
            val seqs = tapPackets.map { it.seq!! }
            seqs.forEach { sendStat(deviceId, it, injected) }
            return seqs
        }
    }

    private fun fixture(deviceCount: Int, authorize: Int = deviceCount): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "runner-$deviceCount-$authorize.json").toPath(), nowMs = { 1_000L })
        val transports = LinkedHashMap<String, FakeTransport>()
        for (i in 1..deviceCount) {
            assertTrue(pool.add(desc(i)) is AddTerminalResult.Added)
            transports["dev-$i"] = FakeTransport()
        }
        var requestCounter = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> transports.getValue(entry.deviceId) },
            newRequestId = { "req-${++requestCounter}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowNs = { 0L },
            nowMs = { 1_000L },
        )
        assertTrue(manager.connectAll().values.all { it is SessionConnectResult.Connected })
        val f = Fixture(pool, manager, transports, LinkedHashMap())
        for (i in 1..authorize) f.authorize("dev-$i")
        return f
    }

    @Test
    fun `built-in check-in sequence has two fixed normalized tap steps - FR18`() {
        assertEquals(2, BatchCheckinBuiltIn.STEPS.size)
        assertEquals(listOf("打开签到页", "点击签到"), BatchCheckinBuiltIn.STEPS.map { it.label })
        val taps = BatchCheckinBuiltIn.STEPS.map { it.gesture as CheckinGesture.Tap }
        assertEquals(2, taps.size)
        taps.forEach { tap ->
            assertTrue(tap.x in 0.0..1.0)
            assertTrue(tap.y in 0.0..1.0)
        }
        assertTrue(taps[0] != taps[1])
    }

    @Test
    fun `executes two steps per device sequentially only after valid input stats and interval - FR18`() {
        val f = fixture(2)
        var now = 1_000L
        val runner = BatchCheckinRunner(
            pool = f.pool,
            sessionManager = f.manager,
            nowMs = { now },
        )
        assertTrue(runner.start(listOf("dev-1", "dev-2"), now))

        // 第一台第一步已发送：打开签到页（0.5, 0.82），DOWN+UP 两包
        val step1 = f.inputPackets("dev-1")
        assertEquals(2, step1.size)
        assertEquals(ControlPacketCodec.InputKind.TAP, step1[0].kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, step1[0].action)
        assertEquals(ControlPacketCodec.InputAction.UP, step1[1].action)
        assertEquals(0.5, step1[0].x!!, 0.0001)
        assertEquals(0.82, step1[0].y!!, 0.0001)
        assertTrue(f.inputPackets("dev-2").isEmpty())
        assertEquals(BatchTaskState.Running(1, 2), f.pool.get("dev-1")?.batchState)
        assertEquals(BatchTaskState.Waiting, f.pool.get("dev-2")?.batchState)
        val firstSnapshot = runner.snapshot()
        assertEquals(BatchItemStatus.RUNNING, firstSnapshot.items[0].status)
        assertEquals(1, firstSnapshot.items[0].currentStep)
        assertEquals(BatchItemStatus.WAITING, firstSnapshot.items[1].status)

        // 必须集齐当前步骤全部 input seq 的 input_stats；只有 DOWN 统计时继续等待
        f.sendStat("dev-1", step1[0].seq!!)
        now = 1_100L
        runner.tick(now)
        assertEquals("仅收到一条 input_stats 不得提前进入下一步", 2, f.inputPackets("dev-1").size)
        assertTrue(runner.isRunning)

        // UP 统计注入成功 → 步骤 1 完成；500ms 间隔内不得发送步骤 2
        f.sendStat("dev-1", step1[1].seq!!)
        now = 1_200L
        runner.tick(now)
        assertEquals(2, f.inputPackets("dev-1").size)
        assertEquals(BatchTaskState.Running(1, 2), f.pool.get("dev-1")?.batchState)
        now = 1_699L
        runner.tick(now)
        assertEquals("步骤间隔未到不得发送下一步", 2, f.inputPackets("dev-1").size)

        // 间隔到达：发送步骤 2 点击签到（0.5, 0.72）
        now = 1_700L
        runner.tick(now)
        val afterStep2 = f.inputPackets("dev-1")
        assertEquals(4, afterStep2.size)
        assertEquals(0.5, afterStep2[2].x!!, 0.0001)
        assertEquals(0.72, afterStep2[2].y!!, 0.0001)
        assertEquals(BatchTaskState.Running(2, 2), f.pool.get("dev-1")?.batchState)
        assertEquals(2, runner.snapshot().items[0].currentStep)

        // 步骤 2 的 input_stats 全部成功 → 第一台「已执行（注入成功）」，随即开始第二台
        f.ackLastTap("dev-1")
        now = 1_800L
        runner.tick(now)
        val dev1 = runner.snapshot().items[0]
        assertEquals(BatchItemStatus.SUCCESS, dev1.status)
        assertEquals("已执行（注入成功）", dev1.progressText)
        assertEquals(2, dev1.currentStep)
        assertEquals(BatchTaskState.Success, f.pool.get("dev-1")?.batchState)
        assertEquals(BatchTaskState.Running(1, 2), f.pool.get("dev-2")?.batchState)
        assertEquals(2, f.inputPackets("dev-2").size)
        assertTrue(runner.isRunning)

        // 第二台同样两步完成
        f.ackLastTap("dev-2")
        now = 1_900L
        runner.tick(now)
        now = 2_400L
        runner.tick(now)
        assertEquals(4, f.inputPackets("dev-2").size)
        f.ackLastTap("dev-2")
        now = 2_500L
        runner.tick(now)
        assertFalse(runner.isRunning)
        val done = runner.snapshot()
        assertEquals(2_500L, done.finishedAtMs)
        assertEquals(listOf(BatchItemStatus.SUCCESS, BatchItemStatus.SUCCESS), done.items.map { it.status })
        assertEquals(BatchTaskState.Success, f.pool.get("dev-2")?.batchState)
        assertEquals("每台 2 步 × 2 个 INPUT 包", 4, f.inputPackets("dev-1").size)
        assertEquals(4, f.inputPackets("dev-2").size)

        // 完成后重复 start 允许开启下一轮；空目标/执行中拒绝
        assertFalse(runner.start(emptyList(), 3_000L))
        assertTrue(runner.start(listOf("dev-1"), 3_000L))
        assertFalse(runner.start(listOf("dev-1"), 3_000L))
    }

    @Test
    fun `injected zero marks injection_failed at failing step and continues remaining devices - FR18`() {
        val f = fixture(2)
        var now = 1_000L
        val runner = BatchCheckinRunner(pool = f.pool, sessionManager = f.manager, nowMs = { now })
        assertTrue(runner.start(listOf("dev-1", "dev-2"), now))
        val firstStep = f.inputPackets("dev-1").takeLast(2)
        f.sendStat("dev-1", firstStep[0].seq!!, injected = 0L)

        now = 1_100L
        runner.tick(now)
        val failed = runner.snapshot().items[0]
        assertEquals(BatchItemStatus.FAILED, failed.status)
        assertEquals(1, failed.failedStep)
        assertEquals(1, failed.currentStep)
        assertEquals(BatchCheckinRunner.ERROR_INJECTION_FAILED, failed.errorCode)
        assertTrue(failed.progressText.contains("injected=0"))
        assertEquals(BatchTaskState.Failed(BatchCheckinRunner.ERROR_INJECTION_FAILED), f.pool.get("dev-1")?.batchState)
        // 第一台失败后不得继续发送第二步；第二台不受影响并从步骤 1 开始
        assertEquals(2, f.inputPackets("dev-1").size)
        assertEquals(2, f.inputPackets("dev-2").size)
        assertEquals(BatchTaskState.Running(1, 2), f.pool.get("dev-2")?.batchState)

        f.ackLastTap("dev-2")
        now = 1_200L
        runner.tick(now)
        now = 1_700L
        runner.tick(now)
        f.ackLastTap("dev-2")
        now = 1_800L
        runner.tick(now)
        assertFalse(runner.isRunning)
        assertEquals(BatchItemStatus.FAILED, runner.snapshot().items[0].status)
        assertEquals(BatchItemStatus.SUCCESS, runner.snapshot().items[1].status)
    }

    @Test
    fun `step timeout marks timeout and skips to next device - FR18`() {
        val f = fixture(2)
        var now = 1_000L
        val runner = BatchCheckinRunner(
            pool = f.pool,
            sessionManager = f.manager,
            stepTimeoutMs = 3_000L,
            nowMs = { now },
        )
        assertTrue(runner.start(listOf("dev-1", "dev-2"), now))
        assertEquals(2, f.inputPackets("dev-1").size)

        now = 3_999L
        runner.tick(now)
        assertTrue(runner.isRunning)
        assertEquals(BatchItemStatus.RUNNING, runner.snapshot().items[0].status)
        assertEquals(0, f.inputPackets("dev-2").size)

        now = 4_000L
        runner.tick(now)
        val timedOut = runner.snapshot().items[0]
        assertEquals(BatchItemStatus.TIMEOUT, timedOut.status)
        assertEquals(1, timedOut.failedStep)
        assertEquals(BatchCheckinRunner.ERROR_TIMEOUT, timedOut.errorCode)
        assertTrue(timedOut.progressText.startsWith("超时："))
        assertEquals(BatchTaskState.Failed(BatchCheckinRunner.ERROR_TIMEOUT), f.pool.get("dev-1")?.batchState)
        assertEquals("超时后跳过该台，继续下一台步骤 1", 2, f.inputPackets("dev-2").size)
        assertEquals(BatchTaskState.Running(1, 2), f.pool.get("dev-2")?.batchState)

        f.ackLastTap("dev-2")
        now = 4_100L
        runner.tick(now)
        now = 4_600L
        runner.tick(now)
        f.ackLastTap("dev-2")
        now = 4_700L
        runner.tick(now)
        assertFalse(runner.isRunning)
        assertEquals(BatchItemStatus.SUCCESS, runner.snapshot().items[1].status)
    }

    @Test
    fun `unauthorized target is skipped without input and offline mid-step is reported immediately - FR19`() {
        val f = fixture(2, authorize = 1)
        var now = 1_000L
        val runner = BatchCheckinRunner(pool = f.pool, sessionManager = f.manager, nowMs = { now })
        // dev-2 仅连接未授权（READ_ONLY），dev-1 已授权 ACTIVE
        assertTrue(runner.start(listOf("dev-2", "dev-1"), now))
        val skipped = runner.snapshot().items[0]
        assertEquals(BatchItemStatus.UNAUTHORIZED, skipped.status)
        assertEquals(BatchCheckinRunner.ERROR_UNAUTHORIZED, skipped.errorCode)
        assertEquals(BatchTaskState.Unauthorized, f.pool.get("dev-2")?.batchState)
        assertTrue("未授权终端不得收到任何 INPUT", f.inputPackets("dev-2").isEmpty())
        assertEquals(2, f.inputPackets("dev-1").size)
        assertEquals(BatchItemStatus.RUNNING, runner.snapshot().items[1].status)

        // 执行中会话掉线：不空等 3s 超时，立即标 offline 并结束该台
        assertTrue(f.manager.onPeerDisconnected("dev-1", "network_lost"))
        now = 1_100L
        runner.tick(now)
        val offline = runner.snapshot().items[1]
        assertEquals(BatchItemStatus.FAILED, offline.status)
        assertEquals(BatchCheckinRunner.ERROR_OFFLINE, offline.errorCode)
        assertEquals(1, offline.failedStep)
        assertEquals(BatchTaskState.Failed(BatchCheckinRunner.ERROR_OFFLINE), f.pool.get("dev-1")?.batchState)
        assertFalse(runner.isRunning)
        assertEquals(2, f.inputPackets("dev-1").size)
    }

    @Test
    fun `cancel remaining marks waiting targets cancelled immediately and stops current after in-flight step - FR19`() {
        val f = fixture(3)
        var now = 1_000L
        val runner = BatchCheckinRunner(pool = f.pool, sessionManager = f.manager, nowMs = { now })
        assertTrue(runner.start(listOf("dev-1", "dev-2", "dev-3"), now))
        assertEquals(2, f.inputPackets("dev-1").size)
        assertEquals(BatchItemStatus.RUNNING, runner.snapshot().items[0].status)
        assertEquals("执行中 1/2 步", runner.snapshot().items[0].progressText)
        assertEquals(BatchItemStatus.WAITING, runner.snapshot().items[1].status)

        assertTrue(runner.cancelRemaining(1_050L))
        val cancelling = runner.snapshot()
        assertTrue(cancelling.running)
        assertTrue(cancelling.cancelRequested)
        assertEquals(BatchItemStatus.RUNNING, cancelling.items[0].status)
        assertEquals("执行中 1/2 步", cancelling.items[0].progressText)
        assertEquals(BatchItemStatus.CANCELLED, cancelling.items[1].status)
        assertEquals(BatchItemStatus.CANCELLED, cancelling.items[2].status)
        assertEquals(BatchCheckinRunner.CANCEL_REASON, cancelling.items[1].message)
        assertEquals("已取消：用户取消剩余", cancelling.items[1].progressText)
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-2")?.batchState)
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-3")?.batchState)
        assertEquals("重复取消应幂等返回 false", false, runner.cancelRemaining(1_060L))

        // 当前步骤未收到 input_stats 前不得强行推进或重发步骤
        now = 1_100L
        runner.tick(now)
        assertTrue(runner.isRunning)
        assertEquals(BatchItemStatus.RUNNING, runner.snapshot().items[0].status)
        assertEquals(2, f.inputPackets("dev-1").size)

        // 当前步骤（步骤 1）完成后停止并标已取消，不得发送后续步骤 2；等待中的终端零注入
        f.ackLastTap("dev-1")
        now = 1_150L
        runner.tick(now)
        val done = runner.snapshot()
        assertFalse(done.running)
        assertEquals(1_150L, done.finishedAtMs)
        assertEquals(BatchItemStatus.CANCELLED, done.items[0].status)
        assertEquals(1, done.items[0].currentStep)
        assertTrue(done.items[0].progressText.contains("已完成当前步骤"))
        assertEquals(2, f.inputPackets("dev-1").size)
        assertTrue(f.inputPackets("dev-2").isEmpty())
        assertTrue(f.inputPackets("dev-3").isEmpty())
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-1")?.batchState)
        assertEquals(listOf(BatchTaskState.Cancelled, BatchTaskState.Cancelled, BatchTaskState.Cancelled),
            listOf("dev-1", "dev-2", "dev-3").map { f.pool.get(it)?.batchState })
    }

    @Test
    fun `cancel remaining between steps cancels current immediately without resending next step - FR19`() {
        val f = fixture(2)
        var now = 1_000L
        val runner = BatchCheckinRunner(pool = f.pool, sessionManager = f.manager, nowMs = { now })
        assertTrue(runner.start(listOf("dev-1", "dev-2"), now))
        f.ackLastTap("dev-1")
        now = 1_100L
        runner.tick(now)
        assertEquals(2, f.inputPackets("dev-1").size)
        assertTrue(runner.isRunning)

        assertTrue(runner.cancelRemaining(1_200L))
        val done = runner.snapshot()
        assertFalse(done.running)
        assertTrue(done.cancelRequested)
        assertEquals(1_200L, done.finishedAtMs)
        assertEquals(listOf(BatchItemStatus.CANCELLED, BatchItemStatus.CANCELLED), done.items.map { it.status })
        assertEquals(1, done.items[0].currentStep)
        assertEquals(2, f.inputPackets("dev-1").size)
        assertTrue(f.inputPackets("dev-2").isEmpty())
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-1")?.batchState)
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-2")?.batchState)

        // 即使时钟推进到原步骤间隔之后，也不得补发步骤 2
        runner.tick(2_000L)
        assertEquals(2, f.inputPackets("dev-1").size)
        assertTrue(f.inputPackets("dev-2").isEmpty())

        // 新一轮启动重置 cancelRequested
        assertTrue(runner.start(listOf("dev-1"), 3_000L))
        assertFalse(runner.snapshot().cancelRequested)
        assertTrue(runner.isRunning)
    }

    @Test
    fun `cancel remaining while in-flight step fails or times out still resolves cancelled - FR19`() {
        val f = fixture(2)
        var now = 1_000L
        val runner = BatchCheckinRunner(pool = f.pool, sessionManager = f.manager, nowMs = { now })
        assertTrue(runner.start(listOf("dev-1", "dev-2"), now))
        val step1 = f.inputPackets("dev-1").takeLast(2)
        assertTrue(runner.cancelRemaining(1_050L))
        // 取消请求后当前步骤返回 injected=0：仍按取消收口，不标失败、不阻塞下一台/批次收口
        f.sendStat("dev-1", step1[0].seq!!, injected = 0L)
        now = 1_100L
        runner.tick(now)
        val afterRejected = runner.snapshot()
        assertFalse(afterRejected.running)
        assertEquals(BatchItemStatus.CANCELLED, afterRejected.items[0].status)
        assertEquals(BatchCheckinRunner.ERROR_CANCELLED, afterRejected.items[0].errorCode)
        assertEquals(BatchItemStatus.CANCELLED, afterRejected.items[1].status)
        assertTrue(f.inputPackets("dev-2").isEmpty())
        assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-1")?.batchState)

        // 执行中取消且当前步骤超时：同样按取消收口
        val f2 = fixture(1)
        var t = 5_000L
        val runner2 = BatchCheckinRunner(pool = f2.pool, sessionManager = f2.manager, nowMs = { t })
        assertTrue(runner2.start(listOf("dev-1"), t))
        assertTrue(runner2.cancelRemaining(5_100L))
        t = 8_200L
        runner2.tick(t)
        val timedOutCancel = runner2.snapshot()
        assertFalse(timedOutCancel.running)
        assertEquals(BatchItemStatus.CANCELLED, timedOutCancel.items.single().status)
        assertEquals(BatchCheckinRunner.ERROR_CANCELLED, timedOutCancel.items.single().errorCode)
        assertTrue(timedOutCancel.items.single().progressText.contains("超时结束"))
        assertEquals(BatchTaskState.Cancelled, f2.pool.get("dev-1")?.batchState)
    }

    @Test
    fun `workspace exposes runner and drives it via runBatchTick - FR18`() {
        val f = fixture(1)
        var now = 1_000L
        val view = MultiTerminalWorkspaceView(pool = f.pool, sessionManager = f.manager)
        val runner = view.batchRunner
        assertNotNull(runner)
        assertTrue(runner!!.start(listOf("dev-1"), now))
        assertEquals(2, f.inputPackets("dev-1").size)
        f.ackLastTap("dev-1")
        now = 1_100L
        view.runBatchTick(now)
        now = 1_600L
        view.runBatchTick(now)
        assertEquals(4, f.inputPackets("dev-1").size)
        f.ackLastTap("dev-1")
        now = 1_700L
        view.runBatchTick(now)
        assertFalse(runner.isRunning)
        assertEquals(BatchItemStatus.SUCCESS, runner.snapshot().items.single().status)
        view.removeAll()
    }
}