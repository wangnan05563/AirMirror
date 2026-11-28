package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.device.EncodeProfile
import io.github.wangnan05563.airmirror.device.QualityTier

/**
 * P2A 反向视频采集规格（FR-13）：
 * Android 复用现有 MediaProjection/MediaCodec，默认 720p30；编码器与设备允许时 1080p30。
 * 只决定采集/编码尺寸，不改变 A2P 的档位协商。
 */
enum class P2ACaptureTier(val label: String, val longEdge: Int, val fps: Int, val maxBitRateKbps: Int) {
    HD720("720p30", 1280, 30, 5_000),
    FHD1080("1080p30", 1920, 30, 6_000),
}

object P2ACaptureProfiles {

    fun chooseTier(supports1080p30: Boolean): P2ACaptureTier =
        if (supports1080p30) P2ACaptureTier.FHD1080 else P2ACaptureTier.HD720

    /**
     * 按长边缩进目标档位并保持方向；宽高取偶数，避免编码器拒绝奇数尺寸。
     * 源小于目标时保持原尺寸，不做无意义放大。
     */
    fun profile(
        sourceWidth: Int,
        sourceHeight: Int,
        supports1080p30: Boolean = false,
    ): EncodeProfile {
        require(sourceWidth > 0 && sourceHeight > 0) { "source size must be positive" }
        val tier = chooseTier(supports1080p30)
        val sourceLong = maxOf(sourceWidth, sourceHeight)
        val scale = if (sourceLong <= tier.longEdge) 1.0 else tier.longEdge.toDouble() / sourceLong
        val quality = if (tier == P2ACaptureTier.FHD1080) QualityTier.FHD60 else QualityTier.HD30
        val bitrate = (tier.maxBitRateKbps * scale.coerceIn(0.5, 1.0)).toInt()
        return EncodeProfile(
            tier = quality,
            width = even(sourceWidth * scale),
            height = even(sourceHeight * scale),
            fps = tier.fps,
            bitRateKbps = bitrate,
        )
    }

    private fun even(value: Double): Int {
        val rounded = value.toInt().coerceAtLeast(2)
        return if (rounded % 2 == 0) rounded else rounded - 1
    }
}
