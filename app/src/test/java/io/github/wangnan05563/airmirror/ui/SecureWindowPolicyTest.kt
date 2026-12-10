package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08698：FLAG_SECURE 逃生开关只在可调试构建里生效，正式包必须恒受保护。 */
class SecureWindowPolicyTest {

    @Test
    fun officialBuildAlwaysProtects() {
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = false, debugFlagSet = false))
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = false, debugFlagSet = true))
    }

    @Test
    fun debugBuildProtectsByDefault() {
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = true, debugFlagSet = false))
    }

    @Test
    fun debugBuildHonorsEscapeHatch() {
        assertFalse(SecureWindowPolicy.shouldApply(debuggable = true, debugFlagSet = true))
    }

    @Test
    fun keyNameStaysStable() {
        assertEquals("airmirror_debug_secure_window_off", SecureWindowPolicy.DEBUG_DISABLE_KEY)
    }
}
