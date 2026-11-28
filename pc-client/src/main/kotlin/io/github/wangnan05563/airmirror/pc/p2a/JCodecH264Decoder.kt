package io.github.wangnan05563.airmirror.pc.p2a

import org.jcodec.codecs.h264.H264Decoder
import org.jcodec.codecs.h264.H264Utils
import org.jcodec.scale.AWTUtil
import java.awt.image.BufferedImage
import java.nio.ByteBuffer

/**
 * P2A H.264 解码的纯 Java 回退实现（JCodec）。
 * 输入沿用 AirMirror 的 CONFIG 格式：width(u16) + height(u16) + Annex-B SPS/PPS；
 * VIDEO 载荷为 Annex-B 切片，不与 CONFIG 重复。
 */
class JCodecH264Decoder : P2AVideoDecoder {
    private var decoder = H264Decoder()
    private var planes: Array<ByteArray>? = null
    private var width = 0
    private var height = 0

    override fun decode(config: ByteArray?, payload: ByteArray): BufferedImage? {
        val annex = ArrayList<Byte>()
        if (config != null) {
            if (config.size < 6) return null
            val w = ((config[0].toInt() and 0xFF) shl 8) or (config[1].toInt() and 0xFF)
            val h = ((config[2].toInt() and 0xFF) shl 8) or (config[3].toInt() and 0xFF)
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return null
            if (w != width || h != height || planes == null) {
                width = w
                height = h
                // H.264 宏块按 16 对齐；源高 180 时 JCodec 仍会写满 192 行，缓冲必须覆盖 padding。
                val paddedWidth = (w + 15) / 16 * 16
                val paddedHeight = (h + 15) / 16 * 16
                planes = arrayOf(
                    ByteArray(paddedWidth * paddedHeight),
                    ByteArray(paddedWidth * paddedHeight / 4),
                    ByteArray(paddedWidth * paddedHeight / 4),
                )
            }
            config.copyOfRange(4, config.size).forEach { annex += it }
        }
        if (annex.isEmpty() && planes == null) return null
        payload.forEach { annex += it }
        if (annex.isEmpty()) return null
        val nals = H264Utils.splitFrame(ByteBuffer.wrap(annex.toByteArray()))
        if (nals.isEmpty()) return null
        val frame = decoder.decodeFrameFromNals(nals, planes ?: return null) ?: return null
        return AWTUtil.toBufferedImage(frame)
    }

    fun reset() {
        planes = null
        width = 0
        height = 0
        decoder = H264Decoder()
    }

    override fun close() = reset()
}
