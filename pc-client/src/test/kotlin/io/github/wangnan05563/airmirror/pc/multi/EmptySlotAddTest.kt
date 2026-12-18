package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.MdnsDiscovery
import io.github.wangnan05563.airmirror.pc.PairedDeviceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities

/** FR-16 / AC-02：2×2、3×3 空白格显示剩余格位提示，点击打开设备池/发现列表并添加终端。 */
class EmptySlotAddTest {

    private fun poolWith(count: Int): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = null)
        repeat(count) { i ->
            pool.add(TerminalDescriptor(deviceId = "dev-${i + 1}", name = "终端${i + 1}", host = "192.168.1.${i + 1}", port = 4001 + i))
        }
        return pool
    }

    @Test
    fun `empty slot hint follows effective grid layout - FR16`() {
        val pool = poolWith(3)
        var width = 1280
        val controller = WorkspaceLayoutController(pool, windowWidth = { width })
        assertEquals(LayoutMode.GRID_2X2, controller.layout)
        assertEquals("2×2 网格剩余格位", controller.emptySlotHint())
        assertEquals(1, controller.remainingEmptySlots())

        controller.setLayout(LayoutMode.GRID_3X3)
        assertEquals("3×3 网格剩余格位", controller.emptySlotHint())
        assertEquals(6, controller.remainingEmptySlots())

        // 窄窗口下 3×3 实际按 2×2 生效，提示与格位同步为 2×2
        width = 960
        assertEquals("2×2 网格剩余格位", controller.emptySlotHint())
        assertEquals(1, controller.remainingEmptySlots())

        controller.setLayout(LayoutMode.SINGLE_TAB)
        assertNull(controller.emptySlotHint())
        assertEquals(0, controller.remainingEmptySlots())
    }

    @Test
    fun `candidate catalog merges paired and mdns devices and marks existing - FR16`() {
        val existing = poolWith(1).entries()
        val paired = listOf(
            PairedDeviceStore.Device("dev-1", "终端1", "192.168.1.1", 4001, 100),
            PairedDeviceStore.Device("dev-2", "已配对终端", "192.168.1.2", 4002, 200),
        )
        val discovered = listOf(
            MdnsDiscovery.Device("同地址发现", "192.168.1.2", 4002, "fp-dup", 300),
            MdnsDiscovery.Device("发现终端", "192.168.1.3", 4003, "fp-3", 400),
        )
        val candidates = TerminalCandidateCatalog.from(paired, discovered, existing)
        assertEquals(listOf("dev-1", "dev-2", "fp-3"), candidates.map { it.descriptor.deviceId })
        assertEquals("dev-1", candidates[0].existingDeviceId)
        assertFalse(candidates[0].selectable)
        assertTrue(candidates[0].label.contains("已在设备池"))
        assertTrue(candidates[1].selectable)
        assertEquals(TerminalSource.PAIRED, candidates[1].descriptor.source)
        assertEquals(TerminalSource.MDNS, candidates[2].descriptor.source)
    }

    @Test
    fun `workspace view shows remaining slot hints and opens candidate list on click - FR16 AC-02`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = poolWith(6)
        var addedSlot = -1
        lateinit var view: MultiTerminalWorkspaceView
        val candidates = listOf(
            TerminalCandidate(TerminalDescriptor(deviceId = "dev-1", name = "终端1", host = "192.168.1.1", port = 4001, source = TerminalSource.PAIRED), existingDeviceId = "dev-1"),
            TerminalCandidate(TerminalDescriptor(deviceId = "new-1", name = "新发现终端", host = "192.168.1.50", port = 4050, source = TerminalSource.MDNS)),
        )
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(
                pool = pool,
                onAddTerminal = { addedSlot = it },
                deviceCandidateSource = { candidates },
            )
            view.setSize(1100, 720)
            view.doLayout()
        }
        try {
            SwingUtilities.invokeAndWait {
                // 默认 2×2 第 1 页满 4 台：无空格；翻到第 2 页有 2 台 + 2 空格
                assertTrue(view.emptySlotHints.isEmpty())
                view.pagerNextButton.doClick()
                assertEquals(2, view.emptySlotButtons.size)
                assertEquals(2, view.emptySlotHints.size)
                assertEquals(listOf("2×2 网格剩余格位", "2×2 网格剩余格位"), view.emptySlotHints.map { it.text })
                assertEquals(2, view.emptySlotTiles.size)
                assertTrue(view.emptySlotHints.all { it.isVisible || it.parent != null })

                view.emptySlotButtons[0].doClick()
                assertEquals(2, addedSlot)
                val dialog = view.lastAddDialog
                assertNotNull(dialog)
                assertEquals(2, dialog!!.listModel.size())
                // 已在设备池的项不可重复添加，默认选中首个可添加候选
                assertEquals("new-1", dialog.selectedCandidate()!!.descriptor.deviceId)
                assertTrue(dialog.addButton.isEnabled)
                val result = dialog.addSelected()
                assertTrue(result is AddTerminalResult.Added)
                assertEquals("new-1", (result as AddTerminalResult.Added).entry.deviceId)
                assertEquals(7, pool.size())
                assertTrue(dialog.statusLabel.text.contains("已添加"))
                dialog.dispose()

                // 切 3×3：7 台 + 2 个空格，提示同步为 3×3
                view.layoutButtons[LayoutMode.GRID_3X3]!!.doClick()
                assertEquals(2, view.emptySlotHints.size)
                assertEquals(listOf("3×3 网格剩余格位", "3×3 网格剩余格位"), view.emptySlotHints.map { it.text })

                // 切单屏 Tab：不渲染网格空位与提示
                view.layoutButtons[LayoutMode.SINGLE_TAB]!!.doClick()
                assertTrue(view.emptySlotButtons.isEmpty())
                assertTrue(view.emptySlotHints.isEmpty())
                assertTrue(view.emptySlotTiles.isEmpty())
            }
        } finally {
            SwingUtilities.invokeAndWait { view.lastAddDialog?.dispose(); view.removeAll() }
        }
    }
}