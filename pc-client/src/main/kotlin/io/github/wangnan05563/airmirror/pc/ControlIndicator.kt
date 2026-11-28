package io.github.wangnan05563.airmirror.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingConstants
import javax.swing.SwingUtilities

interface PcControlIndicatorSink {
    fun showFor(deviceName: String)
    fun hideIndicator()
}

/**
 * PC 被控端 always-on-top 常驻条（FR-07 / AC-08）：
 * 红点 + 「正在被控制 · 设备名」+ 48px 停止按钮；无边框、不抢焦点、不遮挡主窗口操作。
 */
class PcControlIndicator : JWindow(), PcControlIndicatorSink {

    var onStop: (() -> Unit)? = null

    private val redDot = JLabel("●").apply {
        foreground = Color(0xD9, 0x3B, 0x3B)
        font = font.deriveFont(Font.BOLD, font.size2D + 6f)
    }
    private val textLabel = JLabel("正在被控制", SwingConstants.LEFT)
    internal val stopButton = JButton("停止控制").apply {
        preferredSize = Dimension(112, 48)
        isFocusable = false
        addActionListener { onStop?.invoke() }
    }

    init {
        isAlwaysOnTop = true
        type = Type.UTILITY
        focusableWindowState = false
        layout = BorderLayout(8, 0)
        val panel = JPanel(BorderLayout(8, 0)).apply {
            background = Color(24, 24, 24)
            border = BorderFactory.createEmptyBorder(8, 12, 8, 8)
            add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                isOpaque = false
                add(redDot)
                add(textLabel.apply {
                    foreground = Color.WHITE
                    font = font.deriveFont(Font.BOLD, font.size2D + 1f)
                })
            }, BorderLayout.CENTER)
            add(stopButton, BorderLayout.EAST)
        }
        add(panel)
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                onStop?.invoke()
            }
        })
    }

    override fun showFor(deviceName: String) {
        val update = {
            textLabel.text = "正在被控制 · ${clip(deviceName.ifBlank { "未知设备" }, 24)}"
            pack()
            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            setLocation(Point(bounds.x + bounds.width - width - 16, bounds.y + 16))
            isVisible = true
        }
        if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater(Runnable(update))
    }

    override fun hideIndicator() {
        if (SwingUtilities.isEventDispatchThread()) {
            isVisible = false
        } else {
            SwingUtilities.invokeLater { isVisible = false }
        }
    }

    fun isShowingControl(): Boolean = isVisible

    internal fun textForTest(): String = textLabel.text

    private fun clip(value: String, max: Int): String = if (value.length <= max) value else value.take(max)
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

    fun show(requestId: String, deviceName: String) {
        activeRequestId = requestId
        activeSinceMs = nowMs()
        lastStopLatencyMs = null
        indicator?.showFor(deviceName)
    }

    /**
     * 同步停止：先释放本地按键，再收口会话与隐藏常驻条；即使会话停止抛错也保证释放。
     * 返回从 stop 被调用到 releaseAll 完成的实际耗时，供 1 秒验收留证。
     */
    fun stop(reason: String): Long {
        val started = nowMs()
        activeRequestId = null
        try {
            runCatching { stopSession() }
        } finally {
            releaseAll()
            indicator?.hideIndicator()
        }
        val elapsed = (nowMs() - started).coerceAtLeast(0L)
        lastStopLatencyMs = elapsed
        return elapsed
    }

    fun lastStopLatency(): Long? = lastStopLatencyMs

    fun isActive(): Boolean = activeRequestId != null

    fun activeFor(): String? = activeRequestId

    fun activeSeconds(): Long =
        if (activeRequestId == null) 0L else ((nowMs() - activeSinceMs) / 1000L).coerceAtLeast(0L)
}
