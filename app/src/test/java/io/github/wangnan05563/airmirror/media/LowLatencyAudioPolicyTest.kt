package io.github.wangnan05563.airmirror.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** T07247：低延迟 AudioTrack 只对白名单设备启用，其余回退。 */
class LowLatencyAudioPolicyTest {

    @Test
    fun `an empty allowlist always falls back`() {
        assertFalse(LowLatencyAudioPolicy.isEnabledFor("abc123", sdk = 35, allowlist = emptySet()))
        assertFalse(
            "生产空白名单必须直接关闭，不能依赖 Build 字段",
            LowLatencyAudioPolicy.isEnabledForCurrentDevice(),
        )
    }

    @Test
    fun `only the exact hashed device key is enabled`() {
        val key = LowLatencyAudioPolicy.deviceKey("Acme", "X1", "x1")
        assertTrue(LowLatencyAudioPolicy.isEnabledFor(key, sdk = 35, allowlist = setOf(key)))
        assertFalse(LowLatencyAudioPolicy.isEnabledFor(key, sdk = 35, allowlist = setOf("other")))
    }

    @Test
    fun `api 26 is the inclusive boundary`() {
        val key = LowLatencyAudioPolicy.deviceKey("Acme", "X1", "x1")
        assertTrue(LowLatencyAudioPolicy.isEnabledFor(key, sdk = 26, allowlist = setOf(key)))
        assertFalse(LowLatencyAudioPolicy.isEnabledFor(key, sdk = 25, allowlist = setOf(key)))
    }

    @Test
    fun `allowlist entries are normalized and invalid keys are dropped`() {
        val key = LowLatencyAudioPolicy.deviceKey("Acme", "X1", "x1")
        val normalized = LowLatencyAudioPolicy.normalizeAllowlist(
            setOf("  ${key.uppercase()}  ", key, "not-a-key", ""),
        )
        assertEquals(setOf(key), normalized)
    }

    @Test
    fun `the key is stable and does not expose the raw model`() {
        val a = LowLatencyAudioPolicy.deviceKey("Acme", "X1", "x1")
        val b = LowLatencyAudioPolicy.deviceKey("acme", " x1 ", "X1")
        assertEquals(a, b)
        assertEquals(16, a.length)
        assertTrue(a.matches(Regex("[0-9a-f]{16}")))
        assertNotEquals(a, LowLatencyAudioPolicy.deviceKey("Acme", "X2", "x1"))
    }
}
