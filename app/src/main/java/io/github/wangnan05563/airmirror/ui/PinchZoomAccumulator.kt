package io.github.wangnan05563.airmirror.ui

import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * 双指缩放格数累加器（触控模式的 [ControlGestureRecognizer] 与虚拟鼠标模式的
 * [VirtualMouseController] 共用，避免两份阈值/公式各自漂移）。
 *
 * 两指间距每变化约 12% 记一格；返回值正数表示张开（放大），调用方按协议取负得到
 * `dy`（映射 PC 端 Ctrl+滚轮向上）。间距趋近 0（两指重合）或比例异常时直接复位，
 * 防止 `ln(0) = -∞` 把累计值污染成持续极值输出。
 */
internal class PinchZoomAccumulator(
    private val minSpan: Float,
    private val notchRatio: Float = 1.12f,
) {
    private var lastSpan = 0f
    private var accum = 0f

    fun reset() {
        lastSpan = 0f
        accum = 0f
    }

    fun resetAccumulator() {
        accum = 0f
    }

    /** 进入缩放模式时用当前间距建立基准，首帧不会凭空产生格数。 */
    fun seed(span: Float) {
        lastSpan = span
        accum = 0f
    }

    /**
     * 输入当前两指间距，返回本次应发送的格数（正数放大、负数缩小）；0 表示暂无。
     * [current] 低于 [minSpan] 时复位基准并丢弃累计，等间距恢复正常后再重新起算。
     */
    fun consumeNotches(current: Float): Int {
        if (current < minSpan) {
            lastSpan = current
            accum = 0f
            return 0
        }
        if (lastSpan < minSpan) {
            lastSpan = current
            accum = 0f
            return 0
        }
        // 单帧间距突变（丢帧/多指切换）限幅在 0.25x~4x，避免瞬时打出大量格数。
        val ratio = (current / lastSpan).coerceIn(0.25f, 4f)
        accum = (accum + ln(ratio) / ln(notchRatio)).coerceIn(-20f, 20f)
        lastSpan = current
        val notches = accum.roundToInt().coerceIn(-10, 10)
        if (notches == 0) return 0
        accum -= notches
        return notches
    }
}