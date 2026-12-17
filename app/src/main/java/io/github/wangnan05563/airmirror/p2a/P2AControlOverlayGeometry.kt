package io.github.wangnan05563.airmirror.p2a

/** P2A 顶部提示框的窗口坐标（相对整个屏幕左上角，单位 px）。 */
internal data class P2AControlOverlayPosition(val x: Int, val y: Int)

/**
 * P2A 提示框几何规则（T09022）：纯计算、无 Android 依赖，便于单测锁住默认定位与拖拽边界。
 * - 默认：状态栏/挖孔下方居中（顶部安全 inset 由调用方通过 topMarginPx 传入），左右至少保留安全边距；
 * - 拖拽：不越出屏幕，同时避让顶部状态栏/挖孔与底部导航栏；不自动回弹，松手即停在用户放置处；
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
        raw: P2AControlOverlayPosition,
        screenWidth: Int,
        screenHeight: Int,
        bannerWidth: Int,
        bannerHeight: Int,
        safeTopPx: Int = 0,
        safeBottomPx: Int = 0,
    ): P2AControlOverlayPosition {
        val maxX = maxOf(0, screenWidth - bannerWidth.coerceAtLeast(0))
        val maxY = maxOf(0, screenHeight - bannerHeight.coerceAtLeast(0))
        val minY = safeTopPx.coerceIn(0, maxY)
        val maxAllowedY = maxOf(minY, maxY - safeBottomPx.coerceAtLeast(0))
        return P2AControlOverlayPosition(
            raw.x.coerceIn(0, maxX),
            raw.y.coerceIn(minY, maxAllowedY),
        )
    }
}