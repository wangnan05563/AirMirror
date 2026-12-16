package io.github.wangnan05563.airmirror.p2a

/** P2A 顶部提示框的窗口坐标（相对整个屏幕左上角，单位 px）。 */
internal data class P2AControlOverlayPosition(val x: Int, val y: Int)

/**
 * P2A 提示框几何规则（T09022）：纯计算、无 Android 依赖，便于单测锁住默认定位与拖拽边界。
 * - 默认：顶部紧贴屏幕最上方，水平居中，且左右至少保留安全边距；
 * - 拖拽：只限制在屏幕内，不限制具体位置，也不自动回弹，松手即停在用户放置处；
 * - 先按可用宽度测量，宽度不够时禁止把提示框裁出屏幕。
 */
internal object P2AControlOverlayGeometry {

    const val DEFAULT_SIDE_MARGIN_DP = 10
    const val DEFAULT_TOP_MARGIN_DP = 0

    fun defaultPosition(
        screenWidth: Int,
        screenHeight: Int,
        bannerWidth: Int,
        bannerHeight: Int,
        sideMarginPx: Int,
        topMarginPx: Int,
    ): P2AControlOverlayPosition {
        val safeWidth = bannerWidth.coerceAtLeast(0)
        val minX = sideMarginPx.coerceAtLeast(0)
        val maxX = maxOf(minX, screenWidth - safeWidth - minX)
        val centeredX = (screenWidth - safeWidth) / 2
        val x = centeredX.coerceIn(minX, maxX)
        val maxY = maxOf(0, screenHeight - bannerHeight.coerceAtLeast(0))
        val y = topMarginPx.coerceIn(0, maxY)
        return P2AControlOverlayPosition(x, y)
    }

    fun clamp(
        rawX: Int,
        rawY: Int,
        screenWidth: Int,
        screenHeight: Int,
        bannerWidth: Int,
        bannerHeight: Int,
    ): P2AControlOverlayPosition {
        val maxX = maxOf(0, screenWidth - bannerWidth.coerceAtLeast(0))
        val maxY = maxOf(0, screenHeight - bannerHeight.coerceAtLeast(0))
        return P2AControlOverlayPosition(
            rawX.coerceIn(0, maxX),
            rawY.coerceIn(0, maxY),
        )
    }
}