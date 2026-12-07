package io.github.wangnan05563.airmirror.ui

/**
 * T08593：首启向导的版面预算（纯逻辑，不依赖 android.*）。
 *
 * 原实现把卡片直接 WRAP_CONTENT 居中塞进全屏 FrameLayout。竖屏内容矮时没问题，
 * 横屏（可用高度约 300~400dp）三步文案一折行，卡片上下就顶出屏幕，底部
 * 「上一步 / 跳过 / 下一步」和顶部「第 N / 3 步」同时被裁。
 *
 * 现在的结构：卡片放进 ScrollView（clipToPadding=false），滚动区顶部预留右上
 * 「跳过全部」的位置、底部留出手势条/圆角屏的安全边，内容再长也能滚到底部按钮。
 * 这里只负责把「留多少」算成可单测的数字。
 */
object OnboardingLayoutPolicy {

    /** 可点控件高度下限，和 UiKit.TOUCH_TARGET_DP 保持一致。 */
    const val TOUCH_TARGET_DP = 48

    /** 右上「跳过全部」占位：48dp 触控 + 20dp 外边距 + 8dp 间隔。 */
    const val SKIP_RESERVE_DP = TOUCH_TARGET_DP + 28

    /** 卡片外沿留边：>=380dp 宽用 48dp，窄屏 24dp（沿用原小屏收紧策略）。 */
    fun sideMarginDp(screenWidthDp: Int): Int = if (screenWidthDp < 380) 24 else 48

    /** 横屏/矮视口把卡片纵向内边距从 28dp 压到 16dp，把高度让给正文。 */
    fun cardPaddingVDp(screenWidthDp: Int, screenHeightDp: Int): Int =
        if (screenWidthDp > screenHeightDp || screenHeightDp <= 420) 16 else 28

    /** 滚动区底部留白：手势条与圆角屏会压住最后一行按钮。 */
    fun scrollBottomDp(isTv: Boolean): Int = if (isTv) 24 else 8

    /** 内容比视口高就必须可滚，否则底部按钮不可达。 */
    fun needsScroll(contentHeightPx: Int, viewportHeightPx: Int): Boolean =
        contentHeightPx > viewportHeightPx
}
