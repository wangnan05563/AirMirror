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
import javax.swing.JMenuItem
import javax.swing.JPopupMenu
import javax.swing.SwingUtilities

/** FR-26 / AC-07：主从切换主控、失效自动改选与提示、全广播返回修正及手势不迁移。 */
class SyncMasterSwitchTest {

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
    )

    private fun activatedPool(count: Int): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            pool.add(TerminalDescriptor(deviceId = "dev-$i", name = "终端$i", host = "192.168.1.$i", port = 4000 + i))
            pool.transition("dev-$i", TerminalSessionState.CONNECTING)
            pool.transition("dev-$i", TerminalSessionState.READ_ONLY)
            pool.transition("dev-$i", TerminalSessionState.REQUESTING)
            pool.transition("dev-$i", TerminalSessionState.ACTIVE)
        }
        return pool
    }

    private fun syncedPool(count: Int = 3): TerminalPoolModel {
        val pool = activatedPool(count)
        pool.joinSync("dev-1", asMaster = true)
        for (i in 2..count) pool.joinSync("dev-$i")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        return pool
    }

    private fun harness(count: Int = 3): Harness {
        val fresh = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            fresh.add(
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
        val freshTransports = LinkedHashMap<String, FakeTransport>()
        var freshSeq = 0
        val freshManager = TerminalSessionManager(
            pool = fresh,
            transportFactory = { entry -> FakeTransport().also { freshTransports[entry.deviceId] = it } },
            newRequestId = { "req-${++freshSeq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
            nowNs = { 1_000_000_000L },
        )
        freshManager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(freshManager.requestControl(id))
            val request = ControlPacketCodec.decode(freshTransports[id]!!.sent.last())!!
            val allow = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = request.nonce,
                allow = true,
                reason = "ok",
            ).encode()
            assertTrue(freshManager.handleControlPayload(id, allow))
            assertEquals(TerminalSessionState.ACTIVE, fresh.get(id)?.sessionState)
        }
        return Harness(fresh, freshTransports, freshManager)
    }

    private fun Harness.syncedGroup(count: Int = 3) {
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

    private fun sample(px: Double, py: Double, atMs: Long): PointerSample =
        PointerSample.fromContentRect(px, py, 0.0, 0.0, 200.0, 400.0, atMs)

    private fun findMenuItem(menu: JPopupMenu, name: String): JMenuItem? =
        menu.components.filterIsInstance<JMenuItem>().firstOrNull { it.name == name }

    @Test
    fun `slave can be set as master immediately with detailed result and validation - FR26 AC07`() {
        val pool = activatedPool(4)
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        pool.joinSync("dev-3")

        // 同步未开启时虽有角色，但不允许切换主控
        assertEquals(SyncMasterMessages.SYNC_OFF, SyncUiFormatter.setMasterBlockReason(pool, "dev-2"))
        assertFalse(SyncUiFormatter.canSetMaster(pool, "dev-2"))
        val syncOff = pool.setMasterDetailed("dev-2")
        assertTrue(syncOff is SyncMasterSwitchResult.Rejected)
        assertEquals(SyncMasterMessages.SYNC_OFF, (syncOff as SyncMasterSwitchResult.Rejected).reason)
        assertFalse(pool.setMaster("dev-2"))

        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        assertTrue(SyncUiFormatter.canSetMaster(pool, "dev-2"))
        assertFalse(SyncUiFormatter.canSetMaster(pool, "dev-1"))
        assertEquals(SyncMasterMessages.ALREADY_MASTER, SyncUiFormatter.setMasterBlockReason(pool, "dev-1"))
        assertEquals(SyncMasterMessages.NOT_IN_GROUP, SyncUiFormatter.setMasterBlockReason(pool, "dev-4"))

        val events = ArrayList<TerminalPoolEvent>()
        pool.addListener { events += it }
        val result = pool.setMasterDetailed("dev-2")
        assertTrue(result is SyncMasterSwitchResult.Ok)
        result as SyncMasterSwitchResult.Ok
        assertEquals("dev-2", result.master.deviceId)
        assertEquals("dev-1", result.previousMasterId)
        assertEquals("已设 终端2 为主控", result.notice)
        assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-1")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
        assertEquals(3, pool.syncMembers().size)
        assertTrue(events.any { it is TerminalPoolEvent.Updated && it.entry.deviceId == "dev-1" && it.reason == "sync_master_demoted" })
        assertTrue(events.any { it is TerminalPoolEvent.Updated && it.entry.deviceId == "dev-2" && it.reason == "sync_master_set" })
        assertTrue(events.any {
            it is TerminalPoolEvent.Notice && it.eventType == "sync_master_set" && it.message == result.notice
        })

        // 已暂停成员、已是主控均拒绝且带原因
        assertTrue(pool.pauseSync("dev-3"))
        val paused = pool.setMasterDetailed("dev-3")
        assertTrue(paused is SyncMasterSwitchResult.Rejected)
        assertEquals(SyncMasterMessages.PAUSED, (paused as SyncMasterSwitchResult.Rejected).reason)
        assertEquals(SyncMasterMessages.PAUSED, SyncUiFormatter.setMasterBlockReason(pool, "dev-3"))
        assertEquals(SyncMasterMessages.ALREADY_MASTER, pool.setMasterDetailed("dev-2").let {
            (it as SyncMasterSwitchResult.Rejected).reason
        })

        // 全广播模式不提供主控：显式拒绝，兼容入口返回 false
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
        val allBroadcast = pool.setMasterDetailed("dev-1")
        assertTrue(allBroadcast is SyncMasterSwitchResult.Rejected)
        assertEquals(SyncMasterMessages.ALL_BROADCAST, (allBroadcast as SyncMasterSwitchResult.Rejected).reason)
        assertEquals(SyncMasterMessages.ALL_BROADCAST, SyncUiFormatter.setMasterBlockReason(pool, "dev-1"))
        assertFalse(SyncUiFormatter.canSetMaster(pool, "dev-1"))
        assertFalse(pool.setMaster("dev-1"))
        assertNull(pool.syncMembers().firstOrNull { it.syncRole == SyncRole.MASTER })
    }

    @Test
    fun `master offline or auth invalid fails over to first available member with notice - FR26`() {
        val pool = syncedPool(4)
        assertTrue(pool.pauseSync("dev-2"))
        val notices = ArrayList<TerminalPoolEvent.Notice>()
        pool.addListener { if (it is TerminalPoolEvent.Notice) notices += it }

        // 主控离线：跳过已暂停的 dev-2，按排序选首个可广播成员 dev-3
        assertTrue(pool.transition("dev-1", TerminalSessionState.OFFLINE, "network lost"))
        assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-1")!!.syncRole)
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
        assertEquals(SyncRole.MASTER, pool.get("dev-3")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-4")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
        val offlineNotice = notices.lastOrNull { it.eventType == "sync_master_auto" }
        assertNotNull(offlineNotice)
        assertEquals("dev-3", offlineNotice!!.deviceId)
        assertEquals("主控不可用，已自动切换为 终端3", offlineNotice.message)

        // 新主控权限失效：再次自动改选剩余唯一可用成员 dev-4
        notices.clear()
        assertTrue(pool.transition("dev-3", TerminalSessionState.AUTH_INVALID, "accessibility revoked"))
        assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-3")!!.syncRole)
        assertEquals(SyncRole.MASTER, pool.get("dev-4")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertEquals(2, pool.syncMembers().size)
        val authNotice = notices.lastOrNull { it.eventType == "sync_master_auto" }
        assertNotNull(authNotice)
        assertEquals("dev-4", authNotice!!.deviceId)
        assertEquals("主控不可用，已自动切换为 终端4", authNotice.message)
    }

    @Test
    fun `master leaving group or removed triggers ordered auto failover - FR26`() {
        val pool = syncedPool(4)
        val notices = ArrayList<TerminalPoolEvent.Notice>()
        pool.addListener { if (it is TerminalPoolEvent.Notice) notices += it }

        // 主控主动移出同步组
        assertTrue(pool.leaveSync("dev-1"))
        assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-3")!!.syncRole)
        assertEquals("主控不可用，已自动切换为 终端2", notices.last().message)
        assertTrue(pool.syncEnabled)

        // 主控从设备池移除后自动改选下一台
        notices.clear()
        assertNotNull(pool.remove("dev-2"))
        assertEquals(SyncRole.MASTER, pool.get("dev-3")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-4")!!.syncRole)
        assertEquals("主控不可用，已自动切换为 终端3", notices.last().message)
        assertTrue(pool.syncEnabled)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
    }

    @Test
    fun `ongoing gesture keeps original target snapshot while new master takes effect - FR26 AC07`() {
        val h = harness(3)
        h.syncedGroup(3)
        val gestures = BroadcastGestureController(h.pool, h.manager)
        h.clearSent()

        // 原主控开始拖动：越过 8px 阈值建立活动手势
        assertTrue(gestures.pointerDown("dev-1", sample(100.0, 200.0, 1_000L)).outcome == BroadcastOutcome.ACCEPTED_BROADCAST)
        val start = gestures.pointerMove("dev-1", sample(120.0, 200.0, 1_050L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, start.outcome)
        assertEquals(SyncRole.MASTER, start.sourceRole)
        assertEquals(setOf("dev-1", "dev-2", "dev-3"), start.pointerMirror!!.participants.toSet())

        // 拖动中切换主控：立即生效、同步不中断，但进行中的手势仍按原目标快照完成
        val switched = h.pool.setMasterDetailed("dev-2")
        assertTrue(switched is SyncMasterSwitchResult.Ok)
        assertTrue(h.pool.syncEnabled)
        assertTrue(gestures.isGestureActive)
        assertEquals("dev-1", gestures.activeSourceId)
        h.clearSent()

        val move = gestures.pointerMove("dev-1", sample(140.0, 220.0, 1_100L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, move.outcome)
        assertEquals("dev-1", move.sourceId)
        assertEquals(SyncRole.MASTER, move.sourceRole)
        assertEquals(listOf("dev-2", "dev-3"), move.broadcastTargets)
        assertTrue(h.inputs("dev-2").any { it.kind == ControlPacketCodec.InputKind.DRAG && it.action == ControlPacketCodec.InputAction.MOVE })
        assertTrue(h.inputs("dev-3").any { it.kind == ControlPacketCodec.InputKind.DRAG && it.action == ControlPacketCodec.InputAction.MOVE })

        val up = gestures.pointerUp("dev-1", sample(160.0, 240.0, 1_200L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, up.outcome)
        assertEquals("drag", up.gestureKind)
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), up.delivered)
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            assertEquals(ControlPacketCodec.InputAction.UP, h.inputs(id).last().action)
        }
        assertFalse(gestures.isGestureActive)

        // 后续手势按新主控立即生效：原主控被拦截，新主控广播给其余成员
        val blocked = gestures.pointerDown("dev-1", sample(30.0, 30.0, 2_000L))
        assertEquals(BroadcastOutcome.BLOCKED_SLAVE, blocked.outcome)
        h.clearSent()
        val next = gestures.pointerDown("dev-2", sample(30.0, 30.0, 2_100L))
        assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, next.outcome)
        assertEquals(listOf("dev-1", "dev-3"), next.broadcastTargets)
        val nextUp = gestures.pointerUp("dev-2", sample(30.0, 30.0, 2_150L))
        assertEquals(listOf("dev-2", "dev-1", "dev-3"), nextUp.delivered)
        assertTrue(h.pool.syncEnabled)
    }

    @Test
    fun `tile menu switches master immediately and auto failover notice reaches workspace - FR26`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = syncedPool(3)
        val notices = ArrayList<String>()
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool, onSyncNotice = { notices += it })
            view.setSize(1200, 760)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                // 从控菜单提供「设为主控」，主控自身与全广播模式不提供
                val menu = view.buildTileMenu("dev-2")!!
                val item = findMenuItem(menu, "tile-menu-set-master-dev-2")
                assertNotNull(item)
                assertNull(findMenuItem(view.buildTileMenu("dev-1")!!, "tile-menu-set-master-dev-1"))
                item!!.doClick()

                assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
                assertEquals(SyncRole.SLAVE, pool.get("dev-1")!!.syncRole)
                assertTrue(pool.syncEnabled)
                val result = view.lastMasterSwitchResult
                assertTrue(result is SyncMasterSwitchResult.Ok)
                assertEquals("已设 终端2 为主控", view.lastSyncNotice)
                assertEquals(view.lastSyncNotice, view.syncGroupPanel.noticeLabel.text)
                assertTrue(view.syncStatusLabel.text.contains("主控：终端2"))
                assertTrue(notices.contains("已设 终端2 为主控"))

                // 全广播模式不展示「设为主控」
                assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
                assertNull(findMenuItem(view.buildTileMenu("dev-1")!!, "tile-menu-set-master-dev-1"))
                assertTrue(pool.setSyncMode(SyncBroadcastMode.MASTER_SLAVE) is SyncModeSwitchResult.Ok)
                // 全广播切回主从会自动重选主控为排序首个可用成员 dev-1
                assertEquals(SyncRole.MASTER, pool.get("dev-1")!!.syncRole)

                // 主控离线触发的自动改选提示同步到面板、回调与状态条
                notices.clear()
                assertTrue(pool.transition("dev-1", TerminalSessionState.OFFLINE, "network lost"))
                assertEquals(SyncRole.MASTER, pool.get("dev-2")!!.syncRole)
                assertEquals("主控不可用，已自动切换为 终端2", view.lastMasterAutoNotice)
                assertEquals("主控不可用，已自动切换为 终端2", view.lastSyncNotice)
                assertEquals("主控不可用，已自动切换为 终端2", view.syncGroupPanel.noticeLabel.text)
                assertTrue(notices.contains("主控不可用，已自动切换为 终端2"))
                assertTrue(view.syncStatusLabel.text.contains("主控：终端2"))
                assertTrue(pool.syncEnabled)
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }
}