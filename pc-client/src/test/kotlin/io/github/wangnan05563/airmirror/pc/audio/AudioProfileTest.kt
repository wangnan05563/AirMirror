package io.github.wangnan05563.airmirror.pc.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class AudioProfileTest {
    @Test
    fun `default profile matches wire format`() {
        assertEquals(AudioProfile(48_000, 2, 128), AudioProfile.DEFAULT)
        assertEquals("48000 Hz · 双声道 · 128 kbps", AudioProfile.DEFAULT.label())
    }

    @Test
    fun `rejects combinations the receiver decoder cannot build`() {
        assertNull("采样率不在 AAC 表内", AudioProfile.of(45_000, 2, 128))
        assertNull("声道只支持 1/2", AudioProfile.of(48_000, 0, 128))
        assertNull("声道只支持 1/2", AudioProfile.of(48_000, 3, 128))
        assertNull("码率下限", AudioProfile.of(48_000, 2, AudioProfile.MIN_BIT_RATE_KBPS - 1))
        assertNull("码率上限", AudioProfile.of(48_000, 2, AudioProfile.MAX_BIT_RATE_KBPS + 1))
        assertEquals(AudioProfile(44_100, 1, 64), AudioProfile.of(44_100, 1, 64))
    }

    @Test
    fun `non-default profile negotiates its own config and asc`() {
        val profile = AudioProfile.of(44_100, 1, 96)!!
        assertEquals(
            "sr=44100&ch=1&br=96&enc=aac-lc",
            String(PcAudioFormat.encode(profile.sampleRate, profile.channels, profile.bitRateKbps), Charsets.UTF_8),
        )
        assertArrayEquals(
            byteArrayOf(0x12, 0x08),
            PcAudioFormat.audioSpecificConfig(profile.sampleRate, profile.channels),
        )
    }

    @Test
    fun `profile survives a store round trip`() {
        val dir = Files.createTempDirectory("airmirror-audio-profile")
        val file = dir.resolve("audio-profile.properties")
        val store = AudioProfileStore(file)
        try {
            assertEquals(AudioProfile.DEFAULT, store.load())
            store.save(AudioProfile(24_000, 1, 256))
            assertEquals(AudioProfile(24_000, 1, 256), store.load())
            store.update(sampleRate = 16_000, channels = 2, bitRateKbps = 320)
            assertEquals(AudioProfile(16_000, 2, 320), store.load())
            assertNull(store.update(sampleRate = 99_000, channels = 2, bitRateKbps = 128))
            assertEquals(AudioProfile(16_000, 2, 320), store.load())
        } finally {
            deleteQuietly(file)
            deleteQuietly(file.resolveSibling(file.fileName.toString() + ".tmp"))
            deleteQuietly(dir)
        }
    }

    @Test
    fun `broken config falls back to default instead of blocking connect`() {
        val dir = Files.createTempDirectory("airmirror-audio-profile-bad")
        val file = dir.resolve("audio-profile.properties")
        try {
            Files.writeString(file, "这不是 properties 文件\n")
            assertEquals(AudioProfile.DEFAULT, AudioProfileStore(file).load())
            Files.writeString(file, "sampleRate=45000\nchannels=2\nbitRateKbps=128\n")
            assertEquals(AudioProfile.DEFAULT, AudioProfileStore(file).load())
            Files.writeString(file, "sampleRate=abc\n")
            assertEquals(AudioProfile.DEFAULT, AudioProfileStore(file).load())
        } finally {
            deleteQuietly(file)
            deleteQuietly(dir)
        }
    }

    private fun deleteQuietly(path: java.nio.file.Path) {
        runCatching { Files.deleteIfExists(path) }
    }
}
