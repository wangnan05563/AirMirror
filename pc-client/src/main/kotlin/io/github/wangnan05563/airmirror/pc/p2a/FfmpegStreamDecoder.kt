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

    @Volatile private var video: Video? = null
    @Volatile private var closed = false
    private val stateLock = Any()

    override fun decode(config: ByteArray?, payload: ByteArray): BufferedImage? {
        if (closed) return null
        val annex = buildAnnex(config, payload)
        if (annex.isEmpty()) return null
        val width = configWidth(config) ?: video?.width ?: return null
        val height = configHeight(config) ?: video?.height ?: return null
        val active = acquireVideo(width, height) ?: return null
        return try {
            active.process.outputStream.write(annex)
            active.process.outputStream.flush()
            // 预热阶段快速喂帧：1 秒阻塞会让 47 帧的 H.264 启动过程拖到 40+ 秒，并连带延迟 CONTROL 回包。
            active.frames.poll(120, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            retire(active)
            null
        }
    }

    /** 创建/复用 FFmpeg 进程；不持有 stateLock 做管道写入或等待，close 不会被阻塞的 decode 卡住。 */
    private fun acquireVideo(width: Int, height: Int): Video? {
        val old: Video? = synchronized(stateLock) {
            if (closed) return null
            val current = video
            if (current != null && current.width == width && current.height == height) return current
            video = null
            current
        }
        destroy(old)
        val started = start(width, height) ?: return null
        synchronized(stateLock) {
            if (closed) {
                // 竞态期间已 close：锁外销毁刚启动的进程，不留下孤儿 FFmpeg。
            } else {
                video = started
                return started
            }
        }
        destroy(started)
        return null
    }

    private fun retire(active: Video) {
        synchronized(stateLock) {
            if (video === active) video = null
        }
        destroy(active)
    }

    private fun destroy(target: Video?) {
        if (target == null) return
        runCatching { target.process.outputStream.close() }
        runCatching { target.process.destroyForcibly() }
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
                val image = toImage(bytes, width, height)
                if (!frames.offer(image)) {
                    // 输出积压时丢最旧帧，始终让消费端拿到最新解码画面。
                    frames.poll()
                    frames.offer(image)
                }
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

    override fun close() {
        closed = true
        val current = synchronized(stateLock) {
            val v = video
            video = null
            v
        }
        destroy(current)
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
