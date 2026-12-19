package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T09199：调试包默认允许截图，正式包恒受 FLAG_SECURE 保护。 */
class SecureWindowPolicyTest {

    @Test
    fun officialBuildAlwaysProtects() {
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = false, debugSecureOn = false))
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = false, debugSecureOn = true))
    }

    @Test
    fun debugBuildAllowsScreenshotByDefault() {
        assertFalse(SecureWindowPolicy.shouldApply(debuggable = true, debugSecureOn = false))
    }

    @Test
    fun debugBuildCanOptBackIntoProtection() {
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = true, debugSecureOn = true))
    }

    @Test
    fun keyNameStaysStable() {
        assertEquals("airmirror_debug_secure_window_on", SecureWindowPolicy.DEBUG_SECURE_KEY)
    }
}