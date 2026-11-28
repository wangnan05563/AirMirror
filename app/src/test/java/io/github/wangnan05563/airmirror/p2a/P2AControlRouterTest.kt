package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AControlRouterTest {

    private class Sink : P2AInputSink {
        val requests = mutableListOf<P2ARouteEvent.Request>()
        val inputs = mutableListOf<P2ARouteEvent.Input>()
        val stops = mutableListOf<String>()
        val results = mutableListOf<P2ARouteEvent.Result>()

        override fun onRequest(event: P2ARouteEvent.Request) {
            requests += event
        }

        override fun onResult(event: P2ARouteEvent.Result) {
            results += event
        }

        override fun onInput(event: P2ARouteEvent.Input) {
            inputs += event
        }

        override fun onStop(reason: String) {
            stops += reason
        }

        override fun onStats(event: P2ARouteEvent.Stats) = Unit
    }

    private fun request(id: String, nonce: String = "nonce-0123456789ab") =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.P2A,
            role = ControlPacketCodec.Role.CONTROLLER,
            from = "PC-01",
            sid = "session-01",
            requestId = id,
            nonce = nonce,
            controllerType = ControlPacketCodec.ControllerType.DESKTOP,
        ).encode()

    private fun input(
        id: String,
        seq: Long = 1,
        kind: ControlPacketCodec.InputKind = ControlPacketCodec.InputKind.TAP,
        action: ControlPacketCodec.InputAction = ControlPacketCodec.InputAction.DOWN,
        x: Double? = 0.5,
        y: Double? = 0.5,
        direction: ControlPacketCodec.Direction = ControlPacketCodec.Direction.P2A,
    ) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_INPUT,
        direction = direction,
        requestId = id,
        seq = seq,
        kind = kind,
        action = action,
        x = x,
        y = y,
    ).encode()

    @Test
    fun `request enters requested and duplicate same direction is busy`() {
        val sink = Sink()
        val router = P2AControlRouter(ControlSessionStateMachine(), sink)
        val id = "request-0123456789"
        val result = router.route(request(id))
        assertTrue(result.ok)
        assertEquals(1, sink.requests.size)
        assertEquals(ControlPacketCodec.ControllerType.DESKTOP, sink.requests[0].controllerType)
        assertEquals("nonce-0123456789ab", sink.requests[0].nonce)
        val duplicate = router.route(request(id, nonce = "nonce-9876543210ab"))
        assertEquals(ControlErrorCode.CONTROL_BUSY.wire, duplicate.error)
    }

    @Test
    fun `reverse direction request is rejected`() {
        val router = P2AControlRouter(ControlSessionStateMachine(), Sink())
        val id = "request-0123456789"
        router.route(request(id))
        val a2p = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.A2P,
            role = ControlPacketCodec.Role.CONTROLLER,
            from = "phone",
            sid = "session-01",
            requestId = "request-abcdefghij",
            nonce = "nonce-0123456789cd",
            controllerType = ControlPacketCodec.ControllerType.PHONE,
        ).encode()
        assertEquals(ControlErrorCode.CONTROL_DIRECTION_CONFLICT.wire, router.route(a2p).error)
    }

    @Test
    fun `input before authorize is busy and after authorize reaches sink`() {
        val sink = Sink()
        val router = P2AControlRouter(ControlSessionStateMachine(), sink)
        val id = "request-0123456789"
        router.route(request(id))
        assertEquals(ControlErrorCode.CONTROL_BUSY.wire, router.route(input(id)).error)
        assertTrue(router.authorize(id))
        assertTrue(router.route(input(id, action = ControlPacketCodec.InputAction.DOWN)).ok)
        assertTrue(router.route(input(id, action = ControlPacketCodec.InputAction.UP, seq = 2)).ok)
        assertEquals(2, sink.inputs.size)
        assertEquals(0.5, sink.inputs[0].x)
        assertEquals(0.5, sink.inputs[1].y)
    }

    @Test
    fun `a2p input while p2a active is direction conflict`() {
        val router = P2AControlRouter(ControlSessionStateMachine(), Sink())
        val id = "request-0123456789"
        router.route(request(id))
        assertTrue(router.authorize(id))
        assertEquals(
            ControlErrorCode.CONTROL_DIRECTION_CONFLICT.wire,
            router.route(input(id, direction = ControlPacketCodec.Direction.A2P)).error,
        )
    }

    @Test
    fun `stop releases session and old request id cannot be reused`() {
        val sink = Sink()
        val router = P2AControlRouter(ControlSessionStateMachine(), sink)
        val id = "request-0123456789"
        router.route(request(id))
        assertTrue(router.authorize(id))
        val stop = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_STOP,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = id,
            reason = "user",
        ).encode()
        assertTrue(router.route(stop).ok)
        assertEquals(listOf("user"), sink.stops)
        assertEquals(ControlErrorCode.STALE_REQUEST.wire, router.route(request(id)).error)
        assertEquals(ControlErrorCode.SESSION_ENDED.wire, router.route(input(id)).error)
    }

    @Test
    fun `result allow activates controller`() {
        val router = P2AControlRouter(ControlSessionStateMachine(), Sink())
        val id = "request-0123456789"
        router.route(request(id))
        val result = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = id,
            nonce = "nonce-0123456789ab",
            allow = true,
            reason = "ok",
        ).encode()
        val routed = router.route(result)
        assertTrue(routed.ok)
        assertTrue(router.route(input(id)).ok)
    }

    @Test
    fun `malformed payload and unknown op are rejected`() {
        val router = P2AControlRouter(ControlSessionStateMachine(), Sink())
        assertEquals(ControlErrorCode.BAD_PAYLOAD.wire, router.route("op=broken".toByteArray()).error)
        assertFalse(router.authorize("short"))
    }

    @Test
    fun `control disabled gate rejects request and input`() {
        var enabled = false
        val sink = Sink()
        val router = P2AControlRouter(ControlSessionStateMachine(), sink, requestAllowed = { enabled })
        val id = "request-0123456789"
        assertEquals(ControlErrorCode.CONTROL_DISABLED.wire, router.route(request(id)).error)
        assertEquals(0, sink.requests.size)
        enabled = true
        assertTrue(router.route(request(id)).ok)
        assertTrue(router.authorize(id))
        enabled = false
        assertEquals(ControlErrorCode.CONTROL_DISABLED.wire, router.route(input(id)).error)
        assertEquals(0, sink.inputs.size)
    }
}
