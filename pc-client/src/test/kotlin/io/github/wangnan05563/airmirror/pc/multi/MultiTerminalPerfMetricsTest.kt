package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** NFR-01~NFR-08 / AC-05/AC-08/AC-14 可复现性能与稳定性验收口径测试。 */
class MultiTerminalPerfMetricsTest {

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }

        override fun close() = Unit
    }

    private class Harness(
        val pool: TerminalPoolModel,
        val transports: Map<String, FakeTransport>,
        val manager: TerminalSessionManager,
        val clock: java.util.concurrent.atomic.AtomicLong,
        val requestIds: Map<String, String>,
    ) {
        fun clearSent() = transports.values.forEach { it.sent.clear() }

        fun inputs(deviceId: String): List<ControlPacketCodec.Packet> =
            transports.getValue(deviceId).sent.mapNotNull { ControlPacketCodec.decode(it) }
                .filter { it.op == ControlPacketCodec.OP_INPUT }

        fun packets(deviceId: String): List<ControlPacketCodec.Packet> =
            transports.getValue(deviceId).sent.mapNotNull { ControlPacketCodec.decode(it) }
    }

    private fun harness(count: Int = 3): Harness {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            pool.add(
                TerminalDescriptor(
                    deviceId = "dev-$i",
                    name = "终端$i",
                    host = "192.168.1.$i",
                    port = 4000 + i,
                    androidVersion = "Android 14",
                    security = TerminalSecurity.SECURE,
                ),
            )
        }
        val transports = LinkedHashMap<String, FakeTransport>()
        val requestIds = LinkedHashMap<String, String>()
        var requestSeq = 0
        val clock = java.util.concurrent.atomic.AtomicLong(1_000L)
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++requestSeq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { clock.get() },
            nowNs = { clock.get() * 1_000_000L },
        )
        manager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = ControlPacketCodec.decode(transports[id]!!.sent.last())!!
            requestIds[id] = request.requestId!!
            val allow = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = request.nonce,
                allow = true,
                reason = "ok",
            ).encode()
            assertTrue(manager.handleControlPayload(id, allow))
            assertEquals(TerminalSessionState.ACTIVE, pool.get(id)?.sessionState)
        }
        return Harness(pool, transports, manager, clock, requestIds)
    }

    private fun statsPayload(
        requestId: String,
        seq: Long,
        injected: Long = 1L,
        latencyMs: Long = 20L,
    ): ByteArray = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_STATS,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        seq = seq,
        injected = injected,
        latencyMs = latencyMs,
        dropped = 0L,
        badPayload = 0L,
        badEvent = 0L,
    ).encode()

    private fun Harness.masterSlaveGroup(count: Int = 3) {
        for (i in 1..count) {
            assertTrue(pool.joinSync("dev-$i", asMaster = i == 1) is SyncMembershipResult.Ok)
        }
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
    }

    private fun sample(px: Double, py: Double, atMs: Long): PointerSample =
        PointerSample.fromContentRect(px, py, 0.0, 0.0, 200.0, 400.0, atMs)

    private fun tap(gestures: BroadcastGestureController, source: String, atMs: Long): BroadcastDispatchResult {
        gestures.pointerDown(source, sample(50.0, 100.0, atMs))
        return gestures.pointerUp(source, sample(51.0, 101.0, atMs + 25L))
    }

    @Test
    fun `NFR 03 sync and batch success rates pass only at 99 percent or above`() {
        val h = harness(3)
        try {
            h.masterSlaveGroup(3)
            val gestures = BroadcastGestureController(h.pool, h.manager)
            var delivered = 0
            var attempted = 0
            repeat(100) { index ->
                val result = tap(gestures, "dev-1", 1_000L + index * 100L)
                assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, result.outcome)
                delivered += result.delivered.distinct().size
                attempted += 3
            }
            assertEquals(300, delivered)
            assertEquals(300, attempted)
            val gate = MultiTerminalPerfMetrics.inputSuccessGate(delivered.toLong(), attempted.toLong())
            assertTrue(gate.passed)
            assertEquals(1.0, gate.measured, 0.0)
            assertTrue(MultiTerminalPerfMetrics.meetsSuccessRate(99, 100))
            assertFalse(MultiTerminalPerfMetrics.meetsSuccessRate(98, 100))
            assertFalse(MultiTerminalPerfMetrics.meetsSuccessRate(0, 0))
            assertEquals(0.98, MultiTerminalPerfMetrics.successRate(98, 100), 0.0001)

            // 批量签到成功率按全部目标口径统计；99/100 达标，5/6 不达标。
            assertTrue(MultiTerminalPerfMetrics.batchSuccessGate(BatchCheckinResultSummary(99, 1, 0, 0)).passed)
            assertFalse(MultiTerminalPerfMetrics.batchSuccessGate(BatchCheckinResultSummary(5, 1, 0, 0)).passed)
            assertEquals(1.0, MultiTerminalPerfMetrics.batchSuccessRate(BatchCheckinResultSummary(6, 0, 0, 0)), 0.0)
        } finally {
            h.manager.closeAll()
        }
    }

    @Test
    fun `NFR 03 metrics counts injected and failed input stats`() {
        val metrics = P2AMetrics(nowNs = { 1_000_000L }, cpuNs = { 0L })
        repeat(99) { index ->
            metrics.recordInputStat(
                seq = index + 1L,
                injected = 1L,
                latencyMs = 10L,
                dropped = 0L,
                badPayload = 0L,
                badEvent = 0L,
                receivedAtMs = 1_000L + index,
            )
        }
        metrics.recordInputStat(
            seq = 100L,
            injected = 0L,
            latencyMs = 0L,
            dropped = 0L,
            badPayload = 0L,
            badEvent = 0L,
            receivedAtMs = 2_000L,
        )
        assertEquals(0.99, metrics.inputSuccessRate(), 0.000001)
        assertTrue(metrics.meetsInputSuccessRate())
        assertFalse(metrics.meetsInputSuccessRate(0.995))
        val empty = P2AMetrics(nowNs = { 0L }, cpuNs = { 0L })
        assertEquals(0.0, empty.inputSuccessRate(), 0.0)
        assertFalse(empty.meetsInputSuccessRate())
    }

    @Test
    fun `NFR 01 collects per-target input seq and gates estimated one-way latency P95`() {
        val h = harness(3)
        try {
            h.masterSlaveGroup(3)
            val gestures = BroadcastGestureController(h.pool, h.manager)
            h.clock.set(1_000L)
            val result = tap(gestures, "dev-1", 500L)
            assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, result.outcome)
            assertEquals(setOf("dev-1", "dev-2", "dev-3"), result.deliveredSeqs.keys)
            assertTrue(result.deliveredSeqs.values.all { it > 0L })

            // PC 发出 t0=1000ms，t1=1100ms 收到各台 input_stats（rtt=100ms），注入耗时 20ms。
            h.clock.set(1_100L)
            val sampler = MultiTerminalPerfMetrics.SyncLatencySampler()
            for ((deviceId, seq) in result.deliveredSeqs) {
                assertTrue(
                    h.manager.handleControlPayload(
                        deviceId,
                        statsPayload(h.requestIds.getValue(deviceId), seq, injected = 1L, latencyMs = 20L),
                    ),
                )
                val session = h.manager.session(deviceId) as P2ATerminalSession
                val stat = session.metrics.latestStat(seq)!!
                assertEquals(100L, stat.rttMs)
                assertEquals(20L, stat.latencyMs)
                val estimate = sampler.recordFromAck(stat.rttMs!!, stat.latencyMs)
                assertEquals(40.0, estimate, 0.0)
            }
            assertEquals(3, sampler.count())
            assertTrue(sampler.snapshot().all { it == 40.0 })
            assertFalse("少于 300 样本不得判定达标", sampler.meetsNfr01())

            val passSampler = MultiTerminalPerfMetrics.SyncLatencySampler()
            repeat(285) { passSampler.recordFromAck(100L, 20L) }
            repeat(15) { passSampler.recordFromAck(400L, 20L) }
            assertEquals(300, passSampler.count())
            assertEquals(40.0, passSampler.estimatedP95Ms(), 0.0)
            assertTrue(passSampler.meetsNfr01())

            val failSampler = MultiTerminalPerfMetrics.SyncLatencySampler()
            repeat(284) { failSampler.recordFromAck(100L, 20L) }
            repeat(16) { failSampler.recordFromAck(400L, 20L) }
            assertEquals(190.0, failSampler.estimatedP95Ms(), 0.0)
            assertFalse(failSampler.meetsNfr01())
        } finally {
            h.manager.closeAll()
        }
    }

    @Test
    fun `NFR 02 cross-device deviation uses ack range P95 and optional injection adjustment`() {
        assertEquals(100L, MultiTerminalPerfMetrics.crossDeviceRangeMs(listOf(100L, 200L, 150L)))
        assertEquals(
            40L,
            MultiTerminalPerfMetrics.crossDeviceRangeMs(listOf(100L, 200L), listOf(20L, 80L)),
        )
        assertEquals(0L, MultiTerminalPerfMetrics.crossDeviceRangeMs(listOf(100L)))
        assertFalse(MultiTerminalPerfMetrics.crossDeviceDeviationGate(emptyList()).passed)
        assertFalse(MultiTerminalPerfMetrics.crossDeviceDeviationGate(listOf(listOf(10L))).passed)

        val passSampler = MultiTerminalPerfMetrics.CrossDeviceDeviationSampler()
        repeat(285) { passSampler.recordGroup(listOf(100L, 130L, 150L)) }
        repeat(15) { passSampler.recordGroup(listOf(100L, 300L, 150L)) }
        assertEquals(300, passSampler.count())
        assertEquals(50.0, passSampler.deviationP95Ms(), 0.0)
        assertTrue(passSampler.meetsNfr02())

        val failSampler = MultiTerminalPerfMetrics.CrossDeviceDeviationSampler()
        repeat(284) { failSampler.recordGroup(listOf(100L, 130L, 150L)) }
        repeat(16) { failSampler.recordGroup(listOf(100L, 300L, 150L)) }
        assertEquals(200.0, failSampler.deviationP95Ms(), 0.0)
        assertFalse(failSampler.meetsNfr02())

        // 剔除以注入耗时差异后的极端值应回落至阈值内。
        failSampler.recordGroup(listOf(100L, 300L), listOf(10L, 10L))
        assertEquals(190L, MultiTerminalPerfMetrics.crossDeviceRangeMs(listOf(100L, 300L), listOf(10L, 20L)))
    }

    @Test
    fun `NFR 04 nine-grid quality plan keeps slave fps at least 10 and focused at least 20`() {
        val h = harness(9)
        try {
            h.masterSlaveGroup(9)
            val layout = WorkspaceLayoutController(h.pool)
            assertTrue(layout.setLayout(LayoutMode.GRID_3X3))
            assertTrue(layout.selectTab("dev-2"))
            val quality = layout.qualityPlan(focusedId = "dev-2")
            assertEquals(9, quality.size)
            assertTrue(quality.values.all { it.decodeEnabled })
            assertTrue(quality.getValue("dev-1").fps >= MultiTerminalPerfMetrics.NFR04_FOCUSED_MIN_FPS)
            assertTrue(quality.getValue("dev-2").fps >= MultiTerminalPerfMetrics.NFR04_FOCUSED_MIN_FPS)
            for (i in 3..9) {
                assertTrue(
                    "dev-$i 从控帧率应 ≥10fps，实际 ${quality.getValue("dev-$i").fps}",
                    quality.getValue("dev-$i").fps >= MultiTerminalPerfMetrics.NFR04_SLAVE_MIN_FPS,
                )
            }
            // 切到单屏后只有聚焦 Tab 解码，其余瓦片立即暂停解码（AC-14 资源回落）。
            assertTrue(layout.setLayout(LayoutMode.SINGLE_TAB))
            val singleQuality = layout.qualityPlan(focusedId = layout.focusedDeviceId())
            assertEquals(1, singleQuality.values.count { it.decodeEnabled })
            assertTrue(singleQuality.getValue("dev-2").fps >= MultiTerminalPerfMetrics.NFR04_FOCUSED_MIN_FPS)
            assertFalse(singleQuality.getValue("dev-1").decodeEnabled)

            assertTrue(MultiTerminalPerfMetrics.previewFpsGate(TileQualityRole.SLAVE, listOf(10.0, 12.0)).passed)
            assertFalse(MultiTerminalPerfMetrics.previewFpsGate(TileQualityRole.SLAVE, listOf(8.0, 9.0)).passed)
            assertFalse(MultiTerminalPerfMetrics.previewFpsGate(TileQualityRole.FOCUSED, listOf(18.0, 19.0)).passed)
            assertTrue(MultiTerminalPerfMetrics.previewFpsGate(TileQualityRole.FOCUSED, listOf(20.0, 24.0)).passed)
            assertTrue(MultiTerminalPerfMetrics.previewFpsGate(TileQualityRole.HIDDEN, emptyList()).passed)

            val sampler = MultiTerminalPerfMetrics.PreviewFpsSampler()
            sampler.recordFrame(0L)
            sampler.recordFrame(16L)
            sampler.recordFrame(33L)
            sampler.recordFrame(50L)
            assertEquals(60.0, sampler.fps(), 1.0)
            assertTrue(sampler.meetsNfr04(TileQualityRole.SLAVE))
            assertTrue(sampler.meetsNfr04(TileQualityRole.MASTER))
        } finally {
            h.manager.closeAll()
        }
    }

    @Test
    fun `NFR 05 resource usage gate enforces 35 percent cpu and 150 MB memory delta`() {
        assertTrue(MultiTerminalPerfMetrics.resourceUsageGate(35.0, 150.0).passed)
        assertTrue(MultiTerminalPerfMetrics.resourceUsageGate(12.5, 40.0).passed)
        assertFalse(MultiTerminalPerfMetrics.resourceUsageGate(35.1, 40.0).passed)
        assertFalse(MultiTerminalPerfMetrics.resourceUsageGate(12.5, 150.1).passed)
        assertFalse(MultiTerminalPerfMetrics.resourceUsageGate(-1.0, 20.0).passed)
        assertFalse(MultiTerminalPerfMetrics.resourceUsageGate(10.0, -1.0).passed)
        assertEquals(150.0, MultiTerminalPerfMetrics.memoryDeltaMb(256L * 1024 * 1024, 406L * 1024 * 1024), 0.001)
        assertEquals(0.0, MultiTerminalPerfMetrics.memoryDeltaMb(300L * 1024 * 1024, 200L * 1024 * 1024), 0.0)

        val sampler = MultiTerminalPerfMetrics.ResourceUsageSampler()
        assertFalse("无采样不得判定通过", sampler.meetsNfr05())
        repeat(10) { sampler.record(20.0 + it, 50.0 + it) }
        sampler.record(34.9, 149.0)
        assertEquals(11, sampler.count())
        assertTrue(sampler.meetsNfr05())
        sampler.record(36.0, 80.0)
        assertFalse("CPU 峰值越线应失败", sampler.meetsNfr05())
        val memFail = MultiTerminalPerfMetrics.ResourceUsageSampler()
        memFail.record(10.0, 151.0)
        assertFalse("内存增量峰值越线应失败", memFail.meetsNfr05())
    }

    private fun beginStreamingDrag(gestures: BroadcastGestureController, atMs: Long) {
        gestures.pointerDown("dev-1", sample(20.0, 40.0, atMs))
        gestures.pointerMove("dev-1", sample(25.0, 45.0, atMs + 10L))
        val result = gestures.pointerMove("dev-1", sample(60.0, 80.0, atMs + 20L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, result.outcome)
        assertTrue(gestures.isGestureActive)
        assertTrue(gestures.activeMirror!!.participants.contains("dev-1"))
    }

    private fun authorize(h: Harness, deviceId: String) {
        assertTrue(h.manager.requestControl(deviceId))
        val request = h.packets(deviceId).last()
        val allow = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = request.requestId,
            nonce = request.nonce,
            allow = true,
            reason = "ok",
        ).encode()
        assertTrue(h.manager.handleControlPayload(deviceId, allow))
        assertEquals(TerminalSessionState.ACTIVE, h.manager.session(deviceId)?.state)
    }

    private fun lastInputAction(h: Harness, deviceId: String): ControlPacketCodec.InputAction? =
        h.inputs(deviceId).lastOrNull()?.action

    @Test
    fun `NFR 07 stop sync releases active drag and sends cancel within one second`() {
        val h = harness(3)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        try {
            h.masterSlaveGroup(3)
            h.clearSent()
            beginStreamingDrag(gestures, 1_000L)
            assertTrue(h.inputs("dev-1").any { it.action == ControlPacketCodec.InputAction.DOWN })

            val startNs = System.nanoTime()
            assertTrue(h.pool.setSyncEnabled(false) is SyncToggleResult.Ok)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("停止同步释放必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(gestures.isGestureActive)
            assertNull(gestures.activeMirror)
            for (i in 1..3) {
                val id = "dev-$i"
                assertEquals("$id 停止同步后末帧应为 CANCEL", ControlPacketCodec.InputAction.CANCEL, lastInputAction(h, id))
                assertEquals(TerminalSessionState.ACTIVE, h.manager.session(id)?.state)
                assertTrue(h.pool.get(id)!!.controllable)
            }
        } finally {
            gestures.dispose()
            h.manager.closeAll()
        }
    }

    @Test
    fun `NFR 07 stop all releases drag before stop packet within one second`() {
        val h = harness(3)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        try {
            h.masterSlaveGroup(3)
            h.clearSent()
            beginStreamingDrag(gestures, 2_000L)

            val startNs = System.nanoTime()
            assertEquals(3, h.manager.stopAll("user"))
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("全部停止释放必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(gestures.isGestureActive)
            assertNull(gestures.activeMirror)
            for (i in 1..3) {
                val id = "dev-$i"
                assertEquals("$id 末帧输入应为 CANCEL", ControlPacketCodec.InputAction.CANCEL, lastInputAction(h, id))
                val packets = h.packets(id)
                val cancelIndex = packets.indexOfLast {
                    it.op == ControlPacketCodec.OP_INPUT && it.action == ControlPacketCodec.InputAction.CANCEL
                }
                val stopIndex = packets.indexOfLast { it.op == ControlPacketCodec.OP_STOP }
                assertTrue("$id CANCEL 必须先于 control_stop", cancelIndex in 0 until stopIndex)
                assertEquals(TerminalSessionState.READ_ONLY, h.manager.session(id)?.state)
            }
            assertFalse(h.pool.syncEnabled)
        } finally {
            gestures.dispose()
            h.manager.closeAll()
        }
    }

    @Test
    fun `NFR 07 permission revoke injection failure peer disconnect and remove release drag within one second`() {
        // 1) 对端下发 control_stop(projection_revoked)：源会话 AUTH_INVALID、移出同步组、手势本地收口。
        val h1 = harness(3)
        val g1 = BroadcastGestureController(h1.pool, h1.manager)
        try {
            h1.masterSlaveGroup(3)
            h1.clearSent()
            beginStreamingDrag(g1, 3_000L)
            val startNs = System.nanoTime()
            val revoke = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STOP,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = h1.requestIds.getValue("dev-1"),
                reason = "projection_revoked",
            ).encode()
            assertTrue(h1.manager.handleControlPayload("dev-1", revoke))
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("权限撤销释放必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(g1.isGestureActive)
            assertNull(g1.activeMirror)
            assertEquals(TerminalSessionState.AUTH_INVALID, h1.manager.session("dev-1")?.state)
            assertFalse(h1.pool.syncMembers().any { it.deviceId == "dev-1" })
            assertEquals(ControlPacketCodec.InputAction.CANCEL, lastInputAction(h1, "dev-2"))
            assertEquals(ControlPacketCodec.InputAction.CANCEL, lastInputAction(h1, "dev-3"))
            assertFalse("源失效后不得再发送输入", h1.manager.session("dev-1")!!.dragMove(0.7, 0.8, 4_000_000_000L))
        } finally {
            g1.dispose()
            h1.manager.closeAll()
        }

        // 2) input_stats(injected=0) 确定性注入失败：先补 CANCEL 再 control_stop，会话进入 AUTH_INVALID。
        val h2 = harness(2)
        val g2 = BroadcastGestureController(h2.pool, h2.manager)
        try {
            h2.masterSlaveGroup(2)
            h2.clearSent()
            beginStreamingDrag(g2, 5_000L)
            val seq = h2.manager.session("dev-1")!!.currentInputSeq()
            val startNs = System.nanoTime()
            assertTrue(
                h2.manager.handleControlPayload(
                    "dev-1",
                    statsPayload(h2.requestIds.getValue("dev-1"), seq, injected = 0L, latencyMs = 15L),
                ),
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("注入失败撤销必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(g2.isGestureActive)
            assertEquals(TerminalSessionState.AUTH_INVALID, h2.manager.session("dev-1")?.state)
            assertTrue(
                "权限撤销前应向源端补 CANCEL",
                h2.inputs("dev-1").any { it.action == ControlPacketCodec.InputAction.CANCEL },
            )
            assertTrue(h2.packets("dev-1").any { it.op == ControlPacketCodec.OP_STOP })
        } finally {
            g2.dispose()
            h2.manager.closeAll()
        }

        // 3) 对端断线：不再发包但本地手势/镜像立即清理，其余目标收到 CANCEL。
        val h3 = harness(3)
        val g3 = BroadcastGestureController(h3.pool, h3.manager)
        try {
            h3.masterSlaveGroup(3)
            h3.clearSent()
            beginStreamingDrag(g3, 6_000L)
            val startNs = System.nanoTime()
            assertTrue(h3.manager.onPeerDisconnected("dev-1", "socket_lost"))
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("断线释放必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(g3.isGestureActive)
            assertNull(g3.activeMirror)
            assertEquals(TerminalSessionState.OFFLINE, h3.manager.session("dev-1")?.state)
            assertEquals(ControlPacketCodec.InputAction.CANCEL, lastInputAction(h3, "dev-2"))
            assertEquals(ControlPacketCodec.InputAction.CANCEL, lastInputAction(h3, "dev-3"))
            assertFalse("对端断线不得再发新输入", h3.manager.session("dev-1")!!.dragMove(0.7, 0.8, 7_000_000_000L))
        } finally {
            g3.dispose()
            h3.manager.closeAll()
        }

        // 4) 移除终端/关窗 closeAll：会话关闭前补 CANCEL 并 control_stop，手势在 1s 内释放。
        val h4 = harness(3)
        val g4 = BroadcastGestureController(h4.pool, h4.manager)
        try {
            h4.masterSlaveGroup(3)
            h4.clearSent()
            beginStreamingDrag(g4, 7_000L)
            val startNs = System.nanoTime()
            val removed = h4.manager.remove("dev-1")
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("移除释放必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertEquals("dev-1", removed?.deviceId)
            assertFalse(g4.isGestureActive)
            assertNull(g4.activeMirror)
            val packets = h4.packets("dev-1")
            val cancelIndex = packets.indexOfLast {
                it.op == ControlPacketCodec.OP_INPUT && it.action == ControlPacketCodec.InputAction.CANCEL
            }
            val stopIndex = packets.indexOfLast { it.op == ControlPacketCodec.OP_STOP }
            assertTrue("移除前应先 CANCEL 再 control_stop", cancelIndex in 0 until stopIndex)
            assertNull(h4.manager.session("dev-1"))
        } finally {
            g4.dispose()
            h4.manager.closeAll()
        }

        val h5 = harness(2)
        val g5 = BroadcastGestureController(h5.pool, h5.manager)
        try {
            h5.masterSlaveGroup(2)
            h5.clearSent()
            beginStreamingDrag(g5, 8_000L)
            val startNs = System.nanoTime()
            h5.manager.closeAll()
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("关窗关闭全部会话必须在 1s 内，实际 ${elapsedMs}ms", elapsedMs < 1_000L)
            assertFalse(g5.isGestureActive)
            assertNull(g5.activeMirror)
            for (id in listOf("dev-1", "dev-2")) {
                assertEquals(ControlPacketCodec.InputAction.CANCEL, lastInputAction(h5, id))
            }
        } finally {
            g5.dispose()
        }
    }

    @Test
    fun `NFR 06 AC 02 layout switch renders first frame under 15 seconds without restarting sessions`() {
        val h = harness(9)
        try {
            h.masterSlaveGroup(9)
            val controller = WorkspaceLayoutController(h.pool)
            val sessionsBefore = (1..9).associate { "dev-$it" to h.manager.session("dev-$it")!! }
            val visibleEvents = ArrayList<Set<String>>()
            val observed = WorkspaceLayoutController(
                pool = h.pool,
                onVisibleTerminalsChanged = { visibleEvents += it },
            )
            h.clearSent()

            val gridStartNs = System.nanoTime()
            assertTrue(observed.setLayout(LayoutMode.GRID_3X3))
            val gridElapsedMs = (System.nanoTime() - gridStartNs) / 1_000_000L
            val gridGate = MultiTerminalPerfMetrics.firstFrameGate(gridElapsedMs)
            assertTrue("3×3 首帧应在 1.5s 内: ${gridGate.detail} ${gridGate.measured}ms", gridGate.passed)
            assertEquals(9, observed.visibleTerminalIds().size)
            assertEquals(MultiTerminalPerfMetrics.NFR06_FIRST_FRAME_MAX_MS, gridGate.threshold.toLong())

            assertTrue(observed.selectTab("dev-4"))
            val singleStartNs = System.nanoTime()
            assertTrue(observed.setLayout(LayoutMode.SINGLE_TAB))
            val singleElapsedMs = (System.nanoTime() - singleStartNs) / 1_000_000L
            val singleGate = MultiTerminalPerfMetrics.firstFrameGate(singleElapsedMs)
            assertTrue("单屏首帧应在 1.5s 内: ${singleGate.detail} ${singleGate.measured}ms", singleGate.passed)
            assertEquals("dev-4", observed.focusedDeviceId())
            assertEquals(9, observed.visibleTerminalIds().size)
            val singleQuality = observed.qualityPlan()
            assertEquals(1, singleQuality.values.count { it.decodeEnabled })
            assertTrue(singleQuality.getValue("dev-4").fps >= MultiTerminalPerfMetrics.NFR04_FOCUSED_MIN_FPS)
            assertFalse(observed.showPager)

            // 每次布局切换只回调可见集合，不重建会话对象、不改变授权或同步组、不发控制/重连包。
            assertTrue(visibleEvents.isNotEmpty())
            for (i in 1..9) {
                val id = "dev-$i"
                assertTrue("$id 会话对象不得重建", sessionsBefore.getValue(id) === h.manager.session(id))
                assertEquals(TerminalSessionState.ACTIVE, h.manager.session(id)?.state)
                assertTrue(h.pool.get(id)!!.controllable)
                assertTrue("$id 布局切换不得发送控制包", h.transports.getValue(id).sent.isEmpty())
            }
            assertEquals(9, h.pool.syncMembers().size)
            assertEquals(SyncRole.MASTER, h.pool.get("dev-1")?.syncRole)
            assertTrue(h.pool.syncEnabled)

            // 切回 3×3 仍不重启任何会话。
            assertTrue(observed.setLayout(LayoutMode.GRID_3X3))
            assertEquals(9, observed.visibleTerminalIds().size)
            for (i in 1..9) {
                val id = "dev-$i"
                assertTrue(sessionsBefore.getValue(id) === h.manager.session(id))
                assertTrue(h.transports.getValue(id).sent.isEmpty())
            }
            assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
            assertTrue(MultiTerminalPerfMetrics.firstFrameGate(1_500L).passed)
            assertFalse(MultiTerminalPerfMetrics.firstFrameGate(1_501L).passed)
            assertFalse(MultiTerminalPerfMetrics.firstFrameGate(100L, restartedSessions = 1).passed)
        } finally {
            h.manager.closeAll()
        }
    }

    private class SoakTransport : TerminalTransport {
        var sentCount = 0L
        var lastBytes: ByteArray? = null
        override fun send(bytes: ByteArray): Boolean {
            sentCount++
            lastBytes = bytes
            return true
        }
        override fun close() = Unit
    }

    @Test
    fun `NFR 08 thirty minute nine-device soak has no stuck gesture drift drop or crash`() {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..9) {
            pool.add(
                TerminalDescriptor(
                    deviceId = "dev-$i",
                    name = "终端$i",
                    host = "192.168.1.$i",
                    port = 4000 + i,
                    androidVersion = "Android 14",
                    security = TerminalSecurity.SECURE,
                ),
            )
        }
        val transports = LinkedHashMap<String, SoakTransport>()
        var seq = 0
        val clock = java.util.concurrent.atomic.AtomicLong(0L)
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> SoakTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { clock.get() },
            nowNs = { clock.get() * 1_000_000L },
        )
        manager.connectAll()
        for (i in 1..9) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = ControlPacketCodec.decode(transports.getValue(id).lastBytes!!)!!
            val allow = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = request.nonce,
                allow = true,
                reason = "ok",
            ).encode()
            assertTrue(manager.handleControlPayload(id, allow))
            assertTrue(pool.joinSync(id, asMaster = i == 1) is SyncMembershipResult.Ok)
        }
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)

        val gestures = BroadcastGestureController(pool, manager)
        var syncOffCount = 0
        var syncOnCount = 0
        var dragMoves = 0L
        var clicks = 0L
        var stuck = 0
        var drift = 0
        var dropped = 0L
        var crashes = 0
        val totalSeconds = 30 * 60
        try {
            for (second in 0 until totalSeconds) {
                val baseMs = second * 1_000L
                clock.set(baseMs)
                try {
                    val startX = 20.0 + ((second * 7) % 100)
                    val startY = 80.0 + ((second * 11) % 120)
                    gestures.pointerDown("dev-1", sample(startX, startY, baseMs))
                    // 约 60Hz：每秒 58 帧 MOVE（16ms 采样）。
                    for (frame in 1..58) {
                        val px = 20.0 + ((second * 3 + frame * 2) % 160)
                        val py = 60.0 + ((second * 5 + frame * 3) % 200)
                        val atMs = baseMs + frame * 16L
                        val result = gestures.pointerMove("dev-1", sample(px, py, atMs))
                        dragMoves++
                        dropped += result.droppedMoves
                        if (result.outcome != BroadcastOutcome.ACCEPTED_BROADCAST ||
                            result.pointerMirror?.participants?.size != 9 ||
                            (result.localExecuted && result.deliveredSeqs.size != 9)
                        ) {
                            drift++
                        }
                        val mirror = result.pointerMirror
                        if (mirror == null ||
                            kotlin.math.abs(mirror.x - px / 200.0) > 1e-9 ||
                            kotlin.math.abs(mirror.y - py / 400.0) > 1e-9
                        ) {
                            drift++
                        }
                    }
                    val endResult = gestures.pointerUp("dev-1", sample(180.0, 260.0, baseMs + 950L))
                    if (endResult.outcome != BroadcastOutcome.ACCEPTED_BROADCAST || endResult.delivered.size != 9) {
                        drift++
                    }
                    if (gestures.isGestureActive || gestures.activeMirror != null) stuck++

                    // 周期点击：每秒一次整手势 tap，9 台全部送达。
                    gestures.pointerDown("dev-1", sample(100.0, 200.0, baseMs + 970L))
                    val tapResult = gestures.pointerUp("dev-1", sample(101.0, 201.0, baseMs + 990L))
                    clicks++
                    if (tapResult.gestureKind != "tap" ||
                        tapResult.outcome != BroadcastOutcome.ACCEPTED_BROADCAST ||
                        tapResult.delivered.size != 9 ||
                        gestures.isGestureActive
                    ) {
                        stuck++
                    }

                    clock.set(baseMs + 999L)
                    if ((second + 1) % 180 == 0) {
                        assertTrue(pool.setSyncEnabled(false) is SyncToggleResult.Ok)
                        syncOffCount++
                        assertFalse(pool.syncEnabled)
                        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
                        syncOnCount++
                        assertTrue(pool.syncEnabled)
                    }
                } catch (t: Throwable) {
                    crashes++
                    if (crashes >= 3) throw t
                }
            }
            assertFalse(gestures.isGestureActive)
            assertNull(gestures.activeMirror)
            assertEquals(9, pool.syncMembers().size)
            for (i in 1..9) {
                assertEquals(TerminalSessionState.ACTIVE, manager.session("dev-$i")?.state)
            }
            val report = MultiTerminalPerfMetrics.StabilitySoakReport(
                durationMs = totalSeconds * 1_000L,
                deviceCount = 9,
                syncOffCount = syncOffCount,
                syncOnCount = syncOnCount,
                dragMoves = dragMoves,
                clickCount = clicks,
                stuckGestures = stuck,
                driftEvents = drift,
                droppedMoves = dropped,
                crashes = crashes,
            )
            val gate = MultiTerminalPerfMetrics.stabilitySoakGate(report)
            assertTrue("NFR-08 门禁应通过: ${gate.detail}", gate.passed)
            assertEquals(30.0, gate.measured, 0.0)
            assertEquals(10, syncOffCount)
            assertEquals(10, syncOnCount)
            assertEquals(0, stuck)
            assertEquals(0, drift)
            assertEquals(0L, dropped)
            assertEquals(0, crashes)
            assertEquals(totalSeconds.toLong(), clicks)
            assertTrue(dragMoves > totalSeconds.toLong() * 50L)
            assertTrue("虚拟 30 分钟应发送大量输入包", transports.values.sumOf { it.sentCount } > 500_000L)

            // 门禁负向边界：少一分钟、少一台、开关不足、卡键/漂移/丢弃/崩溃均判失败。
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(durationMs = 29 * 60_000L)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(deviceCount = 8)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(syncOffCount = 9)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(syncOnCount = 9)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(stuckGestures = 1)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(driftEvents = 1)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(droppedMoves = 1)).passed)
            assertFalse(MultiTerminalPerfMetrics.stabilitySoakGate(report.copy(crashes = 1)).passed)
        } finally {
            gestures.dispose()
            manager.closeAll()
        }
    }
}
