package io.github.wangnan05563.airmirror.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityTierTest {

    @Test
    fun `negotiation takes the lower of local and peer ceiling`() {
        assertEquals(
            QualityTier.FHD60,
            QualityTiers.negotiate(QualityTier.UHD60, QualityTier.FHD60, NetworkBand.GHZ_5),
        )
        assertEquals(
            QualityTier.HD30,
            QualityTiers.negotiate(QualityTier.HD30, QualityTier.UHD60, NetworkBand.GHZ_5),
        )
    }

    @Test
    fun `2_4ghz caps at 720p`() {
        assertEquals(
            QualityTier.HD30,
            QualityTiers.negotiate(QualityTier.UHD60, QualityTier.UHD60, NetworkBand.GHZ_2),
        )
    }

    @Test
    fun `unsupported peer turns the negotiation off`() {
        assertFalse(QualityTiers.negotiate(QualityTier.UHD60, QualityTier.OFF, NetworkBand.GHZ_5).isUsable)
    }

    @Test
    fun `peer fps ceiling only ever lowers the tier frame rate`() {
        assertEquals(60, QualityTiers.effectiveFps(QualityTier.FHD60, 0))
        assertEquals(60, QualityTiers.effectiveFps(QualityTier.FHD60, 90))
        assertEquals(30, QualityTiers.effectiveFps(QualityTier.FHD60, 30))
        assertEquals(15, QualityTiers.effectiveFps(QualityTier.FHD60, 15))
        assertEquals(30, QualityTiers.effectiveFps(QualityTier.HD30, 60))
        assertEquals(0, QualityTiers.effectiveFps(QualityTier.OFF, 30))
    }

    @Test
    fun `downgrade walks down one tier and stops at the floor`() {
        assertEquals(QualityTier.QHD, QualityTiers.downgrade(QualityTier.UHD60))
        assertEquals(QualityTier.FHD60, QualityTiers.downgrade(QualityTier.QHD))
        assertEquals(QualityTier.HD30, QualityTiers.downgrade(QualityTier.FHD60))
        assertEquals(QualityTier.SD480, QualityTiers.downgrade(QualityTier.HD30))
        assertEquals(QualityTier.SD480, QualityTiers.downgrade(QualityTier.SD480))
    }

    @Test
    fun `upgrade climbs back but never above the ceiling`() {
        assertEquals(QualityTier.HD30, QualityTiers.upgrade(QualityTier.SD480, QualityTier.FHD60))
        assertEquals(QualityTier.FHD60, QualityTiers.upgrade(QualityTier.QHD, QualityTier.FHD60))
        assertEquals(QualityTier.FHD60, QualityTiers.upgrade(QualityTier.FHD60, QualityTier.FHD60))
    }

    @Test
    fun `decoder fit falls back to a tier it can actually decode`() {
        assertEquals(QualityTier.HD30, QualityTiers.fitDecoder(QualityTier.FHD60, 1280, 720, true))
        assertEquals(QualityTier.FHD60, QualityTiers.fitDecoder(QualityTier.FHD60, 1920, 1080, true))
        assertEquals(QualityTier.OFF, QualityTiers.fitDecoder(QualityTier.FHD60, 0, 0, true))
    }

    @Test
    fun `software only decoder falls back to the smallest tier`() {
        assertEquals(QualityTier.SD480, QualityTiers.fitDecoder(QualityTier.UHD60, 0, 0, false))
    }

    @Test
    fun `portrait screen is capped by its long edge and keeps orientation`() {
        val profile = QualityTiers.profile(QualityTier.FHD60, 1080, 2400)
        assertEquals(864, profile.width)
        assertEquals(1920, profile.height)
        assertTrue(profile.width % 16 == 0 && profile.height % 16 == 0)
        assertEquals(60, profile.fps)
        assertTrue(profile.bitRateKbps in QualityTier.FHD60.minBitRateKbps..QualityTier.FHD60.maxBitRateKbps)
    }

    @Test
    fun `source that already fits is not upscaled but stays aligned to encoder`() {
        val profile = QualityTiers.profile(QualityTier.FHD60, 1080, 1920)
        assertEquals(1072, profile.width)
        assertEquals(1920, profile.height)
        assertTrue(profile.width <= 1080)
    }

    @Test
    fun `480p profile is aligned to multiple of 16 for Amlogic encoders`() {
        val profile = QualityTiers.profile(QualityTier.SD480, 1920, 1080)
        assertEquals(848, profile.width)
        assertEquals(480, profile.height)
        assertTrue(profile.width % 16 == 0 && profile.height % 16 == 0)
        assertTrue(profile.width <= QualityTier.SD480.width && profile.height <= QualityTier.SD480.height)
    }

    @Test
    fun `unsupported tier produces no encoder input`() {
        val profile = QualityTiers.profile(QualityTier.OFF, 1080, 2400)
        assertEquals(0, profile.width)
        assertEquals(0, profile.height)
    }

    @Test
    fun `tier within maps a peer resolution onto our ladder`() {
        assertEquals(QualityTier.UHD60, QualityTiers.tierWithin(3840, 2160))
        assertEquals(QualityTier.FHD60, QualityTiers.tierWithin(1920, 1080))
        assertEquals(QualityTier.SD480, QualityTiers.tierWithin(1000, 600))
        assertEquals(QualityTier.OFF, QualityTiers.tierWithin(0, 0))
    }

    @Test
    fun `receiver ceiling is the lower of grade and decoder capability`() {
        val bGrade = DeviceFacts(28, 2_000, 1920, 1080, true, false, 4_000, true, true)
        val policy = DeviceGrading.policyFor(bGrade)
        assertEquals(QualityTier.FHD60, QualityTiers.receiverCeiling(policy, bGrade))

        val cappedDecoder = bGrade.copy(hardwareDecodeWidth = 1280, hardwareDecodeHeight = 720)
        assertEquals(QualityTier.HD30, QualityTiers.receiverCeiling(policy, cappedDecoder))
    }

    @Test
    fun `unsupported device has no ceiling`() {
        val facts = DeviceFacts(30, 4_000, 3840, 2160, true, true, 4_000, false, true)
        val policy = DeviceGrading.policyFor(facts)
        assertEquals(QualityTier.OFF, QualityTiers.receiverCeiling(policy, facts))
    }

    @Test
    fun `note names the peer when the receiver is what caps quality`() {
        val note = QualityTiers.note(QualityTier.FHD60, QualityTier.UHD60, QualityTier.FHD60, NetworkBand.GHZ_5)
        assertEquals(QualityTier.FHD60, note.tier)
        assertEquals("对方上限", note.reason)
        assertEquals("已按 1080p60 投屏 · 对方上限", note.text())
    }

    @Test
    fun `note names 2_4ghz when the band is what caps quality`() {
        val note = QualityTiers.note(QualityTier.HD30, QualityTier.UHD60, QualityTier.UHD60, NetworkBand.GHZ_2)
        assertEquals("2.4GHz Wi-Fi 上限", note.reason)
        assertTrue(note.text().contains("720p30"))
    }

    @Test
    fun `note names the local ceiling when only this phone is limited`() {
        val note = QualityTiers.note(QualityTier.HD30, QualityTier.HD30, QualityTier.UHD60, NetworkBand.GHZ_5)
        assertEquals("本机上限", note.reason)
    }

    @Test
    fun `note stays quiet when 4K is actually reachable`() {
        val note = QualityTiers.note(QualityTier.UHD60, QualityTier.UHD60, QualityTier.UHD60, NetworkBand.GHZ_5)
        assertEquals("", note.reason)
        assertEquals("已按 4K 投屏", note.text())
    }

    @Test
    fun `note says unavailable instead of inventing a tier`() {
        assertEquals("当前无法投屏", QualityTiers.note(QualityTier.OFF, QualityTier.UHD60, null, NetworkBand.GHZ_5).text())
    }

    @Test
    fun `merging ceilings takes the worse tier`() {
        assertEquals(QualityTier.FHD60, QualityTiers.lower(QualityTier.UHD60, QualityTier.FHD60))
        assertEquals(QualityTier.FHD60, QualityTiers.lower(QualityTier.FHD60, QualityTier.UHD60))
        assertEquals(QualityTier.SD480, QualityTiers.lower(QualityTier.HD30, QualityTier.SD480))
    }

    @Test
    fun `a locked tier above the machine ceiling is clamped`() {
        assertEquals(QualityTier.FHD60, QualityTiers.lockWithin(QualityTier.FHD60, QualityTier.UHD60))
        assertEquals(QualityTier.HD30, QualityTiers.lockWithin(QualityTier.FHD60, QualityTier.HD30))
        // 没锁（null）就是不设限，上限照旧
        assertEquals(QualityTier.FHD60, QualityTiers.lockWithin(QualityTier.FHD60, null))
        assertEquals(QualityTier.FHD60, QualityTiers.lockWithin(QualityTier.FHD60, QualityTier.OFF))
    }

    @Test
    fun `unmeasured bandwidth does not cap anything`() {
        assertEquals(QualityTier.UHD60, QualityTiers.tierWithinBandwidth(0))
        assertEquals(QualityTier.UHD60, QualityTiers.tierWithinBandwidth(-5))
    }

    @Test
    fun `bandwidth is read against each tier floor`() {
        assertEquals(QualityTier.UHD60, QualityTiers.tierWithinBandwidth(40_000))
        assertEquals(QualityTier.UHD60, QualityTiers.tierWithinBandwidth(20_000))
        assertEquals(QualityTier.QHD, QualityTiers.tierWithinBandwidth(19_999))
        assertEquals(QualityTier.FHD60, QualityTiers.tierWithinBandwidth(8_000))
        assertEquals(QualityTier.HD30, QualityTiers.tierWithinBandwidth(3_000))
        assertEquals(QualityTier.SD480, QualityTiers.tierWithinBandwidth(1_000))
        // 静止画面实测约 50kbps：按 Mbps 取整是 0，会被读成「还没量到」；按 kbps 落到保底档
        assertEquals(QualityTier.SD480, QualityTiers.tierWithinBandwidth(50))
    }

    @Test
    fun `unreachable tiers are not offered at all`() {
        assertEquals(
            listOf(QualityTier.UHD60, QualityTier.QHD, QualityTier.FHD60, QualityTier.HD30, QualityTier.SD480),
            QualityTiers.reachable(QualityTier.UHD60),
        )
        // 老设备：设置页里 4K 与 1440p 连行都不出现（PRD FS-05 验收「不可达隐藏」）
        assertEquals(
            listOf(QualityTier.FHD60, QualityTier.HD30, QualityTier.SD480),
            QualityTiers.reachable(QualityTier.FHD60),
        )
        assertEquals(listOf(QualityTier.SD480), QualityTiers.reachable(QualityTier.SD480))
        assertEquals(emptyList<QualityTier>(), QualityTiers.reachable(QualityTier.OFF))
    }

    @Test
    fun `fit ceiling shrinks landscape profile to peer ceiling and clamps bitrate`() {
        val base = QualityTiers.profile(QualityTier.SD480, 1920, 1080)
        val fitted = QualityTiers.fitCeiling(base, 640, 360, 1000)
        assertEquals(640, fitted.width)
        assertTrue("height=${fitted.height}", fitted.height <= 360 && fitted.height % 16 == 0)
        assertEquals(1000, fitted.bitRateKbps)
        assertEquals(QualityTier.SD480, fitted.tier)
    }

    @Test
    fun `fit ceiling keeps profile when it already fits and honors portrait orientation`() {
        val portrait = QualityTiers.profile(QualityTier.SD480, 1080, 2400)
        assertEquals(portrait, QualityTiers.fitCeiling(portrait, 854, 480, 0))
        val shrunk = QualityTiers.fitCeiling(portrait, 640, 360, 1000)
        assertTrue("long edge=${maxOf(shrunk.width, shrunk.height)}", maxOf(shrunk.width, shrunk.height) <= 640)
        assertTrue("portrait orientation must be kept", shrunk.height > shrunk.width)
        assertEquals(1000, shrunk.bitRateKbps)
    }

    @Test
    fun `fit ceiling ignores empty ceiling and unsupported tier`() {
        val base = QualityTiers.profile(QualityTier.FHD60, 1080, 1920)
        assertEquals(base, QualityTiers.fitCeiling(base, 0, 0, 0))
        val off = QualityTiers.profile(QualityTier.OFF, 1080, 1920)
        assertEquals(off, QualityTiers.fitCeiling(off, 640, 360, 1000))
    }
}
