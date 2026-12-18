package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities

/** FR-22 / AC-04：同步组勾选、同步操作开关禁用原因与同步状态条。 */
class SyncGroupSwitchTest {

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

    private fun terminal(id: String, role: SyncRole = SyncRole.SLAVE): TerminalEntry =
        TerminalEntry(
            deviceId = id,
            name = id,
            host = "192.168.1.9",
            port = 4009,
            sessionState = TerminalSessionState.ACTIVE,
            syncRole = role,
        )

    @Test
    fun `sync switch requires two active group members and reports state - FR22 AC04`() {
        val pool = activatedPool(3)
        pool.add(TerminalDescriptor(deviceId = "ro", name = "只读机", host = "192.168.1.50", port = 4050))
        pool.transition("ro", TerminalSessionState.CONNECTING)
        pool.transition("ro", TerminalSessionState.READ_ONLY)

        val none = SyncUiFormatter.toggleState(pool)
        assertFalse(none.canToggle)
        assertTrue(none.tooltip!!.contains("至少选择 2 台已授权终端"))
        assertEquals("已关闭", none.stateLabel)

        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertFalse(SyncUiFormatter.toggleState(pool).canToggle)

        val rejected = pool.joinSync("ro")
        assertTrue(rejected is SyncMembershipResult.Rejected)
        assertTrue((rejected as SyncMembershipResult.Rejected).reason.contains("只读"))

        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        val ready = SyncUiFormatter.toggleState(pool)
        assertTrue(ready.canToggle)
        assertTrue(ready.enabled.not())

        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        val on = SyncUiFormatter.toggleState(pool)
        assertTrue(on.canToggle)
        assertTrue(on.enabled)
        assertEquals("已开启", on.stateLabel)
        assertEquals(
            "同步中 · 共 2 台 · 主控：终端1 · 主从模式",
            SyncUiFormatter.statusText(pool, SyncBroadcastMode.MASTER_SLAVE),
        )
        assertEquals(
            "同步中 · 全广播 · 共 2 台",
            SyncUiFormatter.statusText(pool, SyncBroadcastMode.ALL_BROADCAST),
        )

        // 暂停计数与仅剩 1 台可广播提示
        assertTrue(pool.pauseSync("dev-2"))
        val pausedText = SyncUiFormatter.statusText(pool, SyncBroadcastMode.MASTER_SLAVE)
        assertTrue(pausedText.contains("已暂停 1 台"))
        assertTrue(pausedText.contains("当前仅 1 台可广播成员，恢复其他成员后恢复同步广播"))
    }

    @Test
    fun `sync group rows expose disabled reasons and hide role badges when sync off - FR22`() {
        val pool = activatedPool(2)
        pool.add(TerminalDescriptor(deviceId = "off", name = "离线机", host = "192.168.1.60", port = 4060))
        pool.add(TerminalDescriptor(deviceId = "ro", name = "只读机", host = "192.168.1.61", port = 4061))
        pool.transition("ro", TerminalSessionState.CONNECTING)
        pool.transition("ro", TerminalSessionState.READ_ONLY)
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")

        val offRows = SyncUiFormatter.rows(pool)
        val masterOff = offRows.first { it.entry.deviceId == "dev-1" }
        assertTrue(masterOff.checked)
        assertNull(masterOff.roleBadge)
        assertFalse(masterOff.roleBadgeVisible)
        assertTrue(masterOff.showAuthLabel)
        assertEquals("已授权", masterOff.authLabel)
        val offRow = offRows.first { it.entry.deviceId == "off" }
        assertFalse(offRow.checkEnabled)
        assertNotNull(offRow.disabledReason)
        assertTrue(offRow.disabledReason!!.contains("仅已授权"))
        val roRow = offRows.first { it.entry.deviceId == "ro" }
        assertFalse(roRow.checkEnabled)
        assertTrue(roRow.disabledReason!!.contains("只读"))

        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        val onRows = SyncUiFormatter.rows(pool)
        val masterOn = onRows.first { it.entry.deviceId == "dev-1" }
        assertEquals("主控", masterOn.roleBadge)
        assertTrue(masterOn.roleBadgeVisible)
        assertFalse(masterOn.showAuthLabel)
        val slaveOn = onRows.first { it.entry.deviceId == "dev-2" }
        assertEquals("从控", slaveOn.roleBadge)
        assertTrue(slaveOn.roleBadgeVisible)
    }

