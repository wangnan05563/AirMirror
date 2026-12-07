package io.github.wangnan05563.airmirror.pc

import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.image.BufferedImage

/** 屏幕采集：首版用 AWT Robot（无需 native 依赖）；后续替换 Windows Graphics Capture。 */
class ScreenCapture(
    private val targetWidth: Int,
    private val targetHeight: Int,
    /** 每帧现取边界：切换显示器后无需重建采集对象。默认并集，保持旧行为。 */
    private val boundsProvider: () -> Rectangle = { PcDisplayCatalog.union() },
) {
    private val robot = Robot()
    private val frame = BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_3BYTE_BGR)
    private val graphics: Graphics2D = frame.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_SPEED)
    }

    val sourceBounds: Rectangle get() = boundsProvider()

    fun capture(): BufferedImage {
        val screen = robot.createScreenCapture(boundsProvider())
        graphics.drawImage(screen, 0, 0, targetWidth, targetHeight, null)
        return frame
    }

    fun close() {
        graphics.dispose()
    }
}
