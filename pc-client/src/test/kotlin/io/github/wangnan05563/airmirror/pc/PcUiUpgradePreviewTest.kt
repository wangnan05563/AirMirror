package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.update.PcUpdateBanner
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T08621：PC 端 UI 升级的证据图生成器。
 *
 * 主窗口、授权卡、被控条、更新条都是纯 JPanel 组合，headless 环境直接离屏渲染；
 * 不创建 JFrame/JDialog，所以 CI 也能出图（放在 release/build/pc-ui-preview）。
 */
class PcUiUpgradePreviewTest {

    private val outDir = File(System.getProperty("pc.ui.preview.dir", "release/build/pc-ui-preview"))

    @Test
    fun `render upgraded pc ui`() {
        outDir.mkdirs()
        SwingUtilities.invokeAndWait { PcTheme.install() }

        renderMainWindow()
        renderCompactMainWindow("pc-main-compact.png")
        // T08730：图标按钮的三态与 1440/1920 两档宽度。
        renderActionStates()
        renderAuthorizationCard()
        renderIndicatorBar()
        renderUpdateBanner()

        listOf(
            "t08621-main-wide.png",
            "t08621-main-narrow.png",
            "pc-main-compact.png",
            "t08730-main-1440.png",
            "t08730-main-1920.png",
            "t08730-actions-normal.png",
            "t08730-actions-hover.png",
            "t08730-actions-pressed.png",
            "t08621-auth-dialog.png",
            "t08621-indicator.png",
            "t08621-update-banner.png",
        ).forEach {
            val file = File(outDir, it)
            assertTrue("missing preview: $it", file.isFile && file.length() > 0)
        }
    }

    /**
     * T08730：去文本后，按钮的「名字」只剩无障碍名与悬浮提示两条线，任一为空都是可用性缺口。
     */
    @Test
    fun `icon buttons keep accessible name and tooltip`() {
        SwingUtilities.invokeAndWait { PcTheme.install() }
        val controls = previewSampleControls()
        val layout = PcMainLayout(controls)
        val buttons = listOf(
            controls.refreshButton,
            controls.forgetButton,
            controls.scanButton,
            controls.wizardButton,
            controls.fileButton,
            controls.startButton,
            controls.stopButton,
        ).map { it as JButton }

        buttons.forEach { button ->
            org.junit.Assert.assertEquals("图标按钮不应再渲染文字", "", button.text)
            org.junit.Assert.assertNotNull("${button.accessibleContext.accessibleName} 缺图标", button.icon)
            assertTrue("缺悬浮提示：$button", !button.toolTipText.isNullOrBlank())
            assertTrue("缺无障碍名：$button", !button.accessibleContext.accessibleName.isNullOrBlank())
            assertTrue(
                "点击区域应不小于 32×30dp：${button.preferredSize}",
                button.preferredSize.width >= PcTheme.scale(32) && button.preferredSize.height >= PcTheme.scale(30),
            )
        }
        org.junit.Assert.assertEquals("动作行应仍为 5 个按钮", 5, layout.actionsRow.componentCount)
    }

    /** 图标不是占位符：每个都要画出内容，且两两不同（防复制粘贴后忘了改几何）。 */
    @Test
    fun `each icon paints a distinct glyph`() {
        val bitmaps = enumValues<PcIcon>().associateWith { kind ->
            val icon = PcIcons.of(kind, 24, java.awt.Color.BLACK)
            val image = BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
            val g = image.createGraphics()
            icon.paintIcon(null, g, 0, 0)
            g.dispose()
            image
        }
        bitmaps.forEach { (kind, image) ->
            val painted = (0 until 24).sumOf { y ->
                (0 until 24).count { x -> (image.getRGB(x, y) ushr 24) and 0xFF > 16 }
            }
            assertTrue("$kind 没有画出内容", painted > 20)
        }
        val signatures = bitmaps.values.map { image ->
            (0 until 24).sumOf { y -> (0 until 24).sumOf { x -> image.getRGB(x, y).toLong() } }
        }
        org.junit.Assert.assertEquals("图标几何必须彼此不同", bitmaps.size, signatures.toSet().size)
    }

    private fun renderMainWindow() {        renderMainAt(1180, "t08621-main-wide.png")
        renderMainAt(760, "t08621-main-narrow.png")
        // 1440 / 1920 是任务里点名的两档桌面分辨率；两栏布局此宽度下不折列。
        renderMainAt(1440, "t08730-main-1440.png")
        renderMainAt(1920, "t08730-main-1920.png")
    }

    /** 与真实 JFrame 首屏一致：800×540dp 外框 + 14dp 四周边距。 */
    private fun renderCompactMainWindow(name: String) {
        val layout = PcMainLayout(previewSampleControls())
        val frameWidth = PcTheme.scale(800)
        val frameHeight = PcTheme.scale(540)
        val holder = JPanel(BorderLayout()).apply {
            background = PcTheme.surface
            border = javax.swing.border.EmptyBorder(
                PcTheme.scale(14),
                PcTheme.scale(14),
                PcTheme.scale(14),
                PcTheme.scale(14),
            )
        }
        SwingUtilities.invokeAndWait {
            layout.applyResponsive(frameWidth)
            holder.add(layout.panel, BorderLayout.CENTER)
            holder.setSize(frameWidth, frameHeight)
            holder.validate()
            layout.panel.setSize(
                frameWidth - PcTheme.scale(28),
                frameHeight - PcTheme.scale(28),
            )
            write(holder, File(outDir, name))
        }
    }

