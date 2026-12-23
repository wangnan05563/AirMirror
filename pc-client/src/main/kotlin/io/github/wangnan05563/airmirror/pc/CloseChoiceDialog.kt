package io.github.wangnan05563.airmirror.pc

import java.awt.Dimension
import java.awt.event.KeyEvent
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.border.EmptyBorder
import net.miginfocom.swing.MigLayout

/**
 * T09230：点击主窗口关闭按钮时的询问框（模态）。
 *
 * 两个动作按钮 + 「记住此选择，下次不再提示」复选框；
 * 右上角关闭 / Esc 视为取消关闭（[result] 为 null），不替用户执行任何动作。
 */
class CloseChoiceDialog(
    owner: JFrame,
    preferences: ClosePreferences = ClosePreferences(),
) : JDialog(owner, "关闭 AirMirror PC", true) {

    internal val minimizeButton = JButton("最小化到托盘").apply {
        name = "close-minimize-to-tray"
        toolTipText = "隐藏主窗口并保留在系统托盘，投屏会话继续运行"
    }
    internal val exitButton = JButton("直接关闭应用").apply {
        name = "close-exit-app"
        toolTipText = "结束投屏并退出 AirMirror PC 进程"
    }
    internal val rememberBox = JCheckBox("记住此选择，下次不再提示", preferences.rememberChoice).apply {
        isOpaque = false
    }

    internal var result: CloseChoice? = null
        private set

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = false
        BrandIcon.install(this)

        minimizeButton.addActionListener { complete(CloseAction.MINIMIZE_TO_TRAY) }
        exitButton.addActionListener { complete(CloseAction.EXIT_APP) }
        rootPane.defaultButton = minimizeButton
        rootPane.registerKeyboardAction(
            { dispose() },
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW,
        )

        contentPane = JPanel(
            MigLayout("insets ${PcTheme.scale(18)}, gapy ${PcTheme.scale(10)}, fillx, wrap 1", "[grow,fill]"),
        ).apply {
            background = PcTheme.surface
            add(
                JLabel("关闭主窗口时希望执行什么操作？").apply {
                    font = PcTheme.font(14f, bold = true)
                    foreground = PcTheme.textPrimary
                },
                "growx",
            )
            add(
                JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}", "[grow,fill][grow,fill]")).apply {
                    isOpaque = false
                    add(minimizeButton, "growx, h ${PcTheme.scale(34)}!")
                    add(exitButton, "growx, h ${PcTheme.scale(34)}!")
                },
                "growx",
            )
            add(rememberBox, "growx")
        }
        (rootPane as JComponent).border = EmptyBorder(0, 0, 0, 0)
        pack()
        minimumSize = Dimension(PcTheme.scale(380), height)
        setLocationRelativeTo(owner)
    }

    /** 模态展示；右上角关闭 / Esc 返回 null（视为取消关闭，不执行任何动作）。 */
    fun showPrompt(): CloseChoice? {
        isVisible = true
        return result
    }

    internal fun complete(action: CloseAction) {
        result = CloseChoice(action, rememberBox.isSelected)
        isVisible = false
        dispose()
    }
}