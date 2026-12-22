package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroScreenRotationTrackerTest {

    @Test
    fun `rotation accumulates until threshold then toggles landscape`() {
        val tracker = GyroScreenRotationTracker(thresholdDegrees = 48f)
        tracker.reset(landscapeNow = false)
        // 3 rad/s ≈ 172°/s，100ms 一帧约 17.2°；三帧越过 48° 触发一次横竖翻转。
        assertFalse(tracker.onGyro(3f, 100L))
        assertFalse(tracker.isLandscape)
        assertFalse(tracker.onGyro(3f, 100L))
        assertTrue(tracker.onGyro(3f, 100L))
        assertTrue(tracker.isLandscape)
        assertFalse("触发后累计应清零，避免持续转动连续翻转", tracker.onGyro(3f, 20L))
        assertTrue(tracker.isLandscape)
    }

    @Test
    fun `small jitter and abnormal frame interval are ignored`() {
        val tracker = GyroScreenRotationTracker(thresholdDegrees = 48f)
        tracker.reset(landscapeNow = false)
        repeat(50) { assertFalse(tracker.onGyro(0.05f, 16L)) }
        assertFalse(tracker.onGyro(9f, 500L))
        assertFalse(tracker.onGyro(9f, 0L))
        assertFalse(tracker.isLandscape)
    }

    @Test
    fun `reverse rotation toggles back to portrait`() {
        val tracker = GyroScreenRotationTracker(thresholdDegrees = 40f)
        tracker.reset(landscapeNow = true)
        assertTrue(tracker.onGyro(-5f, 150L))
        assertFalse(tracker.isLandscape)
    }
}