    private fun renderMainAt(width: Int, name: String) {
        val layout = PcMainLayout(previewSampleControls())
        val panel = layout.panel
        SwingUtilities.invokeAndWait {
            layout.applyResponsive(width)
            panel.setSize(width, 860)
            panel.validate()
            write(panel, File(outDir, name))
        }
    }

    /** 动作行三态：悬停用真实 MouseEvent 触发 ButtonModel.rollover，按下用 isPressed 并等动画走完。 */
    private fun renderActionStates() {
        val states = listOf<Pair<String, (PcMainControls) -> Unit>>(
            "t08730-actions-normal.png" to { _: PcMainControls -> },
            "t08730-actions-hover.png" to { c: PcMainControls -> hover(c.fileButton as JButton, true) },
            "t08730-actions-pressed.png" to { c: PcMainControls -> press(c.startButton) },
        )
        states.forEach { (name, apply) ->
            val controls = previewSampleControls()
            val layout = PcMainLayout(controls)
            SwingUtilities.invokeAndWait { apply(controls) }
            pumpEventQueue()
            SwingUtilities.invokeAndWait {
                val row = layout.actionsRow
                row.setSize(row.preferredSize.width, row.preferredSize.height)
                row.validate()
                write(row, File(outDir, name))
            }
        }
    }

    private fun hover(button: JButton, on: Boolean) {
        button.dispatchEvent(
            java.awt.event.MouseEvent(
                button,
                if (on) java.awt.event.MouseEvent.MOUSE_ENTERED else java.awt.event.MouseEvent.MOUSE_EXITED,
                System.currentTimeMillis(),
                0,
                0,
                0,
                0,
                false,
            ),
        )
    }

    private fun press(button: JButton) {
        button.model.isArmed = true
        button.model.isPressed = true
    }

    /** 按下动画是 16ms 一跳的 Swing Timer，跑在 EDT 上；让测试线程空出让动画走完再截图。 */
    private fun pumpEventQueue(rounds: Int = 24) {
        repeat(rounds) {
            Thread.sleep(12)
            SwingUtilities.invokeAndWait {}
        }
    }


    private fun renderAuthorizationCard() {
        val countdownLabel = JLabel(PcControlCopy.countdown(30)).apply {
            font = PcTheme.font(14f, bold = true)
            foreground = PcTheme.warn
        }
        val allow = JButton(PcControlCopy.allow())
        val deny = JButton(PcControlCopy.deny())
        val request = PcControlRequest(
            requestId = "req-t08621-preview",
            requesterName = "王工的 Pixel 7 Pro",
            source = "192.168.1.23 · 手机",
        )
        val content = buildAuthorizationContent(request, countdownLabel, allow, deny)
        SwingUtilities.invokeAndWait {
            content.setSize(maxOf(content.preferredSize.width, PcTheme.scale(460)), content.preferredSize.height)
            content.validate()
            write(content, File(outDir, "t08621-auth-dialog.png"))
        }
    }

    private fun renderIndicatorBar() {
        val stop = createIndicatorStopButton()
        val bar = PcIndicatorBar(stop)
        bar.setDeviceName("王工的 Pixel 7 Pro")
        SwingUtilities.invokeAndWait {
            bar.setSize(bar.preferredSize.width, bar.preferredSize.height)
            bar.validate()
            write(bar, File(outDir, "t08621-indicator.png"))
        }
    }

    private fun renderUpdateBanner() {
        SwingUtilities.invokeAndWait {
            val banner = PcUpdateBanner()
            banner.showAvailable("v1.4.0", "1.3.2", 38_000_000)
            banner.setSize(
                PcTheme.scale(900),
                maxOf(banner.preferredSize.height, PcTheme.scale(52)),
            )
            banner.validate()
            val holder = JPanel(BorderLayout()).apply {
                background = PcTheme.surface
                add(banner, BorderLayout.CENTER)
            }
            holder.setSize(banner.width, banner.height)
            holder.validate()
            write(holder, File(outDir, "t08621-update-banner.png"))
        }
    }

    private fun write(component: Component, out: File) {
        // 离屏容器没有窗口 peer，validate() 不会递归排布；手动按父容器分配的尺寸逐层 doLayout。
        layoutTree(component)
        val image = BufferedImage(
            component.width.coerceAtLeast(1),
            component.height.coerceAtLeast(1),
            BufferedImage.TYPE_INT_ARGB,
        )
        val g = image.createGraphics()
        component.paint(g)
        g.dispose()
        ImageIO.write(image, "png", out)
    }

    private fun layoutTree(component: Component) {
        if (component is java.awt.Container) {
            component.doLayout()
            component.components.forEach { layoutTree(it) }
        }
    }
}
