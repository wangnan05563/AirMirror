package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCapabilityTest {

    @Test
    fun controlBitsUseTheFrozenWireValues() {
        assertEquals(0x08, Handshake.Capability.CONTROL_A2P)
        assertEquals(0x10, Handshake.Capability.CONTROL_P2A)
        assertEquals(0x18, Handshake.Capability.CONTROL)
    }

    @Test
    fun legacyAllDoesNotAdvertiseControlByAccident() {
        val legacy = Handshake.Capability.ALL
        assertEquals(0, legacy and Handshake.Capability.CONTROL)
        assertEquals(0x07, legacy)
        // T08576 新增文件任务位与文件访问位、T08577 新增文本与剪贴板位、四期新增 MULTI_SYNC_V1 后 KNOWN 扩到 0x3FF；彼此仍是独立的位。
        assertEquals(0x3FF, Handshake.Capability.KNOWN)
        assertEquals(0x20, Handshake.Capability.FILE_TRANSFER)
        assertEquals(0x40, Handshake.Capability.FILE_ACCESS)
        assertEquals(0x80, Handshake.Capability.TEXT_INPUT)
        assertEquals(0x100, Handshake.Capability.CLIPBOARD_SYNC)
        assertEquals(0x200, Handshake.Capability.MULTI_SYNC_V1)
        assertEquals(0, Handshake.Capability.FILE_TRANSFER and Handshake.Capability.CONTROL)
        assertEquals(0, Handshake.Capability.FILE_ACCESS and Handshake.Capability.CONTROL)
        assertEquals(0, Handshake.Capability.TEXT_INPUT and Handshake.Capability.CONTROL)
        assertEquals(0, Handshake.Capability.CLIPBOARD_SYNC and Handshake.Capability.CONTROL)
        assertEquals(0, Handshake.Capability.MULTI_SYNC_V1 and Handshake.Capability.CONTROL)
    }

    @Test
    fun controlCapabilityRequiresBothSidesToDeclareTheSameBit() {
        val hello = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.VIDEO_H264 or Handshake.Capability.CONTROL_A2P,
            "phone",
        )
        val ack = Handshake.accept(
            hello,
            deviceName = "pc",
            supportedCapabilities = Handshake.Capability.VIDEO_H264 or Handshake.Capability.CONTROL_A2P,
        )
        assertEquals(Handshake.Capability.VIDEO_H264 or Handshake.Capability.CONTROL_A2P, ack.capabilities)
    }

    @Test
    fun touchOnlyLegacyPeerNeverGetsAControlBit() {
        val hello = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.VIDEO_H264 or Handshake.Capability.TOUCH_INPUT,
            "old-tv",
        )
        val ack = Handshake.accept(
            hello,
            deviceName = "pc",
            supportedCapabilities = Handshake.Capability.KNOWN,
        )
        assertEquals(Handshake.Capability.VIDEO_H264 or Handshake.Capability.TOUCH_INPUT, ack.capabilities)
        assertTrue(ack.capabilities and Handshake.Capability.CONTROL == 0)
    }

    @Test
    fun defaultAcceptStaysLegacySafeEvenWhenPeerOffersControl() {
        val hello = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.KNOWN,
            "new-phone",
        )
        val ack = Handshake.accept(hello, deviceName = "pc")
        assertEquals(Handshake.Capability.ALL, ack.capabilities)
        assertTrue(ack.capabilities and Handshake.Capability.CONTROL == 0)
    }
}
