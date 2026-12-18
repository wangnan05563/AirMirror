package io.github.wangnan05563.airmirror.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder
import net.miginfocom.swing.MigLayout

interface PcControlIndicatorSink {
    fun showFor(deviceName: String)
    fun hideIndicator()
}

/** 被控常驻条的纯几何规则：默认顶部居中，拖拽活动范围夹紧在系统工作区内。 */
internal object PcIndicatorGeometry {
    fun defaultPosition(bounds: Rectangle, width: Int, height: Int, topMargin: Int): Point =
        clamp(
            x = bounds.x + ((bounds.width - width) / 2).coerceAtLeast(0),
            y = bounds.y + topMargin,
            width = width,
            height = height,
            bounds = bounds,
        )

    fun clamp(x: Int, y: Int, width: Int, height: Int, bounds: Rectangle): Point {
        val maxX = (bounds.x + bounds.width - width).coerceAtLeast(bounds.x)
        val maxY = (bounds.y + bounds.height - height).coerceAtLeast(bounds.y)
        return Point(x.coerceIn(bounds.x, maxX), y.coerceIn(bounds.y, maxY))
    }
}

/** T09022 风格：红色 36dp 圆形停止按钮，仅图标无可见文字，tooltip/accessibleName 保留「停止控制」。 */
internal fun createIndicatorStopButton(): JButton = PcIndicatorStopButton()

private class PcIndicatorStopButton : JButton("") {
    init {
        isFocusable = false
        isContentAreaFilled = false
        isOpaque = false
        isBorderPainted = false
        isFocusPainted = false
        isRolloverEnabled = true
        icon = PcIcons.of(PcIcon.STOP, 20, Color.WHITE)
        iconTextGap = 0
        margin = Insets(0, 0, 0, 0)
        border = EmptyBorder(0, 0, 0, 0)
        val side = PcTheme.scale(48)
        preferredSize = Dimension(side, side)
        minimumSize = Dimension(side, side)
        maximumSize = Dimension(side, side)
        toolTipText = "停止控制"
        getAccessibleContext().accessibleName = "停止控制"
        getAccessibleContext().accessibleDescription = "停止远程控制，立即释放鼠标与键盘"
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = when {
                model.isPressed -> Color(0xB91C1C)
                model.isRollover -> Color(0xC81E1E)
                else -> Color(0xDC2626)
            }
            // 48×48 触控容器内画 36dp 视觉圆，保持紧凑同时满足点击目标。
            val inset = PcTheme.scale(6)
            g2.fillOval(inset, inset, width - 1 - inset * 2, height - 1 - inset * 2)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}

/**
 * 常驻条的可视部分。抽出来使无桌面会话也能离屏渲染成证据图（[PcUiUpgradePreviewTest]）；
 * 生产路径仍是 [PcControlIndicator] 直接使用同一个实例。
 *
 * T09022 风格统一：紧凑胶囊、仅一句核心状态；设备名/说明进入读屏与悬浮提示；
 * 停止按钮为无文字红色圆形图标按钮，整条可拖拽。
 */
internal class PcIndicatorBar(val stopButton: JButton) : JPanel(
    MigLayout("insets 0, gap ${PcTheme.scale(8)}, fillx", "[grow,fill][]"),
) {
    private val textLabel = JLabel("手机正在控制本机", SwingConstants.LEFT).apply {
        foreground = Color.WHITE
        font = PcTheme.font(13f, bold = true)
    }

    init {
        isOpaque = false
        border = EmptyBorder(PcTheme.scale(4), PcTheme.scale(12), PcTheme.scale(4), PcTheme.scale(4))
        add(textLabel, "growx, pushx")
        add(stopButton, "")
    }

    fun setDeviceName(deviceName: String) {
        val safe = clip(deviceName.ifBlank { "未知设备" }, 24)
        textLabel.text = VISIBLE_TEXT
        textLabel.toolTipText = "控制设备：$safe；点击停止立即释放鼠标与键盘"
        getAccessibleContext().accessibleName = "$VISIBLE_TEXT，控制设备：$safe"
        getAccessibleContext().accessibleDescription = "控制设备：$safe。点击停止控制立即释放鼠标与键盘"
    }

    fun attachDragHandler(listener: MouseAdapter) {
        addMouseListener(listener)
        addMouseMotionListener(listener)
        textLabel.addMouseListener(listener)
        textLabel.addMouseMotionListener(listener)
    }

    fun textForTest(): String = textLabel.text

    fun descriptionForTest(): String = getAccessibleContext().accessibleDescription?.toString().orEmpty()

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            // 90% 深色胶囊（对齐 Android Theme.SCRIM_STRONG：ink950A90 = #E60B1F3A）。
            g2.color = Color(0x0B, 0x1F, 0x3A, 0xE6)
            g2.fillRoundRect(0, 0, width - 1, height - 1, height, height)
        } finally {
            g2.dispose()
        }
    }

    private fun clip(value: String, max: Int): String {
        if (value.codePointCount(0, value.length) <= max) return value
        return value.substring(0, value.offsetByCodePoints(0, max))
    }

    companion object {
        const val VISIBLE_TEXT = "手机正在控制本机"
    }
}

/**
 * PC 被控端 always-on-top 常驻条（FR-07 / AC-08）：
 * 紧凑胶囊 + 「手机正在控制本机」+ 无文字红色停止图标；无边框、不抢焦点、可拖拽。
 * 默认顶部居中并位于系统工作区内；拖拽夹紧在工作区，不压任务栏。
 *
 * T08621 / T09022：字号、间距、按钮尺寸跟随系统缩放；设备名与释放说明仅保留在读屏/提示。
 */
