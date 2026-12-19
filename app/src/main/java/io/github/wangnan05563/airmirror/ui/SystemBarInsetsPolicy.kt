package io.github.wangnan05563.airmirror.ui

/**
 * T06839：页面内边距与系统栏尺寸的合并规则（纯逻辑，便于 JVM 单测）。
 *
 * 页面自己声明的 dp 内边距是「最小留白」，系统栏（状态栏/导航栏/刘海）是「必须避让的区域」，
 * 两者取叠加而不是取最大值：小屏上系统栏更高时按系统栏让位，大屏/TV 上页面留白更大时仍按页面留白。
 */
object SystemBarInsetsPolicy {

    data class Padding(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

    /**
     * 合并基准内边距与系统栏尺寸。
     *
     * 系统栏尺寸按 0 兜底：个别 ROM 会在某些窗口模式下返回负值，
     * 直接相加会把内容推出屏幕，这里只接受「需要让位」的正向增量。
     */
    fun resolve(base: Padding, bars: Padding, avoidBars: Boolean = true): Padding =
        if (!avoidBars) {
            base
        } else {
            Padding(
                left = base.left + bars.left.coerceAtLeast(0),
                top = base.top + bars.top.coerceAtLeast(0),
                right = base.right + bars.right.coerceAtLeast(0),
                bottom = base.bottom + bars.bottom.coerceAtLeast(0),
            )
        }
}
