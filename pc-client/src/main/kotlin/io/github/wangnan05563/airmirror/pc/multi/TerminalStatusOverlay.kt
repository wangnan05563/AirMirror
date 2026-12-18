package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel

/**
 * 终端瓦片状态覆盖层（FR-04 / FR-09）：渲染 [TerminalVisualState] 的徽标、文案与主操作。
 * 只负责展示与回调主操作，具体会话动作由工作区控制器接入，便于无头单测映射逻辑。
 */
class TerminalStatusOverlay(
    private val onAction: (TerminalPrimaryAction) -> Unit = {},
) : JPanel(BorderLayout(8, 4)) {

    private val badgeLabel = JLabel().apply {
        font = font.deriveFont(Font.BOLD, 14f)
    }
    private val messageLabel = JLabel().apply {
        font = font.deriveFont(12f)
    }
    private val actionButton = JButton().apply {
        isFocusPainted = false
        addActionListener { onAction(currentAction) }
    }
    private var currentAction: TerminalPrimaryAction = TerminalPrimaryAction.NONE

    init {
        isOpaque = false
        border = BorderFactory.createEmptyBorder(8, 10, 8, 10)
        add(badgeLabel, BorderLayout.NORTH)
        add(messageLabel, BorderLayout.CENTER)
        add(actionButton, BorderLayout.EAST)
    }

    fun render(visual: TerminalVisualState) {
        badgeLabel.text = visual.badge ?: visual.statusLabel
        badgeLabel.foreground = toneColor(visual.tone)
        val text = listOfNotNull(visual.overlayText ?: visual.statusLabel, visual.syncLabel, visual.batchLabel)
            .distinct()
            .joinToString(" · ")
        messageLabel.text = text
        messageLabel.foreground = toneColor(visual.tone)
        currentAction = visual.primaryAction
        val label = visual.primaryActionLabel
        actionButton.isVisible = visual.primaryAction != TerminalPrimaryAction.NONE && !label.isNullOrBlank()
        actionButton.text = label.orEmpty()
    }

    companion object {
        fun toneColor(tone: TerminalVisualTone): Color = when (tone) {
            TerminalVisualTone.NEUTRAL -> Color(0x6B7280)
            TerminalVisualTone.INFO -> Color(0x2563EB)
            TerminalVisualTone.SUCCESS -> Color(0x059669)
            TerminalVisualTone.WARNING -> Color(0xB45309)
            TerminalVisualTone.DANGER -> Color(0xDC2626)
        }
    }
}