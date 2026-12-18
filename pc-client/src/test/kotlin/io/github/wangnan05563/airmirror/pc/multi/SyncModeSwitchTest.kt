package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.JMenuItem
import javax.swing.SwingUtilities

/** FR-23 / AC-04：主从与全广播模式切换、角色徽标及自动改选主控。 */
class SyncModeSwitchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun activatedPool(count: Int = 3): TerminalPoolModel {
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

    @Test
    fun `mode selector requires sync on and two available members - FR23`() {
        val pool = activatedPool(3)
        val off = SyncUiFormatter.modeSelector(pool)
        assertFalse(off.enabled)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, off.mode)
        assertEquals(SyncModeMessages.MODE_DISABLED_SYNC_OFF, off.tooltip)
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Rejected)

        pool.joinSync("dev-1", asMaster = true)
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Rejected)
        pool.joinSync("dev-2")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        val on = SyncUiFormatter.modeSelector(pool)
        assertTrue(on.enabled)
        assertNull(on.tooltip)

        // 仅剩 1 台可用成员（其余暂停）时模式选择器置灰
        assertTrue(pool.pauseSync("dev-2"))
        val one = SyncUiFormatter.modeSelector(pool)
        assertFalse(one.enabled)
        assertEquals(SyncModeMessages.MODE_DISABLED_NEED_TWO, one.tooltip)
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Rejected)
    }

    @Test
    fun `all broadcast removes master concept and switching back auto selects first available master - FR23`() {
        val pool = activatedPool(3)
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        pool.joinSync("dev-3")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)

        // 指定 dev-2 为主控，再切全广播：不再有主控，成员统一为普通可广播成员
        assertTrue(pool.setMaster("dev-2"))
        val events = ArrayList<TerminalPoolEvent>()
        pool.addListener { events += it }
        val toAll = pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST)
        assertTrue(toAll is SyncModeSwitchResult.Ok)
        assertEquals(SyncBroadcastMode.ALL_BROADCAST, pool.syncMode)
        assertTrue(pool.syncEnabled)
        assertTrue(pool.entries().none { it.syncRole == SyncRole.MASTER })
        assertFalse(pool.setMaster("dev-1"))
        assertTrue(events.any { it is TerminalPoolEvent.SyncModeChanged && it.mode == SyncBroadcastMode.ALL_BROADCAST })
        assertEquals(3, pool.syncMembers().size)

        assertEquals("同步中 · 全广播 · 共 3 台", SyncUiFormatter.statusText(pool, pool.syncMode))
        assertFalse(SyncUiFormatter.canSetMaster(pool, "dev-1"))
        val rows = SyncUiFormatter.rows(pool)
        assertEquals("成员", rows.first { it.entry.deviceId == "dev-1" }.roleBadge)
        assertEquals("成员", rows.first { it.entry.deviceId == "dev-3" }.roleBadge)

        // 全广播模式下暂停 dev-1；切回主从：跳过已暂停成员，自动改选排序下首个可用成员 dev-2
        assertTrue(pool.pauseSync("dev-1"))
        assertEquals("已暂停同步", SyncUiFormatter.rows(pool).first { it.entry.deviceId == "dev-1" }.roleBadge)
        assertNull(pool.syncMembers().firstOrNull { it.syncRole == SyncRole.MASTER })

        val back = pool.setSyncMode(SyncBroadcastMode.MASTER_SLAVE)
        assertTrue(back is SyncModeSwitchResult.Ok)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
        assertEquals(
            "${SyncModeMessages.MASTER_AUTO_PREFIX}终端2",
            (back as SyncModeSwitchResult.Ok).autoMasterNotice,
        )
        assertEquals(SyncRole.MASTER, pool.get("dev-2")?.syncRole)
        assertEquals(SyncRole.PAUSED, pool.get("dev-1")?.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-3")?.syncRole)
        assertTrue(pool.syncEnabled)
        assertTrue(events.any { it is TerminalPoolEvent.Notice && it.eventType == "sync_master_auto" })
        assertTrue(SyncUiFormatter.canSetMaster(pool, "dev-3"))
        assertEquals("主控", SyncUiFormatter.rows(pool).first { it.entry.deviceId == "dev-2" }.roleBadge)
        assertEquals("从控", SyncUiFormatter.rows(pool).first { it.entry.deviceId == "dev-3" }.roleBadge)

        // FR-28：停止同步保留当前模式（不再强行重置主从）与同步组，并清空暂停标记
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
        assertTrue(pool.setSyncEnabled(false) is SyncToggleResult.Ok)
        assertEquals(SyncBroadcastMode.ALL_BROADCAST, pool.syncMode)
        assertEquals(3, pool.syncMembers().size)
        assertTrue(pool.syncMembers().none { it.syncRole == SyncRole.PAUSED })
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        assertEquals(SyncBroadcastMode.ALL_BROADCAST, pool.syncMode)
    }

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }
        override fun close() = Unit
    }

    @Test
    fun `tab sync controller follows pool mode and switchback restores master-slave routing - FR23`() {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "terminals.json").toPath(), nowMs = { 1_000L })
        repeat(4) { i ->
            pool.add(
                TerminalDescriptor(
                    deviceId = "dev-${i + 1}",
                    name = "终端${i + 1}",
                    host = "192.168.1.${i + 1}",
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
        )
        manager.connectAll()
        for (i in 1..4) {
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
        }
        assertTrue(pool.setLayout(LayoutMode.SINGLE_TAB))
        for (i in 1..3) assertTrue(pool.joinSync("dev-$i", asMaster = i == 1) is SyncMembershipResult.Ok)
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        val controller = TabSyncController(pool, manager)
        val layout = WorkspaceLayoutController(pool)
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)

        // 全广播：当前 Tab dev-2（原从控）可作事件源，广播给其余可用成员
        assertTrue(layout.selectTab("dev-2"))
        val allResult = controller.tap(0.3, 0.4, 10L)
        assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, allResult.outcome)
        assertEquals(SyncBroadcastMode.ALL_BROADCAST, allResult.mode)
        assertEquals(listOf("dev-1", "dev-3"), allResult.delivered)

        // 切回主从：dev-1 自动成为主控；dev-2 变回从控并被拦截
        assertTrue(pool.setSyncMode(SyncBroadcastMode.MASTER_SLAVE) is SyncModeSwitchResult.Ok)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        val blocked = controller.tap(0.4, 0.4, 20L)
        assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, blocked.outcome)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, blocked.mode)
        assertTrue(layout.selectTab("dev-1"))
        val masterResult = controller.tap(0.5, 0.5, 30L)
        assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, masterResult.outcome)
        assertEquals(listOf("dev-2", "dev-3"), masterResult.delivered)
    }

    @Test
    fun `workspace view mode selector and tile menu honor mode availability - FR23`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = activatedPool(2)
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool)
            view.setSize(1200, 760)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                assertFalse(view.syncModeButtons.getValue(SyncBroadcastMode.MASTER_SLAVE).isEnabled)
                assertFalse(view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).isEnabled)
                assertEquals(SyncModeMessages.MODE_DISABLED_SYNC_OFF, view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).toolTipText)
                assertTrue(view.syncModeButtons.getValue(SyncBroadcastMode.MASTER_SLAVE).isSelected)

                view.syncToggleButton.doClick()
                assertTrue(pool.syncEnabled)
                assertTrue(view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).isEnabled)
                // 主从模式下从控瓦片菜单提供「设为主控」
                val masterMenu = view.buildTileMenu("dev-2")
                assertNotNull(masterMenu)
                assertTrue((masterMenu!!.components.filterIsInstance<JMenuItem>()).any { it.name == "tile-menu-set-master-dev-2" })

                view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).doClick()
                assertEquals(SyncBroadcastMode.ALL_BROADCAST, pool.syncMode)
                assertTrue(view.syncModeButtons.getValue(SyncBroadcastMode.ALL_BROADCAST).isSelected)
                assertEquals("同步中 · 全广播 · 共 2 台", view.syncStatusLabel.text)
                assertTrue(view.syncGroupPanel.rowsModel.all { it.roleBadge == "成员" })
                // 全广播模式不提供「设为主控」
                val allMenu = view.buildTileMenu("dev-1")
                assertNotNull(allMenu)
                assertFalse((allMenu!!.components.filterIsInstance<JMenuItem>()).any { it.name?.startsWith("tile-menu-set-master") == true })

                // 切回主从：仍可用且状态条恢复主控信息
                view.syncModeButtons.getValue(SyncBroadcastMode.MASTER_SLAVE).doClick()
                assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
                assertTrue(view.syncStatusLabel.text.contains("主控：终端1"))
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }
}