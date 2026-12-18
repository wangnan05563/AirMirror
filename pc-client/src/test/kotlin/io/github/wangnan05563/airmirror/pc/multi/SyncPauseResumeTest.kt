package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.awt.BorderLayout
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import javax.swing.JButton
import javax.swing.JMenuItem
import javax.swing.SwingUtilities

/** FR-25：单台暂停与恢复——规则、恢复校验、侧栏/瓦片菜单/覆盖层与暂停画面降饱和。 */
class SyncPauseResumeTest {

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

    private fun syncedPool(count: Int): TerminalPoolModel {
        val pool = activatedPool(count)
        pool.joinSync("dev-1", asMaster = true)
        for (i in 2..count) pool.joinSync("dev-$i")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        return pool
    }

    private fun findMenuItem(menu: javax.swing.JPopupMenu, name: String): JMenuItem? =
        menu.components.filterIsInstance<JMenuItem>().firstOrNull { it.name == name }

    @Test
    fun `master cannot pause and paused member keeps session position and authorization - FR25`() {
        val pool = syncedPool(4)

        // 主控不可暂停：拒绝且角色不变
        val masterResult = pool.pauseSyncDetailed("dev-1")
        assertTrue(masterResult is SyncPauseResult.Rejected)
        assertEquals(SyncPauseMessages.MASTER_CANNOT_PAUSE, (masterResult as SyncPauseResult.Rejected).reason)
        assertFalse(pool.pauseSync("dev-1"))
        assertEquals(SyncRole.MASTER, pool.get("dev-1")!!.syncRole)

        // 从控暂停：退出广播但保留会话、画面/授权与组内位置
        val paused = pool.pauseSyncDetailed("dev-2")
        assertTrue(paused is SyncPauseResult.Ok)
        val entry = pool.get("dev-2")!!
        assertEquals(SyncRole.PAUSED, entry.syncRole)
        assertEquals(TerminalSessionState.ACTIVE, entry.sessionState)
        assertFalse(entry.security.restricted)
        assertEquals(4, pool.syncMembers().size)
        assertTrue(pool.syncEnabled)
        assertFalse(SyncUiFormatter.canPauseSync(pool, "dev-2"))
        assertEquals(SyncPauseMessages.ALREADY_PAUSED, SyncUiFormatter.pauseBlockReason(pool, "dev-2"))

        // 重复暂停被拒绝；恢复后保留原位置并回到从控
        val again = pool.pauseSyncDetailed("dev-2")
        assertTrue(again is SyncPauseResult.Rejected)
        assertEquals(SyncPauseMessages.ALREADY_PAUSED, (again as SyncPauseResult.Rejected).reason)

        val resumed = pool.resumeSyncDetailed("dev-2")
        assertTrue(resumed is SyncPauseResult.Ok)
        assertTrue((resumed as SyncPauseResult.Ok).resumed)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
        assertEquals(4, pool.syncMembers().size)
        assertTrue(pool.syncEnabled)
    }

    @Test
    fun `last broadcastable member cannot be paused and sync stays on with one member hint - FR25`() {
        val pool = activatedPool(2)
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)

        assertTrue(pool.pauseSync("dev-1"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-1")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
        assertTrue(pool.syncEnabled)

        // 最后一台可广播成员不可暂停
        val rejected = pool.pauseSyncDetailed("dev-2")
        assertTrue(rejected is SyncPauseResult.Rejected)
        assertEquals(SyncPauseMessages.LAST_BROADCASTABLE, (rejected as SyncPauseResult.Rejected).reason)
        assertFalse(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertEquals(2, pool.syncMembers().size)

        val status = SyncUiFormatter.statusText(pool, SyncBroadcastMode.ALL_BROADCAST)
        assertTrue(status.contains("已暂停 1 台"))
        assertTrue(status.contains("当前仅 1 台可广播成员，恢复其他成员后恢复同步广播"))

        // 恢复第一台（全广播模式恢复为普通可广播成员），随后另一台可暂停
        assertTrue(pool.resumeSync("dev-1"))
        assertEquals(SyncRole.SLAVE, pool.get("dev-1")!!.syncRole)
        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
    }

    @Test
    fun `resume rechecks active state and rejects unauthorized member with reauthorize prompt - FR25`() {
        val pool = syncedPool(3)
        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
        // 恢复前校验：暂停期间掉线/权限失效则移出同步组，不能静默恢复
        assertTrue(pool.transition("dev-2", TerminalSessionState.AUTH_INVALID, "accessibility revoked"))
        assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-2")!!.syncRole)
        val result = pool.resumeSyncDetailed("dev-2")
        assertTrue(result is SyncPauseResult.Rejected)
        val reason = (result as SyncPauseResult.Rejected).reason
        assertTrue(reason.contains("重新授权"))
        assertEquals(SyncPauseMessages.RESUME_REQUIRES_CONTROL, reason)
        assertFalse(pool.resumeSync("dev-2"))
        assertFalse(SyncUiFormatter.canResumeSync(pool, "dev-2"))

        // 未暂停的可广播成员恢复被拒绝（不是静默成功）
        val notPaused = pool.resumeSyncDetailed("dev-3")
        assertTrue(notPaused is SyncPauseResult.Rejected)
        assertEquals(SyncPauseMessages.NOT_PAUSED, (notPaused as SyncPauseResult.Rejected).reason)
    }

    @Test
    fun `sync group panel shows pause resume buttons with disabled reasons and notice - FR25`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = syncedPool(3)
        lateinit var panel: SyncGroupPanel
        SwingUtilities.invokeAndWait {
            panel = SyncGroupPanel(pool)
            panel.setSize(320, 300)
        }
        try {
            SwingUtilities.invokeAndWait {
                val masterRow = panel.rowsModel.first { it.entry.deviceId == "dev-1" }
                assertFalse(masterRow.canPause)
                assertEquals(SyncPauseMessages.MASTER_CANNOT_PAUSE, masterRow.pauseDisabledReason)
                val masterButton = panel.pauseButtons["dev-1"]!!
                assertFalse(masterButton.isEnabled)
                assertTrue(masterButton.toolTipText.contains("主控不可暂停"))

                val slaveButton = panel.pauseButtons["dev-2"]!!
                assertTrue(slaveButton.isEnabled)
                assertEquals("暂停", slaveButton.text)
                slaveButton.doClick()
                assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
                assertTrue(panel.noticeLabel.text.contains("已暂停"))

                val pausedRow = panel.rowsModel.first { it.entry.deviceId == "dev-2" }
                assertTrue(pausedRow.canResume)
                val resumeButton = panel.pauseButtons["dev-2"]!!
                assertEquals("恢复", resumeButton.text)
                assertTrue(resumeButton.isEnabled)
                resumeButton.doClick()
                assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
                assertEquals("", panel.noticeLabel.text)
                assertTrue(panel.pauseButtons["dev-2"]!!.text == "暂停")
            }
        } finally {
            SwingUtilities.invokeAndWait { panel.removeAll() }
        }
    }

    @Test
    fun `tile menu overlay and desaturation drive pause and resume - FR25`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = syncedPool(3)
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool)
            view.setSize(1200, 760)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                // 主控不可暂停：覆盖层无暂停操作，菜单项禁用并说明原因
                val masterTile = view.tileViews["dev-1"]!!
                assertEquals(TerminalPrimaryAction.NONE, masterTile.lastContent!!.primaryAction)
                assertFalse(masterTile.videoSurface.isDesaturated)
                val masterMenu = view.buildTileMenu("dev-1")!!
                val masterPause = findMenuItem(masterMenu, "tile-menu-pause-dev-1")
                assertNotNull(masterPause)
                assertFalse(masterPause!!.isEnabled)
                assertEquals(SyncPauseMessages.MASTER_CANNOT_PAUSE, masterPause.toolTipText)

