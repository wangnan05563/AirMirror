package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane

/** FR-19：单台终端在进度面板中的展示行。 */
data class BatchCheckinProgressRow(
    val deviceId: String,
    val displayName: String,
    val statusText: String,
)

/** FR-19：进度面板一次渲染所需的纯数据视图状态（无 Swing 依赖，便于无头环境单测）。 */
data class BatchCheckinProgressViewState(
    val title: String,
    val countText: String,
    val footerText: String,
    val message: String,
    val progressPercent: Int,
    val cancelEnabled: Boolean,
    val cancelText: String,
    val rows: List<BatchCheckinProgressRow>,
)

object BatchCheckinProgressPresenter {
    fun present(
        snapshot: BatchCheckinSnapshot,
        totalSteps: Int = BatchCheckinBuiltIn.STEPS.size,
    ): BatchCheckinProgressViewState {
        val total = snapshot.items.size
        val finished = snapshot.items.count { it.status != BatchItemStatus.WAITING && it.status != BatchItemStatus.RUNNING }
        val message = when {
            snapshot.cancelRequested && snapshot.running -> "正在取消剩余……"
            snapshot.running -> "正在按 $totalSteps 步序列逐台执行。"
            else -> "批量签到已结束。"
        }
        return BatchCheckinProgressViewState(
            title = if (snapshot.running) "正在批量签到" else "批量签到进度",
            countText = "$finished / $total",
            footerText = "已完成 $finished / $total 台",
            message = message,
            progressPercent = if (total == 0) 0 else (finished * 100 / total).coerceIn(0, 100),
            cancelEnabled = snapshot.running && !snapshot.cancelRequested,
            cancelText = if (snapshot.cancelRequested && snapshot.running) "正在取消剩余…" else "取消剩余",
            rows = snapshot.items.map { BatchCheckinProgressRow(it.deviceId, it.displayName, it.progressText) },
        )
    }
}

/**
 * FR-19 批量签到进度面板：逐台展示「等待中 / 执行中 i/N 步 / 已执行（注入成功）/ 失败 / 超时 / 未授权 / 已取消」
 * 与原因，提供总完成数/进度条与「取消剩余」按钮。
 *
 * 本面板只负责展示与取消回调；状态机由 [BatchCheckinRunner] 提供，每次快照变化调用 [render]。
 */
