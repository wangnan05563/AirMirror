package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.Timer

/** P2A 会话页底部工具条动作；导航动作会编码成 CONTROL `input` 的 global 事件。 */
enum class P2AControlAction(
    val label: String,
    val inputAction: ControlPacketCodec.InputAction?,
) {
    BACK("返回", ControlPacketCodec.InputAction.BACK),
    HOME("Home", ControlPacketCodec.InputAction.HOME),
    RECENTS("最近任务", ControlPacketCodec.InputAction.RECENTS),
    STOP("停止", null),
    EXIT("退出控制", null),
}

/** 工具条到线协议的纯编码层，不依赖 AWT/窗口，可直接单测。 */
object P2AControlCommands {
    fun global(requestId: String, action: P2AControlAction, seq: Long): ByteArray {
        val inputAction = requireNotNull(action.inputAction) { "not a global action: $action" }
        require(seq in 1..0xFFFFFFFFL) { "seq out of uint32: $seq" }
        return ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_INPUT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            seq = seq,
            kind = ControlPacketCodec.InputKind.GLOBAL,
            action = inputAction,
        ).encode()
    }

    fun stop(requestId: String, reason: String = "user"): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_STOP,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            reason = reason,
        ).encode()
}

/** 3 秒无操作自动淡出；纯时间计算，避免测试依赖 Swing Timer。 */
class P2AAutoHide(private val timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
    private var lastActivityMs = 0L
    private var visible = true

    fun activity(nowMs: Long) {
        lastActivityMs = nowMs
        visible = true
    }

    fun tick(nowMs: Long): Boolean {
        if (visible && nowMs - lastActivityMs >= timeoutMs) visible = false
        return visible
    }

    fun isVisible(): Boolean = visible

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_000L
    }
}

/**
 * PC「远程 Android」底部工具条（FR-15 / AC-15）：
 * 视频画面即触控面，工具条只做导航辅助；高 64px、半透明 surface、3 秒无操作自动隐藏。
 * 点击视频画面调用 [reveal] 恢复；工具条始终不覆盖视频内容矩形。
 */
class P2AControlToolbar(
    private val autoHide: P2AAutoHide = P2AAutoHide(),
    private val now: () -> Long = System::currentTimeMillis,
) : JPanel() {

    var onAction: ((P2AControlAction) -> Unit)? = null
    var onVisibilityChanged: ((Boolean) -> Unit)? = null

    private val buttons = LinkedHashMap<P2AControlAction, JButton>()
    private val gestureHint = JLabel("画面即触控 · 单击 / 拖拽 / 长按 / 双指滚动").apply {
        foreground = Color(0x47, 0x55, 0x69)
        font = font.deriveFont(Font.PLAIN, 13f)
    }
    private val hideTimer = Timer(250) { tickVisibility() }.apply { isRepeats = true }

    init {
        isOpaque = false
        layout = FlowLayout(FlowLayout.LEFT, 8, 12)
        border = BorderFactory.createEmptyBorder(0, 8, 0, 8)
        preferredSize = Dimension(900, HEIGHT_DP)
        minimumSize = Dimension(640, HEIGHT_DP)
        add(gestureHint.apply { border = BorderFactory.createEmptyBorder(0, 4, 0, 16) })
        P2AControlAction.entries.forEach { action ->
            val button = JButton(action.label).apply {
                preferredSize = Dimension(if (action == P2AControlAction.BACK) 76 else 96, 40)
                font = font.deriveFont(Font.BOLD, 14f)
                isFocusable = action != P2AControlAction.STOP
                foreground = Color(0x0F, 0x17, 0x2A)
                background = when (action) {
                    P2AControlAction.STOP -> Color(0xD9, 0x3B, 0x3B)
                    P2AControlAction.EXIT -> Color(0xDC, 0xE3, 0xEA)
                    else -> Color(0xE2, 0xE8, 0xF0)
                }
                if (action == P2AControlAction.STOP) foreground = Color.WHITE
                isOpaque = true
                toolTipText = when (action) {
                    P2AControlAction.BACK -> "发送返回键（P2A global back）"
                    P2AControlAction.HOME -> "回到 Android 桌面（P2A global home）"
                    P2AControlAction.RECENTS -> "打开最近任务（P2A global recents）"
                    P2AControlAction.STOP -> "立即停止远程控制并释放输入"
                    P2AControlAction.EXIT -> "停止并关闭远程 Android 窗口"
                }
                addActionListener {
                    reveal()
                    onAction?.invoke(action)
                }
            }
            buttons[action] = button
            add(button)
        }
        addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) = reveal()
            override fun mouseDragged(e: MouseEvent) = reveal()
        })
    }

    fun reveal() {
        autoHide.activity(now())
        isVisible = true
        onVisibilityChanged?.invoke(true)
        if (!hideTimer.isRunning) hideTimer.start()
        revalidate()
        repaint()
    }

    fun hideDock() {
        isVisible = false
        onVisibilityChanged?.invoke(false)
        hideTimer.stop()
    }

    fun isAutoHidden(): Boolean = !isVisible

    private fun tickVisibility() {
        if (!autoHide.tick(now())) {
            hideDock()
            return
        }
        if (!isVisible) isVisible = true
    }

    internal fun button(action: P2AControlAction): JButton = buttons.getValue(action)

    internal fun buttonCount(): Int = buttons.size

    override fun paintComponent(g: Graphics) {
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = Color(0xF1, 0xF5, 0xF9, 240)
        g2.fillRect(0, 0, width, height)
        super.paintComponent(g)
    }

    companion object {
        const val HEIGHT_DP = 64
    }
}
