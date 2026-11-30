package io.github.wangnan05563.airmirror.pc.audio

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * 音频编码档位（PRD FR-09「采样率/声道/码率可配置」）。
 *
 * 采样率与声道能否上线由 [PcAudioFormat.audioSpecificConfig] 把关：接收端是按 CONFIG 里的
 * `sr/ch` 建解码器和 AudioTrack 的，落到 AAC 采样率表之外就会在接收端静默失败，
 * 所以这里只允许线上协议本身支持的组合。
 */
data class AudioProfile(
    val sampleRate: Int = PcAudioFormat.SAMPLE_RATE,
    val channels: Int = PcAudioFormat.CHANNELS,
    val bitRateKbps: Int = PcAudioFormat.BIT_RATE_KBPS,
) {
    /** 用于状态栏与下拉框文案。 */
    fun label(): String =
        "$sampleRate Hz · ${if (channels == 1) "单声道" else "双声道"} · ${bitRateKbps} kbps"

    companion object {
        val DEFAULT = AudioProfile()

        /** 低于 24kbps 时 AAC-LC 基本只剩噪声，高于 320kbps 对立体声系统声音没有收益。 */
        const val MIN_BIT_RATE_KBPS = 24
        const val MAX_BIT_RATE_KBPS = 320

        /** GUI 下拉候选；顺序即默认展示顺序。 */
        val SAMPLE_RATES = intArrayOf(48_000, 44_100, 32_000, 24_000, 22_050, 16_000)
        val CHANNEL_CHOICES = intArrayOf(2, 1)
        val BIT_RATES = intArrayOf(64, 96, 128, 160, 192, 256, 320)

        /**
         * 非法组合返回 `null` 而不是回落默认值：命令行写错参数时必须让调用方显式报错，
         * 静默改档会让用户以为按自己要求的码率在推流。
         */
        fun of(sampleRate: Int, channels: Int, bitRateKbps: Int): AudioProfile? {
            if (PcAudioFormat.audioSpecificConfig(sampleRate, channels) == null) return null
            if (bitRateKbps !in MIN_BIT_RATE_KBPS..MAX_BIT_RATE_KBPS) return null
            return AudioProfile(sampleRate, channels, bitRateKbps)
        }
    }
}

/**
 * 音频档位持久化：`%APPDATA%\AirMirror\audio-profile.properties`，与首启向导、配对记录同目录。
 *
 * 读失败（缺文件、字段缺失、值越界）一律回落 [AudioProfile.DEFAULT]，配置文件损坏不能阻断连接。
 */
class AudioProfileStore(private val file: Path = defaultPath()) {
    private val lock = Any()

    fun load(): AudioProfile = synchronized(lock) {
        if (!Files.isRegularFile(file)) return AudioProfile.DEFAULT
        val props = Properties()
        runCatching {
            Files.newBufferedReader(file, Charsets.UTF_8).use { props.load(it) }
        }.getOrNull() ?: return AudioProfile.DEFAULT
        val sampleRate = props.getProperty(KEY_SAMPLE_RATE)?.trim()?.toIntOrNull() ?: return AudioProfile.DEFAULT
        val channels = props.getProperty(KEY_CHANNELS)?.trim()?.toIntOrNull() ?: return AudioProfile.DEFAULT
        val bitRateKbps = props.getProperty(KEY_BIT_RATE)?.trim()?.toIntOrNull() ?: return AudioProfile.DEFAULT
        AudioProfile.of(sampleRate, channels, bitRateKbps) ?: AudioProfile.DEFAULT
    }

    fun save(profile: AudioProfile): AudioProfile = synchronized(lock) {
        runCatching {
            file.parent?.let { Files.createDirectories(it) }
            val props = Properties()
            props.setProperty(KEY_SAMPLE_RATE, profile.sampleRate.toString())
            props.setProperty(KEY_CHANNELS, profile.channels.toString())
            props.setProperty(KEY_BIT_RATE, profile.bitRateKbps.toString())
            val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.newBufferedWriter(temp, Charsets.UTF_8).use {
                props.store(it, "AirMirror PC audio profile")
            }
            runCatching {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        profile
    }

    fun update(
        sampleRate: Int = AudioProfile.DEFAULT.sampleRate,
        channels: Int = AudioProfile.DEFAULT.channels,
        bitRateKbps: Int = AudioProfile.DEFAULT.bitRateKbps,
    ): AudioProfile? {
        val profile = AudioProfile.of(sampleRate, channels, bitRateKbps) ?: return null
        return save(profile)
    }

    companion object {
        internal const val KEY_SAMPLE_RATE = "sampleRate"
        internal const val KEY_CHANNELS = "channels"
        internal const val KEY_BIT_RATE = "bitRateKbps"

        fun defaultPath(): Path = Paths.get(
            System.getenv("APPDATA") ?: System.getProperty("user.home"),
            "AirMirror",
            "audio-profile.properties",
        )
    }
}
