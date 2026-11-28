package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

data class P2AContentRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** 视频按内容矩形 FIT_CENTER；窗口变化只重算矩形，不拉伸像素。 */
object P2ALetterbox {
    fun fit(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): P2AContentRect {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return P2AContentRect(0, 0, 0, 0)
        }
        val scale = minOf(viewWidth.toDouble() / imageWidth, viewHeight.toDouble() / imageHeight)
        val width = Math.round(imageWidth * scale).toInt().coerceAtLeast(1)
        val height = Math.round(imageHeight * scale).toInt().coerceAtLeast(1)
        return P2AContentRect((viewWidth - width) / 2, (viewHeight - height) / 2, width, height)
    }
}

class P2AVideoView : JPanel() {
    @Volatile
    private var frame: BufferedImage? = null

    init {
        background = Color.BLACK
        isOpaque = true
        preferredSize = Dimension(960, 540)
    }

    fun setFrame(image: BufferedImage?) {
        frame = image
        repaint()
    }

    fun clear() = setFrame(null)

    fun contentRect(): P2AContentRect =
        P2ALetterbox.fit(frame?.width ?: 0, frame?.height ?: 0, width, height)

    /** 视频内容矩形内的视图坐标归一化到 0..1；黑边区域返回 null（不产生点击）。 */
    fun normalizedPoint(viewX: Int, viewY: Int): Pair<Double, Double>? {
        val rect = contentRect()
        if (rect.isEmpty || viewX < rect.x || viewY < rect.y ||
            viewX >= rect.x + rect.width || viewY >= rect.y + rect.height
        ) {
            return null
        }
        val nx = if (rect.width <= 1) 0.0 else (viewX - rect.x).toDouble() / (rect.width - 1)
        val ny = if (rect.height <= 1) 0.0 else (viewY - rect.y).toDouble() / (rect.height - 1)
        return nx.coerceIn(0.0, 1.0) to ny.coerceIn(0.0, 1.0)
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val image = frame ?: return
        val rect = P2ALetterbox.fit(image.width, image.height, width, height)
        if (rect.isEmpty) return
        val g2 = g as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g2.drawImage(image, rect.x, rect.y, rect.width, rect.height, null)
    }
}

/** PC “远程 Android”视频窗口；顶部会话状态 + 底部工具条，工具条 3 秒无操作自动隐藏。 */
class P2AVideoWindow(private val deviceName: String) : JFrame("远程 Android · $deviceName") {
    val videoView = P2AVideoView()
    internal val toolbar = P2AControlToolbar()
    private val deviceLabel = JLabel("远程 Android · ${clip(deviceName)}")
    private val statusLabel = JLabel("P2A · 等待画面")
    private val latencyLabel = JLabel("延迟 —")
    private val toolbarHost = JPanel(BorderLayout()).apply {
        background = Color(0xF4, 0xF6, 0xF8)
        preferredSize = Dimension(0, P2AControlToolbar.HEIGHT_DP)
        add(toolbar, BorderLayout.CENTER)
    }
    private var requestId = ""
    private var send: ((ByteArray) -> Unit)? = null
    private var seq = 0L
    private var stopStartedNs = 0L
    private var stopLatencyMs: Long? = null

