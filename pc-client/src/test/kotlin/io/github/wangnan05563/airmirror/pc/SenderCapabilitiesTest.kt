package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Test

/** T08572：PC 发送端只在「允许被控制」打开时声明 A2P，且不冒充 P2A 控制端。 */
class SenderCapabilitiesTest {

    @Test
    fun `switch off keeps every control bit out`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = false)
        assertEquals(Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC, caps)
        assertEquals(0, caps and Handshake.Capability.CONTROL_A2P)
        assertEquals(0, caps and Handshake.Capability.CONTROL_P2A)
    }

    @Test
    fun `switch on adds a2p but not p2a`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = true)
        assertEquals(
            Handshake.Capability.VIDEO_H264 or
                Handshake.Capability.AUDIO_AAC or
                Handshake.Capability.CONTROL_A2P,
            caps,
        )
        assertEquals(0, caps and Handshake.Capability.CONTROL_P2A)
        assertEquals(0, caps and Handshake.Capability.TOUCH_INPUT)
    }

    @Test
    fun `missing audio never advertises aac even when control is allowed`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = false, allowControl = true)
        assertEquals(Handshake.Capability.VIDEO_H264 or Handshake.Capability.CONTROL_A2P, caps)
        assertEquals(0, caps and Handshake.Capability.AUDIO_AAC)
    }
}