class PcControlIndicator : JWindow(), PcControlIndicatorSink {

    var onStop: (() -> Unit)? = null

    internal val stopButton = createIndicatorStopButton().apply {
        addActionListener { onStop?.invoke() }
    }
    private val bar = PcIndicatorBar(stopButton)
    private var dragAnchor: Point? = null

    init {
        isAlwaysOnTop = true
        type = Type.UTILITY
        focusableWindowState = false
        // Windows 支持逐像素透明时四角才是圆角；不支持时退回不透明窗口，不影响功能。
        runCatching { background = Color(0, 0, 0, 0) }

        contentPane = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(bar, BorderLayout.CENTER)
        }
        installDragHandler()
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                onStop?.invoke()
            }
        })
    }

    private fun installDragHandler() {
        val drag = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (!SwingUtilities.isLeftMouseButton(e)) return
                dragAnchor = Point(e.xOnScreen - x, e.yOnScreen - y)
            }

            override fun mouseDragged(e: MouseEvent) {
                val anchor = dragAnchor ?: return
                // 按指针所在显示器的工作区夹紧，多屏负坐标/扩展屏不会弹回主屏。
                val bounds = workAreaAt(Point(e.xOnScreen, e.yOnScreen))
                setLocation(
                    PcIndicatorGeometry.clamp(
                        x = e.xOnScreen - anchor.x,
                        y = e.yOnScreen - anchor.y,
                        width = width,
                        height = height,
                        bounds = bounds,
                    ),
                )
            }

            override fun mouseReleased(e: MouseEvent) {
                dragAnchor = null
            }
        }
        bar.attachDragHandler(drag)
    }

    override fun showFor(deviceName: String) {
        val update = {
            bar.setDeviceName(deviceName)
            pack()
            dragAnchor = null
            val bounds = workAreaAt(null)
            setLocation(PcIndicatorGeometry.defaultPosition(bounds, width, height, PcTheme.scale(8)))
            isVisible = true
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(Runnable(update))
    }

    /** 指定坐标所在屏幕的可用工作区（扣除任务栏）；无桌面/取不到时退回主屏工作区。 */
    private fun workAreaAt(point: Point?): Rectangle = runCatching {
        val env = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val device = point?.let { p -> env.screenDevices.firstOrNull { it.defaultConfiguration.bounds.contains(p) } }
            ?: env.defaultScreenDevice
        val gc = device.defaultConfiguration
        val screen = gc.bounds
        val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(gc)
        Rectangle(
            screen.x + insets.left,
            screen.y + insets.top,
            (screen.width - insets.left - insets.right).coerceAtLeast(1),
            (screen.height - insets.top - insets.bottom).coerceAtLeast(1),
        )
    }.getOrElse { env_fallback ->
        runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrElse { Rectangle(0, 0, 1920, 1080) }
    }

    override fun hideIndicator() {
        if (SwingUtilities.isEventDispatchThread()) {
            isVisible = false
        } else {
            SwingUtilities.invokeLater { isVisible = false }
        }
    }

    fun isShowingControl(): Boolean = isVisible

    internal fun textForTest(): String = bar.textForTest()

    internal fun descriptionForTest(): String = bar.descriptionForTest()
}

/**
 * 常驻条 + 注入释放的唯一协调点：停止、断线、锁屏、切后台、窗口关闭都走 [stop]，
 * 同步执行 `releaseAll()`，不把“1 秒内释放”交给异步队列。
 */
class PcControlIndicatorController(
    private val indicator: PcControlIndicatorSink? = null,
    private val stopSession: () -> Boolean = { true },
    private val releaseAll: () -> Unit = {},
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var activeRequestId: String? = null
    private var activeSinceMs = 0L
    private var lastStopLatencyMs: Long? = null

    init {
        (indicator as? PcControlIndicator)?.onStop = { stop("user") }
    }

    @Synchronized
    fun show(requestId: String, deviceName: String) {
        activeRequestId = requestId
        activeSinceMs = nowMs()
        lastStopLatencyMs = null
        indicator?.showFor(deviceName)
    }

    /**
     * 同步停止：先释放本地按键，再收口会话与隐藏常驻条；即使会话停止抛错也保证释放和隐藏。
     * 返回从 stop 被调用到 releaseAll 完成的实际耗时，供 1 秒验收留证。
     */
    fun stop(reason: String): Long {
        val started = nowMs()
        synchronized(this) { activeRequestId = null }
        var releasedAt = started
        try {
            releaseAll()
        } finally {
            releasedAt = nowMs()
            runCatching { stopSession() }
                .onFailure { System.err.println("control stop session failed: ${it.javaClass.simpleName}") }
            indicator?.hideIndicator()
            val elapsed = (releasedAt - started).coerceAtLeast(0L)
            synchronized(this) { lastStopLatencyMs = elapsed }
        }
        return (releasedAt - started).coerceAtLeast(0L)
    }

    @Synchronized
    fun lastStopLatency(): Long? = lastStopLatencyMs

    @Synchronized
    fun isActive(): Boolean = activeRequestId != null

    @Synchronized
    fun activeFor(): String? = activeRequestId

    @Synchronized
    fun activeSeconds(): Long =
        if (activeRequestId == null) 0L else ((nowMs() - activeSinceMs) / 1000L).coerceAtLeast(0L)
}