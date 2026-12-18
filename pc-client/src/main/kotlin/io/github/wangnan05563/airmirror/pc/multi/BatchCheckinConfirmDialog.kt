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
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane

/** FR-18：内置序列手势（仅回放已授权的 P2A 点击手势，不做截图/OCR 或脚本执行）。 */
sealed class CheckinGesture {
    /** 归一化坐标点击（x/y 为 0..1 屏幕比例）。 */
    data class Tap(val x: Double, val y: Double) : CheckinGesture()
}

/** FR-18：MVP 内置固定签到序列的步骤摘要（v4.1 才支持录制/自定义）。 */
data class CheckinStepSummary(
    val index: Int,
    val label: String,
    val gesture: CheckinGesture? = null,
)

object BatchCheckinBuiltIn {
    /**
     * 内置默认签到序列：打开签到页 → 点击签到。
     * 两步均为固定归一化点击（底部导航「签到页」入口与页面签到按钮），不含文字输入/脚本/OCR。
     */
    val STEPS: List<CheckinStepSummary> = listOf(
        CheckinStepSummary(1, "打开签到页", CheckinGesture.Tap(0.5, 0.82)),
        CheckinStepSummary(2, "点击签到", CheckinGesture.Tap(0.5, 0.72)),
    )

    const val SEQUENCE_NAME: String = "默认签到"
    const val STEP_INTERVAL_MS: Long = 500L
    const val STEP_INTERVAL_LABEL: String = "500 ms"

    fun estimateDurationMs(targetCount: Int): Long =
        STEPS.size.toLong() * STEP_INTERVAL_MS * targetCount.coerceAtLeast(0)

    fun summaryText(): String =
        "$SEQUENCE_NAME（${STEPS.joinToString(" → ") { it.label }}），共 ${STEPS.size} 步"

    fun estimateText(targetCount: Int): String {
        val count = targetCount.coerceAtLeast(0)
        val seconds = estimateDurationMs(count) / 1000.0
        val secondsText = if (seconds % 1.0 == 0.0) seconds.toLong().toString() else String.format("%.1f", seconds)
        return "预计耗时约 ${secondsText} 秒（${STEPS.size} 步 × $STEP_INTERVAL_LABEL × $count 台）"
    }
}

/** FR-17：确认面板中的一台终端（仅已授权可控制终端可选，其余展示不可选原因）。 */
data class BatchTargetOption(
    val entry: TerminalEntry,
    val selectable: Boolean,
    val stateText: String,
    val disabledReason: String?,
)

object BatchCheckinPlanner {
    /** 默认目标：同步组内 ACTIVE（可控制）终端；未加入同步组的已授权终端可供手动增选。 */
    fun defaultTargetIds(pool: TerminalPoolModel): List<String> =
        pool.entries()
            .filter { it.syncRole != SyncRole.NOT_IN_GROUP && it.controllable }
            .map { it.deviceId }

    fun targetOptions(pool: TerminalPoolModel): List<BatchTargetOption> =
        pool.entries().map { entry ->
            val denial = entry.security.denialReason()
            val selectable = entry.controllable
            val stateText = when {
                selectable -> "已授权 · 可执行"
                denial != null -> "不可选 · $denial"
                entry.sessionState == TerminalSessionState.OFFLINE -> "离线 · 不可选"
                entry.sessionState == TerminalSessionState.ACTIVE -> "不可选 · ${entry.sessionState.label}"
                else -> "只读 · 未授权"
            }
            BatchTargetOption(
                entry = entry,
                selectable = selectable,
                stateText = stateText,
                disabledReason = if (selectable) null else {
                    denial ?: when (entry.sessionState) {
                        TerminalSessionState.OFFLINE -> "终端离线，不可选"
                        TerminalSessionState.ACTIVE -> "该终端当前不可控制，不可选"
                        else -> "终端未授权控制，不可选（${entry.sessionState.label}）"
                    }
                },
            )
        }
}

/**
 * FR-17 批量签到确认面板：列出目标终端（默认同步组内 ACTIVE 终端，可增删）、
 * 内置序列摘要（步骤数）与预计耗时，并提供「开始签到 / 取消」。
 */
