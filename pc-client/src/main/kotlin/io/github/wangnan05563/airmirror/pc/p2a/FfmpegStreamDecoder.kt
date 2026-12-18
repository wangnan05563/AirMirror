package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.pc.FfmpegLocator
import java.awt.image.BufferedImage
import java.io.File
import java.io.InputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** P2A 反向视频解码器统一入口。输入 CONFIG（宽高+Annex-B SPS/PPS）与 Annex-B 切片。 */
interface P2AVideoDecoder : AutoCloseable {
    fun decode(config: ByteArray?, payload: ByteArray): BufferedImage?
}

/**
 * FFmpeg 解码通道：stdin 收 H.264，stdout 固定 BGRA 原始帧。
 * 只有进程可用时才创建；启动/首帧失败由工厂回退 JCodec。
 */
class FfmpegStreamDecoder(private val ffmpeg: File) : P2AVideoDecoder {
    private data class Video(val width: Int, val height: Int, val process: Process, val frames: LinkedBlockingQueue<BufferedImage>)

    private var video: Video? = null

    @Synchronized
    override fun decode(config: ByteArray?, payload: ByteArray): BufferedImage? {
        val annex = buildAnnex(config, payload)
        if (annex.isEmpty()) return null
        val width = configWidth(config) ?: video?.width ?: return null
        val height = configHeight(config) ?: video?.height ?: return null
        if (video == null || video!!.width != width || video!!.height != height) {
            stop()
            video = start(width, height)
        }
        val active = video ?: return null
        return try {
            active.process.outputStream.write(annex)
            active.process.outputStream.flush()
            // 预热阶段快速喂帧：1 秒阻塞会让 47 帧的 H.264 启动过程拖到 40+ 秒，并连带延迟 CONTROL 回包。
            active.frames.poll(120, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            stop()
            null
        }
    }

    private fun start(width: Int, height: Int): Video? {
        val process = try {
            ProcessBuilder(
                ffmpeg.absolutePath,
                "-hide_banner",
                "-loglevel", "error",
                "-f", "h264",
                "-i", "pipe:0",
                "-vf", "scale=$width:$height",
                "-fps_mode", "passthrough",
                "-f", "rawvideo",
                "-pix_fmt", "bgra",
                "pipe:1",
            ).redirectErrorStream(false).start()
        } catch (_: Throwable) {
            return null
        }
        val frames = LinkedBlockingQueue<BufferedImage>(8)
        Thread({ readFrames(process.inputStream, width, height, frames) }, "airmirror-p2a-ffmpeg").apply {
            isDaemon = true
            start()
        }
        Thread({ drain(process.errorStream) }, "airmirror-p2a-ffmpeg-err").apply {
            isDaemon = true
            start()
        }
        return Video(width, height, process, frames)
    }

    private fun readFrames(input: InputStream, width: Int, height: Int, frames: LinkedBlockingQueue<BufferedImage>) {
        val bytes = ByteArray(width * height * 4)
        try {
            while (!Thread.currentThread().isInterrupted) {
                var read = 0
                while (read < bytes.size) {
                    val n = input.read(bytes, read, bytes.size - read)
                    if (n < 0) return
                    read += n
                }
                frames.offer(toImage(bytes, width, height))
            }
        } catch (_: Throwable) {
            // 进程退出或解码失败，decode 侧返回 null 并回退。
        }
    }

    private fun toImage(bytes: ByteArray, width: Int, height: Int): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        var i = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val b = bytes[i].toInt() and 0xFF
                val g = bytes[i + 1].toInt() and 0xFF
                val r = bytes[i + 2].toInt() and 0xFF
                val a = bytes[i + 3].toInt() and 0xFF
                image.setRGB(x, y, (a shl 24) or (r shl 16) or (g shl 8) or b)
                i += 4
            }
        }
        return image
    }

    private fun drain(input: InputStream) {
        runCatching { input.use { it.copyTo(java.io.OutputStream.nullOutputStream()) } }
    }

    @Synchronized
    override fun close() {
        stop()
    }

    private fun stop() {
        video?.process?.let { process ->
            runCatching { process.outputStream.close() }
            runCatching { process.destroyForcibly() }
        }
        video = null
    }

    private fun buildAnnex(config: ByteArray?, payload: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        if (config != null && config.size > 4) out.write(config, 4, config.size - 4)
        out.write(payload)
        return out.toByteArray()
    }

    private fun configWidth(config: ByteArray?): Int? =
        config?.takeIf { it.size >= 6 }?.let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }

    private fun configHeight(config: ByteArray?): Int? =
        config?.takeIf { it.size >= 6 }?.let { ((it[2].toInt() and 0xFF) shl 8) or (it[3].toInt() and 0xFF) }
}

object P2ADecoderFactory {
    /** FFmpeg 优先；不可用或启动失败回退纯 Java JCodec。 */
    fun create(preferFfmpeg: Boolean = true): P2AVideoDecoder {
        if (preferFfmpeg) {
            FfmpegLocator.resolve()?.let { file ->
                return FfmpegStreamDecoder(file)
            }
        }
        return JCodecH264Decoder()
    }
}
