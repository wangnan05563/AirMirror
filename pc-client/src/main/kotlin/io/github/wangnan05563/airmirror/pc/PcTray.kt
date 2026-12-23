package io.github.wangnan05563.airmirror.pc

import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon

/**
 * T09230：「最小化到托盘」的托盘图标管理。
 *
 * 只在主窗口隐藏时显示图标；双击图标或右键「显示主窗口」恢复主窗口，右键「退出 AirMirror PC」真正退出进程。
 * 系统不支持托盘 / 品牌图标加载失败时 [show] 返回 false，由调用方降级为最小化到任务栏，避免窗口失联。
 */
class PcTray(
    private val onShow: () -> Unit,
    private val onExit: () -> Unit,
    private val imageProvider: () -> Image? = { BrandIcon.trayImage() },
) {
    private var icon: TrayIcon? = null

    fun isShowing(): Boolean = icon != null

    /** 显示托盘图标；已显示时幂等返回 true。 */
    fun show(): Boolean {
        if (icon != null) return true
        if (!SystemTray.isSupported()) return false
        val image = imageProvider() ?: return false
        return runCatching {
            val popup = PopupMenu()
            popup.add(MenuItem("显示主窗口").apply { addActionListener { onShow() } })
            popup.addSeparator()
            popup.add(MenuItem("退出 AirMirror PC").apply { addActionListener { onExit() } })
            val trayIcon = TrayIcon(image, "AirMirror PC", popup).apply {
                isImageAutoSize = true
                // Windows 上单击/双击托盘图标都走 ActionListener（系统默认动作）。
                addActionListener { onShow() }
            }
            SystemTray.getSystemTray().add(trayIcon)
            icon = trayIcon
            true
        }.getOrElse { false }
    }

    fun hide() {
        val current = icon ?: return
        icon = null
        runCatching { SystemTray.getSystemTray().remove(current) }
    }
}