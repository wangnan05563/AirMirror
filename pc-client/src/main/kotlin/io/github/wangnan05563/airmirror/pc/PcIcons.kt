package io.github.wangnan05563.airmirror.pc

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.Timer

/**
 * T08730：PC 端图标集与按压反馈。
 *
 * 图形几何取自 Lucide（ISC 许可，24×24 网格、圆头 2px 描边），这里用 Java2D 自绘，
 * 不引第三方图标依赖、不带二进制资源；描边色取控件前景色，因此主按钮白图标、
 * 禁用按钮自动降透明度，无需为每个位置单独配色。
 */
enum class PcIcon { REFRESH, TRASH, QR, WIZARD, FOLDER, PLAY, STOP, USB }

object PcIcons {

    /** 生成图标；[color] 为空时跟随控件前景色（禁用态再降透明度）。 */
    fun of(kind: PcIcon, sizeDp: Int = 16, color: Color? = null): Icon =
        VectorIcon(kind, PcTheme.scale(sizeDp), color)

    /** 24×24 视图框内的几何；filled 的图形（播放/停止）用填充而不是描边。 */
    internal fun shapes(kind: PcIcon): List<java.awt.Shape> = when (kind) {
        PcIcon.REFRESH -> listOf(
            path {
                moveTo(3.0, 12.0)
                quadTo(4.0, 4.5, 12.0, 3.0)
                quadTo(16.5, 3.2, 18.7, 5.7)
                lineTo(21.0, 8.0)
            },
            path {
                moveTo(21.0, 3.0); lineTo(21.0, 8.0); lineTo(16.0, 8.0)
            },
            path {
                moveTo(21.0, 12.0)
                quadTo(20.0, 19.5, 12.0, 21.0)
                quadTo(7.5, 20.8, 5.3, 18.3)
                lineTo(3.0, 16.0)
            },
            path {
                moveTo(8.0, 16.0); lineTo(3.0, 16.0); lineTo(3.0, 21.0)
            },
        )

        PcIcon.TRASH -> listOf(
            path { moveTo(3.0, 6.0); lineTo(21.0, 6.0) },
            path {
                moveTo(8.0, 6.0); lineTo(8.0, 4.0)
                quadTo(8.0, 3.0, 9.0, 3.0)
                lineTo(15.0, 3.0)
                quadTo(16.0, 3.0, 16.0, 4.0)
                lineTo(16.0, 6.0)
            },
            path {
                moveTo(19.0, 6.0); lineTo(18.0, 20.0)
                quadTo(17.9, 21.0, 16.9, 21.0)
                lineTo(7.1, 21.0)
                quadTo(6.1, 21.0, 6.0, 20.0)
                lineTo(5.0, 6.0)
            },
            path { moveTo(10.0, 11.0); lineTo(10.0, 17.0) },
            path { moveTo(14.0, 11.0); lineTo(14.0, 17.0) },
        )

        PcIcon.QR -> listOf(
            squares(
                RoundRectangle2D.Double(3.5, 3.5, 6.0, 6.0, 1.6, 1.6),
                RoundRectangle2D.Double(14.5, 3.5, 6.0, 6.0, 1.6, 1.6),
                RoundRectangle2D.Double(3.5, 14.5, 6.0, 6.0, 1.6, 1.6),
                RoundRectangle2D.Double(5.6, 5.6, 1.8, 1.8, 0.6, 0.6),
                RoundRectangle2D.Double(16.6, 5.6, 1.8, 1.8, 0.6, 0.6),
                RoundRectangle2D.Double(5.6, 16.6, 1.8, 1.8, 0.6, 0.6),
                RoundRectangle2D.Double(14.5, 14.5, 3.0, 3.0, 0.8, 0.8),
                RoundRectangle2D.Double(19.0, 14.5, 1.5, 1.5, 0.5, 0.5),
                RoundRectangle2D.Double(14.5, 19.0, 1.5, 1.5, 0.5, 0.5),
                RoundRectangle2D.Double(19.0, 19.0, 1.5, 1.5, 0.5, 0.5),
            ),
        )

        PcIcon.WIZARD -> listOf(
            path { moveTo(4.0, 20.0); lineTo(14.0, 10.0) },
            path {
                moveTo(16.5, 3.0); lineTo(17.6, 5.4); lineTo(20.0, 6.5)
                lineTo(17.6, 7.6); lineTo(16.5, 10.0); lineTo(15.4, 7.6)
                lineTo(13.0, 6.5); lineTo(15.4, 5.4); closePath()
            },
            path { moveTo(6.0, 12.0); lineTo(6.0, 16.0) },
            path { moveTo(4.0, 14.0); lineTo(8.0, 14.0) },
            path { moveTo(19.0, 14.0); lineTo(19.0, 17.0) },
            path { moveTo(17.5, 15.5); lineTo(20.5, 15.5) },
        )

        PcIcon.FOLDER -> listOf(
            path {
                moveTo(3.0, 19.0); lineTo(3.0, 6.0)
                quadTo(3.0, 5.0, 4.0, 5.0)
                lineTo(9.0, 5.0); lineTo(11.0, 8.0)
                lineTo(20.0, 8.0)
                quadTo(21.0, 8.0, 21.0, 9.0)
                lineTo(21.0, 19.0)
                quadTo(21.0, 20.0, 20.0, 20.0)
                lineTo(4.0, 20.0)
                quadTo(3.0, 20.0, 3.0, 19.0)
                closePath()
            },
        )

        PcIcon.PLAY -> listOf(
            path {
                moveTo(8.0, 4.8); lineTo(19.5, 12.0); lineTo(8.0, 19.2); closePath()
            },
        )

        PcIcon.STOP -> listOf(
            RoundRectangle2D.Double(6.0, 6.0, 12.0, 12.0, 2.4, 2.4),
        )

        // T09278：USB 三叉标志（主干 + 箭头 + 左圆点 + 右方块），用于主界面「USB 投屏」状态指示。
        PcIcon.USB -> listOf(
            path { moveTo(12.0, 22.0); lineTo(12.0, 6.5) },
            path { moveTo(12.0, 2.0); lineTo(9.0, 6.5); lineTo(15.0, 6.5); closePath() },
            path { moveTo(12.0, 16.5); lineTo(6.5, 12.5); lineTo(6.5, 10.0) },
            path { moveTo(12.0, 13.5); lineTo(17.5, 10.2); lineTo(17.5, 8.8) },
            ellipse(6.5, 7.9, 1.9, 1.9),
            rect(15.7, 5.2, 3.4, 3.4),
        )
    }

