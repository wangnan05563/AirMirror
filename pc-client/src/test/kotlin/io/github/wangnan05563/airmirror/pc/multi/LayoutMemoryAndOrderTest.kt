package io.github.wangnan05563.airmirror.pc.multi

import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutMemoryAndOrderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun prefsFile(): File = File(tmp.root, "terminals.json")

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
    )

    private fun pool(file: File = prefsFile()): TerminalPoolModel =
        TerminalPoolModel(prefsFile = file.toPath(), nowMs = { 1_000L })

    @Test
    fun `fresh prefs default 2x2 and all layout choices restore on next start - FR-13`() {
        val file = prefsFile()
        val first = pool(file)
        assertEquals("生产首次默认 2×2", LayoutMode.GRID_2X2, first.layout)
        for (i in 1..5) first.add(desc(i))
        val controller = WorkspaceLayoutController(first)
        assertEquals(2, controller.pageCount)

        assertTrue(controller.setLayout(LayoutMode.GRID_3X3))
        val second = pool(file)
        assertEquals("重启恢复 3×3", LayoutMode.GRID_3X3, second.layout)
        for (i in 1..5) second.add(desc(i))
        assertEquals(1, WorkspaceLayoutController(second).pageCount)

        assertTrue(second.setLayout(LayoutMode.SINGLE_TAB))
        val third = pool(file)
        assertEquals("重启恢复单屏 Tab", LayoutMode.SINGLE_TAB, third.layout)
        for (i in 1..5) third.add(desc(i))
        assertEquals(5, third.entries().size)
    }

    @Test
    fun `corrupt prefs fall back to 2x2 without breaking startup - FR-13`() {
        val file = prefsFile()
        file.writeText("{broken-json")
        val restored = pool(file)
        assertEquals(LayoutMode.GRID_2X2, restored.layout)
        assertTrue(restored.entries().isEmpty())
    }

    @Test
    fun `controller moves tiles and auto arrange compacts order across restart - FR-15`() {
        val file = prefsFile()
        val first = pool(file)
        for (i in 1..6) first.add(desc(i))
        val controller = WorkspaceLayoutController(first)

        assertTrue(controller.moveTerminalDown("dev-1"))
        assertEquals(listOf("dev-2", "dev-1", "dev-3", "dev-4", "dev-5", "dev-6"), first.entries().map { it.deviceId })
        assertEquals(listOf("dev-2", "dev-1", "dev-3", "dev-4"), controller.currentPage()!!.slots.mapNotNull { it.terminal?.deviceId })
        assertTrue(controller.nextPage())
        assertEquals(listOf("dev-5", "dev-6"), controller.currentPage()!!.slots.mapNotNull { it.terminal?.deviceId })

        assertTrue(controller.moveTerminalUp("dev-5"))
        assertEquals(listOf("dev-2", "dev-1", "dev-3", "dev-5", "dev-4", "dev-6"), first.entries().map { it.deviceId })
        assertFalse(controller.moveTerminalUp("dev-2"))
        assertFalse(controller.moveTerminalDown("dev-6"))

        // 移除中间项制造空洞，再自动排列：按当前顺序紧凑填充格位并持久化
        first.remove("dev-1")
        assertTrue(controller.autoArrange())
        assertEquals(listOf("dev-2", "dev-3", "dev-5", "dev-4", "dev-6"), first.entries().map { it.deviceId })
        assertEquals(listOf(0, 1, 2, 3, 4), first.entries().map { it.order })
        assertFalse("已紧凑时再次自动排列幂等", controller.autoArrange())

        // 重启后布局与排序都恢复
        assertTrue(controller.setLayout(LayoutMode.GRID_3X3))
        val second = pool(file)
        assertEquals(LayoutMode.GRID_3X3, second.layout)
        for (i in 1..6) second.add(desc(i))
        val restored = second.entries()
        assertEquals(listOf("dev-2", "dev-3", "dev-5", "dev-4", "dev-6", "dev-1"), restored.map { it.deviceId })
        assertEquals(5, restored.last().order)
    }

    @Test
    fun `auto arrange fills current page slots in order - FR-15`() {
        val p = pool(File(tmp.root, "no-prefs.json"))
        for (i in 1..6) p.add(desc(i))
        // 移除第 2 台后自动排列：剩余 5 台按顺序紧凑填充为第一页 4 台 + 第二页 1 台
        p.remove("dev-2")
        assertTrue(p.autoArrange())
        val c = WorkspaceLayoutController(p)
        assertEquals(2, c.pageCount)
        assertEquals(listOf("dev-1", "dev-3", "dev-4", "dev-5"), c.currentPage()!!.slots.mapNotNull { it.terminal?.deviceId })
        assertTrue(c.nextPage())
        val secondPage = c.currentPage()!!
        assertEquals(listOf("dev-6"), secondPage.slots.mapNotNull { it.terminal?.deviceId })
        assertEquals(3, secondPage.slots.count { it.terminal == null })
    }

    @Test
    fun `workspace view exposes auto arrange and tile reorder menu - FR-15`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val p = pool(File(tmp.root, "ui-prefs.json"))
        for (i in 1..5) p.add(desc(i))
        lateinit var view: MultiTerminalWorkspaceView
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(p)
            view.setSize(1100, 720)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                assertEquals("自动排列", view.autoArrangeButton.text)
                val menu = view.buildTileMenu("dev-3")
                assertNotNull(menu)
                val items = menu!!.components.filterIsInstance<javax.swing.JMenuItem>().associateBy { it.name }
                val down = items.getValue("tile-menu-down-dev-3")
                assertEquals("下移", down.text)
                assertTrue(down.isEnabled)
                down.doClick()
                assertEquals(listOf("dev-1", "dev-2", "dev-4", "dev-3", "dev-5"), p.entries().map { it.deviceId })
                val auto = items.getValue("tile-menu-auto-arrange-dev-3")
                assertEquals("自动排列", auto.text)
                auto.doClick()
                assertEquals(listOf("dev-1", "dev-2", "dev-4", "dev-3", "dev-5"), p.entries().map { it.deviceId })
                assertEquals(5, p.entries().size)
                assertEquals(4, view.tileViews.size)
            }
        } finally {
            SwingUtilities.invokeAndWait { view.removeAll() }
        }
    }
}