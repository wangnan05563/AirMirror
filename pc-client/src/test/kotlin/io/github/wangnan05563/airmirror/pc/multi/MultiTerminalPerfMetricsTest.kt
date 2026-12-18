package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}