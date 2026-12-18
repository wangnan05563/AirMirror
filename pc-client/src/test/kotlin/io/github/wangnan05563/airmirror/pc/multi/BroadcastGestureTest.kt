package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.awt.GraphicsEnvironment
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities

/** FR-24 / AC-05：网格手势广播、单机规则、全广播源锁定、实时指针镜像与限流/取消。 */
class BroadcastGestureTest {

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }

        override fun close() = Unit
    }

    private class Harness(val pool: TerminalPoolModel, val transports: Map<String, FakeTransport>, val manager: TerminalSessionManager)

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
        var seq = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++seq}-0123456789abcdef" },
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
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
    }

    private fun Harness.clearSent() = transports.values.forEach { it.sent.clear() }

    private fun Harness.inputs(deviceId: String): List<ControlPacketCodec.Packet> =
        transports.getValue(deviceId).sent.mapNotNull { ControlPacketCodec.decode(it) }
            .filter { it.op == ControlPacketCodec.OP_INPUT }

    /** 200×400 内容矩形采样：px 位移即逻辑像素位移。 */
    private fun sample(px: Double, py: Double, atMs: Long): PointerSample =
        PointerSample.fromContentRect(px, py, 0.0, 0.0, 200.0, 400.0, atMs)

    @Test
    fun `tap long and streaming drag broadcast normalized coordinates in master-slave - FR24`() {
        val h = harness(3)
        h.masterSlaveGroup(3)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        val notices = ArrayList<String>()
        h.clearSent()

        // tap：<8px 且 <500ms
        assertTrue(gestures.pointerDown("dev-1", sample(50.0, 100.0, 1_000L)).outcome == BroadcastOutcome.ACCEPTED_BROADCAST)
        val tap = gestures.pointerUp("dev-1", sample(52.0, 102.0, 1_100L))
        assertEquals("tap", tap.gestureKind)
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, tap.outcome)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), tap.delivered)
        assertTrue(tap.localExecuted)
        assertNull(tap.pointerMirror)
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val inputs = h.inputs(id)
            assertEquals(2, inputs.size)
            assertTrue(inputs.all { it.kind == ControlPacketCodec.InputKind.TAP })
            assertEquals(ControlPacketCodec.InputAction.DOWN, inputs[0].action)
            assertEquals(ControlPacketCodec.InputAction.UP, inputs[1].action)
            assertEquals(0.26, inputs[0].x!!, 0.0001)
            assertEquals(0.255, inputs[0].y!!, 0.0001)
        }

        // long：位移 <8px 且 >=500ms
        h.clearSent()
        gestures.pointerDown("dev-1", sample(100.0, 200.0, 2_000L))
        val long = gestures.pointerUp("dev-1", sample(104.0, 203.0, 2_500L))
        assertEquals("long", long.gestureKind)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), long.delivered)
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val inputs = h.inputs(id)
            assertEquals(2, inputs.size)
            assertTrue(inputs.all { it.kind == ControlPacketCodec.InputKind.LONG })
        }

        // drag：越过 8px 阈值立即下发 DOWN，随后实时 MOVE，抬手 UP；路径聚合 <=10 点
        h.clearSent()
        gestures.pointerDown("dev-1", sample(100.0, 200.0, 3_000L))
        // 尚未越过阈值：不发送任何 DRAG
        gestures.pointerMove("dev-1", sample(105.0, 200.0, 3_050L))
        assertTrue(h.inputs("dev-2").isEmpty())
        val start = gestures.pointerMove("dev-1", sample(120.0, 200.0, 3_100L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, start.outcome)
        assertNotNull(start.pointerMirror)
        assertTrue(start.pointerMirror!!.active)
        assertEquals(setOf("dev-1", "dev-2", "dev-3"), start.pointerMirror!!.participants.toSet())
        assertEquals(0.6, start.pointerMirror!!.x, 0.0001)
        assertEquals(0.5, start.pointerMirror!!.y, 0.0001)
        var midMirror: PointerMirrorState? = null
        for (i in 1..12) {
            val move = gestures.pointerMove("dev-1", sample(120.0 + i * 3.0, 200.0 + i * 2.0, 3_100L + i * 20L))
            if (i == 12) midMirror = move.pointerMirror
        }
        assertEquals(0.78, midMirror!!.x, 0.0001)
        assertEquals(0.56, midMirror!!.y, 0.0001)
        assertTrue(midMirror!!.active)
        assertEquals(setOf("dev-1", "dev-2", "dev-3"), midMirror!!.participants.toSet())
        // 拖动过程中 activeMirror 跟随最新采样，源与目标共享同一归一化坐标
        assertEquals(midMirror, gestures.activeMirror)
        val end = gestures.pointerUp("dev-1", sample(160.0, 240.0, 3_500L))
        assertEquals("drag", end.gestureKind)
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, end.outcome)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), end.delivered)
        assertNull(end.pointerMirror)
        assertTrue(end.path.size in 2..BroadcastGestureController.MAX_DRAG_POINTS)
        assertEquals(0.5 to 0.5, end.path.first())
        assertEquals(0.8 to 0.6, end.path.last())

        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val inputs = h.inputs(id)
            assertTrue(inputs.size >= 4)
            assertTrue(inputs.all { it.kind == ControlPacketCodec.InputKind.DRAG })
            assertEquals(ControlPacketCodec.InputAction.DOWN, inputs.first().action)
            assertEquals(0.5, inputs.first().x!!, 0.0001)
            assertEquals(0.5, inputs.first().y!!, 0.0001)
            assertEquals(ControlPacketCodec.InputAction.UP, inputs.last().action)
            assertEquals(0.8, inputs.last().x!!, 0.0001)
            assertEquals(0.6, inputs.last().y!!, 0.0001)
            assertTrue(inputs.drop(1).dropLast(1).any { it.action == ControlPacketCodec.InputAction.MOVE })
        }
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `slave is blocked in master-slave while all-broadcast locks source until up - FR24`() {
        val h = harness(3)
        h.masterSlaveGroup(3)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(h.pool, h.manager, onNotice = { notices += it })
        h.clearSent()

        val blocked = gestures.pointerDown("dev-2", sample(50.0, 50.0, 1_000L))
        assertEquals(BroadcastOutcome.BLOCKED_SLAVE, blocked.outcome)
        assertFalse(blocked.localExecuted)
        assertEquals(BroadcastGestureController.MASTER_SLAVE_BLOCKED_MESSAGE, blocked.notice)
        assertTrue(notices.contains(BroadcastGestureController.MASTER_SLAVE_BLOCKED_MESSAGE))
        assertTrue(h.transports.values.all { it.sent.isEmpty() })
        val log = h.manager.eventLog.snapshot().last()
        assertEquals(BroadcastGestureController.EVENT_SYNC, log.eventType)
        assertEquals("blocked_slave", log.resultCode)

        // 全广播模式：任意可用成员可作源，一次手势期间源锁定
        assertTrue(h.pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
        val down = gestures.pointerDown("dev-2", sample(50.0, 50.0, 2_000L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, down.outcome)
        assertEquals(listOf("dev-1", "dev-3"), down.broadcastTargets)
        val busy1 = gestures.pointerDown("dev-1", sample(100.0, 100.0, 2_050L))
        assertEquals(BroadcastOutcome.IGNORED_BUSY, busy1.outcome)
        assertEquals(BroadcastGestureController.BUSY_MESSAGE, busy1.notice)
        val busy2 = gestures.scroll("dev-3", 3, 2_060L)
        assertEquals(BroadcastOutcome.IGNORED_BUSY, busy2.outcome)
        val busy3 = gestures.global("dev-1", ControlPacketCodec.InputAction.HOME, 2_070L)
        assertEquals(BroadcastOutcome.IGNORED_BUSY, busy3.outcome)
        assertTrue(h.transports.getValue("dev-1").sent.isEmpty())
        assertTrue(h.transports.getValue("dev-3").sent.isEmpty())

        // 源抬手：tap 广播给组内其他可用成员
        val up = gestures.pointerUp("dev-2", sample(50.0, 50.0, 2_100L))
        assertEquals("tap", up.gestureKind)
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, up.outcome)
        assertEquals(listOf("dev-2", "dev-1", "dev-3"), up.delivered)
        assertTrue(h.inputs("dev-1").any { it.kind == ControlPacketCodec.InputKind.TAP })
        assertTrue(h.inputs("dev-3").any { it.kind == ControlPacketCodec.InputKind.TAP })

        // 全广播下滚动与导航键同步广播
        h.clearSent()
        val scroll = gestures.scroll("dev-1", 3, 3_000L)
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, scroll.outcome)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), scroll.delivered)
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val input = h.inputs(id).single()
            assertEquals(ControlPacketCodec.InputKind.SCROLL, input.kind)
            assertEquals(3, input.dy)
        }
        h.clearSent()
        val back = gestures.global("dev-1", ControlPacketCodec.InputAction.BACK, 4_000L)
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, back.outcome)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), back.delivered)
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val input = h.inputs(id).single()
            assertEquals(ControlPacketCodec.InputKind.GLOBAL, input.kind)
            assertEquals(ControlPacketCodec.InputAction.BACK, input.action)
        }
        assertTrue(notices.contains(BroadcastGestureController.BUSY_MESSAGE))
    }

    @Test
    fun `paused and ungrouped go single-machine and sync off stays local with logs - FR24`() {
        val h = harness(3)
        for (i in 1..2) assertTrue(h.pool.joinSync("dev-$i", asMaster = i == 1) is SyncMembershipResult.Ok)
        assertTrue(h.pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(h.pool, h.manager, onNotice = { notices += it })
        h.clearSent()

        // 未加入同步组：仅本机单机执行，不广播，日志标注单机
        val single = gestures.pointerDown("dev-3", sample(40.0, 80.0, 1_000L))
        assertEquals(BroadcastOutcome.ACCEPTED_LOCAL_ONLY, single.outcome)
        assertTrue(single.singleMachine)
        assertTrue(single.broadcastTargets.isEmpty())
        assertEquals(TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE, single.notice)
        val singleUp = gestures.pointerUp("dev-3", sample(40.0, 80.0, 1_080L))
        assertTrue(singleUp.localExecuted)
        assertEquals(listOf("dev-3"), singleUp.delivered)
        assertTrue(h.transports.getValue("dev-1").sent.isEmpty())
        assertTrue(h.transports.getValue("dev-2").sent.isEmpty())
        assertTrue(h.inputs("dev-3").any { it.kind == ControlPacketCodec.InputKind.TAP })
        var log = h.manager.eventLog.snapshot().last()
        assertEquals(BroadcastGestureController.EVENT_SINGLE, log.eventType)
        assertEquals("not_in_group", log.resultCode)
        assertEquals(1, log.terminalCount)

        // 暂停的从控：仅该台单机执行
        assertTrue(h.pool.pauseSync("dev-2"))
        h.clearSent()
        val paused = gestures.pointerDown("dev-2", sample(100.0, 100.0, 2_000L))
        assertEquals(BroadcastOutcome.ACCEPTED_LOCAL_ONLY, paused.outcome)
        assertTrue(paused.singleMachine)
        assertEquals(TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE, paused.notice)
        val pausedUp = gestures.pointerUp("dev-2", sample(100.0, 100.0, 2_050L))
        assertTrue(pausedUp.localExecuted)
        assertEquals(listOf("dev-2"), pausedUp.delivered)
        assertTrue(h.inputs("dev-1").isEmpty())
        assertTrue(h.inputs("dev-3").isEmpty())
        log = h.manager.eventLog.snapshot().last()
        assertEquals(BroadcastGestureController.EVENT_SINGLE, log.eventType)
        assertEquals("paused", log.resultCode)
        assertTrue(notices.contains(TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE))

        // 同步关闭：仅本台反馈，日志标注 sync_off
        assertTrue(h.pool.setSyncEnabled(false) is SyncToggleResult.Ok)
        h.clearSent()
        val local = gestures.pointerDown("dev-1", sample(20.0, 20.0, 3_000L))
        assertEquals(BroadcastOutcome.ACCEPTED_LOCAL_ONLY, local.outcome)
        assertFalse(local.singleMachine)
        val localUp = gestures.pointerUp("dev-1", sample(20.0, 20.0, 3_040L))
        assertTrue(localUp.localExecuted)
        assertEquals(listOf("dev-1"), localUp.delivered)
        assertTrue(h.inputs("dev-2").isEmpty())
        assertTrue(h.inputs("dev-3").isEmpty())
        log = h.manager.eventLog.snapshot().last()
        assertEquals(BroadcastGestureController.EVENT_LOCAL, log.eventType)
        assertEquals("sync_off", log.resultCode)
    }

    @Test
    fun `move rate limit drops middle moves but keeps down and up and path is capped - FR24`() {
        val h = harness(3)
        h.masterSlaveGroup(3)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        h.clearSent()
        gestures.pointerDown("dev-1", sample(10.0, 20.0, 5_000L))
        gestures.pointerMove("dev-1", sample(30.0, 20.0, 5_010L))
        var lastMove: BroadcastDispatchResult? = null
        for (i in 1..70) {
            lastMove = gestures.pointerMove("dev-1", sample(30.0 + i * 2.0, 20.0 + i, 5_020L))
        }
        val up = gestures.pointerUp("dev-1", sample(180.0, 360.0, 5_030L))
        assertEquals("drag", up.gestureKind)
        assertTrue(up.droppedMoves > 0)
        assertTrue((lastMove?.droppedMoves ?: 0) > 0)
        assertTrue(up.path.size <= BroadcastGestureController.MAX_DRAG_POINTS)
        assertEquals(0.05 to 0.05, up.path.first())
        assertEquals(0.9 to 0.9, up.path.last())
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val inputs = h.inputs(id)
            assertEquals(ControlPacketCodec.InputAction.DOWN, inputs.first().action)
            assertEquals(ControlPacketCodec.InputAction.UP, inputs.last().action)
            val moves = inputs.count { it.action == ControlPacketCodec.InputAction.MOVE }
            assertTrue("moves=$moves", moves in 1..BroadcastGestureController.MAX_EVENTS_PER_WINDOW)
        }
    }

    @Test
    fun `cancel active drag sends cancel to all and clears pointer mirror - FR24`() {
        val h = harness(2)
        h.masterSlaveGroup(2)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        h.clearSent()
        gestures.pointerDown("dev-1", sample(50.0, 50.0, 6_000L))
        gestures.pointerMove("dev-1", sample(80.0, 50.0, 6_050L))
        assertTrue(gestures.isGestureActive)
        assertNotNull(gestures.activeMirror)
        assertTrue(gestures.cancelActive())
        assertFalse(gestures.isGestureActive)
        assertNull(gestures.activeMirror)
        assertFalse(gestures.cancelActive())
        for (id in listOf("dev-1", "dev-2")) {
            val inputs = h.inputs(id)
            assertEquals(ControlPacketCodec.InputAction.DOWN, inputs.first().action)
            assertEquals(ControlPacketCodec.InputAction.CANCEL, inputs.last().action)
        }
        // 取消后没有悬挂 DOWN：再次操作可开启新手势
        val next = gestures.pointerDown("dev-1", sample(10.0, 10.0, 7_000L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, next.outcome)
        gestures.pointerUp("dev-1", sample(10.0, 10.0, 7_040L))
    }

    @Test
    fun `workspace tiles wire pointer gestures mirrors and blocked flash - FR24`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val h = harness(2)
        h.masterSlaveGroup(2)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(h.pool, h.manager)
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(h.pool, gestureController = gestures, onSyncNotice = { notices += it })
            view.setSize(1200, 800)
            view.doLayout()
        }

        fun dispatch(surface: TileVideoSurface, id: Int, x: Int, y: Int) {
            val button = if (id == MouseEvent.MOUSE_PRESSED) MouseEvent.BUTTON1 else MouseEvent.NOBUTTON
            val event = MouseEvent(surface, id, 1_000L, 0, x, y, 1, false, button)
            when (id) {
                MouseEvent.MOUSE_PRESSED -> surface.mouseListeners.forEach { it.mousePressed(event) }
                MouseEvent.MOUSE_RELEASED -> surface.mouseListeners.forEach { it.mouseReleased(event) }
                MouseEvent.MOUSE_DRAGGED -> surface.mouseMotionListeners.forEach { it.mouseDragged(event) }
            }
        }

        SwingUtilities.invokeAndWait {
            val slave = view.tileViews.getValue("dev-2")
            val surface = slave.videoSurface
            surface.setSize(200, 400)
            dispatch(surface, MouseEvent.MOUSE_PRESSED, 100, 100)
            dispatch(surface, MouseEvent.MOUSE_RELEASED, 100, 100)
            assertEquals(BroadcastOutcome.BLOCKED_SLAVE, view.lastGestureResult?.outcome)
            assertEquals(1, slave.blockedFlashCount)
            assertEquals(BroadcastGestureController.MASTER_SLAVE_BLOCKED_MESSAGE, slave.lastBlockedMessage)
            assertTrue(notices.contains(BroadcastGestureController.MASTER_SLAVE_BLOCKED_MESSAGE))

            // 切换全广播后，从控瓦片可作为源拖动：双瓦片显示实时指针镜像，抬手清除
            view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).doClick()
            val source = view.tileViews.getValue("dev-2")
            val target = view.tileViews.getValue("dev-1")
            val srcSurface = source.videoSurface
            srcSurface.setSize(200, 400)
            dispatch(srcSurface, MouseEvent.MOUSE_PRESSED, 60, 80)
            dispatch(srcSurface, MouseEvent.MOUSE_DRAGGED, 90, 80)
            assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, view.lastGestureResult?.outcome)
            assertTrue(source.pointerMirrorLayer.pointerVisible)
            assertTrue(target.pointerMirrorLayer.pointerVisible)
            assertEquals(0.45, source.pointerMirrorLayer.pointerX, 0.001)
            assertEquals(0.45, target.pointerMirrorLayer.pointerX, 0.001)
            dispatch(srcSurface, MouseEvent.MOUSE_RELEASED, 90, 80)
            assertEquals("drag", view.lastGestureResult?.gestureKind)
            assertFalse(source.pointerMirrorLayer.pointerVisible)
            assertFalse(target.pointerMirrorLayer.pointerVisible)
        }
    }
}