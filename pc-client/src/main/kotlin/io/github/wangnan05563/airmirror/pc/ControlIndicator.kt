package io.github.wangnan05563.airmirror.pc

import java.awt.BorderLayout
import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.Point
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

/**
 * 常驻条的可视部分。抽出来使无桌面会话也能离屏渲染成证据图（[PcUiUpgradePreviewTest]）；
 * 生产路径仍是 [PcControlIndicator] 直接使用同一个实例。
 */
internal class PcIndicatorBar(val stopButton: JButton) : PcCard(
    MigLayout("insets 0, gap ${PcTheme.scale(12)}, fillx", "[][grow,fill][]"),
) {
    private val textLabel = JLabel("正在被控制", SwingConstants.LEFT).apply {
        foreground = Color.WHITE
        font = PcTheme.font(14f, bold = true)
    }
    private val noteLabel = JLabel("锁屏或 UAC 出现时自动释放全部按键", SwingConstants.LEFT).apply {
        foreground = PcTheme.onDarkMuted
        font = PcTheme.font(12f)
    }

    init {
        style(background = Color(0x111827), borderColor = Color(0x374151), paddingDp = 10)
        add(
            JLabel("●").apply {
                foreground = Color(0xEF4444)
                font = PcTheme.font(16f, bold = true)
            },
            "",
        )
        add(
            JPanel(MigLayout("insets 0, gapy ${PcTheme.scale(2)}, fillx, wrap 1", "[grow,fill]")).apply {
                isOpaque = false
                add(textLabel, "growx")
                add(noteLabel, "growx")
            },
            "growx, pushx",
        )
        add(stopButton, "")
    }

    fun setDeviceName(deviceName: String) {
        textLabel.text = "正在被控制 · ${clip(deviceName.ifBlank { "未知设备" }, 24)}"
    }

    fun textForTest(): String = textLabel.text

    private fun clip(value: String, max: Int): String = if (value.length <= max) value else value.take(max)
}

/**
 * PC 被控端 always-on-top 常驻条（FR-07 / AC-08）：
 * 红点 + 「正在被控制 · 设备名」+ 停止按钮；无边框、不抢焦点、不遮挡主窗口操作。
 *
 * T08621：停止按钮改为内边距驱动（不再写死 112×48），字号/间距跟随系统缩放，
 * 长设备名只截断文本，不挤压按钮。
 */
class PcControlIndicator : JWindow(), PcControlIndicatorSink {

    var onStop: (() -> Unit)? = null

    internal val stopButton = JButton("停止控制").apply {
        isFocusable = false
        font = PcTheme.font(14f, bold = true)
        foreground = Color.WHITE
        background = Color(0xDC2626)
        putClientProperty("JButton.buttonType", "roundRect")
        border = EmptyBorder(
            PcTheme.scale(8),
            PcTheme.scale(18),
            PcTheme.scale(8),
            PcTheme.scale(18),
        )
        addActionListener { onStop?.invoke() }
    }
    private val bar = PcIndicatorBar(stopButton)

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
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                onStop?.invoke()
            }
        })
    }

    override fun showFor(deviceName: String) {
        val update = {
            bar.setDeviceName(deviceName)
            pack()
            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            setLocation(
                Point(
                    bounds.x + bounds.width - width - PcTheme.scale(16),
                    bounds.y + PcTheme.scale(16),
                ),
            )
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

    internal fun textForTest(): String = bar.textForTest()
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
