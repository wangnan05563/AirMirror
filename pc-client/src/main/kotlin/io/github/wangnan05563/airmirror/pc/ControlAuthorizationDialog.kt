package io.github.wangnan05563.airmirror.pc

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.GridLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.Timer

/**
 * PC 被控授权弹窗（FR-02/FR-07）：设备名、来源、可执行操作、30 秒倒计时；
 * 默认按钮是「拒绝」，30 秒归零自动拒绝，关闭窗口等同拒绝。
 */
class PcControlAuthorizationDialog(
    owner: Frame?,
    private val request: PcControlRequest,
) : JDialog(owner, PcControlCopy.title(), ModalityType.APPLICATION_MODAL) {

    private val countdown = PcControlCountdown(30)
    private val countdownLabel = JLabel(PcControlCopy.countdown(30), SwingConstants.CENTER)
    internal val allowButton = JButton(PcControlCopy.allow())
    internal val denyButton = JButton(PcControlCopy.deny())
    private var timer: Timer? = null

    var decision: PcControlDecision? = null
        private set

    var requestId: String = request.requestId
        private set

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = false
        layout = BorderLayout(0, 12)
        (rootPane as javax.swing.JComponent).border = BorderFactory.createEmptyBorder(16, 18, 14, 18)

        val body = JPanel(GridLayout(0, 1, 0, 8))
        body.add(JLabel(PcControlCopy.headline(request)).apply {
            font = font.deriveFont(Font.BOLD, font.size2D + 4f)
        })
        body.add(JLabel(PcControlCopy.source(request)))
        body.add(JLabel(PcControlCopy.scope(request)))
        body.add(JLabel("控制期间可随时点「停止控制」结束").apply {
            foreground = java.awt.Color(90, 90, 90)
        })
        body.add(countdownLabel.apply {
            font = font.deriveFont(Font.BOLD, font.size2D + 1f)
        })
        add(body, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0))
        buttons.add(denyButton)
        buttons.add(allowButton)
        add(buttons, BorderLayout.SOUTH)

        denyButton.addActionListener { finish(PcControlDecision.DENY) }
        allowButton.addActionListener { finish(PcControlDecision.ALLOW) }
        rootPane.defaultButton = denyButton
        addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent?) {
                if (decision == null) decision = PcControlDecision.DENY
                stopTimer()
            }
        })
        preferredSize = Dimension(420, 240)
        pack()
        setLocationRelativeTo(owner)
    }

    /** 模态展示；返回 ALLOW/DENY/TIMEOUT。 */
    fun showPrompt(): PcControlDecision {
        startTimer()
        isVisible = true
        return decision ?: PcControlDecision.TIMEOUT
    }

    internal fun remainingSeconds(): Int = countdown.remaining

    private fun startTimer() {
        stopTimer()
        timer = Timer(1000) {
            countdown.tick()
            countdownLabel.text = PcControlCopy.countdown(countdown.remaining)
            if (countdown.expired()) finish(PcControlDecision.TIMEOUT)
        }.apply { start() }
    }

    private fun stopTimer() {
        timer?.stop()
        timer = null
    }

    private fun finish(value: PcControlDecision) {
        if (decision == null) decision = value
        stopTimer()
        isVisible = false
        dispose()
    }
}
