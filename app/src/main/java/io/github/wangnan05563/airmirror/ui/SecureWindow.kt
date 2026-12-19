package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.provider.Settings
import android.view.WindowManager

/**
 * T06832：四个页面统一按 [SecureWindowPolicy] 给窗口打 FLAG_SECURE。
 *
 * 待连接页把 6 位投屏码、配对二维码和 4 位 PIN 直接铺在屏幕上，默认这些内容会进最近任务快照、
 * 屏幕录制与投屏镜像。FLAG_SECURE 是平台唯一能同时切断这三路的开关。
 *
 * T09199：调试包默认放开截图，方便测试人员记录缺现场；正式包 `debuggable=false` 仍恒受保护。
 * 需要临时恢复调试包保护时写全局设置 `airmirror_debug_secure_window_on=1`。
 */
object SecureWindow {

    fun protect(activity: Activity) {
        if (!SecureWindowPolicy.shouldApply(isDebuggable(activity), debugSecureOn(activity))) return
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** 窗口是否已受保护，供单测与运行期自检使用。 */
    fun isProtected(activity: Activity): Boolean =
        activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    private fun isDebuggable(activity: Activity): Boolean =
        activity.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private fun debugSecureOn(activity: Activity): Boolean = runCatching {
        Settings.Global.getInt(activity.contentResolver, SecureWindowPolicy.DEBUG_SECURE_KEY, 0) == 1
    }.getOrDefault(false)
}