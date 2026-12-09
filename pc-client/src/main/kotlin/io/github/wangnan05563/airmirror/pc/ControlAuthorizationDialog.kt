package io.github.wangnan05563.airmirror.pc

import java.awt.Dimension
import java.awt.Frame
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.Timer
import javax.swing.border.EmptyBorder

/**
 * PC 被控授权弹窗（FR-02/FR-07）：设备名、来源、可执行操作、30 秒倒计时；
 * 默认按钮是「拒绝」，30 秒归零自动拒绝，关闭窗口等同拒绝。
 *
 * T08621：去掉固定 420×240，改为内容驱动的卡片布局；长设备名/长文案换行而不是挤压。
 */
class PcControlAuthorizationDialog(
    owner: Frame?,
    private val request: PcControlRequest,
) : JDialog(owner, PcControlCopy.title(), ModalityType.APPLICATION_MODAL) {

    private val countdown = PcControlCountdown(30)
    private val countdownLabel = JLabel(PcControlCopy.countdown(30)).apply {
        font = PcTheme.font(14f, bold = true)
        foreground = PcTheme.warn
    }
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
        background = PcTheme.surface
        (rootPane as javax.swing.JComponent).border = EmptyBorder(0, 0, 0, 0)

        contentPane = buildAuthorizationContent(request, countdownLabel, allowButton, denyButton)

        denyButton.addActionListener { finish(PcControlDecision.DENY) }
        allowButton.addActionListener { finish(PcControlDecision.ALLOW) }
        rootPane.defaultButton = denyButton
        addWindowListener(object : java.awt.event.WindowAdapter() {
            override fun windowClosing(e: java.awt.event.WindowEvent?) {
                if (decision == null) decision = PcControlDecision.DENY
                stopTimer()
            }
        })
        pack()
        minimumSize = Dimension(PcTheme.scale(440), height)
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
            countdownLabel.foreground = if (countdown.remaining <= 10) PcTheme.warn else PcTheme.textSecondary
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
