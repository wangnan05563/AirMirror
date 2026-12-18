package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane

/** FR-20：一次批量签到（或失败项重试轮次）的汇总计数；超时按失败汇总，取消项单独列出。 */
data class BatchCheckinResultSummary(
    val success: Int,
    val failed: Int,
    val unauthorized: Int,
    val cancelled: Int,
) {
    val retryableCount: Int get() = failed + unauthorized
    val total: Int get() = success + failed + unauthorized + cancelled

    fun summaryText(): String {
        val base = "成功 $success 台，失败 $failed 台，未授权 $unauthorized 台"
        return if (cancelled > 0) "$base，已取消 $cancelled 台。" else "$base。"
    }

    /** 事件日志结果码：仅含状态分类与数量，不携带终端名称/地址等敏感信息。 */
    fun resultCode(): String {
        val hasFailure = failed > 0 || unauthorized > 0
        val hasCancelled = cancelled > 0
        return when {
            !hasFailure && !hasCancelled -> "OK"
            success > 0 || (hasFailure && hasCancelled) -> "PARTIAL"
            hasFailure -> "FAILED"
            else -> "CANCELLED"
        }
    }
}

/** FR-20：结果弹窗单台明细行（状态 + 失败步骤/错误码）。 */
data class BatchCheckinResultRow(
    val deviceId: String,
    val displayName: String,
    val statusText: String,
    val detailText: String,
    val retryable: Boolean,
)

data class BatchCheckinResultViewState(
    val title: String,
    val summary: BatchCheckinResultSummary,
    val summaryText: String,
    val descriptionText: String,
    val rows: List<BatchCheckinResultRow>,
    val retryableIds: List<String>,
    val showRetry: Boolean,
    val retryButtonText: String,
    val resultCode: String,
)

object BatchCheckinResultPresenter {
    fun summarize(snapshot: BatchCheckinSnapshot): BatchCheckinResultSummary {
        var success = 0
        var failed = 0
        var unauthorized = 0
        var cancelled = 0
        for (item in snapshot.items) {
            when (item.status) {
                BatchItemStatus.SUCCESS -> success++
                BatchItemStatus.FAILED, BatchItemStatus.TIMEOUT -> failed++
                BatchItemStatus.UNAUTHORIZED -> unauthorized++
                BatchItemStatus.CANCELLED -> cancelled++
                BatchItemStatus.WAITING, BatchItemStatus.RUNNING -> Unit
            }
        }
        return BatchCheckinResultSummary(success, failed, unauthorized, cancelled)
    }

    fun retryableDeviceIds(snapshot: BatchCheckinSnapshot): List<String> =
        snapshot.items.filter { it.isRetryableResult() }.map { it.deviceId }

    fun present(snapshot: BatchCheckinSnapshot): BatchCheckinResultViewState {
        val summary = summarize(snapshot)
        val rows = snapshot.items.map { item ->
            BatchCheckinResultRow(
                deviceId = item.deviceId,
                displayName = item.displayName,
                statusText = item.progressText,
                detailText = detailText(item),
                retryable = item.isRetryableResult(),
            )
        }
        val retryableIds = rows.filter { it.retryable }.map { it.deviceId }
        val description = buildString {
            append(summary.summaryText())
            append(" MVP「成功」表示协议层两步注入均成功，不代表业务页面已完成签到。")
            if (retryableIds.isNotEmpty()) {
                append(" 失败/未授权项可重试，重试将重新执行完整序列并保留已完成终端。")
            }
        }
        return BatchCheckinResultViewState(
            title = "签到完成",
            summary = summary,
            summaryText = summary.summaryText(),
            descriptionText = description,
            rows = rows,
            retryableIds = retryableIds,
            showRetry = retryableIds.isNotEmpty(),
            retryButtonText = "重试失败项（${retryableIds.size}）",
            resultCode = summary.resultCode(),
        )
    }

    private fun BatchCheckinItem.isRetryableResult(): Boolean =
        status == BatchItemStatus.FAILED || status == BatchItemStatus.TIMEOUT || status == BatchItemStatus.UNAUTHORIZED

