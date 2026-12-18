package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.KeyStroke

/** 单屏 Tab 栏的一项（FR-10）：状态点 + 名称 + 角色徽标（仅同步开启时显示）。 */
data class SingleScreenTabItem(
    val deviceId: String,
    val index: Int,
    val title: String,
    val statusDot: String,
    val tone: TerminalVisualTone,
    val statusLabel: String,
    val roleBadge: String?,
    val selected: Boolean,
) {
    /** 可访问性/可复核的完整标签文本。 */
    val label: String
        get() = buildString {
            append(statusDot)
            append(' ')
            append(title)
            if (roleBadge != null) {
                append(" · ")
                append(roleBadge)
            }
        }
}

object SingleScreenTabMapper {
    const val STATUS_DOT = "●"

    /**
     * 映射 Tab 栏：
     * - 状态点颜色/图标语义来自 [TerminalVisualMapper]，并附带 statusLabel 避免只靠颜色；
     * - 角色徽标仅同步开启时显示：主控「主控」、已暂停「已暂停同步」；
     * - 未显式选中（selectedId 为空或失效）时首台视为当前大画面。
     */
    fun resolve(entries: List<TerminalEntry>, syncEnabled: Boolean, selectedId: String?): List<SingleScreenTabItem> {
        if (entries.isEmpty()) return emptyList()
        val effectiveSelected = selectedId?.takeIf { id -> entries.any { it.deviceId == id } } ?: entries.first().deviceId
        return entries.mapIndexed { index, entry ->
            val visual = TerminalVisualMapper.resolve(entry, syncEnabled)
            val roleBadge = if (syncEnabled) {
                when (entry.syncRole) {
                    SyncRole.MASTER -> "主控"
                    SyncRole.PAUSED -> "已暂停同步"
                    else -> null
                }
            } else {
                null
            }
            SingleScreenTabItem(
                deviceId = entry.deviceId,
                index = index,
                title = entry.displayName,
                statusDot = STATUS_DOT,
                tone = visual.tone,
                statusLabel = visual.statusLabel,
                roleBadge = roleBadge,
                selected = entry.deviceId == effectiveSelected,
            )
        }
    }

    fun dotColor(tone: TerminalVisualTone): Color = when (tone) {
        TerminalVisualTone.NEUTRAL -> Color(0x808080)
        TerminalVisualTone.INFO -> Color(0x2F80ED)
        TerminalVisualTone.SUCCESS -> Color(0x27AE60)
        TerminalVisualTone.WARNING -> Color(0xF2994A)
        TerminalVisualTone.DANGER -> Color(0xEB5757)
    }
}

/** 单屏 Tab 键位解析（FR-10）：Ctrl+Tab 下一台、Ctrl+Shift+Tab 上一台、Ctrl+1…9 直达。 */
sealed class SingleScreenTabShortcut {
    data object Next : SingleScreenTabShortcut()
    data object Previous : SingleScreenTabShortcut()
    data class Direct(val number: Int) : SingleScreenTabShortcut()
}

object SingleScreenTabShortcuts {
    fun resolve(keyCode: Int, modifiers: Int): SingleScreenTabShortcut? {
        val ctrl = (modifiers and java.awt.event.InputEvent.CTRL_DOWN_MASK) != 0
        if (!ctrl) return null
        val alt = (modifiers and java.awt.event.InputEvent.ALT_DOWN_MASK) != 0
        if (alt) return null
        val shift = (modifiers and java.awt.event.InputEvent.SHIFT_DOWN_MASK) != 0
        if (keyCode == KeyEvent.VK_TAB) return if (shift) SingleScreenTabShortcut.Previous else SingleScreenTabShortcut.Next
        if (shift) return null
        val digit = when (keyCode) {
            in KeyEvent.VK_1..KeyEvent.VK_9 -> keyCode - KeyEvent.VK_0
            in KeyEvent.VK_NUMPAD1..KeyEvent.VK_NUMPAD9 -> keyCode - KeyEvent.VK_NUMPAD0
            else -> null
        } ?: return null
        return SingleScreenTabShortcut.Direct(digit)
    }
}

