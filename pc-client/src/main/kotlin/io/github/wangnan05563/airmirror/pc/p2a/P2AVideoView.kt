package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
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

/** 窗口相机手势（坐标已按内容矩形归一化到 0..1）；由传输层翻译成 P2A 输入包。 */
sealed class P2APointerGesture {
    abstract val atNs: Long

    data class Tap(val x: Double, val y: Double, override val atNs: Long) : P2APointerGesture()
    data class Drag(val points: List<Pair<Double, Double>>, override val atNs: Long) : P2APointerGesture()
    data class LongPress(val x: Double, val y: Double, override val atNs: Long) : P2APointerGesture()
    data class Scroll(val dy: Int, override val atNs: Long) : P2APointerGesture()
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
        background = P2AColors.surface
        preferredSize = Dimension(0, P2AControlToolbar.HEIGHT_DP)
        add(toolbar, BorderLayout.CENTER)
    }
    @Volatile private var requestId = ""
    @Volatile private var send: ((ByteArray) -> Unit)? = null
    @Volatile private var controller: P2AController? = null
    private var seq = 0L
    @Volatile private var stopStartedNs = 0L
    @Volatile private var stopLatencyMs: Long? = null
    @Volatile private var stopped = false

    /** 工具条导航回调；外部传输层可用 [bindSession] 自动发包，也可在这里接管。 */
    var onNavigate: ((P2AControlAction) -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null

    /** 画面手势回调；未绑定控制器时为空，鼠标只用于唤出工具条。 */
    @Volatile var onPointer: ((P2APointerGesture) -> Unit)? = null

    private var pressPoint: Pair<Double, Double>? = null
    private var pressNs = 0L
    private var pressMaxDistance = 0.0
    private val dragPoints = ArrayList<Pair<Double, Double>>()

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        contentPane.layout = BorderLayout()
        contentPane.background = P2AColors.surface
        contentPane.add(header(), BorderLayout.NORTH)
        contentPane.add(videoView, BorderLayout.CENTER)
        contentPane.add(toolbarHost, BorderLayout.SOUTH)
        videoView.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = toolbar.reveal()

            override fun mousePressed(e: MouseEvent) {
                toolbar.reveal()
                if (!SwingUtilities.isLeftMouseButton(e)) return
                val point = videoView.normalizedPoint(e.x, e.y) ?: return
                pressPoint = point
                pressNs = System.nanoTime()
                pressMaxDistance = 0.0
                dragPoints.clear()
                dragPoints += point
            }

            override fun mouseReleased(e: MouseEvent) {
                val start = pressPoint ?: return
                pressPoint = null
                val end = videoView.normalizedPoint(e.x, e.y)
                val sink = onPointer
                if (end != null && pressMaxDistance > DRAG_THRESHOLD) {
                    if (dragPoints.last() != end) dragPoints += end
                    sink?.invoke(P2APointerGesture.Drag(dragPoints.toList(), pressNs))
                    return
                }
                val target = end ?: start
                val heldMs = (System.nanoTime() - pressNs) / 1_000_000L
                val gesture = if (heldMs >= LONG_PRESS_MS) {
                    P2APointerGesture.LongPress(target.first, target.second, pressNs)
                } else {
                    P2APointerGesture.Tap(target.first, target.second, pressNs)
                }
                sink?.invoke(gesture)
            }
        })
        videoView.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                val start = pressPoint ?: return
                val point = videoView.normalizedPoint(e.x, e.y) ?: return
                pressMaxDistance = maxOf(pressMaxDistance, distance(start, point))
                if (dragPoints.size < MAX_DRAG_POINTS && distance(dragPoints.last(), point) > DRAG_SAMPLE_STEP) {
                    dragPoints += point
                }
            }
        })
        videoView.addMouseWheelListener { e ->
            val sink = onPointer ?: return@addMouseWheelListener
            val dy = e.wheelRotation
            if (dy != 0) sink(P2APointerGesture.Scroll(dy, System.nanoTime()))
        }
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
        fitInitialWindow()
    }

    /** 默认窗口按可用屏幕收敛并居中，避免 1280×800@150% 等小屏下越界裁掉底部工具条。 */
    private fun fitInitialWindow() {
        val bounds = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
        if (bounds == null || bounds.width <= 0 || bounds.height <= 0) {
            minimumSize = Dimension(640, 460)
            size = Dimension(1024, 720)
            setLocationRelativeTo(null)
            return
        }
        val width = 1024.coerceAtMost((bounds.width - WINDOW_MARGIN * 2).coerceAtLeast(640))
        val height = 720.coerceAtMost((bounds.height - WINDOW_MARGIN * 2).coerceAtLeast(460))
        minimumSize = Dimension(minOf(640, width), minOf(460, height))
        size = Dimension(width, height)
        setLocation(
            bounds.x + ((bounds.width - width) / 2).coerceAtLeast(0),
            bounds.y + ((bounds.height - height) / 2).coerceAtLeast(0),
        )
    }

    /** 复用窗口承接新会话时清掉上一台设备的画面、标题、控制绑定与终态。 */
    fun resetForSession(peerName: String) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { resetForSession(peerName) }
            return
        }
        title = "远程 Android · $peerName"
        deviceLabel.text = "远程 Android · ${clip(peerName)}"
        statusLabel.text = "P2A · 等待画面"
        latencyLabel.text = "延迟 —"
        videoView.clear()
        requestId = ""
        send = null
        controller = null
        onPointer = null
        seq = 0L
        stopStartedNs = 0L
        stopLatencyMs = null
        stopped = false
        toolbar.reveal()
    }

    /** 绑定当前 P2A 请求；工具条导航/停止将按协议编码后交给传输层。 */
    fun bindSession(requestId: String, send: (ByteArray) -> Unit) {
        this.requestId = requestId
        this.send = send
        this.controller = null
        this.onPointer = null
        seq = 0L
        stopStartedNs = 0L
        stopLatencyMs = null
        stopped = false
    }

    /** 生产入口：工具条与画面手势统一交给控制器编码，鼠标与按钮共用同一条 seq。 */
    fun bindController(controller: P2AController) {
        this.controller = controller
        this.requestId = controller.requestId
        this.send = null
        seq = 0L
        stopStartedNs = 0L
        stopLatencyMs = null
        stopped = false
        onPointer = { gesture ->
            when (gesture) {
                is P2APointerGesture.Tap -> controller.tap(gesture.x, gesture.y, gesture.atNs)
                is P2APointerGesture.Drag -> controller.drag(gesture.points, gesture.atNs)
                is P2APointerGesture.LongPress -> controller.longPress(gesture.x, gesture.y, gesture.atNs)
                is P2APointerGesture.Scroll -> controller.scroll(gesture.dy, gesture.atNs)
            }
            toolbar.reveal()
        }
    }

    fun showFrame(image: BufferedImage, status: String = "已连接") {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { showFrame(image, status) }
            return
        }
        videoView.setFrame(image)
        // 停止后的终态文案不能再被后续视频帧的“已连接”覆盖。
        if (!stopped) setStatus(status)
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
    fun markStopped(terminalMessage: String? = null) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { markStopped(terminalMessage) }
            return
        }
        stopped = true
        val started = stopStartedNs
        val elapsed = if (started <= 0L) 0L else
            ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
        stopLatencyMs = elapsed
        val message = terminalMessage ?: if (elapsed <= 1_000L) {
            "已停止 · ${elapsed}ms"
        } else {
            "已停止 · ${elapsed}ms（超过 1 秒）"
        }
        setStatus(message)
        toolbar.hideDock()
    }

    internal fun statusText(): String {
        if (!SwingUtilities.isEventDispatchThread()) {
            var text = ""
            runCatching { SwingUtilities.invokeAndWait { text = statusLabel.text } }
            return text
        }
        return statusLabel.text
    }

    fun lastStopLatencyMs(): Long? = stopLatencyMs

    fun requestControlId(): String = requestId

    fun hasController(): Boolean = controller != null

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
        val ctrl = controller
        if (ctrl != null) {
            val input = when (action) {
                P2AControlAction.BACK -> io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.InputAction.BACK
                P2AControlAction.HOME -> io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.InputAction.HOME
                P2AControlAction.RECENTS -> io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.InputAction.RECENTS
                else -> return
            }
            val sent = ctrl.global(input)
            setStatus(if (sent) "已发送${action.label}" else "未授权，无法发送${action.label}")
            return
        }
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
        val ctrl = controller
        if (ctrl != null) {
            // 停止发包不能阻塞 Swing EDT；状态收口在 stop() 内先行完成，终态由 onState 回写。
            Thread({ runCatching { ctrl.stop("user") } }, "airmirror-p2a-stop").apply {
                isDaemon = true
                start()
            }
            return
        }
        if (requestId.isBlank()) return
        val sink = send ?: return
        val payload = runCatching { P2AControlCommands.stop(requestId) }.getOrNull() ?: return
        Thread({ runCatching { sink(payload) } }, "airmirror-p2a-stop").apply {
            isDaemon = true
            start()
        }
    }

    private fun header(): JPanel = JPanel(BorderLayout(8, 0)).apply {
        background = P2AColors.surface
        border = BorderFactory.createEmptyBorder(8, 12, 8, 12)
        deviceLabel.foreground = P2AColors.textPrimary
        deviceLabel.font = deviceLabel.font.deriveFont(java.awt.Font.BOLD, 15f)
        statusLabel.foreground = P2AColors.textSecondary
        statusLabel.border = BorderFactory.createEmptyBorder(0, 24, 0, 0)
        latencyLabel.foreground = P2AColors.textMuted
        add(deviceLabel, BorderLayout.WEST)
        add(statusLabel, BorderLayout.CENTER)
        add(latencyLabel, BorderLayout.EAST)
    }

    private fun clip(value: String): String = clipCodePoints(value.ifBlank { "Android 设备" }, 24)

    private fun clipCodePoints(value: String, maxCodePoints: Int): String {
        if (value.codePointCount(0, value.length) <= maxCodePoints) return value
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints))
    }

    private fun distance(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
        val dx = a.first - b.first
        val dy = a.second - b.second
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private companion object {
        /** 归一化坐标下的拖动判定：约 1% 画面宽度，低于它按单击处理，避免手抖变拖拽。 */
        const val DRAG_THRESHOLD = 0.012

        /** 拖动过程中相邻采样点的最小间距，限制 MOVE 包数量。 */
        const val DRAG_SAMPLE_STEP = 0.01
        const val MAX_DRAG_POINTS = 10
        const val LONG_PRESS_MS = 600L
        const val WINDOW_MARGIN = 12
    }
}
