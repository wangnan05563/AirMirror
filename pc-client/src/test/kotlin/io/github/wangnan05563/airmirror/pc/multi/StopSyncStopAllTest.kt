package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities

/** FR-28 / AC-08：区分「停止同步」与「全部停止」专项测试。 */
class StopSyncStopAllTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport(val capabilities: Int = 0) : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false

        override val peerCapabilities: Int get() = capabilities

        override fun send(bytes: ByteArray): Boolean {
            if (closed) return false
            sent += bytes
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private class Fixture(
        val pool: TerminalPoolModel,
        val manager: TerminalSessionManager,
        val transports: Map<String, FakeTransport>,
        val requestIds: Map<String, String>,
    )

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
    )

    private fun packets(transport: FakeTransport): List<ControlPacketCodec.Packet> =
        transport.sent.mapNotNull { ControlPacketCodec.decode(it) }

    private fun inputs(transport: FakeTransport): List<ControlPacketCodec.Packet> =
        packets(transport).filter { it.op == ControlPacketCodec.OP_INPUT }

    private fun stops(transport: FakeTransport): List<ControlPacketCodec.Packet> =
        packets(transport).filter { it.op == ControlPacketCodec.OP_STOP }

    private fun syncStates(transport: FakeTransport): List<ControlPacketCodec.Packet> =
        packets(transport).filter { it.op == ControlPacketCodec.OP_SYNC_STATE }

    private fun allowPayload(requestId: String, nonce: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_RESULT,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        nonce = nonce,
        allow = true,
        reason = "ok",
    ).encode()

    private fun fixture(
        key: String,
        count: Int = 3,
        capabilities: (Int) -> Int = { 0 },
        joinGroup: Boolean = true,
        groupSize: Int = count,
        enableSync: Boolean = true,
    ): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "$key-terminals.json").toPath(), nowMs = { 1_000L })
        val transports = LinkedHashMap<String, FakeTransport>()
        val requestIds = LinkedHashMap<String, String>()
        (1..count).forEach { pool.add(desc(it)) }
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry ->
                val index = entry.deviceId.substringAfter("dev-").toInt()
                FakeTransport(capabilities(index)).also { transports[entry.deviceId] = it }
            },
            nowMs = { 1_000L },
            nowNs = { 1_000_000_000L },
        )
        manager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = packets(transports[id]!!).last()
            assertEquals(ControlPacketCodec.OP_REQUEST, request.op)
            requestIds[id] = request.requestId!!
            assertTrue(manager.handleControlPayload(id, allowPayload(request.requestId!!, request.nonce!!)))
            assertEquals(TerminalSessionState.ACTIVE, manager.session(id)?.state)
        }
        if (joinGroup) {
            assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
            (2..groupSize).forEach { assertTrue(pool.joinSync("dev-$it") is SyncMembershipResult.Ok) }
            if (enableSync && groupSize >= 2) assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        }
        return Fixture(pool, manager, transports, requestIds)
    }

    private fun clearSent(f: Fixture) = f.transports.values.forEach { it.sent.clear() }

    private fun sample(px: Double, py: Double, atMs: Long): PointerSample =
        PointerSample.fromContentRect(px, py, 0.0, 0.0, 200.0, 400.0, atMs)

    private fun startDrag(gestures: BroadcastGestureController) {
        gestures.pointerDown("dev-1", sample(100.0, 200.0, 1_000L))
        gestures.pointerMove("dev-1", sample(105.0, 200.0, 1_050L))
        val start = gestures.pointerMove("dev-1", sample(130.0, 230.0, 1_100L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, start.outcome)
        assertTrue(gestures.isGestureActive)
    }

    // ---------------- 停止同步（FR-28 / AC-08） ----------------

    @Test
    fun `stop sync via status bar keeps authorization and group clears pauses and sends no control_stop`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val f = fixture(
            "stop-sync",
            count = 4,
            capabilities = { i -> if (i == 1 || i == 3) Handshake.Capability.MULTI_SYNC_V1 else 0 },
            groupSize = 3,
        )
        val pool = f.pool
        val manager = f.manager
        // dev-2 暂停，dev-4 不在同步组但保持 ACTIVE 授权
        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")?.syncRole)
        val gestures = BroadcastGestureController(pool, manager)
        var view: MultiTerminalWorkspaceView? = null
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(
                pool = pool,
                gestureController = gestures,
                sessionManager = manager,
            )
            view!!.setSize(1200, 760)
            view!!.doLayout()
        }
        val v = view!!
        try {
            // 按钮位置/文案/常驻属性
            assertTrue(v.stopSyncButton.parent === v.syncStatusBar)
            assertEquals("停止同步", v.stopSyncButton.text)
            assertEquals("全部停止", v.stopAllButton.text)
            assertTrue(v.stopAllButton.isVisible)
            assertEquals(Color(0xDC2626), v.stopAllButton.background)
            assertTrue(SwingUtilities.isDescendingFrom(v.stopAllButton, v))

            clearSent(f)
            // 在同步打开时按下并拖过阈值，形成广播中的流式拖动
            startDrag(gestures)
            assertTrue(gestures.activeMirror!!.participants.contains("dev-1"))
            assertTrue(gestures.activeMirror!!.participants.contains("dev-3"))
            assertFalse("暂停成员不参与广播拖动", inputs(f.transports["dev-2"]!!).isNotEmpty())
            assertTrue(inputs(f.transports["dev-1"]!!).any { it.action == ControlPacketCodec.InputAction.DOWN })
            assertTrue(inputs(f.transports["dev-3"]!!).any { it.action == ControlPacketCodec.InputAction.DOWN })

            val beforeInputs = f.transports.mapValues { inputs(it.value).size }
            SwingUtilities.invokeAndWait { v.stopSyncButton.doClick() }
            // 刷新由池监听异步排队到 EDT，先冲刷事件队列再断言 Swing 组件，避免跨线程读写
            SwingUtilities.invokeAndWait { }
            assertFalse(pool.syncEnabled)
            assertFalse(gestures.isGestureActive)
            assertNull(gestures.activeMirror)

            // 授权与同步组保留，暂停被清空，全部终端仍 ACTIVE/可控
            assertEquals(listOf("dev-1", "dev-2", "dev-3"), pool.syncMembers().map { it.deviceId })
            assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
            assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)
            assertEquals(SyncRole.SLAVE, pool.get("dev-3")?.syncRole)
            assertTrue(pool.entries().none { it.syncRole == SyncRole.PAUSED })
            assertTrue(pool.entries().all { it.sessionState == TerminalSessionState.ACTIVE && it.controllable })
            for (i in 1..4) {
                assertEquals(TerminalSessionState.ACTIVE, manager.session("dev-$i")?.state)
            }
            assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)

            // 停止了广播且不发 control_stop；被控端回只读仅发生在「全部停止」
            for ((id, transport) in f.transports) {
                assertTrue("$id 不得收到 control_stop", stops(transport).isEmpty())
            }
            // 源与目标补齐 CANCEL，之后无任何新的 input；未参与拖动的 dev-2/4 无 input
            for (id in listOf("dev-1", "dev-3")) {
                val inputsAfter = inputs(f.transports.getValue(id)).drop(beforeInputs.getValue(id))
                assertTrue("$id 应补 CANCEL", inputsAfter.isNotEmpty() && inputsAfter.last().action == ControlPacketCodec.InputAction.CANCEL)
                assertEquals(
                    "$id 停止后不得再有输入",
                    ControlPacketCodec.InputAction.CANCEL,
                    inputs(f.transports.getValue(id)).last().action,
                )
            }
            assertTrue(inputs(f.transports.getValue("dev-2")).isEmpty())
            assertTrue(inputs(f.transports.getValue("dev-4")).isEmpty())

            // 仅声明 MULTI_SYNC_V1 的组内端收到 sync_state active=0
            for (id in listOf("dev-1", "dev-3")) {
                val state = syncStates(f.transports.getValue(id)).last()
                assertEquals(false, state.syncActive)
                assertEquals(ControlPacketCodec.SyncStateMode.MASTER, state.syncMode)
                assertEquals(3, state.syncGroup)
                assertEquals(0, state.syncCount)
                assertEquals(f.requestIds[id], state.requestId)
            }
            assertEquals(
                ControlPacketCodec.SyncRouteRole.MASTER,
                syncStates(f.transports.getValue("dev-1")).last().syncRole,
            )
            assertEquals(
                ControlPacketCodec.SyncRouteRole.SLAVE,
                syncStates(f.transports.getValue("dev-3")).last().syncRole,
            )
            assertTrue("未声明能力位的 dev-2 不收到 sync_state", syncStates(f.transports.getValue("dev-2")).isEmpty())
            assertTrue("组外 dev-4 不收到 sync_state", syncStates(f.transports.getValue("dev-4")).isEmpty())

            // UI：状态条/角色徽标隐藏，但同步组勾选保留、开关可重新开启
            assertFalse(v.syncStatusBar.isVisible)
            assertTrue(v.syncToggleButton.isEnabled)
            assertFalse(v.syncToggleButton.isSelected)
            assertEquals("已关闭", v.syncStateLabel.text)
            assertTrue(v.syncGroupPanel.checkBoxes.getValue("dev-1").isSelected)
            assertTrue(v.syncGroupPanel.checkBoxes.getValue("dev-2").isSelected)
            assertTrue(v.syncGroupPanel.checkBoxes.getValue("dev-3").isSelected)
            assertFalse(v.tileViews.getValue("dev-1").syncHighlighted)
            assertFalse(v.tileViews.getValue("dev-1").roleBadgeLabel.isVisible)
            assertEquals("已停止同步：控制授权与同步组保留", v.lastSyncNotice)
            val log = manager.eventLog.snapshot().last { it.eventType == "sync_stopped" }
            assertEquals("user", log.resultCode)
            assertEquals(3, log.terminalCount)

            // 重新开启无需重新勾选组队；能力位端收到 active=1 且 count=3
            SwingUtilities.invokeAndWait { v.syncToggleButton.doClick() }
            SwingUtilities.invokeAndWait { }
            assertTrue(pool.syncEnabled)
            assertEquals(3, pool.syncMembers().size)
            assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
            val activeBack = syncStates(f.transports.getValue("dev-1")).last()
            assertEquals(true, activeBack.syncActive)
            assertEquals(3, activeBack.syncGroup)
            assertEquals(3, activeBack.syncCount)
        } finally {
            gestures.dispose()
            SwingUtilities.invokeAndWait { }
            SwingUtilities.invokeAndWait { v.removeAll() }
        }
    }

    @Test
    fun `stop sync without capability declaration sends no sync_state packet`() {
        val f = fixture("stop-sync-legacy", count = 2, capabilities = { 0 })
        val manager = f.manager
        val pool = f.pool
        clearSent(f)
        val session = manager.session("dev-1")!!
        // 未声明能力位时即使会话 ACTIVE 也不发送可选包
        assertFalse(
            session.sendSyncState(
                active = false,
                mode = ControlPacketCodec.SyncStateMode.MASTER,
                role = ControlPacketCodec.SyncRouteRole.MASTER,
                group = 2,
                count = 0,
            ),
        )
        assertTrue(pool.setSyncEnabled(false) is SyncToggleResult.Ok)
        assertEquals(0, manager.notifySyncState())
        assertTrue(f.transports.getValue("dev-1").sent.isEmpty())
        assertTrue(f.transports.getValue("dev-2").sent.isEmpty())
    }

    // ---------------- 全部停止（FR-28 / AC-08） ----------------

    @Test
    fun `stop all releases gestures stops every active session under one second and clears sync group`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val f = fixture("stop-all", count = 4, capabilities = { 0 }, groupSize = 3)
        val pool = f.pool
        val manager = f.manager
        assertTrue(pool.pauseSync("dev-2"))
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
        val gestures = BroadcastGestureController(pool, manager)
        var view: MultiTerminalWorkspaceView? = null
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(
                pool = pool,
                gestureController = gestures,
                sessionManager = manager,
            )
            view!!.setSize(1200, 760)
            view!!.doLayout()
        }
        val v = view!!
        try {
            clearSent(f)
            startDrag(gestures)
            assertTrue(inputs(f.transports.getValue("dev-1")).any { it.action == ControlPacketCodec.InputAction.DOWN })
            assertTrue(inputs(f.transports.getValue("dev-3")).any { it.action == ControlPacketCodec.InputAction.DOWN })

            val startedNs = System.nanoTime()
            SwingUtilities.invokeAndWait { v.stopAllButton.doClick() }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            SwingUtilities.invokeAndWait { }
            assertTrue("全部停止必须在 1s 内完成，实际 ${elapsedMs}ms", elapsedMs < 1_000L)

            // 全部 ACTIVE 会话（含暂停成员与组外已授权成员）均收到一次 control_stop(reason=user)
            for (i in 1..4) {
                val id = "dev-$i"
                val transport = f.transports.getValue(id)
                val stops = stops(transport)
                assertEquals("$id 应收到 1 次 control_stop", 1, stops.size)
                assertEquals("user", stops.single().reason)
                assertEquals(f.requestIds[id], stops.single().requestId)
                assertEquals(TerminalSessionState.READ_ONLY, manager.session(id)?.state)
                assertEquals(TerminalSessionState.READ_ONLY, pool.get(id)?.sessionState)
                assertFalse(pool.get(id)!!.controllable)
                assertFalse("只读后不得再发输入", manager.session(id)!!.tap(0.5, 0.5))
            }
            // 活跃拖动已释放：源与目标在 control_stop 之前补 CANCEL；全部停止之后没有任何 input
            for (id in listOf("dev-1", "dev-3")) {
                val list = packets(f.transports.getValue(id))
                val cancelIndex = list.indexOfLast { it.op == ControlPacketCodec.OP_INPUT && it.action == ControlPacketCodec.InputAction.CANCEL }
                val stopIndex = list.indexOfLast { it.op == ControlPacketCodec.OP_STOP }
                assertTrue("$id 应先补 CANCEL 再 control_stop", cancelIndex >= 0 && cancelIndex < stopIndex)
                assertTrue(
                    "$id control_stop 后不得再有输入",
                    list.drop(stopIndex).none { it.op == ControlPacketCodec.OP_INPUT },
                )
            }
            assertTrue("暂停成员未参与拖动", inputs(f.transports.getValue("dev-2")).isEmpty())
            assertTrue("组外成员未参与拖动", inputs(f.transports.getValue("dev-4")).isEmpty())
            assertFalse(gestures.isGestureActive)
            assertNull(gestures.activeMirror)

            // 同步组、暂停状态与模式全部清空，重新授权后需重新勾选组队
            assertFalse(pool.syncEnabled)
            assertTrue(pool.syncMembers().isEmpty())
            assertTrue(pool.entries().none { it.syncRole != SyncRole.NOT_IN_GROUP })
            assertTrue(pool.entries().none { it.syncRole == SyncRole.PAUSED })
            assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
            assertFalse(v.syncStatusBar.isVisible)
            assertFalse(v.syncToggleButton.isEnabled)
            assertEquals("已关闭", v.syncStateLabel.text)
            assertTrue(v.syncGroupPanel.checkBoxes.values.none { it.isSelected })
            assertEquals("同步组（0/4）", v.syncGroupPanel.titleLabel.text)
            assertTrue(v.stopAllButton.isVisible)
            assertEquals(
                "已全部停止：4 台控制会话结束，被控端回到只读；同步组已清空",
                v.lastSyncNotice,
            )
            val log = manager.eventLog.snapshot().last { it.eventType == "stop_all" }
            assertEquals("user", log.resultCode)
            assertEquals(4, log.terminalCount)
            assertTrue(log.durationMs < 1_000L)

            // 重复点击全部停止幂等：只读会话不再收到第二包 control_stop
            val after = f.transports.mapValues { it.value.sent.size }
            SwingUtilities.invokeAndWait { v.stopAllFromUi() }
            SwingUtilities.invokeAndWait { }
            for ((id, sizeBefore) in after) {
                assertEquals("$id 只读后不得重复 control_stop", sizeBefore, f.transports.getValue(id).sent.size)
            }

            // 全部停止后需重新逐台授权，且同步组/开关不自动恢复，必须重新勾选组队
            assertTrue(manager.requestControl("dev-1"))
            val reauth = packets(f.transports.getValue("dev-1")).last()
            assertEquals(ControlPacketCodec.OP_REQUEST, reauth.op)
            assertTrue(manager.handleControlPayload("dev-1", allowPayload(reauth.requestId!!, reauth.nonce!!)))
            assertEquals(TerminalSessionState.ACTIVE, manager.session("dev-1")?.state)
            assertTrue(pool.syncMembers().isEmpty())
            assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-1")?.syncRole)
            assertFalse(pool.syncEnabled)
            assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Rejected)
        } finally {
            gestures.dispose()
            SwingUtilities.invokeAndWait { }
            SwingUtilities.invokeAndWait { v.removeAll() }
        }
    }

    @Test
    fun `session releaseAll cancels open streaming drag and manager stopAll only targets active sessions`() {
        val f = fixture("release-cancel", count = 3, joinGroup = false)
        val session = f.manager.session("dev-1")!!
        val transport = f.transports.getValue("dev-1")
        clearSent(f)

        assertFalse("无悬挂手势返回 false", session.releaseAll())
        assertTrue(session.dragBegin(0.5, 0.5, 1_000L))
        assertTrue(session.dragMove(0.6, 0.6, 1_010L))
        assertTrue(session.releaseAll())
        val cancel = inputs(transport).last()
        assertEquals(ControlPacketCodec.InputKind.DRAG, cancel.kind)
        assertEquals(ControlPacketCodec.InputAction.CANCEL, cancel.action)
        val sizeAfterCancel = transport.sent.size
        assertFalse("CANCEL 已闭合后再次 releaseAll 返回 false", session.releaseAll())
        assertEquals(sizeAfterCancel, transport.sent.size)
        assertTrue(session.dragBegin(0.2, 0.2, 2_000L))
        assertTrue(session.dragEnd(0.2, 0.2, 2_010L))
        assertFalse("UP 已闭合后 releaseAll 返回 false", session.releaseAll())

        // manager.stopAll：先 releaseAll 补 CANCEL，再仅向 ACTIVE 会话发 control_stop
        clearSent(f)
        assertTrue(session.dragBegin(0.3, 0.3, 3_000L))
        val stopped = f.manager.stopAll("user")
        assertEquals(3, stopped)
        val dev1Packets = packets(transport)
        assertTrue(dev1Packets.any { it.op == ControlPacketCodec.OP_INPUT && it.action == ControlPacketCodec.InputAction.CANCEL })
        assertEquals(1, stops(transport).size)
        assertEquals("user", stops(transport).single().reason)
        for (id in listOf("dev-2", "dev-3")) {
            assertEquals(1, stops(f.transports.getValue(id)).size)
        }
        // 全部处于只读后，再调用 stopAll 不再发送任何包
        val counts = f.transports.mapValues { it.value.sent.size }
        assertEquals(0, f.manager.stopAll("user"))
        for ((id, expected) in counts) assertEquals(expected, f.transports.getValue(id).sent.size)
    }
}