package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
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

/** PC “远程 Android”视频窗口；工具条由 T06622 接入，本类只负责视频与状态。 */
class P2AVideoWindow(deviceName: String) : JFrame("远程 Android · $deviceName") {
    val videoView = P2AVideoView()
    private val statusLabel = JLabel("等待画面")

    init {
        minimumSize = Dimension(1024, 720)
        defaultCloseOperation = DISPOSE_ON_CLOSE
        contentPane.layout = BorderLayout()
        contentPane.add(videoView, BorderLayout.CENTER)
        contentPane.add(statusLabel, BorderLayout.SOUTH)
        pack()
        setLocationRelativeTo(null)
    }

    fun showFrame(image: BufferedImage, status: String = "已连接") {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { showFrame(image, status) }
            return
        }
        videoView.setFrame(image)
        statusLabel.text = status
    }

    fun setStatus(status: String) {
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater { setStatus(status) }
            return
        }
        statusLabel.text = status
    }
}
