package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SyncRoutingTest {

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

    private class Fixture(val pool: TerminalPoolModel, val manager: TerminalSessionManager, val transports: Map<String, FakeTransport>)

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
        security = TerminalSecurity.SECURE,
    )

    private fun packet(transport: FakeTransport, index: Int = transport.sent.lastIndex): ControlPacketCodec.Packet =
        ControlPacketCodec.decode(transport.sent[index])!!

    private fun allowPayload(requestId: String, nonce: String): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            nonce = nonce,
            allow = true,
            reason = "ok",
        ).encode()

    private fun fixture(count: Int = 4, groupCount: Int = 3): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "terminals.json").toPath(), nowMs = { 1_000L })
        repeat(count) { pool.add(desc(it + 1)) }
        val transports = LinkedHashMap<String, FakeTransport>()
        var seq = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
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
        pool.setLayout(LayoutMode.SINGLE_TAB)
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        for (i in 2..groupCount) {
            assertTrue(pool.joinSync("dev-$i") is SyncMembershipResult.Ok)
        }
        val enabled = pool.setSyncEnabled(true)
        assertTrue(enabled is SyncToggleResult.Ok)
        assertTrue((enabled as SyncToggleResult.Ok).enabled)
        return Fixture(pool, manager, transports)
    }

    @Test
    fun `master input broadcasts tap drag long press scroll and global navigation to all slaves`() {
        val f = fixture()
        val notices = ArrayList<String>()
        val controller = TabSyncController(f.pool, f.manager, onNotice = { notices += it })
        val layout = WorkspaceLayoutController(f.pool)
        assertTrue(layout.selectTab("dev-1"))
        assertEquals("dev-1", controller.currentSourceId)
        var prev = f.transports.mapValues { it.value.sent.size }

        fun verifyBroadcast(result: SyncDispatchResult) {
            assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, result.outcome)
            assertTrue(result.localExecuted)
            assertEquals(listOf("dev-2", "dev-3"), result.broadcastTargets)
            assertEquals(listOf("dev-2", "dev-3"), result.delivered)
            val next = f.transports.mapValues { it.value.sent.size }
            val masterDelta = next.getValue("dev-1") - prev.getValue("dev-1")
            assertTrue("master must emit packets", masterDelta > 0)
            assertEquals(masterDelta, next.getValue("dev-2") - prev.getValue("dev-2"))
            assertEquals(masterDelta, next.getValue("dev-3") - prev.getValue("dev-3"))
            assertEquals(0, next.getValue("dev-4") - prev.getValue("dev-4"))
            prev = next
        }

        val resultTap = controller.tap(0.25, 0.75, 10L)
        assertEquals(SyncRole.MASTER, resultTap.sourceRole)
        verifyBroadcast(resultTap)

        verifyBroadcast(controller.drag(listOf(0.1 to 0.1, 0.5 to 0.5), 20L))
        verifyBroadcast(controller.longPress(0.4, 0.4, 30L))
        verifyBroadcast(controller.scroll(-3, 40L))
        verifyBroadcast(controller.global(ControlPacketCodec.InputAction.BACK, 50L))

        // 主控 + 两台从控收到的输入包数量逐手势一致；最后一条均为输入包；未入组终端只保留授权请求。
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val transport = f.transports[id]!!
            assertEquals(ControlPacketCodec.OP_INPUT, packet(transport).op)
        }
        assertEquals(1, f.transports["dev-4"]!!.sent.size)
        assertEquals(ControlPacketCodec.OP_REQUEST, packet(f.transports["dev-4"]!!).op)
        assertTrue(notices.isEmpty())

        // 主控与从控收到的输入包字段同源（最后一条均为导航/同时间戳序列）。
        val masterPacket = packet(f.transports["dev-1"]!!)
        val slavePacket = packet(f.transports["dev-2"]!!)
        assertEquals(ControlPacketCodec.OP_INPUT, masterPacket.op)
        assertEquals(masterPacket.kind, slavePacket.kind)
        assertEquals(masterPacket.action, slavePacket.action)
        assertEquals(masterPacket.t, slavePacket.t)
    }

    @Test
    fun `slave input in master-slave mode is prompted and never sent to any terminal`() {
        val f = fixture()
        val notices = ArrayList<String>()
        val controller = TabSyncController(f.pool, f.manager, onNotice = { notices += it })
        val layout = WorkspaceLayoutController(f.pool)
        assertTrue(layout.selectTab("dev-2"))
        assertEquals("dev-2", controller.currentSourceId)
        val before = f.transports.mapValues { it.value.sent.size }

        val result = controller.tap(0.5, 0.5, 10L)
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, result.outcome)
        assertEquals(SyncRole.SLAVE, result.sourceRole)
        assertFalse(result.localExecuted)
        assertTrue(result.broadcastTargets.isEmpty())
        assertTrue(result.delivered.isEmpty())
        assertEquals(TabSyncController.SLAVE_BLOCKED_MESSAGE, result.notice)
        assertEquals(listOf(TabSyncController.SLAVE_BLOCKED_MESSAGE), notices)
        for ((id, transport) in f.transports) {
            assertEquals("$id must not receive input", before[id], transport.sent.size)
        }

        // 拖动/长按/滚动/导航同样被阻止。
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, controller.drag(listOf(0.1 to 0.1, 0.2 to 0.2), 20L).outcome)
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, controller.longPress(0.5, 0.5, 30L).outcome)
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, controller.scroll(2, 40L).outcome)
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, controller.global(ControlPacketCodec.InputAction.HOME, 50L).outcome)
        for ((id, transport) in f.transports) {
            assertEquals("$id must stay silent", before[id], transport.sent.size)
        }
    }

    @Test
    fun `paused and not-in-group tabs only execute locally while all-broadcast mode uses current tab as source`() {
        val f = fixture()
        val notices = ArrayList<String>()
        var mode = SyncBroadcastMode.ALL_BROADCAST
        val controller = TabSyncController(
            pool = f.pool,
            sessions = f.manager,
            modeProvider = { mode },
            onNotice = { notices += it },
        )
        val layout = WorkspaceLayoutController(f.pool)

        // 全广播：当前 Tab（从控 dev-2）为事件源，本机 + 其余可用成员（主控 dev-1、从控 dev-3）。
        assertTrue(layout.selectTab("dev-2"))
        val baseline = f.transports.mapValues { it.value.sent.size }
        val all = controller.tap(0.3, 0.3, 10L)
        assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, all.outcome)
        assertEquals("dev-2", all.sourceId)
        assertEquals(listOf("dev-1", "dev-3"), all.broadcastTargets)
        assertEquals(listOf("dev-1", "dev-3"), all.delivered)
        val afterAll = f.transports.mapValues { it.value.sent.size }
        assertEquals(
            afterAll.getValue("dev-2") - baseline.getValue("dev-2"),
            afterAll.getValue("dev-1") - baseline.getValue("dev-1"),
        )
        assertTrue(afterAll.getValue("dev-1") - baseline.getValue("dev-1") > 0)
        assertEquals(
            afterAll.getValue("dev-2") - baseline.getValue("dev-2"),
            afterAll.getValue("dev-3") - baseline.getValue("dev-3"),
        )
        assertEquals(baseline.getValue("dev-4"), afterAll.getValue("dev-4"))

        // 暂停 dev-3：即便全广播，它也不是目标；选中它操作时仅本机执行不广播。
        assertTrue(f.pool.pauseSync("dev-3"))
        val beforeMaster = f.transports["dev-1"]!!.sent.size
        val beforeSource = f.transports["dev-2"]!!.sent.size
        val beforePaused = f.transports["dev-3"]!!.sent.size
        val afterPause = controller.scroll(1, 20L)
        assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, afterPause.outcome)
        assertEquals(listOf("dev-1"), afterPause.broadcastTargets)
        val masterDelta = f.transports["dev-1"]!!.sent.size - beforeMaster
        assertTrue(masterDelta > 0)
        assertEquals(masterDelta, f.transports["dev-2"]!!.sent.size - beforeSource)
        assertEquals(beforePaused, f.transports["dev-3"]!!.sent.size)

        assertTrue(layout.selectTab("dev-3"))
        val pausedBefore = f.transports["dev-3"]!!.sent.size
        val pausedMasterBefore = f.transports["dev-1"]!!.sent.size
        val pausedTap = controller.tap(0.6, 0.6, 30L)
        assertEquals(SyncDispatchOutcome.LOCAL_ONLY, pausedTap.outcome)
        assertTrue(pausedTap.localExecuted)
        assertTrue(pausedTap.broadcastTargets.isEmpty())
        assertEquals(TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE, pausedTap.notice)
        assertTrue(f.transports["dev-3"]!!.sent.size > pausedBefore)
        assertEquals(pausedMasterBefore, f.transports["dev-1"]!!.sent.size)

        // 未入组 dev-4：仅本机执行不广播。
        assertTrue(layout.selectTab("dev-4"))
        val notInGroupBefore = f.transports["dev-4"]!!.sent.size
        val masterBefore4 = f.transports["dev-1"]!!.sent.size
        val local = controller.tap(0.7, 0.7, 40L)
        assertEquals(SyncDispatchOutcome.LOCAL_ONLY, local.outcome)
        assertTrue(local.localExecuted)
        assertTrue(local.broadcastTargets.isEmpty())
        assertEquals(TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE, local.notice)
        assertTrue(f.transports["dev-4"]!!.sent.size > notInGroupBefore)
        assertEquals(masterBefore4, f.transports["dev-1"]!!.sent.size)
        assertTrue(notices.contains(TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE))
        assertTrue(notices.contains(TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE))

        // 回到主从模式：暂停/未入组仍按单机规则；主控恢复广播。
        mode = SyncBroadcastMode.MASTER_SLAVE
        assertTrue(layout.selectTab("dev-1"))
        val masterTap = controller.tap(0.8, 0.8, 50L)
        assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, masterTap.outcome)
        assertEquals(listOf("dev-2"), masterTap.broadcastTargets)
        assertEquals(listOf("dev-2"), masterTap.delivered)
    }

    @Test
    fun `tab switching keeps sync group and authorized sessions untouched without reauthorization`() {
        val f = fixture()
        val layout = WorkspaceLayoutController(f.pool)
        layout.setLayout(LayoutMode.SINGLE_TAB)
        assertTrue(layout.selectTab("dev-1"))
        val entriesBefore = f.pool.entries()
        val statesBefore = f.manager.sessionStates()
        val sentBefore = f.transports.mapValues { it.value.sent.size }
        val eventLogBefore = f.manager.eventLog.snapshot().size

        assertTrue(layout.selectNextTab())
        assertEquals("dev-2", layout.focusedDeviceId())
        assertTrue(layout.selectNextTab())
        assertEquals("dev-3", layout.focusedDeviceId())
        assertTrue(layout.selectNextTab())
        assertEquals("dev-4", layout.focusedDeviceId())
        assertTrue(layout.selectNextTab())
        assertEquals("dev-1", layout.focusedDeviceId())
        assertTrue(layout.selectPreviousTab())
        assertEquals("dev-4", layout.focusedDeviceId())
        assertTrue(layout.selectTabNumber(2))
        assertEquals("dev-2", layout.focusedDeviceId())
        assertTrue(layout.selectTab("dev-3"))
        assertEquals("dev-3", layout.focusedDeviceId())

        assertEquals(entriesBefore, f.pool.entries())
        assertEquals(statesBefore, f.manager.sessionStates())
        assertTrue(f.pool.syncEnabled)
        assertEquals(3, f.pool.syncMembers().size)
        assertEquals(
            mapOf("dev-1" to SyncRole.MASTER, "dev-2" to SyncRole.SLAVE, "dev-3" to SyncRole.SLAVE),
            f.pool.syncMembers().associate { it.deviceId to it.syncRole },
        )
        for ((id, transport) in f.transports) {
            assertEquals("$id no control_request on tab switch", sentBefore[id], transport.sent.size)
            assertEquals(TerminalSessionState.ACTIVE, f.manager.session(id)?.state)
        }
        assertEquals(eventLogBefore, f.manager.eventLog.snapshot().size)

        // 画质计划随聚焦 Tab 切换，但控制器仍只切换选中态。
        val plan = layout.qualityPlan(focusedId = layout.focusedDeviceId())
        assertEquals(true, plan["dev-3"]?.decodeEnabled)
        assertEquals(1920, plan["dev-3"]?.width)
        assertEquals(false, plan["dev-2"]?.decodeEnabled)
    }
}