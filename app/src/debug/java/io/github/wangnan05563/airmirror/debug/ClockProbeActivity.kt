package io.github.wangnan05563.airmirror.debug

import android.app.Activity
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.util.Log
import io.github.wangnan05563.airmirror.media.AudioFormat
import io.github.wangnan05563.airmirror.media.AudioOut
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * T06915 发声时钟源应用内探针（仅 debug 变体，release 不打包）。
 *
 * 目的：在**应用进程**里跑真实的 [AudioOut]，判定 `AudioTrack.getTimestamp` 是否可用。
 * T07194 起同一次运行连跑两条腿（default / lowlatency），同构建 A/B，
 * 采「钟领先发声」与 `underrunCount`。
 *
 * 运行：
 *   adb shell am start -n io.github.wangnan05563.airmirror.clockprobe/io.github.wangnan05563.airmirror.debug.ClockProbeActivity
 *   adb logcat -s AirMirrorClockProbe
 */
class ClockProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread({
            runLeg(lowLatency = false)
            Thread.sleep(1_500)
            runLeg(lowLatency = true)
        }, "clock-probe").start()
    }

    private fun runLeg(lowLatency: Boolean) {
        val spec = AudioFormat.default()
        val mode = if (lowLatency) "lowlatency" else "default"
        val tag = "AirMirrorClockProbe"
        var out: AudioOut? = null
        var encoder: MediaCodec? = null
        try {
            Log.i(
                tag,
                "PROBE-BEGIN mode=$mode sdk=${android.os.Build.VERSION.SDK_INT} " +
                    "${spec.sampleRate}Hz/${spec.channels}ch",
            )
            out = AudioOut(spec, lowLatency = lowLatency)
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                val format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, spec.sampleRate, spec.channels,
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, spec.bitRateKbps * 1000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16 * 1024)
                }
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            feed(encoder, out, spec, tag, mode)
        } catch (t: Throwable) {
            Log.e(tag, "PROBE FATAL mode=$mode ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { out?.release() }
            Log.i(tag, "PROBE-END mode=$mode")
        }
    }

    /** 编码 6 秒 440Hz 正弦并喂给真实的 AudioOut，然后采样 clockLeadMs。 */
    private fun feed(encoder: MediaCodec, out: AudioOut, spec: AudioFormat.Spec, tag: String, mode: String) {
        val info = MediaCodec.BufferInfo()
        val framesPerBuffer = AudioFormat.SAMPLES_PER_FRAME
        var samplesFed = 0L
        val totalSamples = spec.sampleRate.toLong() * 6
        var ptsUs = 0L
        var leadOk = 0
        var leadNull = 0
        val leads = ArrayList<Int>()
        val startedAt = System.nanoTime()
        var midUnderrunsLogged = false

        while (samplesFed < totalSamples && (System.nanoTime() - startedAt) < 9_000_000_000L) {
            val index = encoder.dequeueInputBuffer(20_000)
            if (index >= 0) {
                val buffer = encoder.getInputBuffer(index)!!
                buffer.clear()
                val pcm = tone(framesPerBuffer, samplesFed, spec)
                buffer.put(pcm)
                encoder.queueInputBuffer(index, 0, pcm.size, ptsUs, 0)
                samplesFed += framesPerBuffer
                ptsUs = samplesFed * 1_000_000L / spec.sampleRate
            }
            while (true) {
                val outIndex = encoder.dequeueOutputBuffer(info, 0)
                if (outIndex < 0) break
                val bytes = ByteArray(info.size)
                encoder.getOutputBuffer(outIndex)!!.apply {
                    position(info.offset)
                    get(bytes, 0, info.size)
                }
                encoder.releaseOutputBuffer(outIndex, false)
                if (info.size > 0) out.write(bytes, info.presentationTimeUs)
            }
            val now = System.nanoTime()
            // 稳态欠载（4.5s）单记一笔：结尾停止喂数据后的欠载不算破音
            if (!midUnderrunsLogged && (now - startedAt) > 4_500_000_000L) {
                midUnderrunsLogged = true
                Log.i(tag, "UNDERRUN mode=$mode mid=${out.underrunCount()} level=${out.levelMs()}ms")
            }
            if ((now - startedAt) / 100_000_000L > (leadOk + leadNull) / 2) {
                val lead = out.clockLeadMs()
                if (lead == null) {
                    leadNull++
                    Log.i(tag, "LEAD mode=$mode null clock=${out.clockUs()}us level=${out.levelMs()}ms")
                } else {
                    leadOk++
                    leads.add(lead)
                    Log.i(tag, "LEAD mode=$mode ok ${lead}ms clock=${out.clockUs()}us level=${out.levelMs()}ms")
                }
            }
            Thread.sleep(50)
        }
        val sorted = leads.sorted()
        fun q(p: Double): Int = if (sorted.isEmpty()) -1 else sorted[((sorted.size - 1) * p).toInt()]
        Log.i(
            tag,
            "SUMMARY mode=$mode ok=$leadOk null=$leadNull p50=${q(0.5)} p90=${q(0.9)} " +
                "max=${sorted.lastOrNull() ?: -1} underruns=${out.underrunCount()}",
        )
    }

    private fun tone(samples: Int, startSample: Long, spec: AudioFormat.Spec): ByteArray {
        val bytes = ByteArray(AudioFormat.pcmBytes(samples, spec.channels))
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        for (i in 0 until samples) {
            val v = (Math.sin(2.0 * Math.PI * 440.0 * (startSample + i) / spec.sampleRate) * 6000).toInt()
            for (c in 0 until spec.channels) shorts.put(v.toShort())
        }
        return bytes
    }
}