                // 从控：通过瓦片菜单「暂停同步」暂停
                val slaveMenu = view.buildTileMenu("dev-2")!!
                val pauseItem = findMenuItem(slaveMenu, "tile-menu-pause-dev-2")!!
                assertTrue(pauseItem.isEnabled)
                pauseItem.doClick()
                assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
                assertTrue(pool.syncEnabled)
                assertEquals(3, pool.syncMembers().size)

                val pausedTile = view.tileViews["dev-2"]!!
                assertTrue(pausedTile.syncPaused)
                assertTrue(pausedTile.videoSurface.isDesaturated)
                assertTrue(pausedTile.overlay.isVisible)
                assertEquals(TerminalPrimaryAction.RESUME_SYNC, pausedTile.lastContent!!.primaryAction)

                // 暂停画面实际绘制降饱和：纯红帧绘制后 R=G=B
                pausedTile.videoSurface.setSize(120, 90)
                val red = BufferedImage(120, 90, BufferedImage.TYPE_INT_RGB).apply {
                    val g = createGraphics()
                    g.color = Color.RED
                    g.fillRect(0, 0, 120, 90)
                    g.dispose()
                }
                pausedTile.videoSurface.showFrame(red)
                val canvas = BufferedImage(120, 90, BufferedImage.TYPE_INT_RGB)
                val cg = canvas.createGraphics()
                pausedTile.videoSurface.paint(cg)
                cg.dispose()
                val pixel = canvas.getRGB(60, 45)
                val r = (pixel ushr 16) and 0xFF
                val gr = (pixel ushr 8) and 0xFF
                val b = pixel and 0xFF
                assertEquals(r, gr)
                assertEquals(gr, b)
                assertTrue(r in 1..254)

                // 点击覆盖层「恢复同步」恢复广播成员
                val resumeMenu = view.buildTileMenu("dev-2")!!
                val resumeItem = findMenuItem(resumeMenu, "tile-menu-resume-dev-2")
                assertNotNull(resumeItem)
                val actionButton = pausedTile.overlay.components
                    .flatMap { if (it is javax.swing.JPanel) it.components.toList() else listOf(it) }
                    .filterIsInstance<JButton>()
                    .last()
                assertEquals("恢复同步", actionButton.text)
                actionButton.doClick()
                assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
                val restoredTile = view.tileViews["dev-2"]!!
                assertFalse(restoredTile.syncPaused)
                assertFalse(restoredTile.videoSurface.isDesaturated)

                // 全广播模式下最后一台可广播成员：覆盖层无暂停操作，菜单禁用并提示最后一台
                assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
                assertTrue(pool.pauseSync("dev-1"))
                assertTrue(pool.pauseSync("dev-3"))
                assertTrue(pool.syncEnabled)
                assertEquals(3, pool.syncMembers().size)
                val lastTile = view.tileViews["dev-2"]!!
                assertEquals(TerminalPrimaryAction.NONE, lastTile.lastContent!!.primaryAction)
                val lastMenuPause = findMenuItem(view.buildTileMenu("dev-2")!!, "tile-menu-pause-dev-2")!!
                assertFalse(lastMenuPause.isEnabled)
                assertEquals(SyncPauseMessages.LAST_BROADCASTABLE, lastMenuPause.toolTipText)
                assertTrue(view.syncStatusLabel.text.contains("当前仅 1 台可广播成员"))
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }
}