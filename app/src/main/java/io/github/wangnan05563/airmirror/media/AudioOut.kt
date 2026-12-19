package io.github.wangnan05563.airmirror.media

import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import io.github.wangnan05563.airmirror.perf.AvSync
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import io.github.wangnan05563.airmirror.privacy.Redactor

/**
 * 接收端音频输出：AAC 解码 → AudioTrack 播放，同时它就是 PRD FR-09 说的**主时钟**。
 *
 * 时钟口径：写进 AudioTrack 的样本按流时间戳换算，播出去多少就是「听众正听到哪一刻」；
 * 画面拿这个值和自己的 pts 比，才知道自己是早到该等还是晚到该丢。
 *
 * 缓冲水位用 [AvSync] 的两条刹车线控制：总缓冲低于 40ms 不再追帧（防抽穿声卡），
 * 高于 80ms 不再垫静音（防把延迟做上去）。40–80ms 不是目标水位，实际总缓冲含 AudioTrack
 * 固定 sink 缓冲，三轮实测 p50 107/158/166ms（T06826）。
 * 单次动作不超过 10ms——按拍直接丢帧会把声音抽成一串洞。
 */
class AudioOut(
    private val spec: AudioFormat.Spec,
    /**
     * T07194：是否请求 `PERFORMANCE_MODE_LOW_LATENCY`。
     * T07247：生产默认由 [LowLatencyAudioPolicy] 的设备白名单决定；debug 包可用
     * `DEBUG_AUDIO_MODE` 显式覆盖，做同构建 A/B。
     */
    private val lowLatency: Boolean = lowLatencyDefault,
) {

    /** 解码出来还没写进声卡的 PCM，排在一条短队列上 */
    data class Pcm(val bytes: ByteArray, val ptsUs: Long)

    /** 第一个写进声卡的样本对应的流时间戳；硬对齐或清空后重新锚定 */
    @Volatile
    private var anchorPtsUs = -1L

    @Volatile
    private var anchorSamples = 0L

    /**
     * 第一次写进声卡时，声卡播放头所在的位置。
     * 不能假设 flush() 一定把 playbackHeadPosition 归零：部分电视盒子/Audio HAL 不归零，
     * 硬对齐后 clockUs 会把「开机以来播过的所有样本」再加一遍，算出一个越来越大的假偏差，
     * 于是每秒硬对齐一次、三次后一路降档——用户看到的就是“反复重新对齐 + 清晰度越来越差”。
     */
    @Volatile
    private var anchorHeadSamples = 0L

    @Volatile
    private var writtenSamples = 0L

    /**
     * 串行化「写一块 PCM + 计数/锚定」与「硬对齐/释放」。
     * 否则 [hardAlign] 的 flush 与 pump 里正在阻塞的 write 会交错：旧 PCM 在 flush 之后落地，
     * 播放头时钟又被旧 pts 锚定，下一次采样就是一次假偏差，正好形成「对齐→更偏→再对齐」的循环。
     */
    private val writeLock = Any()

    @Volatile
    private var alignGeneration = 0L

    private val frameBytes = AudioFormat.pcmBytes(1, spec.channels)
    private val queue = LinkedBlockingQueue<Pcm>(QUEUE_FRAMES)

    @Volatile
    private var released = false

    /** 写进声卡的帧数（含垫的静音），只用于打点与低版本的水位兜底 */
    @Volatile
    var playedFrames = 0L
        private set

    private var droppedByQueue = 0L

    private var writeRejected = 0L

    private var anchoredLogged = false

    private val track: AudioTrack = newTrack()

    private val codec: MediaCodec = try {
        MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, spec.sampleRate, spec.channels)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
            // 裸访问单元必须靠 csd-0 才知道自己是 AAC-LC/几声道，缺了它解码器只会一路拿静音顶替
            spec.csd()?.let { format.setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
            configure(format, null, null, 0)
            start()
        }
    } catch (e: Exception) {
        // 解码器建不起来时 track 已经先建好，别把硬件音频资源漏在后台
        runCatching { track.release() }
        throw e
    }

    init {
        try {
            track.play()
        } catch (e: Exception) {
            // 起播失败（电视盒子 HDMI 路由未就绪/被占用等）不能假装有声音：
            // 释放已建资源并抛给 openAudio，由上层给出明确的音频不可用结论与日志
            Log.w(TAG, "audio track start failed: ${Redactor.throwable(e)}")
            runCatching { track.release() }
            runCatching { codec.release() }
            throw IllegalStateException("audio track start failed", e)
        }
        thread(name = "airmirror-audio-out", isDaemon = true) { pump() }
    }

    /** 喂一个 AAC 访问单元；解码同步取，所以调用线程就是排队线程。 */
    fun write(aac: ByteArray, ptsUs: Long) {
        if (released) return
        val index = codec.dequeueInputBuffer(QUEUE_TIMEOUT_US)
        if (index < 0) {
            Log.w(TAG, "audio decoder busy, frame dropped")
            return
        }
        val buffer = inputBuffer(index)
        buffer.clear()
        buffer.put(aac)
        codec.queueInputBuffer(index, 0, aac.size, ptsUs, 0)
        drain()
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (!released) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                index >= 0 -> {
                    val buffer = outputBuffer(index)
                    val bytes = ByteArray(info.size.coerceAtLeast(0))
                    if (info.size > 0) {
                        buffer.position(info.offset)
                        buffer.get(bytes, 0, info.size) // NOSONAR(kotlin:S6518) ByteBuffer 批量读取，不是索引访问
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (bytes.isNotEmpty()) enqueue(Pcm(bytes, info.presentationTimeUs))
                }
            }
        }
    }

    private fun enqueue(pcm: Pcm) {
        if (!queue.offer(pcm)) {
            droppedByQueue++
            if (droppedByQueue % 50 == 0L) Log.w(TAG, "audio queue full, dropped $droppedByQueue frames")
        }
    }

    /** 写入线程：AudioTrack 的阻塞写天然给播放定速，队列取空时静等，不让 CPU 空转。 */
    private fun pump() {
        while (!released) {
            val pcm = try {
                queue.poll(20, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                return
            } ?: continue
            if (released) return
            val generation = alignGeneration
            val written = writeLocked(pcm, generation)
            if (generation != alignGeneration) continue
            // 声卡一口不吞通常是被独占或设备掉了：不记就只会看到「音画偏差 0ms」这种没有结论的现象
            if (written <= 0 && writeRejected++ % 50 == 0L) {
                Log.w(TAG, "audio track rejected $writeRejected writes")
            }
        }
    }

    /** 写、计数、锚定必须在同一把锁里完成：硬对齐一旦插进来，旧 PCM 不能再算进新基准。 */
    private fun writeLocked(pcm: Pcm, generation: Long): Int = synchronized(writeLock) {
        if (released || generation != alignGeneration) {
            return@synchronized 0
        }
        val count = runCatching {
            track.write(pcm.bytes, 0, pcm.bytes.size)
        }.getOrDefault(0)
        if (count > 0) {
            anchorIfNeeded(pcm.ptsUs)
            writtenSamples += count / frameBytes
            playedFrames++
        }
        count
    }

    private fun anchorIfNeeded(ptsUs: Long) {
        if (anchorPtsUs >= 0L) return
        // 先写好锚点数值，最后用 volatile 的 anchorPtsUs 发布；
        // 否则采样线程可能看到新的 pts、旧的播放头，算出一次假偏差。
        anchorSamples = writtenSamples
        // 记录锚点时的真实播放头：flush 后归零的设备这里就是 0；
        // 不归零的设备也能用差值算，不会把旧样本算进新时钟。
        anchorHeadSamples = playedSamples()
        anchorPtsUs = ptsUs
        // 每次硬对齐都会重新锚定一次，取证看接收端的 hard align 日志；这里只报第一条，免得刷屏
        if (!anchoredLogged) {
            anchoredLogged = true
            Log.i(TAG, "audio playback anchored at ${ptsUs}us head=$anchorHeadSamples")
        }
    }

    /**
     * 缓冲水位（毫秒）：解码完还没写的 + 写进声卡还没播出去的。
     * 只算声卡那一头会低估一大截（解码队列能压到半秒），40–80ms 的目标区间就成了假判据。
     */
    fun levelMs(): Int {
        val queued = queue.sumOf { it.bytes.size / frameBytes }.toLong()
        // 与 clockUs 同理：有些设备 flush 后播放头不归零，直接 writtenSamples - playedSamples()
        // 会被减成 0，微调逻辑误以为缓冲见底，反而不敢追帧。
        val playedSinceAnchor = (playedSamples() - anchorHeadSamples).coerceAtLeast(0L)
        val pending = (writtenSamples - playedSinceAnchor).coerceAtLeast(0L)
        return ((queued + pending) * 1_000 / spec.sampleRate).toInt()
    }

    /**
     * 主时钟：此刻听众正听到的那一帧对应的时间戳；还没开播回 0，调用方据此判「还不能拿来对表」。
     * 用锚点前后的播放头差值计算，不假设 `flush()` 一定把播放头清零——部分电视盒子不会。
     */
    fun clockUs(): Long {
        val anchor = anchorPtsUs
        if (anchor < 0L) return 0L
        // 用「播放头相对锚点的增量」，而不是假设播放头从 0 开始：
        // 这样即使某个盒子的 flush() 不重置 playbackHeadPosition，也不会算出假偏差。
        return anchor + (playedSamples() - anchorHeadSamples).coerceAtLeast(0L) * 1_000_000L / spec.sampleRate
    }

    private fun playedSamples(): Long =
        if (Build.VERSION.SDK_INT >= 21) track.playbackHeadPosition.toLong() else writtenSamples - queue.size.toLong()

    /**
     * 此刻真正「已经在播/已出声」的帧位置，与 [playedSamples] 同一计数域；量不到回 null。
     *
     * `playbackHeadPosition` 只表示样本被取进混音缓冲，声卡还要再压一段才响。公开 SDK 没有
     * `AudioTrack.getLatency()`（android-34/35 的 android.jar 已核实），`getTimestamp` 才是
     * 能给出「正在播出那一帧」的公开 API（T06822）。
     * 时间戳是过去某一瞬间的采样点，按 `nanoTime` 到现在的间隔外推，并夹在播放头以内不外溢。
     */
    fun soundedSamples(): Long? {
        val ts = AudioTimestamp()
        val ok = runCatching { track.getTimestamp(ts) }.getOrDefault(false)
        if (!ok || ts.framePosition < 0L) return null
        // AudioTimestamp.nanoTime 是 CLOCK_MONOTONIC，与 System.nanoTime 同域
        val elapsedNs = (System.nanoTime() - ts.nanoTime).coerceAtLeast(0L)
        val advanced = elapsedNs * spec.sampleRate / 1_000_000_000L
        return (ts.framePosition + advanced).coerceAtMost(playedSamples())
    }

    /**
     * 声卡欠载次数（T07194 A/B 用）。`getUnderrunCount` 是 API 24 才有的，
     * 低版本/读取失败返回 null 表示“该设备没有这个计数”，不当 0 用。
     */
    fun underrunCountOrNull(): Int? =
        if (Build.VERSION.SDK_INT >= 24) runCatching { track.underrunCount }.getOrNull() else null

    /** 兼容旧调试页：保留 -1 哨兵；正式日志请用 [underrunCountOrNull] 区分 UNKNOWN。 */
    fun underrunCount(): Int = underrunCountOrNull() ?: -1

    /** 主时钟比真实发声超前多少毫秒（送卡位置 − 播出位置）；时间戳不可用时回 null，不当 0 用。 */
    fun clockLeadMs(): Int? {
        val sounded = soundedSamples() ?: return null
        val played = playedSamples()
        if (played < sounded) return null
        return ((played - sounded) * 1_000 / spec.sampleRate).toInt()
    }

    /** 追帧：丢掉排在声卡前面的若干个 PCM 帧，把声音往前赶。 */
    fun skip(frames: Int) {
        repeat(frames) { queue.poll() }
    }

    /** 轻微拉长：垫一段静音，把声音往后压一点，不改播放速率（PRD「避免可听出的变速」）。 */
    fun pad(millis: Int) {
        val samples = (millis.toLong() * spec.sampleRate / 1_000).toInt()
        if (samples <= 0) return
        queue.offer(Pcm(ByteArray(samples * frameBytes), nextPtsUs()))
    }

    private fun nextPtsUs(): Long {
        val anchor = anchorPtsUs
        if (anchor < 0L) return 0L
        val queuedSamples = queue.sumOf { it.bytes.size / frameBytes }.toLong()
        return anchor + (writtenSamples + queuedSamples - anchorSamples) * 1_000_000L / spec.sampleRate
    }

    /**
     * 硬对齐 / 重新对齐：一次跳变把声音拉到画面那一侧（PRD「允许一帧内的轻微跳变」）。
     * 清空解码队列与声卡缓冲，下一条 PCM 重新锚定时间戳。
     */
    fun hardAlign() {
        // 与 pump 的 write/计数互斥：先等在途 write 返回，再 flush，旧 PCM 不会落到新基准里
        synchronized(writeLock) {
            alignGeneration++
            queue.clear()
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
            anchorPtsUs = -1L
            anchorSamples = 0L
            anchorHeadSamples = 0L
            writtenSamples = 0L
        }
    }

    private fun newTrack(): AudioTrack {
        // 只打脱敏键前缀；原始机型/序列号不进日志（SLO §04）
        Log.i(
            TAG,
            "audio track lowLatency=$lowLatency key=${LowLatencyAudioPolicy.currentDeviceKey().take(8)}",
        )
        // 声道掩码跟采集到的声道数走：单声道却按立体声建声卡，播出来是加速的变调噪音
        val mask = if (spec.channels == 1) AndroidAudioFormat.CHANNEL_OUT_MONO else AndroidAudioFormat.CHANNEL_OUT_STEREO
        val minBuffer = AudioTrack.getMinBufferSize(spec.sampleRate, mask, AndroidAudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4 * 1024)
        if (Build.VERSION.SDK_INT >= 23) {
            // 低延迟被 OEM 拒绝时先退回普通 Builder；Builder 整体不可用（部分电视盒子音频 HAL）
            // 再退回 STREAM_MUSIC 旧构造，不能让整条音频因为属性路由失败而消失
            val attempts = if (lowLatency) listOf(true, false) else listOf(false)
            for (request in attempts) {
                val built = runCatching { buildTrack(mask, minBuffer, requestLowLatency = request) }
                    .onFailure { Log.w(TAG, "audio track build failed (lowLatency=$request): ${Redactor.throwable(it)}") }
                    .getOrNull()
                if (built != null && built.state == AudioTrack.STATE_INITIALIZED) return built
                built?.let { runCatching { it.release() } }
            }
            Log.w(TAG, "audio track builder unavailable, fallback legacy STREAM_MUSIC")
        }
        val legacy = legacyTrack(mask, minBuffer)
        if (legacy.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { legacy.release() }
            throw IllegalStateException("audio track not initialized")
        }
        return legacy
    }

    @Suppress("DEPRECATION")
    private fun legacyTrack(mask: Int, minBuffer: Int): AudioTrack = AudioTrack(
        AudioManager.STREAM_MUSIC,
        spec.sampleRate,
        mask,
        AndroidAudioFormat.ENCODING_PCM_16BIT,
        minBuffer * 2,
        AudioTrack.MODE_STREAM,
    )

    private fun buildTrack(mask: Int, minBuffer: Int, requestLowLatency: Boolean): AudioTrack {
        val builder = AudioTrack.Builder()
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(spec.sampleRate)
                    .setChannelMask(mask)
                    .build(),
            )
            .setBufferSizeInBytes(minBuffer * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            // USAGE_MEDIA 让镜像声音走媒体音量通道，与投屏内容的听感一致
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
        // T07194：API 26 才有 PERFORMANCE_MODE_LOW_LATENCY；低版本保持默认构造。
        if (requestLowLatency && Build.VERSION.SDK_INT >= 26) {
            runCatching { builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) }
                .onFailure { Log.w(TAG, "low-latency mode rejected: ${Redactor.throwable(it)}") }
        }
        val track = builder.build()
        if (Build.VERSION.SDK_INT >= 26) {
            val actual = runCatching { track.performanceMode }.getOrDefault(-1)
            Log.i(TAG, "audio track actual performanceMode=$actual requested=$requestLowLatency")
            if (requestLowLatency && actual != AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) {
                Log.w(TAG, "low-latency mode was requested but not granted (actual=$actual)")
            }
        }
        return track
    }

    private fun inputBuffer(index: Int): ByteBuffer =
        if (Build.VERSION.SDK_INT >= 21) codec.getInputBuffer(index)!! else codec.inputBuffers[index]

    private fun outputBuffer(index: Int): ByteBuffer =
        if (Build.VERSION.SDK_INT >= 21) codec.getOutputBuffer(index)!! else codec.outputBuffers[index]

    fun release() {
        if (released) return
        released = true
        synchronized(writeLock) {
            alignGeneration++
            queue.clear()
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    companion object {
        private const val TAG = "AirMirrorAudio"

        /** 约 0.5 秒的解码队列：再长就等于自己造延迟，追帧也追不回来 */
        private const val QUEUE_FRAMES = 24
        private const val QUEUE_TIMEOUT_US = 2_000L

        /**
         * T07194：生产默认是否请求低延迟。
         * T07247：默认值改为设备白名单计算结果（当前白名单为空，A 档真机等全部回退）；
         * debug 包可用 `DEBUG_AUDIO_MODE` 覆盖，仅用于复测，不改变生产策略。
         */
        @Volatile
        var lowLatencyDefault: Boolean = LowLatencyAudioPolicy.isEnabledForCurrentDevice()
    }
}
