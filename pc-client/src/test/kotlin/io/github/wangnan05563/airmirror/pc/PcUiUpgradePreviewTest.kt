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
import javax.swing.border.EmptyBorder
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
        renderAuthorizationCard()
        renderIndicatorBar()
        renderUpdateBanner()

        listOf(
            "t08621-main-wide.png",
            "t08621-main-narrow.png",
            "t08621-auth-dialog.png",
            "t08621-indicator.png",
            "t08621-update-banner.png",
        ).forEach {
            val file = File(outDir, it)
            assertTrue("missing preview: $it", file.isFile && file.length() > 0)
        }
    }

    private fun renderMainWindow() {
        val layout = PcMainLayout(sampleControls())
        val panel = layout.panel
        SwingUtilities.invokeAndWait {
            panel.setSize(1180, 780)
            panel.validate()
            write(panel, File(outDir, "t08621-main-wide.png"))
        }
        SwingUtilities.invokeAndWait {
            layout.applyResponsive(760)
            panel.setSize(760, 780)
            panel.validate()
            write(panel, File(outDir, "t08621-main-narrow.png"))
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
        val stop = JButton("停止控制").apply {
            font = PcTheme.font(14f, bold = true)
            foreground = java.awt.Color.WHITE
            background = java.awt.Color(0xDC2626)
            putClientProperty("JButton.buttonType", "roundRect")
            border = EmptyBorder(
                PcTheme.scale(8),
                PcTheme.scale(18),
                PcTheme.scale(8),
                PcTheme.scale(18),
            )
        }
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

    private fun sampleControls(): PcMainControls {
        val deviceBox = JComboBox(arrayOf("客厅电视 · 192.168.1.20", "卧室电视 · 192.168.1.21"))
        val pairedBox = JComboBox(arrayOf("客厅电视 · 192.168.1.20"))
        val hostField = JTextField("192.168.1.20")
        val portField = JTextField("41523")
        val codeField = JTextField("628413")
        val nameField = JTextField("AirMirror PC")
        val presetBox = JComboBox(arrayOf("1920x1080 @ 30fps", "1280x720 @ 30fps"))
        val audioBox = JCheckBox("投送系统声音", true).apply { isOpaque = false }
        val volumeSlider = JSlider(0, 100, 100)
        val volumeLabel = JLabel("音量 100%")
        val rateBox = JComboBox(arrayOf("48000 Hz"))
        val channelBox = JComboBox(arrayOf("双声道"))
        val bitRateBox = JComboBox(arrayOf("128 kbps"))
        val allowControlBox = JCheckBox("允许被控制", false)
        val allowTextInputBox = JCheckBox("允许文本输入", false)
        val allowClipboardSyncBox = JCheckBox("允许剪贴板同步", false)
        val scanButton = JButton("扫码配对")
        val wizardButton = JButton("设置向导")
        val fileButton = JButton("文件")
        val startButton = JButton("开始投屏")
        val stopButton = JButton("停止").apply { isEnabled = false }
        val statusLabel = JLabel("未连接")
        val statsLabel = JLabel("已发现 2 台 · 最近设备 1 台")
        val logArea = JTextArea(6, 40).apply {
            isEditable = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            background = PcTheme.logBackground
            foreground = PcTheme.logText
            caretColor = PcTheme.logText
            border = EmptyBorder(
                PcTheme.scale(8),
                PcTheme.scale(12),
                PcTheme.scale(8),
                PcTheme.scale(12),
            )
            text = "等待手机连接…\n已发现 2 台设备：客厅电视、卧室电视"
        }
        return PcMainControls(
            updateBanner = PcUpdateBanner(),
            deviceBox = deviceBox,
            refreshButton = JButton("刷新发现"),
            pairedBox = pairedBox,
            forgetButton = JButton("忘记设备"),
            hostField = hostField,
            portField = portField,
            codeField = codeField,
            nameField = nameField,
            presetBox = presetBox,
            audioBox = audioBox,
            volumeSlider = volumeSlider,
            volumeLabel = volumeLabel,
            rateBox = rateBox,
            channelBox = channelBox,
            bitRateBox = bitRateBox,
            allowControlBox = allowControlBox,
            allowTextInputBox = allowTextInputBox,
            allowClipboardSyncBox = allowClipboardSyncBox,
            scanButton = scanButton,
            wizardButton = wizardButton,
            fileButton = fileButton,
            startButton = startButton,
            stopButton = stopButton,
            statusLabel = statusLabel,
            statsLabel = statsLabel,
            logArea = logArea,
        )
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
