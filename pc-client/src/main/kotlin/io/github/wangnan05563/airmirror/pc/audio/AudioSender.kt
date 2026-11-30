package io.github.wangnan05563.airmirror.pc.audio

import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.SessionControl
import io.github.wangnan05563.airmirror.pc.PcConnection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 把 PC 系统声音串成 AirMirror 的 AUDIO 流（REQ-003 / FR-09）。
 *
 * 采集 → [AudioProfile] 采样率/双声道交织 s16 → FFmpeg AAC-LC → 裸访问单元 → AUDIO 帧。
 * 静音时只停发音频帧，视频继续；恢复时重发 CONFIG 并重置 PTS，避免接收端按旧时间轴追帧。
 */
class AudioSender(
    private val ffmpeg: File,
    private val conn: PcConnection,
    initialEnabled: Boolean = true,
    initialVolume: Int = 100,
    private val epochNanos: Long = 0L,
    private val profile: AudioProfile = AudioProfile.DEFAULT,
    private val onStatus: (String) -> Unit = {},
    private val onNotice: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    private val running = AtomicBoolean(false)
    private val enabled = AtomicBoolean(initialEnabled)
    private val volume = java.util.concurrent.atomic.AtomicInteger(initialVolume.coerceIn(0, 100))
    private val silence = AudioSilenceWatch()
    private val silenceNotified = AtomicBoolean(false)

    /**
     * 编码器与 PTS 队列同时被三个线程改写：WASAPI 采集线程喂帧、UI 线程切静音/音量、
     * 接收端 CONTROL 信号线程（startReader）也切静音。不加锁时静音切换能插进
     * 一帧的拆分过程中，丢帧或多帧，后续所有 PTS 与音频内容错位。
     */
    private val stateLock = Any()
    private val pending = ByteArrayOutputStream()
    private var capture: WasapiLoopbackCapture? = null
    private var converter: PcmConverter? = null
    private var encoder: FfmpegAacEncoder? = null
    private var timestampMapper: AudioTimestampMapper? = null
    private val pendingPts = ConcurrentLinkedQueue<Long>()
    private var pendingStartPtsUs = 0L
    private var pendingSamples = 0L
    private var configSent = false

    fun start() {
        if (!running.compareAndSet(false, true)) return
        silence.reset()
        silenceNotified.set(false)
        if (!WasapiLoopbackCapture.isSupported()) {
            onError("WASAPI 仅支持 Windows")
            running.set(false)
            return
        }
        if (ffmpeg.isFile) {
            onStatus("系统声音：WASAPI 回环 + AAC ${profile.label()}")
        } else {
            onError("FFmpeg 不存在：${ffmpeg.absolutePath}")
            running.set(false)
            return
        }
        timestampMapper = WindowsCaptureClock.create(epochNanos)
        if (enabled.get() && synchronized(stateLock) { ensureEncoder() } == null) {
            running.set(false)
            return
        }
        val source = WasapiLoopbackCapture(
            onPcm = ::onPcm,
            onFormat = { converter = PcmConverter(it) },
            onSilent = ::onSilentPacket,
            onError = { message ->
                if (running.get()) {
                    onError("WASAPI：$message")
                    running.set(false)
                    closeEncoder()
                }
            },
        )
        capture = source
        source.start()
    }

    fun setEnabled(on: Boolean) {
        if (!running.get()) return
        val changed = enabled.getAndSet(on) != on
        if (!changed) return
        silence.reset()
        silenceNotified.set(false)
        synchronized(stateLock) {
            closeEncoder()
            pending.reset()
            pendingStartPtsUs = 0L
            if (on) ensureEncoder()
        }
        onStatus(if (on) "系统声音：已开启" else "系统声音：已静音")
    }

    fun setVolume(percent: Int) {
        volume.set(percent.coerceIn(0, 100))
    }

    private fun onPcm(bytes: ByteArray, qpc: Long) {
        if (!running.get()) return
        // 有真实 PCM 就说明链路有声，静音看门狗清零；不能等转换/编码成功才算恢复
        silence.onSound()
        val conv = converter ?: return
        val packetPtsUs = timestampMapper?.sessionUs(qpc) ?: return
        val output = conv.convert(bytes, volume.get(), profile.sampleRate)
        if (output.pcm.isEmpty()) return
        synchronized(stateLock) {
            if (!enabled.get()) {
                pending.reset()
                pendingSamples = 0L
                return
            }
            val enc = ensureEncoder() ?: return
            if (pending.size() == 0) pendingStartPtsUs = packetPtsUs
            pending.write(output.pcm)
            // FRAME_BYTES 是喂给编码器的交织 PCM 帧（恒为双声道），与线上声道数无关：
            // 单声道由 FFmpeg 输出侧 -ac 1 降混，切档不会改变这里的分帧尺寸。
            while (pending.size() >= PcAudioFormat.FRAME_BYTES) {
                val framePtsUs = pendingStartPtsUs +
                    pendingSamples * 1_000_000L / profile.sampleRate
                val all = pending.toByteArray()
                val frame = all.copyOfRange(0, PcAudioFormat.FRAME_BYTES)
                pending.reset()
                if (all.size > PcAudioFormat.FRAME_BYTES) {
                    pending.write(all, PcAudioFormat.FRAME_BYTES, all.size - PcAudioFormat.FRAME_BYTES)
                }
                pendingPts.add(framePtsUs)
                enc.feed(frame)
                pendingSamples += PcAudioFormat.SAMPLES_PER_FRAME
            }
            if (pending.size() == 0) pendingSamples = 0L
        }
    }

    /**
     * WASAPI 的静音包（`AUDCLNT_BUFFERFLAGS_SILENT` 或本次没有可读数据）。
     *
     * 这里不把「静音」说成「已经检测到 DRM」——系统没有给这个判定能力。
     * 只在连续 10 秒没有声音时提示一次条件句，并通知接收端，避免用户把
     * 「受保护内容/独占模式」误当成设备坏了而反复重投。
     */
    private fun onSilentPacket() {
        if (!running.get() || !enabled.get()) return
        // 用户把发送增益拉到 0 是主动静音，不能反过来提示 DRM
        if (volume.get() <= 0) return
        val now = System.currentTimeMillis()
        if (silence.onSilent(now) && silenceNotified.compareAndSet(false, true)) {
            onNotice("系统声音持续静音：若正在播放受保护内容（DRM）或被独占模式占用，Windows 可能禁止回环采集；画面继续，换普通内容或释放音频设备后自动恢复。")
            sendAudioSilent()
        }
    }

    private fun sendAudioSilent() {
        try {
            conn.send(
                Protocol.Frame(
                    Protocol.Type.CONTROL,
                    flags = 0,
                    ptsUs = 0L,
                    payload = SessionControl.audioSilent(),
                ),
            )
        } catch (e: IOException) {
            onError("发送静音提示失败：${e.message}")
        }
    }

    private fun ensureEncoder(): FfmpegAacEncoder? {
        if (!running.get() || !enabled.get()) return null
        encoder?.let { return it }
        if (!configSent) sendConfig()
        val created = FfmpegAacEncoder(
            ffmpeg = ffmpeg,
            profile = profile,
            onFrame = { unit -> sendUnit(unit) },
            onError = { message ->
                onError("AAC：$message")
                running.set(false)
            },
        )
        encoder = created
        return created
    }

    private fun sendUnit(unit: ByteArray) {
        if (!running.get() || !enabled.get() || unit.isEmpty()) return
        val pts = pendingPts.poll() ?: return
        try {
            conn.send(
                Protocol.Frame(
                    Protocol.Type.AUDIO,
                    flags = 0,
                    ptsUs = pts,
                    payload = unit,
                ),
            )
        } catch (e: IOException) {
            onError("发送音频失败：${e.message}")
            running.set(false)
        }
    }

    private fun sendConfig() {
        if (!running.get() || !enabled.get()) return
        val config = PcAudioFormat.encode(profile.sampleRate, profile.channels, profile.bitRateKbps)
        try {
            conn.send(
                Protocol.Frame(
                    Protocol.Type.AUDIO,
                    flags = Protocol.Flags.CONFIG,
                    payload = config,
                ),
            )
            configSent = true
        } catch (e: IOException) {
            onError("发送音频配置失败：${e.message}")
        }
    }

    private fun closeEncoder() {
        encoder?.let { runCatching { it.close() } }
        encoder = null
        configSent = false
        pendingPts.clear()
        pendingSamples = 0L
    }

    fun stop() {
        close()
    }

    override fun close() {
        if (!running.getAndSet(false)) return
        runCatching { capture?.close() }
        capture = null
        synchronized(stateLock) {
            closeEncoder()
            pending.reset()
            pendingStartPtsUs = 0L
        }
        silence.reset()
    }
}
