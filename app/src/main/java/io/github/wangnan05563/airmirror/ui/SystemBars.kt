package io.github.wangnan05563.airmirror.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * T06839：页面级系统栏安全区适配。
 *
 * 背景：本工程页面全用代码搭 View，顶部标题、底部按钮只靠固定 dp 内边距定位。
 * `targetSdk=35` 起 Android 15 对这类应用强制 edge-to-edge，窗口内容直接铺到状态栏与
 * 导航栏之下，固定 dp 不再能避开系统栏——顶部文字压到时间/信号图标上，底部按钮压到手势条上。
 *
 * 方案：原生 View 体系没有 CSS 的 `env(safe-area-inset-*)`，等价物是平台 WindowInsets。
 * 这里在页面根视图上挂一次监听，把 `systemBars + displayCutout` 的尺寸叠加到**原有**内边距上：
 * - 系统栏为 0（Android 15 以下，或窗口未启用 edge-to-edge）→ 内边距不变，与改动前完全一致；
 * - 系统栏非 0（edge-to-edge/刘海屏）→ 自动让位，不依赖任何机型高度硬编码。
 *
 * 只改根视图的内边距、不改子视图定位，页面内部的 dp 间距与焦点链保持原样。
 */
object SystemBars {

    /**
     * 让 [view] 的内边距随系统栏自适应。对同一个 View 重复调用是幂等的：
     * 基准内边距只在注册时读取一次，后续每次系统栏变化都从基准重算，不会逐次累加。
     *
     * [ime] 为 true 时把软键盘也纳入底部避让：取导航栏与输入法底部 inset 的较大值，
     * 键盘弹起时根布局内容区收缩到键盘上方，底部输入框不再被遮挡（Android 15 强制
     * edge-to-edge 后系统不会自动压缩窗口，需要页面自己消费 IME inset）。
     */
    fun inset(
        view: View,
        ime: Boolean = false,
        onImeVisibilityChanged: ((Boolean) -> Unit)? = null,
        avoidBars: () -> Boolean = { true },
    ) {
        val base = SystemBarInsetsPolicy.Padding(
            left = view.paddingLeft,
            top = view.paddingTop,
            right = view.paddingRight,
            bottom = view.paddingBottom,
        )
        var lastImeVisible: Boolean? = null
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val imeBottom = if (ime) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            val imeVisible = ime && insets.isVisible(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, imeBottom)
            val target = SystemBarInsetsPolicy.resolve(
                base = base,
                bars = SystemBarInsetsPolicy.Padding(bars.left, bars.top, bars.right, bottom),
                avoidBars = avoidBars(),
            )
            if (v.paddingLeft != target.left || v.paddingTop != target.top ||
                v.paddingRight != target.right || v.paddingBottom != target.bottom
            ) {
                v.setPadding(target.left, target.top, target.right, target.bottom)
            }
            if (lastImeVisible != imeVisible) {
                lastImeVisible = imeVisible
                onImeVisibilityChanged?.invoke(imeVisible)
            }
            // 不消费 insets：子视图（如全屏设置面板）仍可各自决定是否继续让位。
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }
}
