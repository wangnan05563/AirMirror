package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.view.WindowManager

/**
 * T06832：四个页面统一给窗口打 FLAG_SECURE。
 *
 * 待连接页把 6 位投屏码、配对二维码和 4 位 PIN 直接铺在屏幕上，默认这些内容会进最近任务快照、
 * 屏幕录制与投屏镜像。FLAG_SECURE 是平台唯一能同时切断这三路的开关。
 *
 * 副作用要知情：打上该标志后 `screencap` 与第三方录屏只会拿到黑屏，UI 取证得改用 uiautomator
 * dump（该标志不影响无障碍树导出，也就挡不住读屏拿 PIN——那部分是 PRD UI-03 的既有权衡）。
 */
object SecureWindow {

    fun protect(activity: Activity) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** 窗口是否已受保护，供单测与运行期自检使用。 */
    fun isProtected(activity: Activity): Boolean =
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
}
