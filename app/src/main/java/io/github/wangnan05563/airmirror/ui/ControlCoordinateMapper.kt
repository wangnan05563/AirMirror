package io.github.wangnan05563.airmirror.ui

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A2P 触摸坐标映射（PRD v1.2 FR-04 / AC-04）。
 *
 * 输入是视频内容矩形（已排除黑边/系统栏/工具栏），输出 0..1 归一化坐标；
 * 只处理内容矩形内的事件，旋转变化中的事件直接丢弃。
 */
object ControlCoordinateMapper {

    data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val valid: Boolean get() = width > 0f && height > 0f

        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    data class Normalized(val x: Float, val y: Float)

    data class PcPoint(val x: Int, val y: Int)

    enum class Error {
        OUTSIDE_CONTENT,
        ORIENTATION_CHANGED,
        INVALID_RECT,
        INVALID_ROTATION,
    }

    data class Result(val normalized: Normalized? = null, val error: Error? = null)

    /** 按 FIT_CENTER 计算视频内容矩形；view/video 任一非正返回 null。 */
    fun contentRect(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int): Rect? {
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return null
        val scale = min(viewWidth.toFloat() / videoWidth, viewHeight.toFloat() / videoHeight)
        val width = videoWidth * scale
        val height = videoHeight * scale
        val left = (viewWidth - width) / 2f
        val top = (viewHeight - height) / 2f
        return Rect(left, top, left + width, top + height)
    }

    /**
     * @param rotationAtDown 按下时 Surface/Display 旋转（0..3）
     * @param rotationNow 当前旋转；与按下时不一致则丢弃，提示用户重试
     */
    fun map(
        touchX: Float,
        touchY: Float,
        content: Rect,
        rotationAtDown: Int,
        rotationNow: Int,
    ): Result {
        if (!content.valid) return Result(error = Error.INVALID_RECT)
        if (rotationAtDown !in 0..3 || rotationNow !in 0..3) {
            return Result(error = Error.INVALID_ROTATION)
        }
        if (rotationAtDown != rotationNow) return Result(error = Error.ORIENTATION_CHANGED)
        if (!content.contains(touchX, touchY)) return Result(error = Error.OUTSIDE_CONTENT)
        val nx = ((touchX - content.left) / content.width).coerceIn(0f, 1f)
        val ny = ((touchY - content.top) / content.height).coerceIn(0f, 1f)
        return Result(Normalized(nx, ny))
    }

    /** PC 主屏像素：x/y 各乘 (screen-1)，避免右/下边越界到副屏。 */
    fun toPcPoint(normalized: Normalized, screenWidth: Int, screenHeight: Int): PcPoint? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val x = (normalized.x.coerceIn(0f, 1f) * (screenWidth - 1)).roundToInt()
        val y = (normalized.y.coerceIn(0f, 1f) * (screenHeight - 1)).roundToInt()
        return PcPoint(x, y)
    }
}
