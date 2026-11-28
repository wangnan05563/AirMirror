package io.github.wangnan05563.airmirror.p2a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2ACaptureProfileTest {

    @Test
    fun `default is 720p30 and keeps landscape orientation`() {
        val profile = P2ACaptureProfiles.profile(2400, 1080, supports1080p30 = false)
        assertEquals(1280, profile.width)
        assertEquals(576, profile.height)
        assertEquals(30, profile.fps)
        assertEquals(2_666, profile.bitRateKbps)
        assertFalse(profile.width == 1920)
    }

    @Test
    fun `capable device uses 1080p30 and keeps portrait orientation`() {
        val profile = P2ACaptureProfiles.profile(1080, 2400, supports1080p30 = true)
        assertEquals(864, profile.width)
        assertEquals(1920, profile.height)
        assertEquals(30, profile.fps)
        assertEquals(4_800, profile.bitRateKbps)
    }

    @Test
    fun `small source is not upscaled`() {
        val profile = P2ACaptureProfiles.profile(640, 360, supports1080p30 = false)
        assertEquals(640, profile.width)
        assertEquals(360, profile.height)
        assertEquals(5_000, profile.bitRateKbps)
    }

    @Test
    fun `odd dimensions are rounded to even`() {
        val profile = P2ACaptureProfiles.profile(1001, 999, supports1080p30 = false)
        assertEquals(1000, profile.width)
        assertEquals(998, profile.height)
    }

    @Test
    fun `tier selection only upgrades with explicit capability`() {
        assertEquals(P2ACaptureTier.HD720, P2ACaptureProfiles.chooseTier(false))
        assertEquals(P2ACaptureTier.FHD1080, P2ACaptureProfiles.chooseTier(true))
        assertTrue(P2ACaptureTier.HD720.longEdge < P2ACaptureTier.FHD1080.longEdge)
    }
}
