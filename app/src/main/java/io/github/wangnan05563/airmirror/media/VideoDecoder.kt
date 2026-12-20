package io.github.wangnan05563.airmirror.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import io.github.wangnan05563.airmirror.perf.FrameLatency
import io.github.wangnan05563.airmirror.perf.LatencyWindow
import java.nio.ByteBuffer

/** 接收端 H.264/H.265 硬解码，输出到 [Surface]。编码由配置帧的标记位决定，见 [configure]。 */
class VideoDecoder(private val surface: Surface) {
    private var codec: MediaCodec? = null
    private var width = 0
    private var height = 0

    /** 当前流水线在解的画幅（收到编码配置后才有值，未出画为 0）：画面角标按它显示分辨率。 */
    val codedWidth: Int get() = width
    val codedHeight: Int get() = height

    /** 摘 Surface 与收流线程并发：界面已销毁后仍可能拿到旧引用，此时喂帧要静默跳过而不是抛「codec is released」。 */
    @Volatile
    private var released = false

    @Volatile
    var renderedFrames = 0L
        private set

    /** 采集→上屏的分位数：以帧时间戳（nanoTime 基准）与投递显示的时刻之差为样本。 */
    val latency = FrameLatency()

    /**
     * 延迟降级策略用的窗口统计：每 [WINDOW_FRAMES] 帧出一张，[takeLatencyWindow] 取走即空。
     * 累计分位数不能用来做降级——起播那几秒的高延迟会永久留在直方图里，
     * 之后无论怎么降档 p90 都下不来，策略就会一路降到底。
     */
    private val window = FrameLatency()
    private val pendingWindow = java.util.concurrent.atomic.AtomicReference<LatencyWindow?>(null)

    /** 最新一张窗口快照的只读副本：`av-drift` 取证行要在不夺走策略输入的场合读到扣帧分位（T06823）。 */
    private val lastWindow = java.util.concurrent.atomic.AtomicReference<LatencyWindow?>(null)
    private var windowFrames = 0L

    /** 本解码器第一次真正投递显示的时刻（nanoTime），未出画为 0；接收端据此算首帧耗时。 */
    @Volatile
    var firstRenderAtNano = 0L
        private set

    /** 最近一帧真正上屏的流时间戳（与音频帧同一 nanoTime 基准）：音画同步拿它和音频主时钟比。 */
    @Volatile
    var lastRenderedPtsUs = 0L
        private set

    /** 最近一帧真正上屏的本机时刻（nanoTime）：用于识别静止画面导致的旧 pts，不能拿来当当前画面时间。 */
    @Volatile
    var lastRenderedAtNano = 0L
        private set

    /**
     * 用发送端的配置帧（内含宽高）建解码器。
     * [videoCodec] 由调用方从 CONFIG 帧的标记位得出：标记位只在对端声明过对应硬解时才会出现，
     * 所以这里不需要再判「能不能解」，只需按编码取 MIME 与配置块结构。
     */
    fun configure(configPayload: ByteArray, videoCodec: VideoCodec = VideoCodec.AVC) {
        if (released) return
        val config = H264.unpackConfig(configPayload)
        width = config.width
        height = config.height
        // 换配置就是换一条流水线，首帧与延迟分布都按新流水线重新计
        latency.reset()
        window.reset()
        windowFrames = 0L
        pendingWindow.set(null)
        lastWindow.set(null)
        firstRenderAtNano = 0L
        renderedFrames = 0L
        lastRenderedPtsUs = 0L
        lastRenderedAtNano = 0L
        val format = when (videoCodec) {
            VideoCodec.AVC -> {
                val units = H264.splitAnnexB(H264.normalize(config.annexB))
                require(units.isNotEmpty()) { "empty codec config" }
                MediaFormat.createVideoFormat(videoCodec.mimeType, width, height).apply {
                    setByteBuffer("csd-0", ByteBuffer.wrap(units[0]))
                    if (units.size > 1) setByteBuffer("csd-1", ByteBuffer.wrap(units[1]))
                }
            }

            VideoCodec.HEVC -> {
                // H.265 多一段 VPS。少任何一段都不建解码器：那样是「配成功、画面全黑」，
                // 报错反而好查，交给调用方按 PRD 回退 H.264
                val units = requireNotNull(H265.csdUnits(config.annexB)) { "incomplete hevc codec config" }
                MediaFormat.createVideoFormat(videoCodec.mimeType, width, height).apply {
                    units.forEachIndexed { index, unit -> setByteBuffer("csd-$index", ByteBuffer.wrap(unit)) }
                }
            }
        }
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        // 旧实例已经不在手上了，先把字段清空：建解码器失败时若还挂着它，
        // 之后每一个视频帧都在已释放的实例上抛异常，画面再也回不来
        codec = null
        val decoder = MediaCodec.createDecoderByType(videoCodec.mimeType)
        try {
            decoder.configure(format, surface, null, 0)
            decoder.start()
        } catch (e: Exception) {
            runCatching { decoder.release() }
            throw e
        }
        codec = decoder
    }

