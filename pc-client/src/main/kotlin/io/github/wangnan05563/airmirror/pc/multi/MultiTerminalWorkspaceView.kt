package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.image.BufferedImage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
import javax.swing.Timer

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
    /** FR-16：提供设备池/发现候选时，点击空白格打开选择列表对话框。 */
    private val deviceCandidateSource: (() -> List<TerminalCandidate>)? = null,
    private val onRefreshDiscovery: () -> Unit = {},
    private val syncModeProvider: () -> SyncBroadcastMode = { pool.syncMode },
    /** FR-24：网格瓦片手势广播控制器；为空时瓦片仅展示不接入鼠标手势。 */
    private val gestureController: BroadcastGestureController? = null,
    private val onSyncNotice: (String) -> Unit = {},
    /** FR-27：会话管理器用于周期驱动会话健康检查（>1.5s 滞后 / 3 次超时或 >5s 自动暂停）。 */
    private val sessionManager: TerminalSessionManager? = null,
    /** FR-17：确认面板点击「开始签到」后的目标终端列表回调（按设备池顺序）。 */
    private val onBatchStart: (List<String>) -> Unit = {},
    /** T09212 / T09130：当前布局的画质计划变化回调，生产入口用它驱动真实解码与码率上限下发。 */
    private val onQualityPlanChanged: (Map<String, StreamQuality>, QualityPriority) -> Unit = { _, _ -> },
) : JPanel(BorderLayout(0, 8)) {

    val layoutButtons: Map<LayoutMode, JToggleButton>
    val autoArrangeButton: JButton
    /** FR-08：工作区设置「画质优先 / 流畅优先」分段开关。 */
    val qualityPriorityButtons: Map<QualityPriority, JToggleButton>
    val qualityPriorityGroup: ButtonGroup = ButtonGroup()
    val syncToggleButton: JToggleButton
    val syncStateLabel: JLabel
    /** FR-23：主从模式 / 全广播模式分段选择器。 */
    val syncModeButtons: Map<SyncBroadcastMode, JToggleButton>
    val syncModeGroup: ButtonGroup = ButtonGroup()
    val syncStatusBar: JPanel
    val syncStatusLabel: JLabel
    /** FR-28：状态条内的「停止同步」按钮：只关同步广播，保留控制授权与同步组勾选。 */
    val stopSyncButton: JButton
    /** FR-17：工具栏「批量签到」按钮（描边/浅主色），打开确认面板。 */
    val batchCheckinButton: JButton
    /** FR-28：工具栏常驻红色「全部停止」按钮：结束全部已授权控制会话并清空同步组。 */
    val stopAllButton: JButton
    val syncGroupPanel: SyncGroupPanel = SyncGroupPanel(
        pool,
        onSyncChanged = { sessionManager?.notifySyncState() },
    )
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

    /** FR-16：最近一次渲染产生的空格剩余格位提示标签（与 [emptySlotButtons] 一一对应）。 */
    val emptySlotHints: MutableList<JLabel> = ArrayList()

    /** FR-16：最近一次渲染产生的空白格容器（按钮 + 剩余格位提示）。 */
    val emptySlotTiles: MutableList<JPanel> = ArrayList()

    /** 最近一次由空白格打开的添加终端列表对话框。 */
    var lastAddDialog: AddTerminalDialog? = null
        private set

    /** FR-17：最近一次打开的批量签到确认面板。 */
    var lastBatchCheckinDialog: BatchCheckinConfirmDialog? = null
        private set

    /** FR-17：最近一次确认面板点击「开始签到」提交的目标（按设备池顺序）；取消时保持 null。 */
    var lastBatchStartTargets: List<String>? = null
        private set

    /** 最近一次渲染的瓦片覆盖层，按 deviceId 索引，供状态断言与操作回调。 */
    val tileOverlays: MutableMap<String, TerminalStatusOverlay> = LinkedHashMap()

    /** 最近一次渲染的完整瓦片视图（标题栏/画面区/底部指标/覆盖层），按 deviceId 索引。 */
    val tileViews: MutableMap<String, TerminalTileView> = LinkedHashMap()

    /** FR-24：最近一次瓦片手势广播结果，供状态提示与测试断言。 */
    var lastGestureResult: BroadcastDispatchResult? = null
        private set

    /** T09130：最近一次实际生效的逐台画质档位（布局/聚焦/画质偏好变化都会重算）。 */
    @Volatile
    var lastQualityPlan: Map<String, StreamQuality> = emptyMap()
        private set

    /** T09212：每台终端最近一帧解码结果；刷新瓦片/切布局后自动回填，避免闪黑。 */
    private val latestFrames: MutableMap<String, BufferedImage> = HashMap()

    /** 非 EDT 线程投递的最新一帧（每设备仅保留最后一个，FRAME_CLEARED 表示清屏）。 */
    private val pendingFrames = ConcurrentHashMap<String, Any>()
    private val drainScheduled = AtomicBoolean(false)
    private val frameCleared = Any()

    /** 上一次已通知的画质计划/偏好：仅在变化时回调，避免每次 refresh 都重发 ceiling。 */
    private var lastNotifiedQualityPlan: Map<String, StreamQuality> = emptyMap()
    private var lastNotifiedQualityPriority: QualityPriority? = null

    /** FR-25：最近一次暂停/恢复结果与用户可见提示（拒绝原因）。 */
    var lastPauseResult: SyncPauseResult? = null
        private set
    /** FR-26：最近一次主控切换结果（含拒绝原因与成功提示），供状态提示与测试断言。 */
    var lastMasterSwitchResult: SyncMasterSwitchResult? = null
        private set
    var lastSyncNotice: String? = null
        private set
    /** FR-26：自动改选主控时的最新提示，便于跨事件保留在主控切换语义下。 */
    var lastMasterAutoNotice: String? = null
        private set

    /** 单屏 Tab 视图（FR-10 / AC-03），仅在单屏 Tab 布局时挂载并刷新。 */
    val singleTabView: SingleScreenTabView = SingleScreenTabView(
        pool = pool,
        controller = controller,
        onAddTerminal = onAddTerminal,
        onPrimaryAction = { deviceId, action -> dispatchPrimaryAction(deviceId, action) },
        syncController = syncController,
        onQuickAction = onQuickAction,
    )

    /** 最近一次渲染的完整 Tab 标签文本（状态点 + 名称 + 角色徽标）。 */
    var renderedTabLabels: List<String> = emptyList()
        private set

    private val contentPanel = JPanel(BorderLayout())

    private val healthCheckTimer: Timer? = sessionManager?.let {
        Timer(HEALTH_CHECK_INTERVAL_MS) { runHealthCheck() }.apply { isRepeats = true }
    }

    /** FR-19：最近一次打开的批量签到逐台进度面板。 */
    var lastBatchProgressDialog: BatchCheckinProgressDialog? = null
        private set

    /** FR-20：最近一次打开的批量签到结果弹窗（成功/失败/未授权/已取消汇总 + 明细 + 重试）。 */
    var lastBatchResultDialog: BatchCheckinResultDialog? = null
        private set

    /** FR-20：最近一次失败项重试轮次提交的目标终端列表。 */
    var lastBatchRetryTargets: List<String>? = null
        private set

    /** FR-20：最近一轮已结束的批量签到快照，供结果弹窗与测试复核。 */
    var lastBatchCompletedSnapshot: BatchCheckinSnapshot? = null
        private set

    /** FR-21：最近一轮批量任务启动时同步开关是否开启（决定结束后恢复还是保持关闭）。 */
    var lastBatchSyncPausedAtStart: Boolean? = null
        private set

    /** FR-21：最近一轮批量任务结束时同步广播是否恢复（启动时未开启时为 false）。 */
    var lastBatchSyncResumed: Boolean? = null
        private set

    private var batchSyncPausedAtStart: Boolean = false
    private var batchSyncLockHeld: Boolean = false

    /** FR-18：内置签到序列执行器；由 [runBatchTick]/Swing Timer 周期驱动。 */
    val batchRunner: BatchCheckinRunner? = sessionManager?.let { manager ->
        BatchCheckinRunner(
            pool,
            manager,
            onUpdate = { snapshot -> dispatchBatchSnapshot(snapshot) },
            onFinished = { snapshot -> dispatchBatchFinished(snapshot) },
        )
    }
    private val batchTickTimer: Timer? = batchRunner?.let {
        Timer(BATCH_TICK_INTERVAL_MS) { runBatchTick() }.apply { isRepeats = true }
    }

    private val poolListener: (TerminalPoolEvent) -> Unit = { event ->
        val update = Runnable {
            if (event is TerminalPoolEvent.Notice && event.isUserVisibleNotice()) {
                if (event.eventType == "sync_master_auto") lastMasterAutoNotice = event.message
                lastSyncNotice = event.message
                syncGroupPanel.noticeLabel.text = event.message
                onSyncNotice(event.message)
            }
            controller.sync()
            refresh()
        }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }

    private fun TerminalPoolEvent.Notice.isUserVisibleNotice(): Boolean =
        eventType == "sync_master_auto" || eventType == "sync_auto_paused" || eventType.startsWith("sync_removed")

    /** FR-27：健康检查定时入口；测试可直接传时钟调用，无需等待 Swing Timer。 */
    fun runHealthCheck(nowMs: Long = System.currentTimeMillis()) {
        sessionManager?.checkHealthAll(nowMs)
    }

    /** FR-18：批量签到状态机推进入口；测试可直接传时钟调用，无需等待 Swing Timer。 */
    fun runBatchTick(nowMs: Long = System.currentTimeMillis()) {
        batchRunner?.tick(nowMs)
    }

    /** FR-19：取消剩余目标（未开始立即取消，执行中完成当前步骤后停止）。 */
    fun cancelBatchRemaining(nowMs: Long = System.currentTimeMillis()): Boolean =
        batchRunner?.cancelRemaining(nowMs) ?: false

    private fun dispatchBatchSnapshot(snapshot: BatchCheckinSnapshot) {
        val update = Runnable { lastBatchProgressDialog?.render(snapshot) }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }

    private fun dispatchBatchFinished(snapshot: BatchCheckinSnapshot) {
        val update = Runnable { handleBatchFinished(snapshot) }
        if (SwingUtilities.isEventDispatchThread()) update.run() else SwingUtilities.invokeLater(update)
    }

    /** FR-20：批量签到结束后的收口：事件日志（脱敏）+ FR-21 恢复/保持同步 + 结果弹窗（汇总/明细/失败项重试）。 */
    private fun handleBatchFinished(snapshot: BatchCheckinSnapshot) {
        lastBatchCompletedSnapshot = snapshot
        val summary = BatchCheckinResultPresenter.summarize(snapshot)
        val durationMs = ((snapshot.finishedAtMs ?: snapshot.startedAtMs) - snapshot.startedAtMs).coerceAtLeast(0L)
        sessionManager?.eventLog?.record(
            eventType = EVENT_BATCH_CHECKIN,
            resultCode = summary.resultCode(),
            terminalCount = snapshot.items.size,
            durationMs = durationMs,
        )
        releaseBatchSyncExclusion()
        val result = buildBatchCheckinResultDialog(snapshot)
        val previous = lastBatchResultDialog
        lastBatchResultDialog = result
        if (previous != null && previous !== result) previous.dispose()
        result.setLocationRelativeTo(this)
        result.isVisible = true
        lastBatchProgressDialog?.dispose()
    }

    override fun addNotify() {
        super.addNotify()
        healthCheckTimer?.let { if (!it.isRunning) it.start() }
        batchTickTimer?.let { if (!it.isRunning) it.start() }
    }

    override fun removeNotify() {
        healthCheckTimer?.stop()
        batchTickTimer?.stop()
        super.removeNotify()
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
                    gestureController?.cancelActive()
                    applyPointerMirror(null)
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
        toolbar.add(JLabel("画质"))
        val qualityButtons = LinkedHashMap<QualityPriority, JToggleButton>()
        for (priority in QualityPriority.values()) {
            val button = JToggleButton(priority.label).apply {
                name = "quality-${priority.name}"
                isFocusPainted = false
                toolTipText = "影响每台瓦片解码分辨率/帧率与发送端码率上限"
                addActionListener {
                    pool.setQualityPriority(priority)
                    refresh()
                }
            }
            qualityPriorityGroup.add(button)
            toolbar.add(button)
            qualityButtons[priority] = button
        }
        qualityPriorityButtons = qualityButtons
        syncToggleButton = JToggleButton(SyncUiFormatter.SWITCH_LABEL).apply {
            name = "sync-toggle"
            isFocusPainted = false
            addActionListener {
                if (pool.batchTaskActive) {
                    showBatchLockedNotice()
                    return@addActionListener
                }
                val desired = isSelected
                if (!desired) {
                    stopSyncFromUi()
                } else {
                    val result = pool.setSyncEnabled(true)
                    if (result is SyncToggleResult.Rejected) {
                        toolTipText = result.reason
                    } else {
                        sessionManager?.notifySyncState()
                    }
                    refresh()
                }
            }
        }
        syncStateLabel = JLabel(SyncUiFormatter.SYNC_OFF_SUFFIX).apply {
            name = "sync-state-label"
            font = font.deriveFont(12f)
        }
        toolbar.add(syncToggleButton)
        toolbar.add(syncStateLabel)
        toolbar.add(JLabel("同步模式"))
        val modeButtons = LinkedHashMap<SyncBroadcastMode, JToggleButton>()
        for (broadcastMode in SyncBroadcastMode.values()) {
            val modeButton = JToggleButton(broadcastMode.label).apply {
                name = "sync-mode-${broadcastMode.name}"
                isFocusPainted = false
                addActionListener {
                    if (SyncUiFormatter.modeSelector(pool).enabled) {
                        val result = pool.setSyncMode(broadcastMode)
                        if (result is SyncModeSwitchResult.Rejected) {
                            toolTipText = result.reason
                        } else {
                            sessionManager?.notifySyncState()
                        }
                    }
                    refresh()
                }
            }
            syncModeGroup.add(modeButton)
            toolbar.add(modeButton)
            modeButtons[broadcastMode] = modeButton
        }
        syncModeButtons = modeButtons

        batchCheckinButton = JButton("批量签到").apply {
            name = "batch-checkin"
            isFocusPainted = false
            background = Color(0xEFF6FF)
            foreground = Color(0x1D4ED8)
            toolTipText = "打开批量签到确认面板（目标终端、内置序列摘要与预计耗时）"
            addActionListener { openBatchCheckinDialog() }
        }
        toolbar.add(batchCheckinButton)

        stopAllButton = JButton("全部停止").apply {
            name = "stop-all"
            isFocusPainted = false
            background = Color(0xDC2626)
            foreground = Color.WHITE
            toolTipText = "立即停止全部控制：释放所有手势、结束全部已授权会话并清空同步组"
            addActionListener { stopAllFromUi() }
        }
        toolbar.add(stopAllButton)

        syncStatusLabel = JLabel("").apply {
            name = "sync-status-label"
            foreground = Color(0x1D4ED8)
            font = font.deriveFont(Font.BOLD, 12f)
        }
        stopSyncButton = JButton("停止同步").apply {
            name = "stop-sync"
            isFocusPainted = false
            toolTipText = "仅关闭同步开关并停止广播；保留控制授权与同步组勾选"
            addActionListener { stopSyncFromUi() }
        }
        syncStatusBar = JPanel(BorderLayout()).apply {
            name = "sync-status-bar"
            background = Color(0xEFF6FF)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(0xBFDBFE)),
                BorderFactory.createEmptyBorder(5, 10, 5, 10),
            )
            add(syncStatusLabel, BorderLayout.CENTER)
            add(stopSyncButton, BorderLayout.EAST)
            isVisible = false
        }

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

        add(
            JPanel(BorderLayout(0, 6)).apply {
                name = "workspace-north"
                add(toolbar, BorderLayout.NORTH)
                add(syncStatusBar, BorderLayout.CENTER)
            },
            BorderLayout.NORTH,
        )
        add(contentPanel, BorderLayout.CENTER)
        add(syncGroupPanel, BorderLayout.EAST)
        add(pagerBar, BorderLayout.SOUTH)

        pool.addListener(poolListener)
        refresh()
    }

    /** 按当前布局与页码重建工具栏选中态、网格/Tab 内容与分页器。 */
    fun refresh() {
        layoutButtons[pool.layout]?.isSelected = true
        contentPanel.removeAll()
        emptySlotButtons.clear()
        emptySlotHints.clear()
        emptySlotTiles.clear()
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
                grid.add(if (entry != null) terminalTile(entry) else emptySlotTile(slot.indexInPage, page.layout))
            }
            contentPanel.add(grid, BorderLayout.CENTER)
        }

        pagerBar.isVisible = controller.showPager
        pagerLabel.text = controller.pagerLabel
        pagerPrevButton.isEnabled = controller.canGoPrev
        pagerNextButton.isEnabled = controller.canGoNext
        // 已移除设备的最后一帧与待渲染帧一并清理，避免长期滞留大图。
        val liveIds = pool.entries().mapTo(HashSet()) { it.deviceId }
        latestFrames.keys.retainAll(liveIds)
        pendingFrames.keys.retainAll(liveIds)
        for ((id, tile) in tileViews) {
            latestFrames[id]?.let { tile.videoSurface.showFrame(it) }
        }
        updateSyncControls()
        val plan = controller.qualityPlan(focusedId = controller.focusedDeviceId())
        lastQualityPlan = plan
        qualityPriorityButtons[pool.qualityPriority]?.isSelected = true
        val priority = pool.qualityPriority
        if (plan != lastNotifiedQualityPlan || priority != lastNotifiedQualityPriority) {
            lastNotifiedQualityPlan = plan
            lastNotifiedQualityPriority = priority
            onQualityPlanChanged(plan, priority)
        }
        contentPanel.revalidate()
        contentPanel.repaint()
    }

    /** T09212：渲染一台终端的真实视频帧；切布局/刷新后从缓存回填。 */
    fun showVideoFrame(deviceId: String, image: BufferedImage?) {
        if (SwingUtilities.isEventDispatchThread()) {
            applyVideoFrame(deviceId, image)
            return
        }
        // 非 EDT 帧：每设备只保留最新一帧并合并为至多一个待执行 drain，
        // 避免 EDT 被模态弹窗/关闭阻塞时 invokeLater 闭包堆积完整 BufferedImage 造成内存峰值。
        pendingFrames[deviceId] = image ?: frameCleared
        if (drainScheduled.compareAndSet(false, true)) {
            SwingUtilities.invokeLater {
                drainScheduled.set(false)
                for (id in pendingFrames.keys.toList()) {
                    val value = pendingFrames.remove(id) ?: continue
                    applyVideoFrame(id, value as? BufferedImage)
                }
            }
        }
    }

    private fun applyVideoFrame(deviceId: String, image: BufferedImage?) {
        if (image == null) latestFrames.remove(deviceId) else latestFrames[deviceId] = image
        tileViews[deviceId]?.videoSurface?.showFrame(image)
    }

    /** FR-22：刷新工具栏同步开关（禁用原因 tooltip/状态文字）、同步状态条与同步组侧栏；FR-21 批量期间全部锁定。 */
    private fun updateSyncControls() {
        val toggle = SyncUiFormatter.toggleState(pool)
        syncToggleButton.isSelected = pool.syncEnabled
        syncToggleButton.isEnabled = toggle.canToggle
        syncToggleButton.toolTipText = toggle.tooltip
        syncStateLabel.text = toggle.stateLabel
        syncStatusBar.isVisible = pool.syncEnabled
        val effectiveMode = syncModeProvider()
        syncStatusLabel.text = if (pool.syncEnabled) SyncUiFormatter.statusText(pool, effectiveMode) else ""
        val selector = SyncUiFormatter.modeSelector(pool)
        for ((mode, button) in syncModeButtons) {
            button.isSelected = mode == effectiveMode
            button.isEnabled = selector.enabled
            button.toolTipText = selector.tooltip
        }
        val batchLocked = pool.batchTaskActive
        stopSyncButton.isEnabled = !batchLocked
        stopSyncButton.toolTipText = if (batchLocked) {
            BatchSyncMessages.LOCKED_SHORT
        } else {
            "仅关闭同步开关并停止广播；保留控制授权与同步组勾选"
        }
        batchCheckinButton.isEnabled = !batchLocked
        batchCheckinButton.toolTipText = if (batchLocked) {
            BatchSyncMessages.GESTURE_BLOCKED
        } else {
            "打开批量签到确认面板（目标终端、内置序列摘要与预计耗时）"
        }
        syncGroupPanel.refresh()
    }

    private fun showBatchLockedNotice(notice: String = BatchSyncMessages.LOCKED) {
        lastSyncNotice = notice
        onSyncNotice(notice)
        refresh()
        syncGroupPanel.noticeLabel.text = notice
    }

    /** FR-21：进入批量任务同步排斥期；记录启动时同步状态并立即暂停广播、锁定配置。 */
    private fun beginBatchSyncExclusion(): Boolean {
        val pausedAtStart = pool.beginBatchTask()
        batchSyncLockHeld = true
        batchSyncPausedAtStart = pausedAtStart
        lastBatchSyncPausedAtStart = pausedAtStart
        lastBatchSyncResumed = null
        val hint = if (pausedAtStart) BatchSyncMessages.PAUSED_HINT else BatchSyncMessages.OFF_HINT
        lastSyncNotice = hint
        syncGroupPanel.noticeLabel.text = hint
        if (pausedAtStart) sessionManager?.notifySyncState()
        refresh()
        syncGroupPanel.noticeLabel.text = hint
        return pausedAtStart
    }

    /** 启动失败回滚：解除锁定并恢复启动前同步广播状态（不产生批量完成日志）。 */
    private fun abortBatchSyncExclusion() {
        if (!batchSyncLockHeld) return
        batchSyncLockHeld = false
        val pausedAtStart = batchSyncPausedAtStart
        batchSyncPausedAtStart = false
        lastBatchSyncPausedAtStart = null
        val resumed = pool.endBatchTask()
        lastBatchSyncResumed = resumed
        if (pausedAtStart && resumed) sessionManager?.notifySyncState()
        refresh()
    }

    /**
     * FR-21：批量任务完成/取消/失败结束后解除同步锁定：
     * - 启动时同步开启且开关仍开启 → 自动恢复广播并提示「同步广播已恢复」；
     * - 启动时同步本就关闭 → 保持关闭、不自动开启，提示文案不得宣称「已恢复」。
     */
    private fun releaseBatchSyncExclusion(): Boolean? {
        if (!batchSyncLockHeld) return null
        batchSyncLockHeld = false
        val pausedAtStart = batchSyncPausedAtStart
        batchSyncPausedAtStart = false
        val resumed = pool.endBatchTask()
        lastBatchSyncResumed = resumed
        val restored = pausedAtStart && resumed
        val message = if (restored) BatchSyncMessages.RESUMED_NOTICE else BatchSyncMessages.KEPT_OFF_NOTICE
        if (restored) sessionManager?.notifySyncState()
        lastSyncNotice = message
        onSyncNotice(message)
        refresh()
        syncGroupPanel.noticeLabel.text = message
        return resumed
    }

    private fun terminalTile(entry: TerminalEntry): TerminalTileView {
        val tile = TerminalTileView(
            onMenu = { deviceId -> showTileMenu(deviceId) },
            onPrimaryAction = { deviceId, action -> dispatchPrimaryAction(deviceId, action) },
        )
        tile.render(
            entry,
            pool.syncEnabled,
            canPauseOverride = SyncUiFormatter.canPauseSync(pool, entry.deviceId),
        )
        attachGestureListeners(entry, tile)
        tileViews[entry.deviceId] = tile
        tileOverlays[entry.deviceId] = tile.overlay
        return tile
    }

    /**
     * FR-28 停止同步（AC-08）：仅关闭同步开关、停止广播并清空暂停标记；
     * 保留每台的控制授权与同步组勾选，不发 control_stop；进行中的手势先本地收口。
     * 对端声明 MULTI_SYNC_V1 时补发 sync_state active=0。
     */
    fun stopSyncFromUi(): Boolean {
        if (pool.batchTaskActive) {
            showBatchLockedNotice()
            return false
        }
        val wasOn = pool.syncEnabled
        gestureController?.cancelActive()
        applyPointerMirror(null)
        if (wasOn) pool.setSyncEnabled(false)
        if (sessionManager != null) {
            sessionManager.notifySyncState()
            if (wasOn) sessionManager.eventLog.record("sync_stopped", "user", pool.syncMembers().size, 0L)
        }
        val message = "已停止同步：控制授权与同步组保留"
        lastSyncNotice = message
        syncGroupPanel.noticeLabel.text = message
        onSyncNotice(message)
        refresh()
        return wasOn
    }

    /**
     * FR-28 全部停止（AC-08）：1s 内立即停止广播、释放所有设备手势、向所有在线已授权（ACTIVE）会话
     * 发送 control_stop(reason=user) 结束控制（被控端回只读），并清空同步组勾选与暂停状态；不弹确认。
     */
    fun stopAllFromUi(): Int {
        val startedNs = System.nanoTime()
        gestureController?.cancelActive()
        applyPointerMirror(null)
        val stopped = sessionManager?.stopAll("user") ?: 0
        pool.clearSyncAfterStopAll()
        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
        sessionManager?.eventLog?.record("stop_all", "user", stopped, elapsedMs)
        val message = "已全部停止：$stopped 台控制会话结束，被控端回到只读；同步组已清空"
        lastSyncNotice = message
        syncGroupPanel.noticeLabel.text = message
        onSyncNotice(message)
        refresh()
        return stopped
    }

    /** FR-25：瓦片覆盖层主操作。PAUSE_SYNC / RESUME_SYNC 由工作区直接校验并执行，其余透传。 */
    private fun dispatchPrimaryAction(deviceId: String, action: TerminalPrimaryAction) {
        when (action) {
            TerminalPrimaryAction.PAUSE_SYNC -> pauseSyncFromUi(deviceId)
            TerminalPrimaryAction.RESUME_SYNC -> resumeSyncFromUi(deviceId)
            else -> onPrimaryAction(deviceId, action)
        }
    }

    fun pauseSyncFromUi(deviceId: String): SyncPauseResult = applySyncActionResult(pool.pauseSyncDetailed(deviceId))

    fun resumeSyncFromUi(deviceId: String): SyncPauseResult {
        val result = pool.resumeSyncDetailed(deviceId)
        if (result is SyncPauseResult.Ok && result.resumed) sessionManager?.resetHealth(deviceId)
        return applySyncActionResult(result)
    }

    /** FR-26：从瓦片菜单直接切换主控；即时生效、无需确认，成功/拒绝均给出提示。 */
    fun setMasterFromUi(deviceId: String): SyncMasterSwitchResult =
        applyMasterSwitchResult(pool.setMasterDetailed(deviceId))

    private fun applyMasterSwitchResult(result: SyncMasterSwitchResult): SyncMasterSwitchResult {
        lastMasterSwitchResult = result
        when (result) {
            is SyncMasterSwitchResult.Ok -> {
                lastSyncNotice = result.notice
                syncGroupPanel.noticeLabel.text = result.notice
                onSyncNotice(result.notice)
                sessionManager?.notifySyncState()
            }
            is SyncMasterSwitchResult.Rejected -> {
                lastSyncNotice = result.reason
                syncGroupPanel.noticeLabel.text = result.reason
                onSyncNotice(result.reason)
            }
        }
        refresh()
        return result
    }

    private fun applySyncActionResult(result: SyncPauseResult): SyncPauseResult {
        lastPauseResult = result
        when (result) {
            is SyncPauseResult.Ok -> {
                lastSyncNotice = null
                syncGroupPanel.noticeLabel.text = if (result.resumed) "" else "已暂停同步，可继续在本机单机操作"
                sessionManager?.notifySyncState()
            }
            is SyncPauseResult.Rejected -> {
                lastSyncNotice = result.reason
                syncGroupPanel.noticeLabel.text = result.reason
                onSyncNotice(result.reason)
            }
        }
        refresh()
        return result
    }

    private fun attachGestureListeners(entry: TerminalEntry, tile: TerminalTileView) {
        val gestures = gestureController ?: return
        val surface = tile.videoSurface
        fun sample(e: MouseEvent): PointerSample {
            val fit = surface.fitRect()
            val rx = if (fit.isEmpty) 0.0 else fit.x.toDouble()
            val ry = if (fit.isEmpty) 0.0 else fit.y.toDouble()
            val rw = if (fit.isEmpty) surface.width.coerceAtLeast(1).toDouble() else fit.width.toDouble()
            val rh = if (fit.isEmpty) surface.height.coerceAtLeast(1).toDouble() else fit.height.toDouble()
            return PointerSample.fromContentRect(e.x.toDouble(), e.y.toDouble(), rx, ry, rw, rh, System.currentTimeMillis())
        }
        fun consume(result: BroadcastDispatchResult) {
            lastGestureResult = result
            applyPointerMirror(result.pointerMirror)
            when (result.outcome) {
                BroadcastOutcome.BLOCKED_SLAVE -> {
                    tileViews[entry.deviceId]?.flashBlocked(result.notice ?: BroadcastGestureController.MASTER_SLAVE_BLOCKED_MESSAGE)
                    result.notice?.let(onSyncNotice)
                }
                BroadcastOutcome.IGNORED_BUSY -> result.notice?.let(onSyncNotice)
                else -> Unit
            }
        }
        surface.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                consume(gestures.pointerDown(entry.deviceId, sample(e)))
            }

            override fun mouseReleased(e: MouseEvent) {
                // 被拦截/源锁定的按下没有开启手势：抬起不产生 NO_SOURCE 覆盖提示
                if (gestures.isGestureActive && gestures.activeSourceId == entry.deviceId) {
                    consume(gestures.pointerUp(entry.deviceId, sample(e)))
                }
            }
        })
        surface.addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                if (gestures.isGestureActive && gestures.activeSourceId == entry.deviceId) {
                    consume(gestures.pointerMove(entry.deviceId, sample(e)))
                }
            }
        })
    }

    /** 更新全部瓦片的实时指针镜像：参与者显示同一点，其余隐藏；null 清空。 */
    fun applyPointerMirror(state: PointerMirrorState?) {
        for ((id, tile) in tileViews) {
            if (state != null && state.active && id in state.participants) {
                tile.showPointerMirror(state.x, state.y)
            } else {
                tile.clearPointerMirror()
            }
        }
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
            // FR-23 / FR-26：设为主控仅在主从模式且该台为可用从控成员时提供；全广播模式不提供。
            // FR-21：批量任务期间保留入口但禁用并给出锁定提示。
            if (SyncUiFormatter.canSetMaster(pool, deviceId)) {
                addSeparator()
                add(JMenuItem("设为主控").apply {
                    name = "tile-menu-set-master-$deviceId"
                    addActionListener { setMasterFromUi(deviceId) }
                })
            } else if (pool.batchTaskActive && pool.syncEnabled && pool.syncMode == SyncBroadcastMode.MASTER_SLAVE) {
                val batchTarget = pool.get(deviceId)
                if (batchTarget != null && batchTarget.syncRole == SyncRole.SLAVE &&
                    batchTarget.sessionState == TerminalSessionState.ACTIVE && !batchTarget.security.restricted
                ) {
                    addSeparator()
                    add(JMenuItem("设为主控").apply {
                        name = "tile-menu-set-master-$deviceId"
                        isEnabled = false
                        toolTipText = BatchSyncMessages.LOCKED
                        addActionListener { setMasterFromUi(deviceId) }
                    })
                }
            }
            // FR-25：暂停/恢复该台同步（暂停后保留会话、画面、授权与组内位置）
            val target = pool.get(deviceId)
            if (pool.syncEnabled && target != null && target.syncRole != SyncRole.NOT_IN_GROUP) {
                addSeparator()
                if (target.syncRole == SyncRole.PAUSED) {
                    val reason = SyncUiFormatter.resumeBlockReason(pool, deviceId)
                    add(JMenuItem("恢复同步").apply {
                        name = "tile-menu-resume-$deviceId"
                        isEnabled = if (pool.batchTaskActive) false else true
                        toolTipText = reason ?: "校验该台仍可控制后恢复同步广播"
                        addActionListener { resumeSyncFromUi(deviceId) }
                    })
                } else {
                    val reason = SyncUiFormatter.pauseBlockReason(pool, deviceId)
                    add(JMenuItem("暂停同步").apply {
                        name = "tile-menu-pause-$deviceId"
                        isEnabled = reason == null
                        toolTipText = reason ?: "暂停该台同步；可继续在本台单机操作，不广播"
                        addActionListener { pauseSyncFromUi(deviceId) }
                    })
                }
            }
        }
    }

    private fun showTileMenu(deviceId: String) {
        val menu = buildTileMenu(deviceId) ?: return
        val anchor = tileViews[deviceId]?.menuButton ?: this
        menu.show(anchor, 0, anchor.height)
    }

    /** FR-16：在当前空白格打开设备池/发现列表；未配置候选来源时返回 null。 */
    fun buildAddTerminalDialog(): AddTerminalDialog? {
        val source = deviceCandidateSource ?: return null
        return AddTerminalDialog(SwingUtilities.getWindowAncestor(this), pool, source, onRefreshDiscovery)
    }

    private fun showAddTerminalDialog() {
        val dialog = buildAddTerminalDialog() ?: return
        lastAddDialog = dialog
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
    }

    /** FR-17：构建批量签到确认面板（默认同步组内 ACTIVE 终端，可增删目标）。 */
    fun buildBatchCheckinDialog(): BatchCheckinConfirmDialog =
        BatchCheckinConfirmDialog(SwingUtilities.getWindowAncestor(this), pool) { targets ->
            // FR-18/FR-19：确认后立即启动内置签到序列，并打开逐台进度面板（可取消剩余）。
            startBatchRound(targets, isRetry = false)
        }

    /** FR-19：构建逐台进度面板；「取消剩余」直接驱动 [BatchCheckinRunner.cancelRemaining]。 */
    fun buildBatchCheckinProgressDialog(): BatchCheckinProgressDialog =
        BatchCheckinProgressDialog(
            SwingUtilities.getWindowAncestor(this),
            pool,
            onCancelRemaining = { batchRunner?.cancelRemaining() },
        )

    /** FR-20：构建汇总结果弹窗；「重试失败项」只重跑失败/超时/未授权终端。 */
    fun buildBatchCheckinResultDialog(snapshot: BatchCheckinSnapshot): BatchCheckinResultDialog =
        BatchCheckinResultDialog(
            SwingUtilities.getWindowAncestor(this),
            pool,
            snapshot,
            onRetry = { retryBatchFailed() },
        )

    /**
     * FR-20：一键重试上一轮失败/超时/未授权的终端，重新执行完整内置序列；
     * 已完成/已取消终端不重跑，设备池中已完成终端的批量状态保持不变。
     */
    fun retryBatchFailed(): Boolean {
        val runner = batchRunner ?: return false
        if (runner.isRunning) return false
        val snapshot = lastBatchCompletedSnapshot ?: runner.snapshot()
        val targets = BatchCheckinResultPresenter.retryableDeviceIds(snapshot)
        if (targets.isEmpty()) return false
        return startBatchRound(targets, isRetry = true)
    }

    private fun startBatchRound(targets: List<String>, isRetry: Boolean): Boolean {
        val distinctTargets = targets.distinct()
        if (distinctTargets.isEmpty()) return false
        val runner = batchRunner
        if (runner != null && runner.isRunning) return false
        if (pool.batchTaskActive || batchSyncLockHeld) return false
        if (isRetry) {
            lastBatchRetryTargets = distinctTargets
        } else {
            lastBatchStartTargets = distinctTargets
            lastBatchRetryTargets = null
        }
        onBatchStart(distinctTargets)
        if (runner == null) return false
        // FR-21：确认开始/重试前先收口进行中的手势并暂停广播，批量期间锁定全部同步配置。
        gestureController?.cancelActive()
        applyPointerMirror(null)
        beginBatchSyncExclusion()
        val progress = buildBatchCheckinProgressDialog()
        val previousProgress = lastBatchProgressDialog
        lastBatchProgressDialog = progress
        if (previousProgress != null && previousProgress !== progress) previousProgress.dispose()
        val previousResult = lastBatchResultDialog
        lastBatchResultDialog = null
        if (previousResult != null) previousResult.dispose()
        val started = runner.start(distinctTargets)
        if (!started) {
            progress.dispose()
            if (lastBatchProgressDialog === progress) lastBatchProgressDialog = null
            abortBatchSyncExclusion()
            return false
        }
        if (runner.isRunning) {
            progress.setLocationRelativeTo(this)
            progress.isVisible = true
        } else {
            // 目标全部在启动时即判定失败/未授权时，onFinished 可能在 start 内已同步触发。
            progress.dispose()
            lastBatchResultDialog?.let {
                it.setLocationRelativeTo(this)
                it.isVisible = true
            }
        }
        return true
    }

    /** FR-17：点击工具栏「批量签到」弹出确认面板。 */
    fun openBatchCheckinDialog(): BatchCheckinConfirmDialog {
        val dialog = buildBatchCheckinDialog()
        lastBatchCheckinDialog = dialog
        dialog.setLocationRelativeTo(this)
        dialog.isVisible = true
        return dialog
    }

    private fun emptySlotTile(slotIndex: Int, layout: LayoutMode): JPanel {
        val button = JButton(WorkspaceLayoutController.EMPTY_SLOT_LABEL).apply {
            name = "empty-slot-$slotIndex"
            isFocusPainted = false
            toolTipText = "打开设备池/发现列表添加终端"
            addActionListener {
                onAddTerminal(slotIndex)
                if (deviceCandidateSource != null) showAddTerminalDialog()
            }
        }
        val hint = JLabel(controller.emptySlotHint(layout) ?: "").apply {
            name = "empty-slot-hint-$slotIndex"
            horizontalAlignment = SwingConstants.CENTER
            font = font.deriveFont(12f)
        }
        emptySlotButtons += button
        emptySlotHints += hint
        return JPanel(BorderLayout(0, 4)).apply {
            name = "empty-slot-tile-$slotIndex"
            preferredSize = Dimension(160, 120)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createDashedBorder(java.awt.Color(0xE2E8F0.toInt()), 1f, 4f, 4f, true),
                BorderFactory.createEmptyBorder(4, 4, 4, 4),
            )
            add(button, BorderLayout.CENTER)
            add(hint, BorderLayout.SOUTH)
            emptySlotTiles += this
        }
    }

    companion object {
        /** FR-27：200ms 周期足以让 1.5s 滞后与 5s 自动暂停在 1s 内呈现与收口。 */
        const val HEALTH_CHECK_INTERVAL_MS = 200

        /** FR-18：批量签到状态机推进周期（统计到达、步骤间隔与超时判定的检查粒度）。 */
        const val BATCH_TICK_INTERVAL_MS = 50

        /** FR-20/FR-29：批量签到结果的事件日志类型（只含结果码/台数/耗时）。 */
        const val EVENT_BATCH_CHECKIN = "batch_checkin"
    }
}