class BatchCheckinProgressDialog(
    owner: Window?,
    private val pool: TerminalPoolModel,
    private val onCancelRemaining: () -> Unit = {},
    private val totalSteps: Int = BatchCheckinBuiltIn.STEPS.size,
) : JDialog(owner, "正在批量签到", ModalityType.MODELESS) {

    val titleLabel = JLabel("正在批量签到").apply {
        name = "batch-progress-title"
        font = font.deriveFont(Font.BOLD, 15f)
    }
    val countLabel = JLabel("0 / 0").apply {
        name = "batch-progress-count"
        font = font.deriveFont(Font.BOLD, 13f)
        foreground = Color(0x1D4ED8)
    }
    val messageLabel = JLabel("正在按 $totalSteps 步序列逐台执行。").apply {
        name = "batch-progress-message"
        font = font.deriveFont(12f)
    }
    val progressBar = JProgressBar(0, 100).apply {
        name = "batch-progress-bar"
        isStringPainted = false
        value = 0
    }
    val rowsContainer = JPanel().apply {
        name = "batch-progress-rows"
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }
    val footerLabel = JLabel("已完成 0 / 0 台").apply {
        name = "batch-progress-footer"
        font = font.deriveFont(12f)
    }
    val cancelRemainingButton = JButton("取消剩余").apply {
        name = "batch-progress-cancel"
        isFocusPainted = false
        toolTipText = "未开始终端立即标已取消；执行中终端完成当前步骤后停止，不重发后续步骤"
        addActionListener { requestCancelRemaining() }
    }

    /** 逐台进度标签，按 deviceId 索引（name=batch-progress-status-<id>）。 */
    val rowStatusLabels: MutableMap<String, JLabel> = LinkedHashMap()
    private val rowNameLabels: MutableMap<String, JLabel> = LinkedHashMap()
    private var renderedIds: List<String> = emptyList()

    var lastSnapshot: BatchCheckinSnapshot? = null
        private set
    var cancelRequestClicks: Int = 0
        private set
    private var cancelPending: Boolean = false

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                if (lastSnapshot?.running != true) dispose()
            }
        })
        val rowsScroll = JScrollPane(rowsContainer).apply {
            name = "batch-progress-scroll"
            preferredSize = Dimension(520, 190)
            border = BorderFactory.createLineBorder(Color(0xE2E8F0))
        }
        val footer = JPanel(BorderLayout(8, 0)).apply {
            name = "batch-progress-footer-row"
            border = BorderFactory.createEmptyBorder(2, 0, 0, 0)
            add(footerLabel, BorderLayout.WEST)
            add(
                JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply { add(cancelRemainingButton) },
                BorderLayout.EAST,
            )
        }
        contentPane = JPanel(BorderLayout(0, 8)).apply {
            name = "batch-progress-panel"
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(
                JPanel(BorderLayout(0, 5)).apply {
                    name = "batch-progress-header"
                    isOpaque = false
                    add(
                        JPanel(BorderLayout(8, 0)).apply {
                            isOpaque = false
                            add(titleLabel, BorderLayout.WEST)
                            add(countLabel, BorderLayout.EAST)
                        },
                        BorderLayout.NORTH,
                    )
                    add(messageLabel, BorderLayout.CENTER)
                    add(progressBar, BorderLayout.SOUTH)
                },
                BorderLayout.NORTH,
            )
            add(rowsScroll, BorderLayout.CENTER)
            add(footer, BorderLayout.SOUTH)
        }
        minimumSize = Dimension(560, 340)
        pack()
    }

    /** 用最新 runner 快照刷新逐台状态、完成数/进度条、取消按钮可用态。 */
    fun render(snapshot: BatchCheckinSnapshot) {
        lastSnapshot = snapshot
        cancelPending = snapshot.running && snapshot.cancelRequested
        val view = BatchCheckinProgressPresenter.present(snapshot, totalSteps)
        titleLabel.text = view.title
        countLabel.text = view.countText
        footerLabel.text = view.footerText
        messageLabel.text = view.message
        progressBar.value = view.progressPercent
        cancelRemainingButton.isEnabled = view.cancelEnabled
        cancelRemainingButton.text = view.cancelText
        val ids = snapshot.items.map { it.deviceId }
        if (ids != renderedIds) rebuildRows(snapshot)
        for (row in view.rows) {
            val statusLabel = rowStatusLabels[row.deviceId] ?: continue
            statusLabel.text = row.statusText
            statusLabel.toolTipText = row.statusText
            statusLabel.foreground = statusColor(snapshot.items.first { it.deviceId == row.deviceId }.status)
        }
        rowsContainer.revalidate()
        rowsContainer.repaint()
    }

    /** 点击「取消剩余」的受控入口；返回是否真正发出取消回调（重复点击/已结束为 false）。 */
    fun requestCancelRemaining(): Boolean {
        val snapshot = lastSnapshot ?: return false
        if (!snapshot.running || snapshot.cancelRequested || cancelPending) return false
        cancelPending = true
        cancelRequestClicks++
        cancelRemainingButton.isEnabled = false
        cancelRemainingButton.text = "正在取消剩余…"
        onCancelRemaining()
        return true
    }

    fun statusText(deviceId: String): String? = rowStatusLabels[deviceId]?.text

    private fun rebuildRows(snapshot: BatchCheckinSnapshot) {
        rowsContainer.removeAll()
        rowStatusLabels.clear()
        rowNameLabels.clear()
        renderedIds = snapshot.items.map { it.deviceId }
        for (item in snapshot.items) {
            val entry = pool.get(item.deviceId)
            val nameLabel = JLabel(entry?.displayName ?: item.displayName).apply {
                name = "batch-progress-name-${item.deviceId}"
                font = font.deriveFont(12f)
            }
            val statusLabel = JLabel(item.progressText).apply {
                name = "batch-progress-status-${item.deviceId}"
                font = font.deriveFont(Font.BOLD, 12f)
                toolTipText = item.progressText
                foreground = statusColor(item.status)
            }
            rowNameLabels[item.deviceId] = nameLabel
            rowStatusLabels[item.deviceId] = statusLabel
            rowsContainer.add(
                JPanel(BorderLayout(8, 0)).apply {
                    name = "batch-progress-row-${item.deviceId}"
                    isOpaque = false
                    border = BorderFactory.createEmptyBorder(4, 6, 4, 6)
                    maximumSize = Dimension(Int.MAX_VALUE, 30)
                    alignmentX = LEFT_ALIGNMENT
                    add(nameLabel, BorderLayout.WEST)
                    add(statusLabel, BorderLayout.EAST)
                },
            )
        }
    }

    private fun statusColor(status: BatchItemStatus): Color = when (status) {
        BatchItemStatus.WAITING -> Color(0x64748B)
        BatchItemStatus.RUNNING -> Color(0x1D4ED8)
        BatchItemStatus.SUCCESS -> Color(0x15803D)
        BatchItemStatus.FAILED, BatchItemStatus.TIMEOUT, BatchItemStatus.UNAUTHORIZED -> Color(0xB91C1C)
        BatchItemStatus.CANCELLED -> Color(0xB45309)
    }
}