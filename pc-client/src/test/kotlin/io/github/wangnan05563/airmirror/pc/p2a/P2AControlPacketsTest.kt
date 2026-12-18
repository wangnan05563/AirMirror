package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T08702：PC 发出的 control_request 必须能被《ControlPacketCodec》原样解码。
 *
 * 真机联调时 PC 发的 request 超过旧 200 字节上限，Android 侧直接
 * `bad_payload: too_large` 丢帧，PC 只能等到 35s 超时。这里把「真实长度能过解码」钉住。
 */
class P2AControlPacketsTest {

    @Test
    fun `request with realistic device name fits payload limit and decodes`() {
        val payload = P2AControlPackets.request(
            requestId = P2AControlPackets.newRequestId(),
            nonce = P2AControlPackets.newNonce(),
            from = "DESKTOP-G10O4NL",
            sid = "pc-0123456789abcdef",
        )

        assertTrue(
            "request payload ${payload.size}B must fit ${ControlPacketCodec.MAX_PAYLOAD_BYTES}B",
            payload.size <= ControlPacketCodec.MAX_PAYLOAD_BYTES,
        )

        val packet = ControlPacketCodec.decode(payload)
        assertNotNull(packet)
        assertEquals(ControlPacketCodec.OP_REQUEST, packet!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals("DESKTOP-G10O4NL", packet.from)
    }

    @Test
    fun `request with max-length device name still decodes`() {
        // from 上限 64 字节（validateText 口径），主机名再长也必须能过，不能在解码层被丢
        val longName = "A".repeat(64)
        val payload = P2AControlPackets.request(
            requestId = P2AControlPackets.newRequestId(),
            nonce = P2AControlPackets.newNonce(),
            from = longName,
            sid = "pc-0123456789abcdef",
        )

        assertTrue(payload.size <= ControlPacketCodec.MAX_PAYLOAD_BYTES)
        val packet = ControlPacketCodec.decode(payload)
        assertNotNull(packet)
        assertEquals(longName, packet!!.from)
    }

    @Test
    fun `sync state packet carries optional FR28 fields and fits payload limit`() {
        val payload = P2AControlPackets.syncState(
            requestId = P2AControlPackets.newRequestId(),
            active = false,
            mode = ControlPacketCodec.SyncStateMode.MASTER,
            role = ControlPacketCodec.SyncRouteRole.SLAVE,
            group = 8,
            count = 0,
        )
        assertTrue(payload.size <= ControlPacketCodec.MAX_PAYLOAD_BYTES)
        val packet = ControlPacketCodec.decode(payload)
        assertNotNull(packet)
        assertEquals(ControlPacketCodec.OP_SYNC_STATE, packet!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals(false, packet.syncActive)
        assertEquals(ControlPacketCodec.SyncStateMode.MASTER, packet.syncMode)
        assertEquals(ControlPacketCodec.SyncRouteRole.SLAVE, packet.syncRole)
        assertEquals(8, packet.syncGroup)
        assertEquals(0, packet.syncCount)
    }
}
