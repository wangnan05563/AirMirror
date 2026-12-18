package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.JToggleButton
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

/**
 * 多终端工作区视图（FR-06 / FR-14 / AC-02）：
 * - 顶部工具栏在 单屏 Tab / 2×2 / 3×3 之间切换，切换只改设备池布局，不重启会话（AC-02）；
 * - 网格区按当前页渲染瓦片，不足一页的格子显示「＋ 添加终端」；
 * - 底部在 2×2 超过 4 台或 3×3 超过 9 台时显示分页器（◀ 1/2 ▶）；
 * - 翻页只改可见瓦片集合，同步组成员保持不变（FR-14）。
 */
class MultiTerminalWorkspaceView(
    private val pool: TerminalPoolModel,
    private val controller: WorkspaceLayoutController = WorkspaceLayoutController(pool),
    private val onAddTerminal: (slotIndex: Int) -> Unit = {},
    private val onPrimaryAction: (deviceId: String, action: TerminalPrimaryAction) -> Unit = { _, _ -> },
) : JPanel(BorderLayout(0, 8)) {

    val layoutButtons: Map<LayoutMode, JToggleButton>
    val pagerBar: JPanel
    val pagerPrevButton: JButton
    val pagerLabel: JLabel
    val pagerNextButton: JButton

    /** 最近一次渲染的网格槽位（单屏 Tab 模式为空）。 */
    var renderedSlots: List<TileSlot> = emptyList()
        private set

    /** 最近一次渲染的 Tab 标题（仅单屏 Tab 模式）。 */
    var renderedTabTitles: List<String> = emptyList()
        private set

    /** 最近一次渲染产生的空格「＋ 添加终端」按钮。 */
    val emptySlotButtons: MutableList<JButton> = ArrayList()

    /** 最近一次渲染的瓦片覆盖层，按 deviceId 索引，供状态断言与操作回调。 */
    val tileOverlays: MutableMap<String, TerminalStatusOverlay> = LinkedHashMap()

    private val contentPanel = JPanel(BorderLayout())

    private val poolListener: (TerminalPoolEvent) -> Unit = {
        val update = Runnable {
            controller.sync()
            refresh()
        }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)

        val group = ButtonGroup()
        val buttons = LinkedHashMap<LayoutMode, JToggleButton>()
        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        toolbar.add(JLabel("布局"))
        for (mode in LayoutMode.values()) {
            val button = JToggleButton(mode.label).apply {
                name = "layout-${mode.name}"
                isFocusPainted = false
                addActionListener {
                    if (controller.setLayout(mode)) refresh()
                }
            }
            group.add(button)
            toolbar.add(button)
            buttons[mode] = button
        }
        layoutButtons = buttons

        pagerPrevButton = JButton(WorkspaceLayoutController.PAGER_PREV_LABEL).apply {
            name = "pager-prev"
            isFocusPainted = false
            addActionListener { if (controller.prevPage()) refresh() }
        }
        pagerLabel = JLabel("1/1", SwingConstants.CENTER).apply {
            name = "pager-label"
            font = font.deriveFont(Font.BOLD, 12f)
        }
        pagerNextButton = JButton(WorkspaceLayoutController.PAGER_NEXT_LABEL).apply {
            name = "pager-next"
            isFocusPainted = false
            addActionListener { if (controller.nextPage()) refresh() }
        }
        pagerBar = JPanel(FlowLayout(FlowLayout.CENTER, 8, 0)).apply {
            name = "pager-bar"
            add(pagerPrevButton)
            add(pagerLabel)
            add(pagerNextButton)
            isVisible = false
        }

        add(toolbar, BorderLayout.NORTH)
        add(contentPanel, BorderLayout.CENTER)
        add(pagerBar, BorderLayout.SOUTH)

        pool.addListener(poolListener)
        refresh()
    }

    /** 按当前布局与页码重建工具栏选中态、网格/Tab 内容与分页器。 */
    fun refresh() {
        layoutButtons[pool.layout]?.isSelected = true
        contentPanel.removeAll()
        emptySlotButtons.clear()
        tileOverlays.clear()

        val page = controller.currentPage()
        if (page == null) {
            renderedSlots = emptyList()
            val entries = controller.entries
            val tabs = JTabbedPane()
            val titles = entries.map { it.displayName }
            if (entries.isEmpty()) {
                renderedTabTitles = listOf(WorkspaceLayoutController.EMPTY_SLOT_LABEL)
                tabs.addTab(WorkspaceLayoutController.EMPTY_SLOT_LABEL, emptySlotButton(0))
            } else {
                renderedTabTitles = titles
                entries.forEach { entry -> tabs.addTab(entry.displayName, terminalTile(entry)) }
            }
            contentPanel.add(tabs, BorderLayout.CENTER)
        } else {
            renderedTabTitles = emptyList()
            renderedSlots = page.slots
            val grid = JPanel(GridLayout(page.layout.rows, page.layout.columns, 8, 8))
            page.slots.forEach { slot ->
                val entry = slot.terminal
                grid.add(if (entry != null) terminalTile(entry) else emptySlotButton(slot.indexInPage))
            }
            contentPanel.add(grid, BorderLayout.CENTER)
        }

        pagerBar.isVisible = controller.showPager
        pagerLabel.text = controller.pagerLabel
        pagerPrevButton.isEnabled = controller.canGoPrev
        pagerNextButton.isEnabled = controller.canGoNext
        contentPanel.revalidate()
        contentPanel.repaint()
    }

    private fun terminalTile(entry: TerminalEntry): JPanel {
        val tile = JPanel(BorderLayout(0, 4)).apply {
            name = "tile-${entry.deviceId}"
            border = BorderFactory.createLineBorder(Color(0xD1, 0xD5, 0xDB))
        }
        val header = JLabel(entry.displayName).apply {
            font = font.deriveFont(Font.BOLD, 13f)
            border = BorderFactory.createEmptyBorder(6, 8, 0, 8)
        }
        val overlay = TerminalStatusOverlay { action -> onPrimaryAction(entry.deviceId, action) }
        overlay.render(TerminalVisualMapper.resolve(entry, pool.syncEnabled))
        tileOverlays[entry.deviceId] = overlay
        tile.add(header, BorderLayout.NORTH)
        tile.add(overlay, BorderLayout.CENTER)
        return tile
    }

    private fun emptySlotButton(slotIndex: Int): JButton = JButton(WorkspaceLayoutController.EMPTY_SLOT_LABEL).apply {
        name = "empty-slot-$slotIndex"
        isFocusPainted = false
        preferredSize = Dimension(160, 120)
        addActionListener { onAddTerminal(slotIndex) }
        emptySlotButtons += this
    }
}