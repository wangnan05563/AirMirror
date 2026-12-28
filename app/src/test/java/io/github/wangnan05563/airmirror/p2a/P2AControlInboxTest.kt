package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T06603 / AC-26：生产 CONTROL 入口在进入路由器前拒绝明文会话。 */
class P2AControlInboxTest {

    @Test
    fun insecureSessionIsRejectedBeforeControllerRuns() {
        val previous = P2AControlInbox.controller
        var invoked = false
        P2AControlInbox.controller = {
            invoked = true
            ""
        }
        try {
            val error = P2AControlInbox.receive(byteArrayOf(1, 2, 3), secure = false)
            assertEquals(ControlErrorCode.INSECURE_SESSION.wire, error)
            assertFalse("plaintext CONTROL must not reach router/injector", invoked)
        } finally {
            P2AControlInbox.controller = previous
        }
    }

    @Test
    fun secureSessionStillDelegatesToController() {
        val previous = P2AControlInbox.controller
        var invoked = false
        P2AControlInbox.controller = {
            invoked = true
            ""
        }
        try {
            val error = P2AControlInbox.receive(byteArrayOf(1), secure = true)
            assertEquals("", error)
            assertTrue(invoked)
        } finally {
            P2AControlInbox.controller = previous
        }
    }

    @Test
    fun noControllerReturnsAccessibilityRevokedOnSecureSession() {
        val previous = P2AControlInbox.controller
        P2AControlInbox.controller = null
        try {
            assertEquals(ControlErrorCode.ACCESSIBILITY_REVOKED.wire, P2AControlInbox.receive(byteArrayOf(1), secure = true))
        } finally {
            P2AControlInbox.controller = previous
        }
    }

    @Test
    fun rejectedRequestYieldsControlResultRejectPayload() {
        val request = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-0123456789abcdef",
            nonce = "nonce-0123456789abcdef",
        )
        val payload = P2AControlInbox.rejectResultPayload(request, ControlErrorCode.INSECURE_SESSION.wire)
        assertNotNull("control_request rejection must send a result frame", payload)
        val decoded = ControlPacketCodec.decode(payload!!)
        assertNotNull(decoded)
        assertEquals(ControlPacketCodec.OP_RESULT, decoded!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, decoded.direction)
        assertEquals("req-0123456789abcdef", decoded.requestId)
        assertEquals("nonce-0123456789abcdef", decoded.nonce)
        assertEquals(false, decoded.allow)
        assertEquals(ControlErrorCode.INSECURE_SESSION.wire, decoded.reason)
    }

    @Test
    fun rejectedNonRequestOrNoErrorDoesNotReply() {
        val stop = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_STOP,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-0123456789abcdef",
        )
        assertNull(P2AControlInbox.rejectResultPayload(stop, ControlErrorCode.INSECURE_SESSION.wire))
        val request = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-0123456789abcdef",
        )
        assertNull(P2AControlInbox.rejectResultPayload(request, ""))
    }
}