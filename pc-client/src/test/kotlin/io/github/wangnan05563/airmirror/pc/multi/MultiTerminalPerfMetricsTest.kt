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
        var requestSeq = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++requestSeq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
            nowNs = { 1_000_000_000L },
        )
        manager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = ControlPacketCodec.decode(transports[id]!!.sent.last())!!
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
        return Harness(pool, transports, manager)
    }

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
}