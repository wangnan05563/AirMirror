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
        assertEquals(0x1F, Handshake.Capability.KNOWN)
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
