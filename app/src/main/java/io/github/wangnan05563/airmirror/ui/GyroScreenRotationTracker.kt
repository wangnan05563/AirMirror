package io.github.wangnan05563.airmirror.ui

import kotlin.math.abs

/**
 * 接收端陀螺仪横竖切换累积器。
 *
 * 只消费 Z 轴角速度（rad/s）与帧间隔；过滤小幅手抖，累计转动角度超过阈值后
 * 翻转一次横/竖方向并把累计清零，避免缓慢持续转动时连续多次翻转。
 * 纯 Kotlin 实现，便于单元测试与在不同设备上复用。
 */
class GyroScreenRotationTracker(
    private val thresholdDegrees: Float = 48f,
    private val minRateRadPerSec: Float = 0.35f,
    private val maxFrameMs: Long = 250L,
) {
    private var accumulatedDegrees = 0f
    private var landscape = false

    val isLandscape: Boolean get() = landscape

    /** 开始新会话或手动切方向后重置基准，避免沿用上一轮的残余积分。 */
    fun reset(landscapeNow: Boolean) {
        accumulatedDegrees = 0f
        landscape = landscapeNow
    }

    fun resetAccumulator() {
        accumulatedDegrees = 0f
    }

    /**
     * 输入一帧陀螺仪 Z 轴角速度；返回 true 表示累计转动越过阈值、屏幕应翻转横竖。
     * 帧间隔异常（<=0 或过长）直接忽略，防止厂商传感器时间戳跳变导致误翻转。
     */
    fun onGyro(zRadPerSec: Float, dtMs: Long): Boolean {
        if (dtMs <= 0L || dtMs > maxFrameMs) return false
        if (abs(zRadPerSec) < minRateRadPerSec) {
            // 低速抖动时让积分缓慢衰减，不把微小漂移攒成一次翻转。
            accumulatedDegrees *= 0.9f
            return false
        }
        accumulatedDegrees += Math.toDegrees(zRadPerSec.toDouble()).toFloat() * (dtMs / 1000f)
        if (abs(accumulatedDegrees) >= thresholdDegrees) {
            accumulatedDegrees = 0f
            landscape = !landscape
            return true
        }
        return false
    }
}
