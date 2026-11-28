package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ControlCoordinateMapperTest {

    private fun assertNear(expected: Float, actual: Float, delta: Float = 0.01f) {
        assertTrue("expected $expected but was $actual", abs(expected - actual) <= delta)
    }

    @Test
    fun portraitViewLetterboxesWidescreenVideo() {
        val rect = ControlCoordinateMapper.contentRect(1080, 2340, 1920, 1080)!!
        assertNear(0f, rect.left)
        assertNear(866.25f, rect.top)
        assertNear(1080f, rect.right)
        assertNear(1473.75f, rect.bottom)
        assertEquals(1080f, rect.width, 0.01f)
        assertEquals(607.5f, rect.height, 0.01f)
    }

    @Test
    fun exactAspectRatioHasNoLetterbox() {
        val rect = ControlCoordinateMapper.contentRect(1280, 720, 1920, 1080)!!
        assertEquals(0f, rect.left, 0f)
        assertEquals(0f, rect.top, 0f)
        assertEquals(1280f, rect.right, 0f)
        assertEquals(720f, rect.bottom, 0f)
    }

    @Test
    fun centerAndCornersMapToNormalizedBounds() {
        val rect = ControlCoordinateMapper.Rect(0f, 0f, 1920f, 1080f)
        assertEquals(0.5f, ControlCoordinateMapper.map(960f, 540f, rect, 0, 0).normalized!!.x)
        assertEquals(0.5f, ControlCoordinateMapper.map(960f, 540f, rect, 0, 0).normalized!!.y)
        assertEquals(0f, ControlCoordinateMapper.map(0f, 0f, rect, 0, 0).normalized!!.x)
        assertEquals(1f, ControlCoordinateMapper.map(1920f, 1080f, rect, 0, 0).normalized!!.y)
    }

    @Test
    fun pcPointUsesInclusiveRightBottomEdge() {
        val center = ControlCoordinateMapper.Normalized(0.5f, 0.5f)
        val point = ControlCoordinateMapper.toPcPoint(center, 1920, 1080)!!
        assertEquals(960, point.x)
        assertEquals(540, point.y)

        assertEquals(0, ControlCoordinateMapper.toPcPoint(ControlCoordinateMapper.Normalized(0f, 0f), 1920, 1080)!!.x)
        assertEquals(1919, ControlCoordinateMapper.toPcPoint(ControlCoordinateMapper.Normalized(1f, 1f), 1920, 1080)!!.x)
        assertEquals(1079, ControlCoordinateMapper.toPcPoint(ControlCoordinateMapper.Normalized(1f, 1f), 1920, 1080)!!.y)
    }

    @Test
    fun letterboxClicksAreIgnored() {
        val rect = ControlCoordinateMapper.contentRect(1080, 2340, 1920, 1080)!!
        val above = ControlCoordinateMapper.map(540f, 100f, rect, 0, 0)
        val below = ControlCoordinateMapper.map(540f, 2200f, rect, 0, 0)
        assertEquals(ControlCoordinateMapper.Error.OUTSIDE_CONTENT, above.error)
        assertEquals(ControlCoordinateMapper.Error.OUTSIDE_CONTENT, below.error)
        assertNull(above.normalized)
        assertNull(below.normalized)
    }

    @Test
    fun rotationChangeDropsEvent() {
        val rect = ControlCoordinateMapper.Rect(0f, 0f, 1920f, 1080f)
        val result = ControlCoordinateMapper.map(960f, 540f, rect, 0, 1)
        assertEquals(ControlCoordinateMapper.Error.ORIENTATION_CHANGED, result.error)
        assertNull(result.normalized)
    }

    @Test
    fun rotatedContentRectRecomputesForPortraitVideo() {
        val portraitVideo = ControlCoordinateMapper.contentRect(1920, 1080, 1080, 1920)!!
        assertNear(656.25f, portraitVideo.left)
        assertNear(0f, portraitVideo.top)
        assertNear(1263.75f, portraitVideo.right)
        assertNear(1080f, portraitVideo.bottom)
    }

    @Test
    fun invalidRectAndRotationAreRejected() {
        val invalid = ControlCoordinateMapper.Rect(10f, 10f, 10f, 20f)
        assertEquals(
            ControlCoordinateMapper.Error.INVALID_RECT,
            ControlCoordinateMapper.map(10f, 10f, invalid, 0, 0).error,
        )
        val rect = ControlCoordinateMapper.Rect(0f, 0f, 100f, 100f)
        assertEquals(
            ControlCoordinateMapper.Error.INVALID_ROTATION,
            ControlCoordinateMapper.map(1f, 1f, rect, 0, 4).error,
        )
    }

    @Test
    fun edgeDragMapsMonotonically() {
        val rect = ControlCoordinateMapper.Rect(0f, 0f, 1280f, 720f)
        val start = ControlCoordinateMapper.map(0f, 0f, rect, 0, 0).normalized!!
        val middle = ControlCoordinateMapper.map(640f, 360f, rect, 0, 0).normalized!!
        val end = ControlCoordinateMapper.map(1279f, 719f, rect, 0, 0).normalized!!
        assertTrue(start.x < middle.x && middle.x < end.x)
        assertTrue(start.y < middle.y && middle.y < end.y)
    }

    @Test
    fun errorAt720pStaysWithinTwoPixels() {
        val rect = ControlCoordinateMapper.Rect(0f, 0f, 1280f, 720f)
        for (x in listOf(0f, 160f, 640f, 1120f, 1279f)) {
            for (y in listOf(0f, 90f, 360f, 630f, 719f)) {
                val point = ControlCoordinateMapper.toPcPoint(
                    ControlCoordinateMapper.map(x, y, rect, 0, 0).normalized!!,
                    1280,
                    720,
                )!!
                assertTrue(abs(point.x - x) <= 2f)
                assertTrue(abs(point.y - y) <= 2f)
            }
        }
    }

    @Test
    fun letterboxedTouchStillMapsToCorrectPcPoint() {
        val rect = ControlCoordinateMapper.contentRect(1080, 2340, 1920, 1080)!!
        val result = ControlCoordinateMapper.map(540f, rect.top + rect.height / 2, rect, 0, 0)
        assertNotNull(result.normalized)
        val point = ControlCoordinateMapper.toPcPoint(result.normalized!!, 1920, 1080)!!
        assertEquals(960, point.x)
        assertEquals(540, point.y)
    }
}