    /**
     * 解码器跑着跑着报了致命错误（MediaCodec 出错后不再接受任何调用）：把这个实例丢掉，
     * 但保留本对象，下一个 CONFIG 会重建流水线。留着死实例等于让后续每帧都撞异常。
     */
    fun discardUnusable() {
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
    }

    /** 解码器只认宽高非零，配置前用占位值；真实尺寸由 SPS 决定。 */
    fun setExpectedSize(w: Int, h: Int) {
        width = w
        height = h
    }

    /**
     * [arrivalUs] 是本机收到该帧的时刻（[System.nanoTime] 基准），用于测到达→上屏延迟；
     * [heldUs] 是这帧按主时钟被主动扣住的时长（PRD FR-09「早到的帧等待」）。
     * 扣帧是我们自己选的等待、不是链路跑不动，必须从样本里减掉，
     * 否则同步做得越准、读数越高，降档阶梯会把健康的会话一路砍到最低档。
     */
    fun decode(data: ByteArray, ptsUs: Long, arrivalUs: Long = 0L, heldUs: Long = 0L) {
        if (released) return
        val decoder = codec ?: return
        // 先抽一次输出。输入队列满时 dequeueInputBuffer 会返回 -1；若此时直接
        // return，输出缓冲同样没人释放，输入/输出互相等待，画面会永久停住。
        drain(decoder, arrivalUs, heldUs)
        val index = decoder.dequeueInputBuffer(10_000)
        if (index < 0) return
        val buffer = inputBuffer(decoder, index)
        buffer.clear()
        buffer.put(data)
        decoder.queueInputBuffer(index, 0, data.size, ptsUs, 0)
        drain(decoder, arrivalUs, heldUs)
    }

    fun drain() {
        if (released) return
        codec?.let { drain(it, 0L, 0L) }
    }

    private fun drain(decoder: MediaCodec, arrivalUs: Long, heldUs: Long) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                index >= 0 -> onFrameRendered(decoder, index, info, arrivalUs, heldUs)
            }
        }
    }

    /** 渲染一帧并记延迟：首个渲染时刻、最后一帧 PTS 与窗口统计都在这里更新。 */
    private fun onFrameRendered(decoder: MediaCodec, index: Int, info: MediaCodec.BufferInfo, arrivalUs: Long, heldUs: Long) {
        decoder.releaseOutputBuffer(index, true)
        renderedFrames++
        val nowNano = System.nanoTime()
        if (firstRenderAtNano == 0L) firstRenderAtNano = nowNano
        if (info.presentationTimeUs > 0L) {
            lastRenderedPtsUs = info.presentationTimeUs
            lastRenderedAtNano = nowNano
        }
        // 端到端延迟只能用本机时钟测量：发送端 pts 与接收端 nanoTime 没有共同零点，
        // 直接 now - pts 会算出「几百万秒」的假延迟并把降档阶梯一路打到底。
        // 没有本机到达时刻（补抽输出）就没有可用基准：计入 skew，
        // 绝不能拿发送端 pts 与本机 nanoTime 直接相减，那会产出小时级假样本。
        if (arrivalUs <= 0L) {
            latency.record(-1L)
            window.record(-1L)
            return
        }
        val holdMs = heldUs / 1_000
        val sample = (nowNano / 1_000 - arrivalUs - heldUs) / 1_000
        // 同一帧同时记两个口径：sample 供阶梯判决，sample+holdMs 供对外延迟声明（T06823）
        latency.record(sample, holdMs)
        window.record(sample, holdMs)
        if (++windowFrames >= WINDOW_FRAMES) {
            windowFrames = 0L
            val snapshot = window.snapshot()
            window.reset()
            // 只留最新一张：收流线程取慢了也不该把过期窗口当成当前状态
            lastWindow.set(snapshot)
            pendingWindow.set(snapshot)
        }
    }

    /** 最近一张窗口统计的只读引用（不清空），给取证日志行用；策略输入仍走 [takeLatencyWindow]。 */
    fun peekLatencyWindow(): LatencyWindow? = lastWindow.get()

    /** 取走最近一张窗口统计（没有则 null）；降级策略只关心最新一段，取走即清空。 */
    fun takeLatencyWindow(): LatencyWindow? = pendingWindow.getAndSet(null)

    private fun inputBuffer(decoder: MediaCodec, index: Int): ByteBuffer =
        if (Build.VERSION.SDK_INT >= 21) decoder.getInputBuffer(index)!! else decoder.inputBuffers[index]

    fun release() {
        released = true
        codec?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        codec = null
    }

    companion object {
        /** 约 0.5~1 秒一个窗口（60fps/30fps），足够出分位数又不至于对抖动反应过慢 */
        const val WINDOW_FRAMES = 30L
    }
}