    internal fun filled(kind: PcIcon): Boolean = kind == PcIcon.PLAY || kind == PcIcon.STOP

    private fun squares(vararg rects: RoundRectangle2D.Double): java.awt.Shape =
        Path2D.Double().also { p -> rects.forEach { p.append(it, false) } }

    private fun ellipse(cx: Double, cy: Double, rx: Double, ry: Double): java.awt.Shape =
        java.awt.geom.Ellipse2D.Double(cx - rx, cy - ry, rx * 2, ry * 2)

    private fun rect(x: Double, y: Double, w: Double, h: Double): java.awt.Shape =
        RoundRectangle2D.Double(x, y, w, h, 0.8, 0.8)

    private inline fun path(block: Path2D.Double.() -> Unit): java.awt.Shape =
        Path2D.Double().apply(block)

    /** 24×24 矢量图标，按目标像素尺寸缩放；颜色取控件前景，禁用时降到 40% 不透明度。 */
    private class VectorIcon(
        private val kind: PcIcon,
        private val pixels: Int,
        private val color: Color?,
    ) : Icon {

        override fun getIconWidth(): Int = pixels

        override fun getIconHeight(): Int = pixels

        override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
                val base = color ?: (component as? javax.swing.JComponent)?.foreground ?: PcTheme.textPrimary
                val enabled = component?.isEnabled ?: true
                g2.color = if (enabled) base else Color(base.red, base.green, base.blue, 102)
                g2.translate(x, y)
                val scale = pixels / 24.0
                g2.scale(scale, scale)
                val shapes = shapes(kind)
                if (filled(kind)) {
                    shapes.forEach { g2.fill(it) }
                } else {
                    g2.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                    shapes.forEach { g2.draw(it) }
                }
            } finally {
                g2.dispose()
            }
        }
    }
}

/**
 * 按压反馈：图标在 140ms 内缩到 88% 并下移半个像素，松开回弹；
 * 只在图标本身动画，不改按钮尺寸，避免动作行在按下时抖动布局。
 */
internal class PressAnimatedIcon(private val delegate: Icon) : Icon {

    private var target = 0f
    private var current = 0f
    private var host: Component? = null
    private val timer = Timer(16) { tick() }

    fun press(down: Boolean) {
        target = if (down) 1f else 0f
        if (!timer.isRunning) timer.start()
    }

    private fun tick() {
        current += (target - current) * 0.32f
        if (kotlin.math.abs(target - current) < 0.02f) {
            current = target
            timer.stop()
        }
        host?.repaint()
    }

    override fun getIconWidth(): Int = delegate.iconWidth

    override fun getIconHeight(): Int = delegate.iconHeight

    override fun paintIcon(component: Component?, g: Graphics, x: Int, y: Int) {
        host = component
        if (current <= 0.01f) {
            delegate.paintIcon(component, g, x, y)
            return
        }
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val scale = 1f - 0.12f * current
            val cx = x + iconWidth / 2.0
            val cy = y + iconHeight / 2.0
            g2.translate(cx, cy)
            g2.scale(scale.toDouble(), scale.toDouble())
            g2.translate(-cx, -cy + 0.6 * current)
            delegate.paintIcon(component, g2, x, y)
        } finally {
            g2.dispose()
        }
    }
}

/** 供 [PcUi.iconAction] 复用：把同样的动画挂到任意 JButton 上。 */
internal fun attachPressAnimation(button: javax.swing.AbstractButton, icon: PressAnimatedIcon) {
    button.icon = icon
    button.addChangeListener { icon.press(button.model.isPressed) }
}
