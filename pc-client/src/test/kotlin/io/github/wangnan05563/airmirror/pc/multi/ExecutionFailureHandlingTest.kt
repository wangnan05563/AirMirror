package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.swing.SwingUtilities

/** FR-27 / AC-09：执行异常摘除与卡顿处理专项测试。 */
class ExecutionFailureHandlingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false
        override fun send(bytes: ByteArray): Boolean {
            if (closed) return false
            sent += bytes
            return true
        }
        override fun close() {
            closed = true
        }
    }

    private class Clock(var now: Long)

    private class Fixture(
        val pool: TerminalPoolModel,
        val manager: TerminalSessionManager,
        val transports: Map<String, FakeTransport>,
        val clock: Clock,
    )

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
    )

    private fun packet(transport: FakeTransport, index: Int = transport.sent.lastIndex): ControlPacketCodec.Packet =
        ControlPacketCodec.decode(transport.sent[index])!!

    private fun inputs(transport: FakeTransport): List<ControlPacketCodec.Packet> =
        transport.sent.mapNotNull { ControlPacketCodec.decode(it) }.filter { it.op == ControlPacketCodec.OP_INPUT }

    private fun allowPayload(requestId: String, nonce: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_RESULT,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        nonce = nonce,
        allow = true,
        reason = "ok",
    ).encode()

    private fun stopPayload(requestId: String, reason: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_STOP,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        reason = reason,
    ).encode()

    private fun statsPayload(
        requestId: String,
        seq: Long,
        injected: Long,
        latencyMs: Long = 20L,
        badPayload: Long = 0L,
        badEvent: Long = 0L,
    ) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_STATS,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        seq = seq,
        injected = injected,
        latencyMs = latencyMs,
        dropped = 0L,
        badPayload = badPayload,
        badEvent = badEvent,
    ).encode()

    private fun fixture(
        key: String,
        count: Int = 3,
        startClock: Long = 10_000L,
        syncEnabled: Boolean = true,
    ): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "$key-terminals.json").toPath(), nowMs = { 1_000L })
        val clock = Clock(startClock)
        val transports = LinkedHashMap<String, FakeTransport>()
        (1..count).forEach { pool.add(desc(it)) }
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            nowMs = { clock.now },
            nowNs = { 0L },
        )
        manager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = packet(transports[id]!!)
            assertEquals(ControlPacketCodec.OP_REQUEST, request.op)
            assertTrue(manager.handleControlPayload(id, allowPayload(request.requestId, request.nonce)))
            assertEquals(TerminalSessionState.ACTIVE, manager.session(id)?.state)
        }
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        (2..count).forEach { assertTrue(pool.joinSync("dev-$it") is SyncMembershipResult.Ok) }
        if (syncEnabled) assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        return Fixture(pool, manager, transports, clock)
    }

    private fun sample(x: Double, y: Double, atMs: Long) = PointerSample(x, y, x * 1000.0, y * 1000.0, atMs)

    private fun notices(fixture: Fixture): MutableList<TerminalPoolEvent.Notice> {
        val list = ArrayList<TerminalPoolEvent.Notice>()
        fixture.pool.addListener { if (it is TerminalPoolEvent.Notice) list += it }
        return list
    }

    @Test
    fun `lock projection accessibility and error stops remove within one pass with permission notice - AC-09`() {
        val reasons = listOf("lock", "projection_revoked", "accessibility_revoked", "error")
        reasons.forEachIndexed { index, reason ->
            val f = fixture("stop-$index")
            val pool = f.pool
            val manager = f.manager
            val noticeEvents = notices(f)

            val requestId = packet(f.transports["dev-2"]!!, 0).requestId
            assertTrue(manager.handleControlPayload("dev-2", stopPayload(requestId, reason)))

            val entry = pool.get("dev-2")!!
            assertEquals(reason, TerminalSessionState.AUTH_INVALID, entry.sessionState)
            assertEquals(reason, SyncRole.NOT_IN_GROUP, entry.syncRole)
            assertEquals(reason, "权限失效 · $reason", entry.lastMessage)
            assertTrue(reason, pool.syncEnabled)
            assertEquals(reason, listOf("dev-1", "dev-3"), pool.syncMembers().map { it.deviceId })
            assertTrue(
                reason,
                noticeEvents.any {
                    it.deviceId == "dev-2" && it.eventType == "sync_removed:AUTH_INVALID" &&
                        it.message == "终端2 控制权限已失效，请重新授权后加入同步"
                },
            )
            assertTrue(manager.eventLog.snapshot().any { it.eventType == "terminal_lost" && it.resultCode == "auth_invalid" })

            // ≤1s 停止发送：失效终端不再收到任何 input，其余终端继续。
            val failedSession = manager.session("dev-2")!!
            val before = f.transports["dev-2"]!!.sent.size
            assertFalse(failedSession.tap(0.5, 0.5))
            assertFalse(failedSession.global(ControlPacketCodec.InputAction.HOME))
            assertEquals(reason, before, f.transports["dev-2"]!!.sent.size)
            assertTrue(reason, manager.session("dev-3")!!.global(ControlPacketCodec.InputAction.BACK))
        }
    }

    @Test
    fun `injection failure from input stats immediately removes member and stops further sends`() {
        val f = fixture("inject")
        val pool = f.pool
        val manager = f.manager
        val noticeEvents = notices(f)

        val dev2 = manager.session("dev-2")!!
        val dev2Transport = f.transports["dev-2"]!!
        assertTrue(dev2.global(ControlPacketCodec.InputAction.HOME))
        val input = inputs(dev2Transport).single()
        assertEquals(1, inputs(dev2Transport).size)

        val requestId = packet(dev2Transport, 0).requestId
        assertTrue(
            manager.handleControlPayload(
                "dev-2",
                statsPayload(requestId, input.seq!!, injected = 0L, latencyMs = 15L, badEvent = 1L),
            ),
        )

        val entry = pool.get("dev-2")!!
        assertEquals(TerminalSessionState.AUTH_INVALID, entry.sessionState)
        assertEquals(SyncRole.NOT_IN_GROUP, entry.syncRole)
        assertEquals("权限失效 · injection_failed", entry.lastMessage)
        assertEquals(1L, (dev2 as P2ATerminalSession).metrics.failedCount())
        assertTrue(pool.syncEnabled)
        assertEquals(listOf("dev-1", "dev-3"), pool.syncMembers().map { it.deviceId })
        assertTrue(
            noticeEvents.any {
                it.deviceId == "dev-2" && it.eventType == "sync_removed:AUTH_INVALID" &&
                    it.message == "终端2 控制权限已失效，请重新授权后加入同步"
            },
        )
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "terminal_lost" && it.resultCode == "auth_invalid" })

        val sentAfterFailure = dev2Transport.sent.size
        assertFalse(dev2.tap(0.3, 0.3))
        assertFalse(dev2.global(ControlPacketCodec.InputAction.HOME))
        assertEquals(sentAfterFailure, dev2Transport.sent.size)
        assertEquals(1, inputs(dev2Transport).size)
        assertTrue(manager.session("dev-3")!!.global(ControlPacketCodec.InputAction.BACK))
    }

    @Test
    fun `target failure mid gesture is pruned while remaining terminals complete the drag`() {
        val f = fixture("target-gesture")
        val pool = f.pool
        val manager = f.manager
        val noticeEvents = notices(f)
        val controller = BroadcastGestureController(pool, manager)
        try {
            controller.pointerDown("dev-1", sample(0.1, 0.1, 1_000L))
            controller.pointerMove("dev-1", sample(0.5, 0.5, 1_010L))
            assertTrue(controller.isGestureActive)
            assertEquals(listOf("dev-1", "dev-2", "dev-3"), controller.activeMirror?.participants)
            assertTrue(inputs(f.transports["dev-2"]!!).isNotEmpty())

            assertTrue(manager.onPeerDisconnected("dev-2", "socket_lost"))
            assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-2")!!.sessionState)
            assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-2")!!.syncRole)
            assertTrue(controller.isGestureActive)
            assertEquals(listOf("dev-1", "dev-3"), controller.activeMirror?.participants)

            val failedCount = f.transports["dev-2"]!!.sent.size
            val dev1Before = f.transports["dev-1"]!!.sent.size
            val dev3Before = f.transports["dev-3"]!!.sent.size
            val move = controller.pointerMove("dev-1", sample(0.6, 0.6, 1_020L))
            assertFalse(move.broadcastTargets.contains("dev-2"))
            assertEquals(failedCount, f.transports["dev-2"]!!.sent.size)
            assertTrue(f.transports["dev-1"]!!.sent.size > dev1Before)
            assertTrue(f.transports["dev-3"]!!.sent.size > dev3Before)

            val up = controller.pointerUp("dev-1", sample(0.6, 0.6, 1_100L))
            assertFalse(controller.isGestureActive)
            assertFalse(up.broadcastTargets.contains("dev-2"))
            assertTrue(up.delivered.containsAll(listOf("dev-1", "dev-3")))
            assertTrue(noticeEvents.any { it.deviceId == "dev-2" && it.eventType == "sync_removed:OFFLINE" && it.message == "终端2 已离线，已移出同步" })
            assertEquals(failedCount, f.transports["dev-2"]!!.sent.size)
            assertTrue(inputs(f.transports["dev-3"]!!).last().action == ControlPacketCodec.InputAction.UP)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun `source failure mid gesture cancels active drag on healthy targets and failover continues broadcast`() {
        val f = fixture("source-gesture")
        val pool = f.pool
        val manager = f.manager
        val noticeEvents = notices(f)
        val controller = BroadcastGestureController(pool, manager)
        try {
            controller.pointerDown("dev-1", sample(0.1, 0.1, 1_000L))
            controller.pointerMove("dev-1", sample(0.5, 0.5, 1_010L))
            assertTrue(controller.isGestureActive)
            val dev1Count = f.transports["dev-1"]!!.sent.size

            assertTrue(manager.onPeerDisconnected("dev-1", "socket_lost"))
            assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-1")!!.sessionState)
            assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-1")!!.syncRole)
            assertFalse("源失效必须取消进行中手势", controller.isGestureActive)
            assertNull(controller.activeMirror)
            assertEquals(dev1Count, f.transports["dev-1"]!!.sent.size)
            assertTrue(
                "其余健康终端应收到 CANCEL 以释放半截手势",
                listOf("dev-2", "dev-3").all { id ->
                    val last = inputs(f.transports[id]!!).lastOrNull()
                    last?.kind == ControlPacketCodec.InputKind.DRAG && last.action == ControlPacketCodec.InputAction.CANCEL
                },
            )
            assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
            assertEquals(SyncRole.SLAVE, pool.get("dev-3")!!.syncRole)
            assertTrue(noticeEvents.any { it.deviceId == "dev-1" && it.eventType == "sync_removed:OFFLINE" })
            assertTrue(noticeEvents.any { it.deviceId == "dev-2" && it.eventType == "sync_master_auto" })

            // 其余终端继续：新主控发起新手势，健康从控仍可接收。
            val dev3Before = inputs(f.transports["dev-3"]!!).size
            controller.pointerDown("dev-2", sample(0.2, 0.2, 2_000L))
            val tap = controller.pointerUp("dev-2", sample(0.205, 0.2, 2_050L))
            assertTrue(tap.outcome == BroadcastOutcome.ACCEPTED_BROADCAST)
            assertTrue(tap.delivered.containsAll(listOf("dev-2", "dev-3")))
            assertTrue(inputs(f.transports["dev-3"]!!).size > dev3Before)
            assertEquals(dev1Count, f.transports["dev-1"]!!.sent.size)
        } finally {
            controller.dispose()
        }
    }

    @Test
    fun `lagging marks badge without removal and stats clears it`() {
        val f = fixture("lag-badge")
        val pool = f.pool
        val manager = f.manager
        val noticeEvents = notices(f)
        val dev2 = manager.session("dev-2")!!
        val dev2Transport = f.transports["dev-2"]!!
        assertTrue(dev2.global(ControlPacketCodec.InputAction.HOME))

        f.clock.now += 1_601L
        val health = manager.checkHealthAll(f.clock.now)["dev-2"]!!
        assertTrue(health.lagging)
        assertFalse(health.autoPauseSuggested)
        val entry = pool.get("dev-2")!!
        assertTrue(entry.lagging)
        assertEquals(TerminalSessionState.ACTIVE, entry.sessionState)
        assertEquals(SyncRole.SLAVE, entry.syncRole)
        assertEquals("滞后", TerminalVisualMapper.resolve(entry, syncEnabled = true).badge)
        assertEquals(3, pool.syncMembers().size)
        assertTrue(noticeEvents.isEmpty())

        val seq = inputs(dev2Transport).single().seq!!
        val requestId = packet(dev2Transport, 0).requestId
        assertTrue(manager.handleControlPayload("dev-2", statsPayload(requestId, seq, injected = 1L)))
        assertFalse(pool.get("dev-2")!!.lagging)
        assertEquals("可控制", TerminalVisualMapper.resolve(pool.get("dev-2")!!, syncEnabled = true).badge)
    }

    @Test
    fun `lagging master auto pause promotes replacement and workspace surfaces recoverable notice`() {
        val f = fixture("lag-auto")
        val pool = f.pool
        val manager = f.manager
        var workspace: MultiTerminalWorkspaceView? = null
        val workspaceNotices = ArrayList<String>()
        SwingUtilities.invokeAndWait {
            workspace = MultiTerminalWorkspaceView(
                pool,
                onSyncNotice = { workspaceNotices += it },
                sessionManager = manager,
            )
        }
        val noticeEvents = notices(f)
        val dev1 = manager.session("dev-1")!!
        repeat(3) { round ->
            assertTrue(dev1.global(ControlPacketCodec.InputAction.HOME))
            f.clock.now += 1_601L
            SwingUtilities.invokeAndWait { workspace!!.runHealthCheck(f.clock.now) }
            if (round < 2) {
                val entry = pool.get("dev-1")!!
                assertTrue(entry.lagging)
                assertEquals(SyncRole.MASTER, entry.syncRole)
                assertTrue(noticeEvents.none { it.eventType == "sync_auto_paused" })
            }
        }
        val paused = pool.get("dev-1")!!
        assertEquals(SyncRole.PAUSED, paused.syncRole)
        assertEquals(TerminalSessionState.ACTIVE, paused.sessionState)
        assertTrue(paused.lagging)
        assertEquals("已暂停 · 滞后", TerminalVisualMapper.resolve(paused, syncEnabled = true).badge)
        assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-3")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertTrue(noticeEvents.any { it.deviceId == "dev-2" && it.eventType == "sync_master_auto" })
        val autoPause = noticeEvents.last { it.eventType == "sync_auto_paused" }
        assertEquals("dev-1", autoPause.deviceId)
        assertEquals("终端1 已暂停 · 滞后（可恢复）", autoPause.message)
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "sync_auto_paused" && it.resultCode == "lagging" })
        assertEquals("终端1 已暂停 · 滞后（可恢复）", workspace!!.lastSyncNotice)
        assertTrue(workspaceNotices.contains("终端1 已暂停 · 滞后（可恢复）"))

        // 通过 UI 显式恢复后回到同步组，且下一健康检查周期不会被旧卡顿计时再次自动暂停。
        val resumed = workspace!!.resumeSyncFromUi("dev-1")
        assertTrue(resumed is SyncPauseResult.Ok && resumed.resumed)
        assertEquals(SyncRole.SLAVE, pool.get("dev-1")!!.syncRole)
        assertFalse(pool.get("dev-1")!!.lagging)
        SwingUtilities.invokeAndWait { workspace!!.runHealthCheck(f.clock.now) }
        assertEquals(SyncRole.SLAVE, pool.get("dev-1")!!.syncRole)

        // 下线的确定性摘除提示同样应进入工作区提示通道。
        assertTrue(manager.onPeerDisconnected("dev-3", "socket_lost"))
        SwingUtilities.invokeAndWait { }
        assertEquals("终端3 已离线，已移出同步", workspace!!.lastSyncNotice)
        assertTrue(workspaceNotices.contains("终端3 已离线，已移出同步"))
    }
}