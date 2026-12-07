package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** T08575：display_list / display_switch 的编解码与范围校验。 */
class DisplayPacketCodecTest {

    private val requestId = "req-0123456789abcdef"

    @Test
    fun `display list roundtrip keeps count and current`() {
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_DISPLAY_LIST,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = requestId,
            count = 2,
            current = 1,
        )
        val decoded = requireNotNull(ControlPacketCodec.decode(packet.encode()))
        assertEquals(ControlPacketCodec.OP_DISPLAY_LIST, decoded.op)
        assertEquals(2, decoded.count)
        assertEquals(1, decoded.current)
    }

    @Test
    fun `display switch roundtrip keeps index`() {
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_DISPLAY_SWITCH,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = requestId,
            index = 1,
        )
        val decoded = requireNotNull(ControlPacketCodec.decode(packet.encode()))
        assertEquals(1, decoded.index)
    }

    @Test
    fun `current beyond count is rejected`() {
        val payload = "op=display_list&direction=a2p&requestId=$requestId&count=1&current=1"
            .toByteArray(Charsets.UTF_8)
        try {
            ControlPacketCodec.decode(payload)
            fail("current >= count must be rejected")
        } catch (_: ControlPacketCodec.ControlPayloadException) {
            // 预期：整帧拒绝，不做部分接受
        }
    }

    @Test
    fun `display switch index beyond range is rejected`() {
        val payload = "op=display_switch&direction=a2p&requestId=$requestId&index=9"
            .toByteArray(Charsets.UTF_8)
        try {
            ControlPacketCodec.decode(payload)
            fail("index beyond MAX_DISPLAYS must be rejected")
        } catch (_: ControlPacketCodec.ControlPayloadException) {
            // 预期：越界拒绝
        }
    }
}
