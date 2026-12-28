package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2ADecoderFactory
import io.github.wangnan05563.airmirror.pc.p2a.P2AVideoDecoder
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiveEngine
import io.github.wangnan05563.airmirror.protocol.Protocol
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * T09212 / T09130：多终端瓦片的真实视频解码管线。
 *
 * 把 [StreamQuality] 真正落到解码与渲染：
 * - `decodeEnabled=false`：立即清空待解码队列并丢弃后续视频帧（不可见页停解码）；
 * - `fps`：**解码器吃全帧**、只对送渲染的帧做时间窗节流，避免在输入侧丢 P 帧把 H.264 参考链截断；
 * - `width/height`：解码结果等比缩放到目标档位，避免高分辨率大图直接贴到小瓦片；
 * - 关键帧对齐：CONFIG 重建、停解码恢复、队列积满或解码失败后，只从带 `KEY_FRAME` 位的帧重新喂解码器，
 *   并通过 [onRequestKeyFrame] 向发送端下发 `sync_request`（Android `OP_SYNC` 会立刻出 IDR）；
 * - 同时提供 [ceilingPayload]，可按档位向 Android P2A 发送端下发码率/帧率上限。
 */
class TerminalVideoPipeline(
    private val onFrame: (BufferedImage?) -> Unit = {},
    private val decoderFactory: () -> P2AVideoDecoder = { P2ADecoderFactory.create(preferFfmpeg = true) },
    private val nowNs: () -> Long = System::nanoTime,
    private val onRequestKeyFrame: () -> Unit = {},
) : AutoCloseable {

    private data class Pending(val config: ByteArray?, val payload: ByteArray)

    private val lock = Any()
    private val queue = ArrayBlockingQueue<Pending>(4)
    private val closed = AtomicBoolean(false)

    @Volatile
    private var quality: StreamQuality = StreamQuality(1280, 720, 30)

    @Volatile
    private var config: ByteArray? = null

    @Volatile
    private var decoder: P2AVideoDecoder? = null

    @Volatile
    private var lastRenderedNs: Long = Long.MIN_VALUE

    @Volatile
    private var lastDecodedImage: BufferedImage? = null

    /** 需要等到下一个关键帧才能继续喂解码器（CONFIG 重建 / 恢复解码 / 队列溢出 / 解码失败后）。 */
    private var awaitingKeyFrame: Boolean = false
    private var awaitingDrops: Int = 0
    private var syncRequestOutstanding: Boolean = false

    val receivedFrames = AtomicLong()
    val droppedByPolicy = AtomicLong()
    val decodedFrames = AtomicLong()
    val renderedFrames = AtomicLong()

    val currentQuality: StreamQuality get() = quality
    val lastFrame: BufferedImage? get() = lastDecodedImage

    private val worker = Thread({ decodeLoop() }, "airmirror-terminal-video").apply {
        isDaemon = true
        start()
    }

    /** 更新单台终端的画质档位；停解码时清空积压帧并立刻回落，恢复解码时重新对齐关键帧。 */
    fun applyQuality(next: StreamQuality) {
        val wasEnabled: Boolean
        synchronized(lock) {
            wasEnabled = quality.decodeEnabled
            quality = next
            if (!next.decodeEnabled) {
                queue.clear()
                lastRenderedNs = Long.MIN_VALUE
                lastDecodedImage = null
                awaitingDrops = 0
            }
        }
        if (!next.decodeEnabled) {
            onFrame(null)
        } else if (!wasEnabled) {
            synchronized(lock) {
                awaitingKeyFrame = true
                awaitingDrops = 0
            }
            requestKeyFrameIfNeeded()
        }
    }

    /** 接收一帧 VIDEO：CONFIG 帧只更新 SPS/PPS 并重建解码器；其余帧对齐关键帧后入队，解码后按 fps 节流渲染。 */
    fun acceptFrame(configFrame: ByteArray?, payload: ByteArray, flags: Int = 0) {
        if (closed.get()) return
        if (configFrame != null) {
            synchronized(lock) {
                config = configFrame
                // 分辨率/编码配置变化后旧解码器状态作废，按需重建。
                runCatching { decoder?.close() }
                decoder = null
                // 新解码器必须从关键帧开始喂，否则参考链缺失会花屏/报错。
                awaitingKeyFrame = true
                awaitingDrops = 0
            }
            requestKeyFrameIfNeeded()
            return
        }
        receivedFrames.incrementAndGet()
        val q = quality
        if (flags and Protocol.Flags.CODEC_HEVC != 0 || !q.decodeEnabled) {
            droppedByPolicy.incrementAndGet()
            return
        }
        val isKeyFrame = flags and Protocol.Flags.KEY_FRAME != 0
        if (!allowFrame(isKeyFrame)) {
            droppedByPolicy.incrementAndGet()
            return
        }
        val cfg = synchronized(lock) { config }
        if (cfg == null) {
            droppedByPolicy.incrementAndGet()
            return
        }
        if (!queue.offer(Pending(cfg, payload))) {
            // 解码 backlog 满说明已经跟不上：清空积压并回到下一个关键帧重新对齐，而不是从中间截断 P 帧参考链。
            droppedByPolicy.incrementAndGet()
            queue.clear()
            synchronized(lock) {
                awaitingKeyFrame = true
                awaitingDrops = 0
            }
            requestKeyFrameIfNeeded()
            if (isKeyFrame && allowFrame(true)) {
                queue.offer(Pending(cfg, payload))
            }
        }
    }

    private fun allowFrame(isKeyFrame: Boolean): Boolean {
        synchronized(lock) {
            if (!awaitingKeyFrame) {
                if (isKeyFrame) syncRequestOutstanding = false
                return true
            }
            if (isKeyFrame) {
                awaitingKeyFrame = false
                awaitingDrops = 0
                syncRequestOutstanding = false
                return true
            }
            awaitingDrops++
            if (awaitingDrops > MAX_AWAIT_KEYFRAME_DROPS) {
                // 老发送端从不置 KEY_FRAME 位：兜底放行当前帧，避免永久黑屏。
                awaitingKeyFrame = false
                awaitingDrops = 0
                syncRequestOutstanding = false
                return true
            }
            return false
        }
    }

    private fun requestKeyFrameIfNeeded() {
        if (closed.get()) return
        synchronized(lock) {
            if (syncRequestOutstanding) return
            syncRequestOutstanding = true
        }
        val sent = runCatching { onRequestKeyFrame() }.isSuccess
        if (!sent) {
            synchronized(lock) { syncRequestOutstanding = false }
        }
    }

    private fun decodeLoop() {
        while (!closed.get()) {
            val pending = try {
                queue.poll(100, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                if (closed.get()) break
                null
            } ?: continue
            val q = quality
            if (!q.decodeEnabled) {
                droppedByPolicy.incrementAndGet()
                continue
            }
            val activeDecoder = synchronized(lock) {
                decoder ?: runCatching { decoderFactory() }.getOrNull()?.also { decoder = it }
            } ?: continue
            val image = runCatching { activeDecoder.decode(pending.config, pending.payload) }.getOrNull()
            if (image == null) {
                // 解码失败通常意味着参考链断了：丢弃该解码器并等下一个关键帧重建。
                synchronized(lock) {
                    if (decoder === activeDecoder) {
                        runCatching { activeDecoder.close() }
                        decoder = null
                        awaitingKeyFrame = true
                        awaitingDrops = 0
                    }
                }
                requestKeyFrameIfNeeded()
                droppedByPolicy.incrementAndGet()
                continue
            }
            if (!quality.decodeEnabled) continue
            decodedFrames.incrementAndGet()
            val current = quality
            val minInterval = if (current.fps > 0) 1_000_000_000L / current.fps else 0L
            val now = nowNs()
            if (minInterval > 0 && lastRenderedNs != Long.MIN_VALUE && now - lastRenderedNs < minInterval) {
                // 解码不停、只节流渲染：保持参考链完整，超出档位 fps 的帧不送到瓦片。
                droppedByPolicy.incrementAndGet()
                continue
            }
            lastRenderedNs = now
            val target = scaleToProfile(image, current)
            lastDecodedImage = target
            renderedFrames.incrementAndGet()
            onFrame(target)
        }
    }

    private fun scaleToProfile(image: BufferedImage, q: StreamQuality): BufferedImage {
        if (!q.decodeEnabled || q.width <= 0 || q.height <= 0) return image
        if (image.width <= q.width && image.height <= q.height) return image
        val scale = minOf(q.width.toDouble() / image.width, q.height.toDouble() / image.height)
        val w = (image.width * scale).toInt().coerceAtLeast(1)
        val h = (image.height * scale).toInt().coerceAtLeast(1)
        val output = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = output.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(image, 0, 0, w, h, null)
        } finally {
            g.dispose()
        }
        return output
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        queue.clear()
        worker.interrupt()
        runCatching { worker.join(1_000L) }
        synchronized(lock) {
            runCatching { decoder?.close() }
            decoder = null
        }
        lastDecodedImage = null
        onFrame(null)
    }

    companion object {
        /** 等关键帧的最长丢帧数：超过后兜底放行，兼容不置 KEY_FRAME 位的老发送端。 */
        const val MAX_AWAIT_KEYFRAME_DROPS = 90

        /** 按档位换算给 Android 发送端的视频码率上限（kbps）。 */
        fun bitrateKbpsFor(q: StreamQuality): Int = when {
            !q.decodeEnabled -> 0
            q.width >= 1920 -> 6_000
            q.width >= 1280 -> 4_000
            q.width >= 854 -> 1_800
            else -> 1_000
        }

        /**
         * 与 Android `Limit.encode` 同口径的画质上限载荷；暂停解码时返回 null（不下发 0 尺寸）。
         * Android 端以 `width/height/fps/bitRateKbps` 为准（`QualityTiers.fitCeiling` 按上限缩放并夹码率），
         * `tierLabel` 仅作展示/日志。
         */
        fun ceilingPayload(q: StreamQuality): ByteArray? {
            if (!q.decodeEnabled || q.width <= 0 || q.height <= 0) return null
            val tier = when {
                q.width >= 1920 -> "FHD30"
                q.width >= 1280 -> "HD30"
                q.width >= 854 -> "SD15"
                else -> "FLOW10"
            }
            return PcReceiveEngine.encode(
                PcReceiveEngine.Ceiling(
                    width = q.width,
                    height = q.height,
                    fps = q.fps.coerceAtLeast(1),
                    bitRateKbps = bitrateKbpsFor(q),
                    tierLabel = tier,
                ),
            )
        }
    }
}