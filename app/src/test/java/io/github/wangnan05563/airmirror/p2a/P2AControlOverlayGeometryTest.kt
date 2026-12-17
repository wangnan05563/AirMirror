package io.github.wangnan05563.airmirror.p2a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AControlOverlayGeometryTest {

    @Test
    fun `default position is top centered with side safety margin`() {
        val position = P2AControlOverlayGeometry.defaultPosition(
            screenWidth = 1080,
            screenHeight = 2400,
            bannerWidth = 420,
            bannerHeight = 132,
            sideMarginPx = 30,
            topMarginPx = 0,
        )
        assertEquals((1080 - 420) / 2, position.x)
        assertEquals(0, position.y)
        assertTrue(position.x >= 30)
        assertTrue(1080 - position.x - 420 >= 30)
    }

    @Test
    fun `default position never violates side margin even near screen width`() {
        val position = P2AControlOverlayGeometry.defaultPosition(
            screenWidth = 720,
            screenHeight = 1280,
            bannerWidth = 700,
            bannerHeight = 88,
            sideMarginPx = 20,
            topMarginPx = 0,
        )
        assertEquals(20, position.x)
        assertEquals(0, position.y)
    }

    @Test
    fun `clamp respects status bar and navigation bar safe insets`() {
        val topLeft = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(-120, -40),
            screenWidth = 1440,
            screenHeight = 3200,
            bannerWidth = 569,
            bannerHeight = 176,
            safeTopPx = 144,
            safeBottomPx = 126,
        )
        assertEquals(P2AControlOverlayPosition(0, 144), topLeft)

        val bottomRight = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(5000, 5000),
            screenWidth = 1440,
            screenHeight = 3200,
            bannerWidth = 569,
            bannerHeight = 176,
            safeTopPx = 144,
            safeBottomPx = 126,
        )
        assertEquals(P2AControlOverlayPosition(871, 3200 - 176 - 126), bottomRight)

        val middle = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(600, 1512),
            screenWidth = 1440,
            screenHeight = 3200,
            bannerWidth = 569,
            bannerHeight = 176,
            safeTopPx = 144,
            safeBottomPx = 126,
        )
        assertEquals(P2AControlOverlayPosition(600, 1512), middle)
    }

    @Test
    fun `clamp keeps banner fully on screen without spring back`() {
        val leftTop = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(-120, -40),
            screenWidth = 1080,
            screenHeight = 2400,
            bannerWidth = 420,
            bannerHeight = 132,
        )
        assertEquals(P2AControlOverlayPosition(0, 0), leftTop)

        val rightBottom = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(5000, 5000),
            screenWidth = 1080,
            screenHeight = 2400,
            bannerWidth = 420,
            bannerHeight = 132,
        )
        assertEquals(P2AControlOverlayPosition(660, 2268), rightBottom)

        val middle = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(333, 888),
            screenWidth = 1080,
            screenHeight = 2400,
            bannerWidth = 420,
            bannerHeight = 132,
        )
        assertEquals(P2AControlOverlayPosition(333, 888), middle)
    }
}