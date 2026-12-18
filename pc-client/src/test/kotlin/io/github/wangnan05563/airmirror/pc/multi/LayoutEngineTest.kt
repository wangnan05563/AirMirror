package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutEngineTest {

    private fun terminals(count: Int): List<TerminalEntry> = (1..count).map { i ->
        TerminalEntry(
            deviceId = "dev-$i",
            name = "终端$i",
            host = "192.168.1.$i",
            port = 4000 + i,
            order = i - 1,
        )
    }

    @Test
    fun `grid 2x2 paginates six terminals into four plus two with empty add slots`() {
        val list = terminals(6)
        assertEquals(2, LayoutEngine.pageCount(LayoutMode.GRID_2X2, list.size))

        val first = LayoutEngine.gridPage(LayoutMode.GRID_2X2, list, 0)!!
        assertEquals(4, first.slots.size)
        assertTrue(first.slots.all { it.terminal != null })
        assertEquals(listOf("dev-1", "dev-2", "dev-3", "dev-4"), first.slots.map { it.terminal?.deviceId })
        assertEquals(0, first.pageIndex)
        assertEquals(2, first.pageCount)

        val second = LayoutEngine.gridPage(LayoutMode.GRID_2X2, list, 1)!!
        assertEquals(4, second.slots.size)
        assertEquals(listOf("dev-5", "dev-6"), second.slots.filter { it.terminal != null }.map { it.terminal?.deviceId })
        assertEquals(2, second.slots.count { it.terminal == null })
        assertEquals(listOf(0, 1, 2, 3), second.slots.map { it.indexInPage })

        // 越界页码收敛到最后一页
        val clamped = LayoutEngine.gridPage(LayoutMode.GRID_2X2, list, 99)!!
        assertEquals(1, clamped.pageIndex)
        assertEquals(1, LayoutEngine.pageForTerminal(LayoutMode.GRID_2X2, list, "dev-6"))
        assertEquals(0, LayoutEngine.pageForTerminal(LayoutMode.GRID_2X2, list, "dev-1"))
        assertEquals(0, LayoutEngine.pageForTerminal(LayoutMode.GRID_2X2, list, "missing"))

        assertEquals(setOf("dev-1", "dev-2", "dev-3", "dev-4"), LayoutEngine.visibleTerminalIds(LayoutMode.GRID_2X2, list, 0))
        assertEquals(setOf("dev-5", "dev-6"), LayoutEngine.visibleTerminalIds(LayoutMode.GRID_2X2, list, 1))
    }

    @Test
    fun `grid 3x3 paginates sixteen terminals and keeps nine slots per page`() {
        val list = terminals(16)
        assertEquals(2, LayoutEngine.pageCount(LayoutMode.GRID_3X3, list.size))

        val first = LayoutEngine.gridPage(LayoutMode.GRID_3X3, list, 0)!!
        assertEquals(9, first.slots.size)
        assertTrue(first.slots.all { it.terminal != null })

        val second = LayoutEngine.gridPage(LayoutMode.GRID_3X3, list, 1)!!
        assertEquals(9, second.slots.size)
        assertEquals(7, second.slots.count { it.terminal != null })
        assertEquals(2, second.slots.count { it.terminal == null })
        assertEquals("dev-16", second.slots.last { it.terminal != null }.terminal?.deviceId)
    }

    @Test
    fun `single tab has no grid paging and exposes all tabs`() {
        val list = terminals(6)
        assertEquals(1, LayoutEngine.pageCount(LayoutMode.SINGLE_TAB, list.size))
        assertNull(LayoutEngine.gridPage(LayoutMode.SINGLE_TAB, list, 0))
        assertEquals(list.map { it.deviceId }.toSet(), LayoutEngine.visibleTerminalIds(LayoutMode.SINGLE_TAB, list, 0))
        assertEquals(0, LayoutEngine.pageForTerminal(LayoutMode.SINGLE_TAB, list, "dev-6"))
    }

    @Test
    fun `empty pool still renders one page of add placeholders`() {
        val empty = emptyList<TerminalEntry>()
        assertEquals(1, LayoutEngine.pageCount(LayoutMode.GRID_2X2, 0))
        val page = LayoutEngine.gridPage(LayoutMode.GRID_2X2, empty, 0)!!
        assertEquals(4, page.slots.size)
        assertTrue(page.slots.all { it.terminal == null })
        assertTrue(LayoutEngine.visibleTerminalIds(LayoutMode.GRID_2X2, empty, 0).isEmpty())
    }

    @Test
    fun `narrow window temporarily downgrades 3x3 to 2x2 with notice`() {
        assertEquals(LayoutMode.GRID_2X2, LayoutEngine.effectiveMode(LayoutMode.GRID_3X3, 960))
        assertEquals("窗口较窄，3×3 已临时切换为 2×2", LayoutEngine.narrowWindowNotice(LayoutMode.GRID_3X3, 960))
        assertEquals(LayoutMode.GRID_3X3, LayoutEngine.effectiveMode(LayoutMode.GRID_3X3, 1280))
        assertNull(LayoutEngine.narrowWindowNotice(LayoutMode.GRID_3X3, 1280))
        assertEquals(LayoutMode.GRID_2X2, LayoutEngine.effectiveMode(LayoutMode.GRID_2X2, 960))
        assertNull(LayoutEngine.narrowWindowNotice(LayoutMode.GRID_2X2, 960))
        val page = LayoutEngine.gridPage(LayoutEngine.effectiveMode(LayoutMode.GRID_3X3, 960), terminals(6), 0)
        assertNotNull(page)
        assertEquals(4, page!!.slots.size)
        assertEquals(2, page.pageCount)
    }
}