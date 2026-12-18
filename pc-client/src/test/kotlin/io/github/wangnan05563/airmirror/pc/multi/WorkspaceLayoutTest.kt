package io.github.wangnan05563.airmirror.pc.multi

import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class WorkspaceLayoutTest {

    private fun poolWith(count: Int): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            pool.add(
                TerminalDescriptor(
                    deviceId = "dev-$i",
                    name = "终端$i",
                    host = "192.168.1.$i",
                    port = 4000 + i,
                ),
            )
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
    fun `layout switch changes grid immediately without touching sessions - AC-02`() {
        val pool = poolWith(6)
        val controller = WorkspaceLayoutController(pool)
        val before = pool.entries()

        // 默认 2×2：6 台分 2 页，每页 4 格
        assertEquals(LayoutMode.GRID_2X2, controller.layout)
        assertEquals(2, controller.pageCount)
        val first = controller.currentPage()!!
        assertEquals(4, first.slots.size)
        assertEquals(2, first.pageCount)

        // 切 3×3：立即生效，6 台一页 9 格
        assertTrue(controller.setLayout(LayoutMode.GRID_3X3))
        assertEquals(LayoutMode.GRID_3X3, pool.layout)
        assertEquals(1, controller.pageCount)
        val grid3 = controller.currentPage()!!
        assertEquals(9, grid3.slots.size)
        assertEquals(6, grid3.slots.count { it.terminal != null })
        assertEquals(3, grid3.slots.count { it.terminal == null })
        assertFalse(controller.showPager)

        // 切单屏 Tab：不分页，全部终端可见
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
        assertEquals(1, controller.pageCount)
        assertEquals(null, controller.currentPage())
        assertEquals(6, controller.visibleTerminalIds().size)

        // 布局切换不改变任何终端条目（会话/授权/同步状态原样保留）
        assertEquals(before, pool.entries())
        // 重复设置同布局返回 false，不产生额外事件
        assertFalse(controller.setLayout(LayoutMode.SINGLE_TAB))
    }

    @Test
    fun `pager appears only on overflow and prev next clamp at ends`() {
        val exactlyFour = poolWith(4)
        val c4 = WorkspaceLayoutController(exactlyFour)
        assertEquals(1, c4.pageCount)
        assertFalse(c4.showPager)
        assertFalse(c4.canGoPrev)
        assertFalse(c4.canGoNext)
        assertFalse(c4.nextPage())

        val five = poolWith(5)
        val c5 = WorkspaceLayoutController(five)
        assertEquals(2, c5.pageCount)
        assertTrue(c5.showPager)
        assertEquals("1/2", c5.pagerLabel)
        assertFalse(c5.canGoPrev)
        assertTrue(c5.canGoNext)
        assertFalse(c5.prevPage())

        assertTrue(c5.nextPage())
        assertEquals(1, c5.pageIndex)
        assertEquals("2/2", c5.pagerLabel)
        assertTrue(c5.canGoPrev)
        assertFalse(c5.canGoNext)
        assertFalse(c5.nextPage())
        assertEquals(setOf("dev-5"), c5.visibleTerminalIds())

        assertTrue(c5.prevPage())
        assertEquals(0, c5.pageIndex)
        assertEquals(setOf("dev-1", "dev-2", "dev-3", "dev-4"), c5.visibleTerminalIds())
        assertTrue(c5.goToPage(1))
        assertFalse(c5.goToPage(99))
        assertEquals(1, c5.pageIndex)
    }

    @Test
    fun `3x3 pager covers 16 terminals and hidden page still syncs - FR-14`() {
        val pool = poolWith(16)
        val controller = WorkspaceLayoutController(pool)
        controller.setLayout(LayoutMode.GRID_3X3)
        assertEquals(2, controller.pageCount)
        assertTrue(controller.showPager)
        assertEquals("1/2", controller.pagerLabel)

        for (i in 1..9) activate(pool, "dev-$i")
        pool.joinSync("dev-1", asMaster = true)
        for (i in 2..9) pool.joinSync("dev-$i")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)
        assertEquals(9, pool.syncMembers().size)

        // 翻到第二页（dev-10..16 未授权），同步组成员与开关保持不变
        assertTrue(controller.nextPage())
        assertEquals("2/2", controller.pagerLabel)
        assertEquals(setOf("dev-10", "dev-11", "dev-12", "dev-13", "dev-14", "dev-15", "dev-16"), controller.visibleTerminalIds())
        assertEquals(9, pool.syncMembers().size)
        assertTrue(pool.syncEnabled)
        // 第二页 9 格中 7 台 + 2 个空占位
        val page = controller.currentPage()!!
        assertEquals(2, page.slots.count { it.terminal == null })

        // 切 2×2 后 16 台分 4 页，页码收敛回合法范围
        controller.setLayout(LayoutMode.GRID_2X2)
        assertEquals(4, controller.pageCount)
        assertEquals(1, controller.pageIndex)
        assertEquals("2/4", controller.pagerLabel)
        assertEquals(9, pool.syncMembers().size)
    }

    @Test
    fun `removing terminal clamps page and empty slots use add label`() {
        val pool = poolWith(6)
        val controller = WorkspaceLayoutController(pool)
        assertTrue(controller.nextPage())
        assertEquals(1, controller.pageIndex)

        // 移除第二页两台后总页数回到 1，页码收敛
        pool.remove("dev-5")
        pool.remove("dev-6")
        controller.sync()
        assertEquals(0, controller.pageIndex)
        assertEquals(1, controller.pageCount)
        assertFalse(controller.showPager)
        val page = controller.currentPage()!!
        assertEquals(4, page.slots.size)
        assertEquals(4, page.slots.count { it.terminal != null })

        val empty = TerminalPoolModel(prefsFile = null)
        val emptyController = WorkspaceLayoutController(empty)
        val emptyPage = emptyController.currentPage()!!
        assertEquals(4, emptyPage.slots.size)
        assertTrue(emptyPage.slots.all { it.terminal == null })
        assertEquals("＋ 添加终端", WorkspaceLayoutController.EMPTY_SLOT_LABEL)
        assertEquals("◀", WorkspaceLayoutController.PAGER_PREV_LABEL)
        assertEquals("▶", WorkspaceLayoutController.PAGER_NEXT_LABEL)
    }

    @Test
    fun `revealTerminal jumps to owning page and narrow window downgrades 3x3`() {
        val pool = poolWith(6)
        var width = 1280
        val controller = WorkspaceLayoutController(pool, windowWidth = { width })
        controller.setLayout(LayoutMode.GRID_3X3)
        assertEquals(1, controller.pageCount)

        // 窄窗口下 3×3 临时按 2×2 生效并分页
        width = 960
        assertEquals(LayoutMode.GRID_2X2, controller.effectiveLayout)
        assertEquals(2, controller.pageCount)
        assertEquals(1, controller.revealTerminal("dev-6"))
        assertEquals("2/2", controller.pagerLabel)

        // 宽度恢复后回到 3×3，页码收敛
        width = 1280
        controller.sync()
        assertEquals(LayoutMode.GRID_3X3, controller.effectiveLayout)
        assertEquals(0, controller.pageIndex)
        assertEquals(1, controller.pageCount)
    }

    @Test
    fun `workspace view renders toolbar pager and empty add slots - AC-02`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = poolWith(6)
        var addedSlot = -1
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool, onAddTerminal = { addedSlot = it })
            view.setSize(1100, 720)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                assertEquals(listOf("单屏 Tab", "2×2", "3×3"), view.layoutButtons.values.map { it.text })
                assertTrue(view.layoutButtons[LayoutMode.GRID_2X2]!!.isSelected)
                // 默认 2×2，6 台 -> 2 页，显示分页器 ◀ 1/2 ▶
                assertTrue(view.pagerBar.isVisible)
                assertEquals("1/2", view.pagerLabel.text)
                assertFalse(view.pagerPrevButton.isEnabled)
                assertTrue(view.pagerNextButton.isEnabled)
                assertEquals(listOf("dev-1", "dev-2", "dev-3", "dev-4"), view.renderedSlots.mapNotNull { it.terminal?.deviceId })
                assertEquals(4, view.tileOverlays.size)
                assertTrue(view.emptySlotButtons.isEmpty())

                // 翻到第 2 页：2 台 + 2 个「＋ 添加终端」空格
                view.pagerNextButton.doClick()
                assertEquals("2/2", view.pagerLabel.text)
                assertFalse(view.pagerNextButton.isEnabled)
                assertEquals(listOf("dev-5", "dev-6"), view.renderedSlots.mapNotNull { it.terminal?.deviceId })
                assertEquals(2, view.emptySlotButtons.size)
                assertTrue(view.emptySlotButtons.all { it.text == "＋ 添加终端" })
                view.emptySlotButtons[1].doClick()
                assertEquals(3, addedSlot)

                // 切 3×3：即时生效，6 台一页 + 3 个空占位，分页器隐藏
                view.layoutButtons[LayoutMode.GRID_3X3]!!.doClick()
                assertEquals(LayoutMode.GRID_3X3, pool.layout)
                assertFalse(view.pagerBar.isVisible)
                assertEquals(9, view.renderedSlots.size)
                assertEquals(3, view.emptySlotButtons.size)
                assertEquals(6, view.tileOverlays.size)

                // 切单屏 Tab：6 个 Tab，分页器隐藏，仍 6 台
                view.layoutButtons[LayoutMode.SINGLE_TAB]!!.doClick()
                assertEquals(LayoutMode.SINGLE_TAB, pool.layout)
                assertEquals(6, view.renderedTabTitles.size)
                assertFalse(view.pagerBar.isVisible)
                assertEquals(6, pool.size())
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }

    @Test
    fun `workspace view shows empty pool with add button and overlay updates on state change`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = TerminalPoolModel(prefsFile = null)
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool)
        }
        SwingUtilities.invokeAndWait {
            assertEquals(4, view.emptySlotButtons.size)
            assertTrue(view.emptySlotButtons.all { it.text == "＋ 添加终端" })
            assertTrue(view.renderedSlots.all { it.terminal == null })
        }
        pool.add(TerminalDescriptor(deviceId = "dev-1", name = "终端1", host = "192.168.1.1", port = 4001))
        SwingUtilities.invokeAndWait {
            assertNotNull(view.tileOverlays["dev-1"])
            assertTrue(view.renderedSlots.any { it.terminal?.deviceId == "dev-1" })
            assertEquals(3, view.emptySlotButtons.size)
        }
    }
}