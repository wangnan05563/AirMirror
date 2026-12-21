package io.github.wangnan05563.airmirror.ui

import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 2026-12-22：按钮震动/音效两个开关独立生效，任一动作异常都不能影响点击。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ButtonFeedbackTest {

    @Test
    fun `haptic and sound switches fire independently`() {
        val view = View(ApplicationProvider.getApplicationContext())
        var haptics = 0
        var sounds = 0
        val feedback = ButtonFeedback(
            hapticEnabled = true,
            soundEnabled = true,
            hapticAction = { haptics++ },
            soundAction = { sounds++ },
        )

        feedback.onPress(view)
        assertEquals(1, haptics)
        assertEquals(1, sounds)

        feedback.hapticEnabled = false
        feedback.onPress(view)
        assertEquals(1, haptics)
        assertEquals(2, sounds)

        feedback.hapticEnabled = true
        feedback.soundEnabled = false
        feedback.onPress(view)
        assertEquals(2, haptics)
        assertEquals(2, sounds)

        feedback.hapticEnabled = false
        feedback.onPress(view)
        assertEquals(2, haptics)
        assertEquals(2, sounds)

        // 新实例默认全开，与设置项默认值保持一致。
        val defaults = ButtonFeedback()
        assertTrue(defaults.hapticEnabled)
        assertTrue(defaults.soundEnabled)
    }

    @Test
    fun `feedback failures are swallowed and never break press handling`() {
        val view = View(ApplicationProvider.getApplicationContext())
        var hapticAttempts = 0
        var soundAttempts = 0
        val feedback = ButtonFeedback(
            hapticEnabled = true,
            soundEnabled = true,
            hapticAction = { hapticAttempts++; error("no vibrator") },
            soundAction = { soundAttempts++; error("audio unavailable") },
        )

        feedback.onPress(view)

        assertEquals(1, hapticAttempts)
        assertEquals(1, soundAttempts)
    }

    @Test
    fun `disabled flags skip invoking platform feedback`() {
        val view = View(ApplicationProvider.getApplicationContext())
        var called = false
        val feedback = ButtonFeedback(
            hapticEnabled = false,
            soundEnabled = false,
            hapticAction = { called = true },
            soundAction = { called = true },
        )

        feedback.onPress(view)

        assertFalse(called)
    }
}