    private fun detailText(item: BatchCheckinItem): String {
        val step = item.failedStep ?: item.currentStep.takeIf { it > 0 }
        val errorCode = item.errorCode ?: when (item.status) {
            BatchItemStatus.FAILED -> BatchCheckinRunner.ERROR_INJECTION_FAILED
            BatchItemStatus.TIMEOUT -> BatchCheckinRunner.ERROR_TIMEOUT
            BatchItemStatus.UNAUTHORIZED -> BatchCheckinRunner.ERROR_UNAUTHORIZED
            BatchItemStatus.CANCELLED -> BatchCheckinRunner.ERROR_CANCELLED
            else -> null
        }
        return when (item.status) {
            BatchItemStatus.SUCCESS -> "已完成 ${item.totalSteps}/${item.totalSteps} 步"
            BatchItemStatus.FAILED, BatchItemStatus.TIMEOUT -> {
                val stepText = if (step != null) "第 $step 步" else "未知步骤"
                "失败步骤：$stepText；错误码：${errorCode ?: "unknown"}"
            }
            BatchItemStatus.UNAUTHORIZED -> {
                val stepPrefix = if (step != null) "失败步骤：第 $step 步；" else ""
                "${stepPrefix}错误码：${errorCode ?: BatchCheckinRunner.ERROR_UNAUTHORIZED}"
            }
            BatchItemStatus.CANCELLED -> "错误码：${errorCode ?: BatchCheckinRunner.ERROR_CANCELLED}"
            BatchItemStatus.WAITING, BatchItemStatus.RUNNING -> "—"
        }
    }
}

/**
 * FR-20 批量签到结果弹窗：汇总「成功/失败/未授权（如有已取消另列）」、逐台明细（失败步骤与错误码）、
 * 失败/未授权项一键重试与完成关闭。明细默认展开，可通过按钮收起/展开。
 */
