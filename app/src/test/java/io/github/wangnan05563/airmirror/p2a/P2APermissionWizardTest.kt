package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2APermissionWizardTest {

    @Test
    fun `api 22 stays read only even with switches on`() {
        val state = P2APermissionWizard.evaluate(22, controlEnabled = true, accessibilityEnabled = true)
        assertFalse(state.apiSupported)
        assertFalse(state.canControl)
        assertEquals(P2APermissionMode.READ_ONLY, state.mode)
        assertEquals(0, state.capabilityBits)
        assertTrue(state.statusText.contains("API 24+"))
    }

    @Test
    fun `control switch must be explicit`() {
        val state = P2APermissionWizard.evaluate(34, controlEnabled = false, accessibilityEnabled = true)
        assertTrue(state.apiSupported)
        assertFalse(state.canControl)
        assertEquals(P2APermissionMode.NEEDS_CONTROL_OPT_IN, state.mode)
        assertEquals(0, state.capabilityBits)
    }

    @Test
    fun `accessibility off keeps entry disabled`() {
        val state = P2APermissionWizard.evaluate(34, controlEnabled = true, accessibilityEnabled = false)
        assertFalse(state.canControl)
        assertEquals(P2APermissionMode.NEEDS_ACCESSIBILITY, state.mode)
        assertEquals(0, state.capabilityBits)
        assertTrue(state.statusText.contains("入口保持灰色"))
    }

    @Test
    fun `ready advertises control p2a without dropping base bits`() {
        val state = P2APermissionWizard.evaluate(34, controlEnabled = true, accessibilityEnabled = true)
        assertTrue(state.canControl)
        assertEquals(P2APermissionMode.READY, state.mode)
        assertEquals(Handshake.Capability.CONTROL_P2A, state.capabilityBits)
        val base = Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC
        val advertised = P2APermissionWizard.advertisedCapabilities(base, state)
        assertEquals(base or Handshake.Capability.CONTROL_P2A, advertised)
        assertEquals(0, advertised and Handshake.Capability.CONTROL_A2P)
    }

    @Test
    fun `disabled never advertises p2a`() {
        val state = P2APermissionWizard.evaluate(34, controlEnabled = false, accessibilityEnabled = true)
        assertEquals(0, P2APermissionWizard.advertisedCapabilities(Handshake.Capability.VIDEO_H264, state) and Handshake.Capability.CONTROL_P2A)
    }
}