    /** 工具条导航回调；外部传输层可用 [bindSession] 自动发包，也可在这里接管。 */
    var onNavigate: ((P2AControlAction) -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null

    init {
        minimumSize = Dimension(1024, 720)
        defaultCloseOperation = DISPOSE_ON_CLOSE
        contentPane.layout = BorderLayout()
        contentPane.background = Color(0xF4, 0xF6, 0xF8)
        contentPane.add(header(), BorderLayout.NORTH)
        contentPane.add(videoView, BorderLayout.CENTER)
        contentPane.add(toolbarHost, BorderLayout.SOUTH)
        videoView.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = toolbar.reveal()
        })
        toolbar.onAction = ::dispatch
        toolbar.onVisibilityChanged = { visible ->
            toolbarHost.isVisible = visible
            toolbarHost.revalidate()
            contentPane.revalidate()
            contentPane.repaint()
        }
        toolbar.reveal()
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                onExit?.invoke()
            }
        })
        pack()
        size = Dimension(1024, 720)
        setLocationRelativeTo(null)
    }

    /** 绑定当前 P2A 请求；工具条导航/停止将按协议编码后交给传输层。 */
    fun bindSession(requestId: String, send: (ByteArray) -> Unit) {
        this.requestId = requestId
        this.send = send
        seq = 0L
        stopStartedNs = 0L
        stopLatencyMs = null
    }

    fun showFrame(image: BufferedImage, status: String = "已连接") {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { showFrame(image, status) }
            return
        }
        videoView.setFrame(image)
        setStatus(status)
        toolbar.reveal()
    }

    fun setStatus(status: String) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { setStatus(status) }
            return
        }
        statusLabel.text = "P2A · $status"
    }

    fun setLatency(latencyMs: Int?) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { setLatency(latencyMs) }
            return
        }
        latencyLabel.text = latencyMs?.let { "延迟 ${it}ms" } ?: "延迟 —"
    }

    /** 传输层确认 control_stop 已发/已断链后调用；记录 1 秒验收的真实耗时。 */
    fun markStopped() {
        val elapsed = if (stopStartedNs <= 0L) 0L else
            ((System.nanoTime() - stopStartedNs) / 1_000_000L).coerceAtLeast(0L)
        stopLatencyMs = elapsed
        setStatus(if (elapsed <= 1_000L) "已停止 · ${elapsed}ms" else "已停止 · ${elapsed}ms（超过 1 秒）")
        toolbar.hideDock()
    }

    fun lastStopLatencyMs(): Long? = stopLatencyMs

    fun requestControlId(): String = requestId

    private fun dispatch(action: P2AControlAction) {
        when (action) {
            P2AControlAction.BACK,
            P2AControlAction.HOME,
            P2AControlAction.RECENTS -> {
                sendGlobal(action)
                onNavigate?.invoke(action)
            }
            P2AControlAction.STOP -> {
                stopStartedNs = System.nanoTime()
                setStatus("正在停止…")
                sendStop()
                toolbar.hideDock()
                onStop?.invoke()
            }
            P2AControlAction.EXIT -> {
                stopStartedNs = System.nanoTime()
                sendStop()
                onExit?.invoke()
                dispose()
            }
        }
    }

    private fun sendGlobal(action: P2AControlAction) {
        val sink = send ?: run {
            setStatus("未绑定会话，无法发送${action.label}")
            return
        }
        if (requestId.isBlank()) {
            setStatus("未绑定会话，无法发送${action.label}")
            return
        }
        seq = (seq + 1).coerceAtMost(0xFFFFFFFFL)
        val result = runCatching { P2AControlCommands.global(requestId, action, seq) }
        result.onSuccess { bytes ->
            runCatching { sink(bytes) }
                .onSuccess { setStatus("已发送${action.label}") }
                .onFailure { setStatus("发送${action.label}失败：${it.javaClass.simpleName}") }
        }.onFailure {
            setStatus("编码${action.label}失败：${it.javaClass.simpleName}")
        }
    }

    private fun sendStop() {
        if (requestId.isBlank()) return
        val sink = send ?: return
        runCatching { P2AControlCommands.stop(requestId) }
            .onSuccess { bytes -> runCatching { sink(bytes) } }
    }

    private fun header(): JPanel = JPanel(BorderLayout(8, 0)).apply {
        background = Color(0xF4, 0xF6, 0xF8)
        border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
        deviceLabel.foreground = Color(0x0F, 0x17, 0x2A)
        deviceLabel.font = deviceLabel.font.deriveFont(java.awt.Font.BOLD, 15f)
        statusLabel.foreground = Color(0x47, 0x55, 0x69)
        statusLabel.border = BorderFactory.createEmptyBorder(0, 24, 0, 0)
        latencyLabel.foreground = Color(0x64, 0x74, 0x8B)
        add(deviceLabel, BorderLayout.WEST)
        add(statusLabel, BorderLayout.CENTER)
        add(latencyLabel, BorderLayout.EAST)
    }

    private fun clip(value: String): String {
        val safe = value.ifBlank { "Android 设备" }
        return if (safe.length <= 24) safe else safe.take(24)
    }
}
