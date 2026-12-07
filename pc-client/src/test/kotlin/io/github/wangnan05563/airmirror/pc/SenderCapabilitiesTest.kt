package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Test

/** T08572：PC 发送端只在「允许被控制」打开时声明 A2P，且不冒充 P2A 控制端。 */
class SenderCapabilitiesTest {

    @Test
    fun `switch off keeps every control bit out`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = false)
        assertEquals(
            Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC or
                Handshake.Capability.FILE_TRANSFER,
            caps,
        )
        assertEquals(0, caps and Handshake.Capability.CONTROL_A2P)
        assertEquals(0, caps and Handshake.Capability.CONTROL_P2A)
        // PC 只作为文件访问方，不开放自身文件，所以永不声明 FILE_ACCESS。
        assertEquals(0, caps and Handshake.Capability.FILE_ACCESS)
    }

    @Test
    fun `switch on adds a2p but not p2a`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = true)
        assertEquals(
            Handshake.Capability.VIDEO_H264 or
                Handshake.Capability.AUDIO_AAC or
                Handshake.Capability.CONTROL_A2P or
                Handshake.Capability.FILE_TRANSFER,
            caps,
        )
        assertEquals(0, caps and Handshake.Capability.CONTROL_P2A)
        assertEquals(0, caps and Handshake.Capability.TOUCH_INPUT)
        assertEquals(0, caps and Handshake.Capability.FILE_ACCESS)
    }

    @Test
    fun `missing audio never advertises aac even when control is allowed`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = false, allowControl = true)
        assertEquals(
            Handshake.Capability.VIDEO_H264 or Handshake.Capability.CONTROL_A2P or
                Handshake.Capability.FILE_TRANSFER,
            caps,
        )
        assertEquals(0, caps and Handshake.Capability.AUDIO_AAC)
    }

    @Test
    fun `file support is independent from control authorization`() {
        val off = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = false)
        val on = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = true)
        assertEquals(0, off and Handshake.Capability.CONTROL)
        assertEquals(Handshake.Capability.FILE_TRANSFER, off and Handshake.Capability.FILE_TRANSFER)
        assertEquals(Handshake.Capability.FILE_TRANSFER, on and Handshake.Capability.FILE_TRANSFER)
    }
}
