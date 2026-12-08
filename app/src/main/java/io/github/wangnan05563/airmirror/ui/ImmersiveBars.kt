package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * T08620：投屏画面默认吃掉接收端的系统栏，点击画面再临时唤出。
 *
 * 只改接收端窗口的呈现，不动系统设置：隐藏时把 `systemBars` 收成 0，根视图
 * 的 `SystemBars.inset` 会把安全区内边距一起归零，画面按可用区域重新铺满；
 * 唤出时恢复原状。退出投屏或页面离开必须调 [show]，保证投屏结束后接收端
 * 表现与投屏前一致。
 */
object ImmersiveBars {

    /** 唤出后无操作自动回落的时间；产品未最终拍板，先按需求里的建议值 3 秒。 */
    const val AUTO_HIDE_MS = 3_000L

    fun hide(activity: Activity) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    fun show(activity: Activity) {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
    }
}
