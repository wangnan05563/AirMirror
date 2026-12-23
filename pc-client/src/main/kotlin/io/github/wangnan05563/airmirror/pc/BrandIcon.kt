package io.github.wangnan05563.airmirror.pc

import java.awt.Dialog
import java.awt.Image
import java.awt.Window
import javax.imageio.ImageIO
import javax.swing.JFrame

/**
 * PC 端窗口图标：与安装包、安卓启动图标共用同一张 3D 毛发标志。
 *
 * 资源 `assets/logo-192.png` 由 `scripts/gen-branding.py` 从
 * `branding/logo-3d-furry-master.png` 生成；缺失时静默跳过，窗口仍可正常显示。
 */
object BrandIcon {

    private val image: Image? by lazy {
        BrandIcon::class.java.getResourceAsStream("/assets/logo-192.png")?.use { stream ->
            runCatching { ImageIO.read(stream) }.getOrNull()
        }
    }

    /** T09230：系统托盘图标复用同一张品牌图；加载失败返回 null（托盘降级为不可用）。 */
    fun trayImage(): Image? = image

    fun install(window: Window) {
        val icon = image ?: return
        when (window) {
            is JFrame -> window.setIconImage(icon)
            is Dialog -> window.setIconImage(icon)
        }
    }
}