class BatchCheckinResultDialog(
    owner: Window?,
    private val pool: TerminalPoolModel,
    snapshot: BatchCheckinSnapshot,
    private val onRetry: (List<String>) -> Unit = {},
) : JDialog(owner, "签到完成", ModalityType.MODELESS) {

    val titleLabel = JLabel("签到完成").apply {
        name = "batch-result-title"
        font = font.deriveFont(Font.BOLD, 15f)
    }
    val summaryLabel = JLabel("").apply {
        name = "batch-result-summary"
        font = font.deriveFont(Font.BOLD, 13f)
        foreground = Color(0x1D4ED8)
    }
    val descriptionLabel = JLabel("").apply {
        name = "batch-result-description"
        font = font.deriveFont(12f)
    }
    val detailToggleButton = JButton("收起明细").apply {
        name = "batch-result-detail-toggle"
        isFocusPainted = false
        addActionListener { toggleDetails() }
    }
    val rowsContainer = JPanel().apply {
        name = "batch-result-rows"
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }
    val detailScroll = JScrollPane(rowsContainer).apply {
        name = "batch-result-details"
        preferredSize = Dimension(520, 190)
        border = BorderFactory.createLineBorder(Color(0xE2E8F0))
    }
    val retryButton = JButton("重试失败项").apply {
        name = "batch-result-retry"
        isFocusPainted = false
        addActionListener { requestRetry() }
    }
    val closeButton = JButton("完成").apply {
        name = "batch-result-close"
        isFocusPainted = false
        addActionListener { requestClose() }
    }

    val rowStatusLabels: MutableMap<String, JLabel> = LinkedHashMap()
    val rowDetailLabels: MutableMap<String, JLabel> = LinkedHashMap()
    private val rowNameLabels: MutableMap<String, JLabel> = LinkedHashMap()
    private var renderedIds: List<String> = emptyList()

    var lastViewState: BatchCheckinResultViewState? = null
        private set
    var detailsExpanded: Boolean = true
        private set
    var retryClicks: Int = 0
        private set
    var lastRetryRequestedIds: List<String> = emptyList()
        private set
    private var retryPending: Boolean = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        val footer = JPanel(BorderLayout(8, 0)).apply {
            name = "batch-result-footer"
            border = BorderFactory.createEmptyBorder(2, 0, 0, 0)
            add(detailToggleButton, BorderLayout.WEST)
            add(
                JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                    add(retryButton)
                    add(closeButton)
                },
                BorderLayout.EAST,
            )
        }
        contentPane = JPanel(BorderLayout(0, 8)).apply {
            name = "batch-result-panel"
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(
                JPanel(BorderLayout(0, 5)).apply {
                    name = "batch-result-header"
                    isOpaque = false
                    add(
                        JPanel(BorderLayout(8, 0)).apply {
                            isOpaque = false
                            add(titleLabel, BorderLayout.WEST)
                            add(summaryLabel, BorderLayout.EAST)
                        },
                        BorderLayout.NORTH,
                    )
                    add(descriptionLabel, BorderLayout.CENTER)
                },
                BorderLayout.NORTH,
            )
            add(detailScroll, BorderLayout.CENTER)
            add(footer, BorderLayout.SOUTH)
        }
        minimumSize = Dimension(560, 360)
        pack()
        render(snapshot)
    }

    fun render(snapshot: BatchCheckinSnapshot) {
        val view = BatchCheckinResultPresenter.present(snapshot)
        lastViewState = view
        titleLabel.text = view.title
        summaryLabel.text = view.summaryText
        descriptionLabel.text = "<html><body style='width:500px'>${view.descriptionText}</body></html>"
        retryButton.isVisible = view.showRetry
        retryButton.isEnabled = view.showRetry && !retryPending
        retryButton.text = if (retryPending) "正在重试…" else view.retryButtonText
        val ids = snapshot.items.map { it.deviceId }
        if (ids != renderedIds) rebuildRows(snapshot)
        for (row in view.rows) {
            val item = snapshot.items.first { it.deviceId == row.deviceId }
            rowStatusLabels[row.deviceId]?.apply {
                text = row.statusText
                toolTipText = row.statusText
                foreground = statusColor(item.status)
            }
            rowDetailLabels[row.deviceId]?.apply {
                text = row.detailText
                toolTipText = row.detailText
            }
        }
        rowsContainer.revalidate()
        rowsContainer.repaint()
    }

    /** 展开/收起逐台明细，返回切换后的展开态。 */
    fun toggleDetails(): Boolean {
        detailsExpanded = !detailsExpanded
        detailScroll.isVisible = detailsExpanded
        detailToggleButton.text = if (detailsExpanded) "收起明细" else "展开明细"
        rowsContainer.revalidate()
        rowsContainer.repaint()
        return detailsExpanded
    }

    /** 点击「重试失败项」的受控入口；仅在存在可重试终端且未重复点击时触发一次回调。 */
    fun requestRetry(): Boolean {
        val view = lastViewState ?: return false
        if (!view.showRetry || retryPending) return false
        retryPending = true
        retryClicks++
        lastRetryRequestedIds = view.retryableIds
        retryButton.isEnabled = false
        retryButton.text = "正在重试…"
        onRetry(view.retryableIds)
        return true
    }

    fun requestClose(): Boolean {
        dispose()
        return true
    }

    fun statusText(deviceId: String): String? = rowStatusLabels[deviceId]?.text

    fun detailText(deviceId: String): String? = rowDetailLabels[deviceId]?.text

    private fun rebuildRows(snapshot: BatchCheckinSnapshot) {
        rowsContainer.removeAll()
        rowStatusLabels.clear()
        rowDetailLabels.clear()
        rowNameLabels.clear()
        renderedIds = snapshot.items.map { it.deviceId }
        for (item in snapshot.items) {
            val entry = pool.get(item.deviceId)
            val nameLabel = JLabel(entry?.displayName ?: item.displayName).apply {
                name = "batch-result-name-${item.deviceId}"
                font = font.deriveFont(Font.BOLD, 12f)
            }
            val statusLabel = JLabel(item.progressText).apply {
                name = "batch-result-status-${item.deviceId}"
                font = font.deriveFont(Font.BOLD, 12f)
                toolTipText = item.progressText
                foreground = statusColor(item.status)
            }
            val detailLabel = JLabel("").apply {
                name = "batch-result-detail-${item.deviceId}"
                font = font.deriveFont(11f)
                foreground = Color(0x475569)
            }
            rowNameLabels[item.deviceId] = nameLabel
            rowStatusLabels[item.deviceId] = statusLabel
            rowDetailLabels[item.deviceId] = detailLabel
            rowsContainer.add(
                JPanel(BorderLayout(8, 2)).apply {
                    name = "batch-result-row-${item.deviceId}"
                    isOpaque = false
                    border = BorderFactory.createEmptyBorder(4, 6, 4, 6)
                    maximumSize = Dimension(Int.MAX_VALUE, 52)
                    alignmentX = LEFT_ALIGNMENT
                    add(
                        JPanel(BorderLayout(8, 0)).apply {
                            isOpaque = false
                            add(nameLabel, BorderLayout.WEST)
                            add(statusLabel, BorderLayout.EAST)
                        },
                        BorderLayout.NORTH,
                    )
                    add(detailLabel, BorderLayout.SOUTH)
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