/** 单个 Tab 按钮：状态点 + 名称 + 可选角色徽标。 */
class SingleScreenTabButton(val item: SingleScreenTabItem) : JToggleButton() {
    val dotLabel: JLabel
    val nameLabel: JLabel
    val badgeLabel: JLabel

    init {
        name = "tab-${item.deviceId}"
        layout = FlowLayout(FlowLayout.LEFT, 4, 4)
        isFocusPainted = false
        isSelected = item.selected
        toolTipText = "${item.title} · ${item.statusLabel}" + (item.roleBadge?.let { " · $it" } ?: "")
        getAccessibleContext().setAccessibleName(item.label)
        dotLabel = JLabel(item.statusDot).apply {
            name = "tab-dot-${item.deviceId}"
            foreground = SingleScreenTabMapper.dotColor(item.tone)
            font = font.deriveFont(Font.PLAIN, 13f)
        }
        nameLabel = JLabel(item.title).apply {
            name = "tab-name-${item.deviceId}"
            font = font.deriveFont(if (item.selected) Font.BOLD else Font.PLAIN, 13f)
        }
        badgeLabel = JLabel(item.roleBadge ?: "").apply {
            name = "tab-badge-${item.deviceId}"
            isVisible = item.roleBadge != null
            font = font.deriveFont(Font.BOLD, 11f)
            foreground = Color(0x1F6FEB)
            border = BorderFactory.createEmptyBorder(1, 5, 1, 5)
            isOpaque = false
        }
        add(dotLabel)
        add(nameLabel)
        if (item.roleBadge != null) add(badgeLabel)
        val forwardClick = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                doClick()
            }
        }
        dotLabel.addMouseListener(forwardClick)
        nameLabel.addMouseListener(forwardClick)
        badgeLabel.addMouseListener(forwardClick)
        preferredSize = Dimension(preferredSize.width.coerceAtLeast(96), 34)
    }
}

/**
 * 单屏 Tab 视图（FR-10 / AC-03）：
 * - 顶部横向 Tab 栏，每台终端一个 Tab（状态点 + 名称 + 角色徽标[仅同步开启时显示]）；
 * - 点击 Tab 或快捷键切换主显示区大画面，只改变选中设备，不触碰会话/授权/同步组；
 * - Ctrl+Tab / Ctrl+Shift+Tab 顺序切换并循环，Ctrl+1…9 直达第 N 台；
 * - 状态点/角色徽标随设备池状态与同步开关刷新。
 */
