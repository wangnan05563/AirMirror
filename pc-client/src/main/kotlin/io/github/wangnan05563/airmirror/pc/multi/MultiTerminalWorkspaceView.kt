package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JPopupMenu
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
    private val syncController: TabSyncController? = null,
    private val onQuickAction: (ControlPacketCodec.InputAction) -> Unit = {},
) : JPanel(BorderLayout(0, 8)) {

    val layoutButtons: Map<LayoutMode, JToggleButton>
    val autoArrangeButton: JButton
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

    /** 最近一次渲染的完整瓦片视图（标题栏/画面区/底部指标/覆盖层），按 deviceId 索引。 */
    val tileViews: MutableMap<String, TerminalTileView> = LinkedHashMap()

    /** 单屏 Tab 视图（FR-10 / AC-03），仅在单屏 Tab 布局时挂载并刷新。 */
    val singleTabView: SingleScreenTabView = SingleScreenTabView(
        pool = pool,
        controller = controller,
        onAddTerminal = onAddTerminal,
        onPrimaryAction = onPrimaryAction,
        syncController = syncController,
        onQuickAction = onQuickAction,
    )

    /** 最近一次渲染的完整 Tab 标签文本（状态点 + 名称 + 角色徽标）。 */
    var renderedTabLabels: List<String> = emptyList()
        private set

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
        autoArrangeButton = JButton("自动排列").apply {
            name = "auto-arrange"
            toolTipText = "按当前顺序紧凑填充格位并保存顺序"
            isFocusPainted = false
            addActionListener { controller.autoArrange() }
        }
        toolbar.add(autoArrangeButton)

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
        tileViews.clear()

        val page = controller.currentPage()
        if (page == null) {
            renderedSlots = emptyList()
            renderedTabTitles = singleTabView.refresh()
            renderedTabLabels = singleTabView.renderedItems.map { it.label }
            singleTabView.emptySlotButtons.forEach { emptySlotButtons += it }
            singleTabView.currentTileView?.let { tile ->
                val focused = singleTabView.renderedItems.firstOrNull { it.selected }
                if (focused != null) {
                    tileViews[focused.deviceId] = tile
                    tileOverlays[focused.deviceId] = tile.overlay
                }
            }
            contentPanel.add(singleTabView, BorderLayout.CENTER)
        } else {
            renderedTabTitles = emptyList()
            renderedTabLabels = emptyList()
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

    private fun terminalTile(entry: TerminalEntry): TerminalTileView {
        val tile = TerminalTileView(
            onMenu = { deviceId -> showTileMenu(deviceId) },
            onPrimaryAction = { deviceId, action -> onPrimaryAction(deviceId, action) },
        )
        tile.render(entry, pool.syncEnabled)
        tileViews[entry.deviceId] = tile
        tileOverlays[entry.deviceId] = tile.overlay
        return tile
    }

    /**
     * 瓦片「⋯」菜单（FR-15）：上移 / 下移调整顺序并持久化；自动排列紧凑填充当前档位格位。
     * 顺序变化由设备池事件统一刷新视图，无需重建会话。
     */
    fun buildTileMenu(deviceId: String): JPopupMenu? {
        val list = controller.entries
        val index = list.indexOfFirst { it.deviceId == deviceId }
        if (index < 0) return null
        return JPopupMenu().apply {
            name = "tile-menu-$deviceId"
            add(JMenuItem("上移").apply {
                name = "tile-menu-up-$deviceId"
                isEnabled = index > 0
                addActionListener { controller.moveTerminalUp(deviceId) }
            })
            add(JMenuItem("下移").apply {
                name = "tile-menu-down-$deviceId"
                isEnabled = index < list.lastIndex
                addActionListener { controller.moveTerminalDown(deviceId) }
            })
            addSeparator()
            add(JMenuItem("自动排列").apply {
                name = "tile-menu-auto-arrange-$deviceId"
                addActionListener { controller.autoArrange() }
            })
        }
    }

    private fun showTileMenu(deviceId: String) {
        val menu = buildTileMenu(deviceId) ?: return
        val anchor = tileViews[deviceId]?.menuButton ?: this
        menu.show(anchor, 0, anchor.height)
    }

    private fun emptySlotButton(slotIndex: Int): JButton = JButton(WorkspaceLayoutController.EMPTY_SLOT_LABEL).apply {
        name = "empty-slot-$slotIndex"
        isFocusPainted = false
        preferredSize = Dimension(160, 120)
        addActionListener { onAddTerminal(slotIndex) }
        emptySlotButtons += this
    }
}