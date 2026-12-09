package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Test

/** T08572：PC 发送端只在「允许被控制」打开时声明 A2P，且不冒充 P2A 控制端。 */
class SenderCapabilitiesTest {

    /** T08577：文本/剪贴板位表示「支持接收」，与控制授权、文件位都互不隐含。 */
    private val textBits = Handshake.Capability.TEXT_INPUT or Handshake.Capability.CLIPBOARD_SYNC

    @Test
    fun `switch off keeps every control bit out`() {
        val caps = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = false)
        assertEquals(
            Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC or
                Handshake.Capability.FILE_TRANSFER or textBits,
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
                Handshake.Capability.FILE_TRANSFER or
                textBits,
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
                Handshake.Capability.FILE_TRANSFER or textBits,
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

    /** FR-17：能力位只说「PC 支持接收」，授权由两个默认关闭的独立开关逐帧判定。 */
    @Test
    fun `text and clipboard capability bits never depend on control switch`() {
        val off = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = false)
        val on = SenderEngine.advertisedCapabilities(audioCapable = true, allowControl = true)
        assertEquals(textBits, off and textBits)
        assertEquals(textBits, on and textBits)
        // 文本位与控制位互不隐含：开着控制不会多带出文本位，关着控制也不会少。
        assertEquals(0, off and Handshake.Capability.CONTROL_A2P)
        assertEquals(Handshake.Capability.CONTROL_A2P, on and Handshake.Capability.CONTROL_A2P)
    }
}
