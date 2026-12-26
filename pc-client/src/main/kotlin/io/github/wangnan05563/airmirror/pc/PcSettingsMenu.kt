package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.usb.UsbConnectBehavior
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectionSettingsController
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.ActionListener
import java.awt.event.KeyEvent
import javax.swing.BorderFactory
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuItem
import javax.swing.JPanel
import javax.swing.JRadioButton
import javax.swing.border.EmptyBorder
import net.miginfocom.swing.MigLayout

/**
 * T09230/T09278：菜单栏「设置(S)」入口。
 * 现有两项：「关闭窗口行为…」与「USB 连接行为…」。
 */
class PcSettingsMenu(
    private val frame: JFrame,
    private val controller: CloseBehaviorController,
    private val usbSettings: UsbConnectionSettingsController? = null,
    private val onUsbBehaviorChanged: (UsbConnectBehavior) -> Unit = {},
) {
    fun build(): JMenu = JMenu("设置(S)").apply {
        mnemonic = KeyEvent.VK_S
        add(JMenuItem("关闭窗口行为…").apply {
            name = "settings-close-behavior"
            addActionListener { openCloseBehaviorDialog() }
        })
        if (usbSettings != null) {
            add(JMenuItem("USB 连接行为…").apply {
                name = "settings-usb-behavior"
                addActionListener { openUsbBehaviorDialog() }
            })
        }
    }

    internal fun openCloseBehaviorDialog(): CloseSettingsDialog {
        val dialog = CloseSettingsDialog(frame, controller)
        dialog.isVisible = true
        return dialog
    }

    internal fun openUsbBehaviorDialog(): UsbConnectSettingsDialog? {
        val settings = usbSettings ?: return null
        val dialog = UsbConnectSettingsDialog(frame, settings, onUsbBehaviorChanged)
        dialog.isVisible = true
        return dialog
    }
}

/**
 * T09278：「设置 → USB 连接行为」设置界面（自动投屏 / 手动确认 / 仅文件传输）。
 * 与关闭行为一致，单选切换即时生效并持久化。
 */
class UsbConnectSettingsDialog(
    owner: JFrame,
    private val settings: UsbConnectionSettingsController,
    private val onChanged: (UsbConnectBehavior) -> Unit = {},
) : JDialog(owner, "设置 - USB 连接行为", true) {

    internal val autoRadio = JRadioButton("自动投屏").apply {
        name = "usb-behavior-auto"
        isOpaque = false
    }
    internal val manualRadio = JRadioButton("手动确认").apply {
        name = "usb-behavior-manual"
        isOpaque = false
    }
    internal val fileOnlyRadio = JRadioButton("仅文件传输").apply {
        name = "usb-behavior-file"
        isOpaque = false
    }
    internal val detailLabel = JLabel().apply {
        name = "usb-behavior-detail"
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
    }
    internal val doneButton = JButton("完成").apply {
        name = "usb-settings-done"
        addActionListener { dispose() }
    }

    private var syncing = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = false
        BrandIcon.install(this)
        ButtonGroup().apply {
            add(autoRadio)
            add(manualRadio)
            add(fileOnlyRadio)
        }
        val applyAction = ActionListener {
            if (!syncing) {
                val behavior = selectedBehavior()
                settings.setBehavior(behavior)
                onChanged(behavior)
                refreshDetail(behavior)
            }
        }
        autoRadio.addActionListener(applyAction)
        manualRadio.addActionListener(applyAction)
        fileOnlyRadio.addActionListener(applyAction)

        contentPane = JPanel(
            MigLayout("insets ${PcTheme.scale(18)}, gapy ${PcTheme.scale(8)}, fillx, wrap 1", "[grow,fill]"),
        ).apply {
            background = PcTheme.surface
            add(
                JLabel("检测到 USB 连接的 Android 设备时").apply {
                    font = PcTheme.font(14f, bold = true)
                    foreground = PcTheme.textPrimary
                },
                "growx",
            )
            add(autoRadio, "growx")
            add(manualRadio, "growx")
            add(fileOnlyRadio, "growx")
            add(detailLabel, "growx, gaptop ${PcTheme.scale(2)}")
            add(
                JLabel(
                    "<html><table cellpadding=0 cellspacing=0><tr><td width='${PcTheme.scale(340)}'>" +
                        "USB 投屏需要手机开启 USB 调试并在弹窗中允许本机调试；" +
                        "选中「自动投屏」时，插线后自动建立 USB 通道并打开手机端投屏页，" +
                        "手机确认录屏后画面经数据线投到电脑，无需连接 Wi-Fi。</td></tr></table></html>",
                ).apply {
                    font = PcTheme.font(12f)
                    foreground = PcTheme.textSecondary
                },
                "growx, gaptop ${PcTheme.scale(2)}",
            )
            add(
                JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
                    isOpaque = false
                    add(doneButton)
                },
                "growx, gaptop ${PcTheme.scale(6)}",
            )
        }
        (rootPane as JComponent).border = EmptyBorder(0, 0, 0, 0)
        rootPane.defaultButton = doneButton
        syncFrom(settings.behavior())
        pack()
        minimumSize = Dimension(PcTheme.scale(400), height)
        setLocationRelativeTo(owner)
    }

    internal fun selectedBehavior(): UsbConnectBehavior = when {
        autoRadio.isSelected -> UsbConnectBehavior.AUTO_CAST
        fileOnlyRadio.isSelected -> UsbConnectBehavior.FILE_ONLY
        else -> UsbConnectBehavior.MANUAL_CONFIRM
    }

    internal fun syncFrom(behavior: UsbConnectBehavior) {
        syncing = true
        try {
            autoRadio.isSelected = behavior == UsbConnectBehavior.AUTO_CAST
            manualRadio.isSelected = behavior == UsbConnectBehavior.MANUAL_CONFIRM
            fileOnlyRadio.isSelected = behavior == UsbConnectBehavior.FILE_ONLY
            refreshDetail(behavior)
        } finally {
            syncing = false
        }
    }

    private fun refreshDetail(behavior: UsbConnectBehavior) {
        detailLabel.text = "<html><table cellpadding=0 cellspacing=0><tr><td width='${PcTheme.scale(340)}'>" +
            behavior.detail + "</td></tr></table></html>"
    }
}