class SingleScreenTabView(
    private val pool: TerminalPoolModel,
    private val controller: WorkspaceLayoutController,
    private val onAddTerminal: (slotIndex: Int) -> Unit = {},
    private val onPrimaryAction: (deviceId: String, action: TerminalPrimaryAction) -> Unit = { _, _ -> },
    private val syncController: TabSyncController? = null,
    private val onQuickAction: (ControlPacketCodec.InputAction) -> Unit = {},
) : JPanel(BorderLayout(0, 8)) {

    val tabBar: JPanel = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
    val contentHost: JPanel = JPanel(BorderLayout())
    val quickActionBar: JPanel = JPanel(FlowLayout(FlowLayout.CENTER, 8, 2))
    val backButton: JButton = quickNavButton("single-tab-back", "返回 Back", ControlPacketCodec.InputAction.BACK)
    val homeButton: JButton = quickNavButton("single-tab-home", "主页 Home", ControlPacketCodec.InputAction.HOME)
    val recentsButton: JButton = quickNavButton("single-tab-recents", "最近任务 Recents", ControlPacketCodec.InputAction.RECENTS)
    val qualityButton: JButton = JButton("画质：自动").apply {
        name = "single-tab-quality"
        isFocusPainted = false
        addActionListener { cycleQuality() }
    }
    private val bottomPanel: JPanel = JPanel(BorderLayout())
    /** 单屏大画面同步联动提示（FR-11：从控被阻止 / 暂停或未入组仅本机执行）。 */
    val syncNoticeLabel: JLabel = JLabel().apply {
        name = "single-tab-sync-notice"
        foreground = Color(0xB45309)
        border = BorderFactory.createEmptyBorder(0, 6, 2, 6)
        isVisible = false
    }

    var renderedItems: List<SingleScreenTabItem> = emptyList()
        private set

    var renderedTabTitles: List<String> = emptyList()
        private set

    val tabButtons: MutableList<SingleScreenTabButton> = ArrayList()

    /** 最近一次渲染产生的「＋ 添加终端」按钮（空池时）。 */
    val emptySlotButtons: MutableList<JButton> = ArrayList()

    var currentTileView: TerminalTileView? = null
        private set

    /** 当前单屏画质档位（FR-12，自动 / 高清 / 流畅）。 */
    val currentQuality: SingleScreenQuality get() = controller.singleScreenQuality

    init {
        tabBar.name = "single-tab-bar"
        contentHost.name = "single-tab-content"
        quickActionBar.name = "single-tab-quick-actions"
        quickActionBar.add(backButton)
        quickActionBar.add(homeButton)
        quickActionBar.add(recentsButton)
        quickActionBar.add(qualityButton)
        bottomPanel.add(quickActionBar, BorderLayout.NORTH)
        bottomPanel.add(syncNoticeLabel, BorderLayout.SOUTH)
        updateQualityButton()
        add(tabBar, BorderLayout.NORTH)
        add(contentHost, BorderLayout.CENTER)
        add(bottomPanel, BorderLayout.SOUTH)
        installKeyBindings()
    }

    private fun quickNavButton(
        componentName: String,
        text: String,
        action: ControlPacketCodec.InputAction,
    ): JButton = JButton(text).apply {
        name = componentName
        isFocusPainted = false
        toolTipText = "向当前终端发送 $text（同步开启时按同步规则广播）"
        addActionListener { performQuickNav(action) }
        getAccessibleContext().setAccessibleName(text)
    }

    /** 快捷操作条导航键：复用单屏手势的同步路由（FR-12）。 */
    fun performQuickNav(action: ControlPacketCodec.InputAction): SyncDispatchResult? {
        if (action != ControlPacketCodec.InputAction.BACK &&
            action != ControlPacketCodec.InputAction.HOME &&
            action != ControlPacketCodec.InputAction.RECENTS
        ) {
            return null
        }
        val result = performGesture(SyncGesture.Global(action, System.nanoTime()))
        if (result == null) onQuickAction(action)
        return result
    }

    /** 画质按钮：按 自动 → 高清 → 流畅 → 自动 循环并更新按钮文案。 */
    fun cycleQuality(): SingleScreenQuality {
        val quality = controller.cycleSingleScreenQuality()
        updateQualityButton()
        return quality
    }

    private fun updateQualityButton() {
        // 与 Demo 的 QUALITY_LABELS 保持一致：自动 / 高清 1080p / 流畅 480p。
        qualityButton.text = "画质：${controller.singleScreenQuality.detail}"
        qualityButton.toolTipText = "切换单屏画质档位（当前：${controller.singleScreenQuality.detail}）"
        qualityButton.getAccessibleContext().setAccessibleName(qualityButton.text)
    }

    /** 处理一次大画面手势：交给同步路由器分发，并把从控阻止/单机提示显示在视图底部（FR-11 / AC-05）。 */
    fun performGesture(gesture: SyncGesture): SyncDispatchResult? {
        val sync = syncController ?: return null
        val result = sync.dispatch(gesture)
        syncNoticeLabel.text = result.notice.orEmpty()
        syncNoticeLabel.isVisible = result.notice != null
        return result
    }

    /** 按当前设备池状态重建 Tab 栏与大画面；返回本次渲染的 Tab 标题。 */
    fun refresh(): List<String> {
        syncNoticeLabel.isVisible = false
        syncNoticeLabel.text = ""
        tabBar.removeAll()
        contentHost.removeAll()
        tabButtons.clear()
        emptySlotButtons.clear()
        currentTileView = null

        val entries = controller.entries
        val hasTerminal = entries.isNotEmpty()
        backButton.isEnabled = hasTerminal
        homeButton.isEnabled = hasTerminal
        recentsButton.isEnabled = hasTerminal
        updateQualityButton()
        if (entries.isEmpty()) {
            renderedItems = emptyList()
            renderedTabTitles = listOf(WorkspaceLayoutController.EMPTY_SLOT_LABEL)
            val emptyTab = JLabel(WorkspaceLayoutController.EMPTY_SLOT_LABEL).apply {
                name = "tab-empty-label"
                foreground = Color(0x808080)
            }
            tabBar.add(emptyTab)
            val add = JButton(WorkspaceLayoutController.EMPTY_SLOT_LABEL).apply {
                name = "empty-slot-0"
                isFocusPainted = false
                preferredSize = Dimension(160, 120)
                addActionListener { onAddTerminal(0) }
            }
            emptySlotButtons += add
            contentHost.add(add, BorderLayout.CENTER)
        } else {
            val syncEnabled = pool.syncEnabled
            val items = SingleScreenTabMapper.resolve(entries, syncEnabled, controller.focusedDeviceId())
            renderedItems = items
            renderedTabTitles = items.map { it.title }
            items.forEach { item ->
                val button = SingleScreenTabButton(item).apply {
                    addActionListener { controller.selectTab(item.deviceId) }
                }
                tabButtons += button
                tabBar.add(button)
            }
            val focusedId = items.firstOrNull { it.selected }?.deviceId
            val entry = entries.firstOrNull { it.deviceId == focusedId } ?: entries.first()
            val tile = TerminalTileView(
                onPrimaryAction = { deviceId, action -> onPrimaryAction(deviceId, action) },
            )
            tile.render(
                entry,
                syncEnabled,
                canPauseOverride = SyncUiFormatter.canPauseSync(pool, entry.deviceId),
            )
            currentTileView = tile
            contentHost.add(tile, BorderLayout.CENTER)
        }
        tabBar.revalidate()
        tabBar.repaint()
        contentHost.revalidate()
        contentHost.repaint()
        return renderedTabTitles
    }

    /** 直接处理一次键位（供测试与宿主快捷键分发），返回是否消费。 */
    fun handleShortcut(keyCode: Int, modifiers: Int): Boolean {
        if (pool.layout != LayoutMode.SINGLE_TAB) return false
        return when (val shortcut = SingleScreenTabShortcuts.resolve(keyCode, modifiers)) {
            SingleScreenTabShortcut.Next -> controller.selectNextTab()
            SingleScreenTabShortcut.Previous -> controller.selectPreviousTab()
            is SingleScreenTabShortcut.Direct -> controller.selectTabNumber(shortcut.number)
            null -> false
        }
    }

    private fun installKeyBindings() {
        val inputMap = getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
        val actionMap = actionMap
        fun bind(keyStroke: KeyStroke, actionKey: String, block: () -> Unit) {
            inputMap.put(keyStroke, actionKey)
            actionMap.put(actionKey, object : AbstractAction() {
                override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                    block()
                }
            })
        }
        bind(
            KeyStroke.getKeyStroke(KeyEvent.VK_TAB, java.awt.event.InputEvent.CTRL_DOWN_MASK),
            "single-tab-next",
        ) { handleShortcut(KeyEvent.VK_TAB, java.awt.event.InputEvent.CTRL_DOWN_MASK) }
        bind(
            KeyStroke.getKeyStroke(
                KeyEvent.VK_TAB,
                java.awt.event.InputEvent.CTRL_DOWN_MASK or java.awt.event.InputEvent.SHIFT_DOWN_MASK,
            ),
            "single-tab-prev",
        ) {
            handleShortcut(
                KeyEvent.VK_TAB,
                java.awt.event.InputEvent.CTRL_DOWN_MASK or java.awt.event.InputEvent.SHIFT_DOWN_MASK,
            )
        }
        for (digit in 1..9) {
            val keyCode = KeyEvent.VK_0 + digit
            bind(
                KeyStroke.getKeyStroke(keyCode, java.awt.event.InputEvent.CTRL_DOWN_MASK),
                "single-tab-direct-$digit",
            ) { handleShortcut(keyCode, java.awt.event.InputEvent.CTRL_DOWN_MASK) }
        }
    }
}