    @Test
    fun `workspace view toggles sync and renders group panel status bar and tile outline - FR22`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = activatedPool(3)
        pool.add(TerminalDescriptor(deviceId = "readonly", name = "只读机", host = "192.168.1.70", port = 4070))
        pool.transition("readonly", TerminalSessionState.CONNECTING)
        pool.transition("readonly", TerminalSessionState.READ_ONLY)
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool)
            view.setSize(1200, 760)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                assertEquals("同步操作", view.syncToggleButton.text)
                assertEquals("已关闭", view.syncStateLabel.text)
                assertFalse(view.syncToggleButton.isEnabled)
                assertTrue(view.syncToggleButton.toolTipText.contains("至少选择 2 台已授权终端"))
                assertFalse(view.syncStatusBar.isVisible)
                assertEquals(4, view.syncGroupPanel.checkBoxes.size)
                assertFalse(view.syncGroupPanel.checkBoxes["readonly"]!!.isEnabled)
                assertNotNull(view.syncGroupPanel.checkBoxes["readonly"]!!.toolTipText)

                // 勾选两台已授权终端 -> 同步开关可用
                view.syncGroupPanel.checkBoxes["dev-1"]!!.doClick()
                view.syncGroupPanel.checkBoxes["dev-2"]!!.doClick()
                assertTrue(pool.get("dev-1")!!.syncRole == SyncRole.MASTER)
                assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
                assertTrue(view.syncToggleButton.isEnabled)

                // 开启同步：状态条可见、瓦片出现同步描边与徽标、角色徽标同步显示
                view.syncToggleButton.doClick()
                assertTrue(pool.syncEnabled)
                assertTrue(view.syncToggleButton.isSelected)
                assertEquals("已开启", view.syncStateLabel.text)
                assertTrue(view.syncStatusBar.isVisible)
                assertEquals("同步中 · 共 2 台 · 主控：终端1 · 主从模式", view.syncStatusLabel.text)
                val masterTile = view.tileViews["dev-1"]!!
                val slaveTile = view.tileViews["dev-2"]!!
                assertTrue(masterTile.syncHighlighted)
                assertTrue(slaveTile.syncHighlighted)
                assertEquals("主控", masterTile.roleBadgeLabel.text)
                assertEquals("同步中", masterTile.syncBadgeLabel.text)
                assertEquals("同步中", slaveTile.syncBadgeLabel.text)
                assertEquals("主控", view.syncGroupPanel.rowsModel.first { it.entry.deviceId == "dev-1" }.roleBadge)

                // FR-28 停止同步：状态条/角色徽标隐藏，但控制授权、同步组勾选与当前角色保留，开关可立即重新开启
                view.syncToggleButton.doClick()
                assertFalse(pool.syncEnabled)
                assertFalse(view.syncStatusBar.isVisible)
                assertTrue(view.syncToggleButton.isEnabled)
                assertFalse(view.syncToggleButton.isSelected)
                assertEquals("已关闭", view.syncStateLabel.text)
                val refreshedMaster = view.tileViews["dev-1"]!!
                assertFalse(refreshedMaster.syncHighlighted)
                assertFalse(refreshedMaster.roleBadgeLabel.isVisible)
                assertFalse(refreshedMaster.syncBadgeLabel.isVisible)
                assertEquals(2, pool.syncMembers().size)
                assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
                assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)
                assertTrue(view.syncGroupPanel.checkBoxes["dev-1"]!!.isSelected)
                assertTrue(view.syncGroupPanel.checkBoxes["dev-2"]!!.isSelected)
                assertTrue(pool.get("dev-1")!!.controllable)
                assertTrue(pool.get("dev-2")!!.controllable)
                // 重新开启无需重新勾选组队
                view.syncToggleButton.doClick()
                assertTrue(pool.syncEnabled)
                assertEquals(2, pool.syncMembers().size)
                assertEquals("同步中 · 共 2 台 · 主控：终端1 · 主从模式", view.syncStatusLabel.text)
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }
}