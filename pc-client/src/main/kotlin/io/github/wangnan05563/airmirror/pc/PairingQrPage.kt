package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pairing.PairingLink
import java.awt.BorderLayout
import java.awt.Font
import java.awt.image.BufferedImage
import javax.swing.ImageIcon
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

/**
 * 接收端的「待连接页」（T05762 范围里的设备待连接页：投屏码 + 二维码）。
 *
 * 二维码承载的是 `airmirror://pair?id&t&n&h&p`，令牌位就是当前投屏码，所以它与码一起 60 秒轮换；
 * 手机上扫这个码等价于手输 IP + 码，不需要第二套配对协议。
 * 只做展示，不参与授权判断——真正的门禁在 [receiver.PcReceiverConnection]。
 */
class PairingQrPage(private val deviceName: String) : JFrame("AirMirror 接收端 · $deviceName") {

    private val codeLabel = JLabel("准备中…", SwingConstants.CENTER).apply {
        font = Font(font.name, Font.BOLD, 34)
    }
    private val hintLabel = JLabel(" 用手机「投屏到电脑」扫码，或手输本机地址与上面的码", SwingConstants.CENTER)
    private val qrLabel = JLabel()

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        contentPane.layout = BorderLayout(0, 12)
        contentPane.add(codeLabel, BorderLayout.NORTH)
        contentPane.add(qrLabel, BorderLayout.CENTER)
        contentPane.add(hintLabel, BorderLayout.SOUTH)
        setSize(420, 520)
        setLocationRelativeTo(null)
    }

    /** 换码时刷新图与文字；二维码画不出来（长度异常等）只退回文字码，页面本身不报错。 */
    fun update(link: PairingLink.Link, image: BufferedImage?) {
        SwingUtilities.invokeLater {
            codeLabel.text = "${link.token} · ${link.host}:${link.port}"
            qrLabel.text = if (image == null) "二维码生成失败，请手输投屏码" else ""
            if (image != null) qrLabel.icon = ImageIcon(image)
        }
    }

    fun closeQuietly() = runCatching { SwingUtilities.invokeLater { isVisible = false; dispose() } }
}