class BatchCheckinConfirmDialog(
    owner: Window?,
    private val pool: TerminalPoolModel,
    private val onStart: (List<String>) -> Unit = {},
) : JDialog(owner, "批量签到", ModalityType.MODELESS) {

    val titleLabel = JLabel("批量签到").apply {
        name = "batch-confirm-title"
        font = font.deriveFont(Font.BOLD, 15f)
    }
    val descriptionLabel = JLabel(
        "<html>对选中的终端依次执行内置默认签到序列。执行期间禁止手势广播并锁定同步配置：启动时同步已开启则自动暂停、结束后恢复；未开启则保持关闭。<br>MVP「成功」= 协议层注入成功，不代表业务页面已完成签到。</html>",
    ).apply {
        name = "batch-confirm-description"
        font = font.deriveFont(12f)
    }
    val sequenceLabel = JLabel(BatchCheckinBuiltIn.summaryText()).apply {
        name = "batch-sequence-summary"
        font = font.deriveFont(12f)
    }
    val targetRowsContainer = JPanel().apply {
        name = "batch-target-rows"
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }
    val selectedCountLabel = JLabel().apply {
        name = "batch-selected-count"
        font = font.deriveFont(12f)
    }
    val etaLabel = JLabel().apply {
        name = "batch-eta"
        font = font.deriveFont(Font.BOLD, 12f)
        foreground = Color(0x1D4ED8)
    }
    val startButton = JButton("开始签到").apply {
        name = "batch-start"
        isFocusPainted = false
        addActionListener { start() }
    }
    val cancelButton = JButton("取消").apply {
        name = "batch-cancel"
        isFocusPainted = false
        addActionListener { cancel() }
    }

    val targetChecks: MutableMap<String, JCheckBox> = LinkedHashMap()
    val targetOptions: List<BatchTargetOption>
    var selectedTargetIds: List<String> = emptyList()
        private set
    var startedTargetIds: List<String>? = null
        private set
    var cancelled: Boolean = false
        private set

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        targetOptions = BatchCheckinPlanner.targetOptions(pool)
        val defaultSelected = BatchCheckinPlanner.defaultTargetIds(pool).toSet()
        selectedTargetIds = targetOptions.map { it.entry.deviceId }.filter { it in defaultSelected }

        for (option in targetOptions) {
            val entry = option.entry
            val check = JCheckBox(entry.displayName).apply {
                name = "batch-target-${entry.deviceId}"
                isSelected = entry.deviceId in defaultSelected
                isEnabled = option.selectable
                toolTipText = option.disabledReason ?: "勾选/取消以增删本次批量签到目标"
                isFocusPainted = false
                alignmentX = LEFT_ALIGNMENT
                addActionListener {
                    selectedTargetIds = selectedIdsFromChecks()
                    updateSummary()
                }
            }
            targetChecks[entry.deviceId] = check
            targetRowsContainer.add(
                JPanel(BorderLayout(8, 0)).apply {
                    name = "batch-target-row-${entry.deviceId}"
                    isOpaque = false
                    border = BorderFactory.createEmptyBorder(3, 2, 3, 2)
                    maximumSize = Dimension(Int.MAX_VALUE, 30)
                    alignmentX = LEFT_ALIGNMENT
                    add(check, BorderLayout.WEST)
                    add(
                        JLabel(option.stateText).apply {
                            name = "batch-target-state-${entry.deviceId}"
                            font = font.deriveFont(11f)
                            foreground = if (option.selectable) Color(0x15803D) else Color(0x64748B)
                        },
                        BorderLayout.EAST,
                    )
                },
            )
        }

        val footer = JPanel(BorderLayout(8, 0)).apply {
            name = "batch-confirm-footer"
            add(
                JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(selectedCountLabel)
                    add(etaLabel)
                },
                BorderLayout.WEST,
            )
            add(
                JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                    add(cancelButton)
                    add(startButton)
                },
                BorderLayout.EAST,
            )
        }
        val targetList = JScrollPane(targetRowsContainer).apply {
            name = "batch-target-scroll"
            preferredSize = Dimension(440, 180)
            border = BorderFactory.createLineBorder(Color(0xE2E8F0))
        }
        contentPane = JPanel(BorderLayout(0, 8)).apply {
            name = "batch-confirm-panel"
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(
                JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    isOpaque = false
                    add(titleLabel)
                    add(javax.swing.Box.createVerticalStrut(4))
                    add(descriptionLabel)
                    add(javax.swing.Box.createVerticalStrut(6))
                    add(sequenceLabel)
                },
                BorderLayout.NORTH,
            )
            add(targetList, BorderLayout.CENTER)
            add(footer, BorderLayout.SOUTH)
        }
        minimumSize = Dimension(500, 380)
        pack()
        updateSummary()
    }

    private fun selectedIdsFromChecks(): List<String> =
        targetOptions.map { it.entry.deviceId }.filter { targetChecks[it]?.isSelected == true }

    private fun updateSummary() {
        val count = selectedTargetIds.size
        selectedCountLabel.text = "已选 $count 台"
        etaLabel.text = BatchCheckinBuiltIn.estimateText(count)
        startButton.isEnabled = count > 0
        startButton.toolTipText = if (count > 0) "开始批量签到" else "至少选择 1 台已授权终端"
    }

    /** 点击「开始签到」：确认当前勾选目标并回调；不自动关闭前由调用方/后续任务接管。 */
    fun start(): List<String> {
        val ids = selectedIdsFromChecks()
        selectedTargetIds = ids
        if (ids.isEmpty()) {
            updateSummary()
            return emptyList()
        }
        startedTargetIds = ids
        isVisible = false
        onStart(ids)
        dispose()
        return ids
    }

    /** 点击「取消」：关闭面板且不触发任何执行。 */
    fun cancel() {
        cancelled = true
        isVisible = false
        dispose()
    }
}