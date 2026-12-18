package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 四期 FR-28 / PRD §6.2：可选 sync_state 线格式与能力位。 */
class SyncStateCodecTest {

    private val requestId = "req-0123456789abcdef"

    @Test
    fun `master slave active sync state round trips all fields`() {
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_SYNC_STATE,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            syncActive = true,
            syncMode = ControlPacketCodec.SyncStateMode.MASTER,
            syncRole = ControlPacketCodec.SyncRouteRole.MASTER,
            syncGroup = 3,
            syncCount = 2,
        )
        val encoded = packet.encode()
        assertTrue(encoded.size <= ControlPacketCodec.MAX_PAYLOAD_BYTES)
        val decoded = ControlPacketCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals(ControlPacketCodec.OP_SYNC_STATE, decoded!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, decoded.direction)
        assertEquals(requestId, decoded.requestId)
        assertEquals(true, decoded.syncActive)
        assertEquals(ControlPacketCodec.SyncStateMode.MASTER, decoded.syncMode)
        assertEquals(ControlPacketCodec.SyncRouteRole.MASTER, decoded.syncRole)
        assertEquals(3, decoded.syncGroup)
        assertEquals(2, decoded.syncCount)
    }

    @Test
    fun `stop sync active zero keeps mode and group with broadcast member role`() {
        val encoded = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_SYNC_STATE,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            syncActive = false,
            syncMode = ControlPacketCodec.SyncStateMode.BROADCAST,
            syncRole = ControlPacketCodec.SyncRouteRole.MEMBER,
            syncGroup = 4,
            syncCount = 0,
        ).encode()
        val fields = String(encoded, Charsets.UTF_8)
        assertTrue(fields.contains("op=sync_state"))
        assertTrue(fields.contains("active=0"))
        assertTrue(fields.contains("mode=broadcast"))
        assertTrue(fields.contains("role=member"))
        assertTrue(fields.contains("group=4"))
        assertTrue(fields.contains("count=0"))
        assertFalse(fields.contains("control_stop"))
        val decoded = ControlPacketCodec.decode(encoded)!!
        assertFalse(decoded.syncActive!!)
        assertEquals(ControlPacketCodec.SyncStateMode.BROADCAST, decoded.syncMode)
        assertEquals(ControlPacketCodec.SyncRouteRole.MEMBER, decoded.syncRole)
        assertEquals(4, decoded.syncGroup)
        assertEquals(0, decoded.syncCount)
    }

    @Test
    fun `invalid sync state payloads are rejected`() {
        val countGtGroup = "op=sync_state&direction=p2a&requestId=$requestId&active=1&mode=master&role=slave&group=2&count=3"
            .toByteArray()
        assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(countGtGroup)
        }
        val badMode = "op=sync_state&direction=p2a&requestId=$requestId&active=1&mode=grid&role=slave&group=2&count=1"
            .toByteArray()
        assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(badMode)
        }
        val badRole = "op=sync_state&direction=p2a&requestId=$requestId&active=1&mode=master&role=paused&group=2&count=1"
            .toByteArray()
        assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(badRole)
        }
        val missing = "op=sync_state&direction=p2a&requestId=$requestId&active=1&mode=master&role=master&group=2"
            .toByteArray()
        assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(missing)
        }
        val unknownKey = "op=sync_state&direction=p2a&requestId=$requestId&active=1&mode=master&role=master&group=2&count=2&x=1"
            .toByteArray()
        assertThrows(ControlPacketCodec.ControlPayloadException::class.java) {
            ControlPacketCodec.decode(unknownKey)
        }
    }

    @Test
    fun `old controller ignores unknown sync state op as null`() {
        val unknown = "op=some_future_op&direction=p2a&requestId=$requestId&foo=bar".toByteArray()
        assertNull(ControlPacketCodec.decode(unknown))
        assertEquals("sync_state", ControlPacketCodec.OP_SYNC_STATE)
        assertEquals(0x200, Handshake.Capability.MULTI_SYNC_V1)
        assertEquals(0x3FF, Handshake.Capability.KNOWN)
    }
}