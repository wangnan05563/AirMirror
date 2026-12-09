package io.github.wangnan05563.airmirror.pc

import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import net.miginfocom.swing.MigLayout

/**
 * 授权弹窗的可视内容。抽出来使无桌面会话也能离屏渲染成证据图；
 * 弹窗 [PcControlAuthorizationDialog] 仍负责倒计时、默认拒绝与模态生命周期。
 */
internal fun buildAuthorizationContent(
    request: PcControlRequest,
    countdownLabel: JLabel,
    allowButton: JButton,
    denyButton: JButton,
): JPanel {
    val card = PcCard(MigLayout("insets 0, gapy ${PcTheme.scale(10)}, fillx, wrap 1", "[grow,fill]"))
    card.style(paddingDp = 16)

    card.add(
        JLabel(PcControlCopy.headline(request)).apply {
            font = PcTheme.font(16f, bold = true)
            foreground = PcTheme.textPrimary
        },
        "growx",
    )
    card.add(mutedLabel(PcControlCopy.source(request)), "growx")

    val scopes = JPanel(MigLayout("insets 0, gapy ${PcTheme.scale(6)}, fillx, wrap 1", "[grow,fill]"))
    scopes.isOpaque = false
    scopes.add(scopeRow("可执行", request.actions.ifBlank { "点击、拖拽、返回键" }, PcTheme.ok), "growx")
    scopes.add(
        scopeRow("不可执行", "读取窗口文本、文件或剪贴板（需单独授权）", PcTheme.textSecondary),
        "growx",
    )
    card.add(scopes, "growx")
    card.add(countdownLabel, "growx")

    val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, PcTheme.scale(8), 0)).apply { isOpaque = false }
    buttons.add(denyButton)
    buttons.add(allowButton)
    PcUi.primary(allowButton)
    denyButton.font = PcTheme.font(14f)
    card.add(buttons, "growx")

    return JPanel(BorderLayout()).apply {
        background = PcTheme.surface
        add(card, BorderLayout.CENTER)
    }
}

private fun scopeRow(title: String, detail: String, color: java.awt.Color): JPanel {
    val row = JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}, fillx", "[][grow,fill]"))
    row.isOpaque = false
    row.add(
        JLabel(title).apply {
            font = PcTheme.font(12f, bold = true)
            foreground = color
        },
        "",
    )
    row.add(mutedLabel(detail), "growx")
    return row
}

private fun mutedLabel(text: String): JLabel = JLabel(text).apply {
    font = PcTheme.font(12f)
    foreground = PcTheme.textSecondary
}
