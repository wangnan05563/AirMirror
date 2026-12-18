package io.github.wangnan05563.airmirror.pc.multi

import java.awt.GraphicsEnvironment
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JComponent
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class SingleScreenTabViewTest {

    private fun entry(
        id: String,
        state: TerminalSessionState = TerminalSessionState.DISCONNECTED,
        role: SyncRole = SyncRole.NOT_IN_GROUP,
        name: String = "终端${id.substringAfter("dev-")}",
        alias: String? = null,
    ): TerminalEntry = TerminalEntry(
        deviceId = id,
        name = name,
        host = "192.168.1.10",
        port = 4000,
        alias = alias,
        sessionState = state,
        syncRole = role,
    )

    private fun poolWith(count: Int): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            pool.add(TerminalDescriptor(deviceId = "dev-$i", name = "终端$i", host = "192.168.1.$i", port = 4000 + i))
        }
        return pool
    }

    private fun activate(pool: TerminalPoolModel, deviceId: String) {
        pool.transition(deviceId, TerminalSessionState.CONNECTING)
        pool.transition(deviceId, TerminalSessionState.READ_ONLY)
        pool.transition(deviceId, TerminalSessionState.REQUESTING)
        pool.transition(deviceId, TerminalSessionState.ACTIVE)
    }

    @Test
    fun `tab mapper renders status dot name and role badge only when sync enabled - FR-10`() {
        val entries = listOf(
            entry("dev-1", state = TerminalSessionState.ACTIVE, role = SyncRole.MASTER, alias = "客厅机"),
            entry("dev-2", state = TerminalSessionState.ACTIVE, role = SyncRole.SLAVE),
            entry("dev-3", state = TerminalSessionState.ACTIVE, role = SyncRole.PAUSED),
            entry("dev-4", state = TerminalSessionState.READ_ONLY),
            entry("dev-5", state = TerminalSessionState.OFFLINE),
        )

        // 同步关闭：所有 Tab 都不显示角色徽标，首台默认选中
        val off = SingleScreenTabMapper.resolve(entries, syncEnabled = false, selectedId = null)
        assertEquals(5, off.size)
        assertTrue(off.none { it.roleBadge != null })
        assertTrue(off[0].selected)
        assertTrue(off.drop(1).none { it.selected })
        assertEquals("客厅机", off[0].title)
        assertEquals("● 客厅机", off[0].label)
        assertEquals("●", off[0].statusDot)
        assertEquals(TerminalVisualTone.SUCCESS, off[0].tone)
        assertEquals("可控制", off[0].statusLabel)
        assertEquals(TerminalVisualTone.WARNING, off[3].tone)
        assertEquals("只读（未授权）", off[3].statusLabel)
        assertEquals(TerminalVisualTone.DANGER, off[4].tone)

        // 同步开启：仅主控/已暂停展示角色徽标，从控与未入组不显示
        val on = SingleScreenTabMapper.resolve(entries, syncEnabled = true, selectedId = "dev-3")
        assertEquals("主控", on[0].roleBadge)
        assertNull(on[1].roleBadge)
        assertEquals("已暂停同步", on[2].roleBadge)
        assertNull(on[3].roleBadge)
        assertNull(on[4].roleBadge)
        assertTrue(on[2].selected)
        assertTrue(on[2].label.contains("已暂停同步"))
        assertFalse(on[0].selected)

        // 选中 ID 失效时回退首台
        val fallback = SingleScreenTabMapper.resolve(entries, syncEnabled = true, selectedId = "missing")
        assertTrue(fallback.first().selected)
    }

    @Test
    fun `controller shortcuts cycle tabs wrap and direct digits 1 to 9 - AC-03`() {
        val pool = poolWith(3)
        val controller = WorkspaceLayoutController(pool)
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))

        // 未选中时首台视为当前大画面
        assertNull(pool.selectedDeviceId)
        assertEquals("dev-1", controller.focusedDeviceId())

        // Ctrl+Tab 顺序切换并循环
        assertTrue(controller.selectNextTab())
        assertEquals("dev-2", pool.selectedDeviceId)
        assertTrue(controller.selectNextTab())
        assertEquals("dev-3", pool.selectedDeviceId)
        assertTrue(controller.selectNextTab())
        assertEquals("dev-1", pool.selectedDeviceId)

        // Ctrl+Shift+Tab 反向切换并循环
        assertTrue(controller.selectPreviousTab())
        assertEquals("dev-3", pool.selectedDeviceId)
        assertTrue(controller.selectPreviousTab())
        assertEquals("dev-2", pool.selectedDeviceId)

        // Ctrl+1…9 直达；越界或非 1..9 不改变选中
        assertTrue(controller.selectTabNumber(1))
        assertEquals("dev-1", pool.selectedDeviceId)
        assertTrue(controller.selectTabNumber(3))
        assertEquals("dev-3", pool.selectedDeviceId)
        assertFalse(controller.selectTabNumber(4))
        assertFalse(controller.selectTabNumber(9))
        assertFalse(controller.selectTabNumber(0))
        assertEquals("dev-3", pool.selectedDeviceId)

        // 空池与单台边界
        val single = poolWith(1)
        val singleController = WorkspaceLayoutController(single)
        singleController.setLayout(LayoutMode.SINGLE_TAB)
        assertFalse(singleController.selectNextTab())
        assertFalse(singleController.selectPreviousTab())
        assertTrue(singleController.selectTabNumber(1))
        assertFalse(singleController.selectTabNumber(2))
        val empty = TerminalPoolModel(prefsFile = null)
        val emptyController = WorkspaceLayoutController(empty)
        emptyController.setLayout(LayoutMode.SINGLE_TAB)
        assertNull(emptyController.focusedDeviceId())
        assertFalse(emptyController.selectNextTab())
        assertFalse(emptyController.selectPreviousTab())
        assertFalse(emptyController.selectTabIndex(0))

        // 快捷键解析：必须带 Ctrl；Alt 不消费；Shift+数字不直达
        assertEquals(SingleScreenTabShortcut.Next, SingleScreenTabShortcuts.resolve(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK))
        assertEquals(
            SingleScreenTabShortcut.Previous,
            SingleScreenTabShortcuts.resolve(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK),
        )
        assertEquals(SingleScreenTabShortcut.Direct(5), SingleScreenTabShortcuts.resolve(KeyEvent.VK_5, InputEvent.CTRL_DOWN_MASK))
        assertEquals(SingleScreenTabShortcut.Direct(9), SingleScreenTabShortcuts.resolve(KeyEvent.VK_NUMPAD9, InputEvent.CTRL_DOWN_MASK))
        assertNull(SingleScreenTabShortcuts.resolve(KeyEvent.VK_TAB, 0))
        assertNull(SingleScreenTabShortcuts.resolve(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK or InputEvent.ALT_DOWN_MASK))
        assertNull(SingleScreenTabShortcuts.resolve(KeyEvent.VK_5, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK))
        assertNull(SingleScreenTabShortcuts.resolve(KeyEvent.VK_0, InputEvent.CTRL_DOWN_MASK))
    }

    @Test
    fun `single screen tab view renders tabs switches by click and shortcuts and updates badges - FR-10 AC-03`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = poolWith(3)
        val controller = WorkspaceLayoutController(pool)
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool, controller)
            view.setSize(1100, 720)
            view.doLayout()
        }
        val tabs = view.singleTabView
        try {
            SwingUtilities.invokeAndWait {
                assertEquals(listOf("终端1", "终端2", "终端3"), view.renderedTabTitles)
                assertEquals(3, tabs.tabButtons.size)
                assertEquals(1, view.tileViews.size)
                assertNotNull(view.tileViews["dev-1"])
                // Tab 结构：状态点 + 名称；同步关闭时无角色徽标
                assertEquals("●", tabs.tabButtons[0].dotLabel.text)
                assertEquals("终端1", tabs.tabButtons[0].nameLabel.text)
                assertFalse(tabs.tabButtons[0].badgeLabel.isVisible)
                assertTrue(tabs.tabButtons[0].isSelected)
                assertEquals("● 终端1", view.renderedTabLabels[0])

                // 点击第二个 Tab：选中切换，主画面切到 dev-2
                tabs.tabButtons[1].doClick()
                assertEquals("dev-2", pool.selectedDeviceId)
                assertNotNull(view.tileViews["dev-2"])
                assertEquals(1, view.tileViews.size)
                assertTrue(tabs.tabButtons[1].isSelected)
                assertFalse(tabs.tabButtons[0].isSelected)

                // Ctrl+Tab / Ctrl+Shift+Tab / Ctrl+1…3 驱动选中与主画面
                assertTrue(tabs.handleShortcut(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK))
                assertEquals("dev-3", pool.selectedDeviceId)
                assertEquals("终端3", view.singleTabView.currentTileView!!.nameLabel.text)
                assertTrue(tabs.handleShortcut(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK))
                assertEquals("dev-2", pool.selectedDeviceId)
                assertTrue(tabs.handleShortcut(KeyEvent.VK_1, InputEvent.CTRL_DOWN_MASK))
                assertEquals("dev-1", pool.selectedDeviceId)
                assertFalse(tabs.handleShortcut(KeyEvent.VK_9, InputEvent.CTRL_DOWN_MASK))
                assertEquals("dev-1", pool.selectedDeviceId)
                // 无效组合键不消费
                assertFalse(tabs.handleShortcut(KeyEvent.VK_TAB, 0))

                // 声明的 InputMap 绑定存在
                val inputMap = tabs.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                assertEquals(
                    "single-tab-next",
                    inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK)),
                )
                assertEquals(
                    "single-tab-direct-3",
                    inputMap.get(KeyStroke.getKeyStroke(KeyEvent.VK_3, InputEvent.CTRL_DOWN_MASK)),
                )

                // 状态变化：未连接 -> 可控制，状态点色调与语义更新
                assertEquals(TerminalVisualTone.NEUTRAL, tabs.renderedItems[0].tone)
                activate(pool, "dev-1")
                val refreshed = view.singleTabView
                assertEquals(TerminalVisualTone.SUCCESS, refreshed.renderedItems[0].tone)
                assertEquals("可控制", refreshed.renderedItems[0].statusLabel)

                // 同步开启：主控/暂停显示角色徽标，从控不显示；关闭同步后徽标消失
                activate(pool, "dev-2")
                activate(pool, "dev-3")
                assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
                assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
                assertTrue(pool.joinSync("dev-3") is SyncMembershipResult.Ok)
                assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
                val synced = view.singleTabView
                assertTrue(synced.tabButtons[0].badgeLabel.isVisible)
                assertEquals("主控", synced.tabButtons[0].badgeLabel.text)
                assertFalse(synced.tabButtons[1].badgeLabel.isVisible)
                assertFalse(synced.tabButtons[2].badgeLabel.isVisible)
                assertTrue(synced.renderedItems[0].label.contains("主控"))
                assertEquals(SingleScreenTabMapper.dotColor(TerminalVisualTone.SUCCESS), synced.tabButtons[0].dotLabel.foreground)

                // 单台暂停同步：角色徽标随状态变化
                pool.pauseSync("dev-2")
                assertEquals("已暂停同步", view.singleTabView.tabButtons[1].badgeLabel.text)
                assertTrue(view.singleTabView.tabButtons[1].badgeLabel.isVisible)

                // 关闭同步：徽标隐藏
                pool.setSyncEnabled(false)
                val closed = view.singleTabView
                assertTrue(closed.renderedItems.none { it.roleBadge != null })
                assertTrue(closed.tabButtons.none { it.badgeLabel.isVisible })

                // 切回网格布局后快捷键不消费
                controller.setLayout(LayoutMode.GRID_2X2)
                assertFalse(tabs.handleShortcut(KeyEvent.VK_TAB, InputEvent.CTRL_DOWN_MASK))
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }

    @Test
    fun `single screen tab empty pool shows add terminal entry`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = TerminalPoolModel(prefsFile = null)
        val controller = WorkspaceLayoutController(pool)
        controller.setLayout(LayoutMode.SINGLE_TAB)
        var addedSlot = -1
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool, controller, onAddTerminal = { addedSlot = it })
            view.doLayout()
            assertEquals(listOf(WorkspaceLayoutController.EMPTY_SLOT_LABEL), view.renderedTabTitles)
            assertEquals(1, view.emptySlotButtons.size)
            assertTrue(view.tileViews.isEmpty())
            view.emptySlotButtons[0].doClick()
            assertEquals(0, addedSlot)
        }
    }
}