/**
 * 「设置 → 关闭窗口行为」设置界面。
 *
 * 单选按钮组切换「最小化到托盘 / 直接关闭应用」，下方独立复选框控制「记住我的选择」。
 * 与「确定/取消」式对话框不同，这里的改动**即时生效并持久化**（关掉对话框不会回滚）：
 * 在设置里显式改过关闭行为即视为记住选择，下次点击关闭不再弹窗；
 * 想要恢复每次询问，取消勾选「记住我的选择」即可。
 */
class CloseSettingsDialog(
    owner: JFrame,
    private val controller: CloseBehaviorController,
) : JDialog(owner, "设置 - 关闭窗口行为", true) {

    internal val minimizeRadio = JRadioButton("最小化到托盘（应用继续运行）").apply {
        name = "close-action-minimize-to-tray"
        isOpaque = false
    }
    internal val exitRadio = JRadioButton("直接关闭应用（退出进程）").apply {
        name = "close-action-exit-app"
        isOpaque = false
    }
    internal val rememberBox = JCheckBox("记住我的选择，关闭时不再提示").apply {
        name = "close-remember-choice"
        isOpaque = false
    }
    internal val doneButton = JButton("完成").apply {
        addActionListener { dispose() }
    }

    private var syncing = false

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        isResizable = false
        BrandIcon.install(this)
        ButtonGroup().apply {
            add(minimizeRadio)
            add(exitRadio)
        }

        val applyAction = ActionListener {
            if (!syncing) {
                val action = if (exitRadio.isSelected) CloseAction.EXIT_APP else CloseAction.MINIMIZE_TO_TRAY
                syncFrom(controller.setCloseAction(action))
            }
        }
        minimizeRadio.addActionListener(applyAction)
        exitRadio.addActionListener(applyAction)
        rememberBox.addActionListener {
            if (!syncing) syncFrom(controller.setRememberChoice(rememberBox.isSelected))
        }

        contentPane = JPanel(
            MigLayout("insets ${PcTheme.scale(18)}, gapy ${PcTheme.scale(8)}, fillx, wrap 1", "[grow,fill]"),
        ).apply {
            background = PcTheme.surface
            add(
                JLabel("关闭主窗口时").apply {
                    font = PcTheme.font(14f, bold = true)
                    foreground = PcTheme.textPrimary
                },
                "growx",
            )
            add(minimizeRadio, "growx")
            add(exitRadio, "growx")
            add(rememberBox, "growx")
            add(
                JLabel(
                    "<html><table cellpadding=0 cellspacing=0><tr><td width='${PcTheme.scale(340)}'>" +
                        "在设置中切换关闭行为会同时记住选择，下次点击关闭不再弹窗；" +
                        "取消勾选「记住我的选择」可恢复每次询问。</td></tr></table></html>",
                ).apply {
                    font = PcTheme.font(12f)
                    foreground = PcTheme.textSecondary
                },
                "growx, gaptop ${PcTheme.scale(2)}",
            )
            add(
                JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply {
                    isOpaque = false
                    add(doneButton)
                },
                "growx, gaptop ${PcTheme.scale(6)}",
            )
        }
        (rootPane as JComponent).border = EmptyBorder(0, 0, 0, 0)
        rootPane.defaultButton = doneButton
        syncFrom(controller.current())
        pack()
        minimumSize = Dimension(PcTheme.scale(400), height)
        setLocationRelativeTo(owner)
    }

    /** 把控制器里的当前配置同步到控件上；程序化回写时加锁避免监听器再次落盘。 */
    internal fun syncFrom(preferences: ClosePreferences) {
        syncing = true
        try {
            minimizeRadio.isSelected = preferences.closeAction == CloseAction.MINIMIZE_TO_TRAY
            exitRadio.isSelected = preferences.closeAction == CloseAction.EXIT_APP
            rememberBox.isSelected = preferences.rememberChoice
        } finally {
            syncing = false
        }
    }
}