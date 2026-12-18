package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AControllerTest {

    private val sent = ArrayList<ByteArray>()
    private var now = 0L
    private var nowMs = 1_000L
    private val metrics = P2AMetrics(nowNs = { now }, cpuNs = { 0L })

    private fun controller(
        requestId: String = "req-0123456789abcdef",
        nonce: String = "nonce-0123456789ab",
    ) = P2AController(
        requestId = requestId,
        nonce = nonce,
        from = "PC-01",
        sid = "pc-sid",
        send = { sent += it },
        metrics = metrics,
        nowNs = { now },
        nowMs = { nowMs },
        onState = { _, _ -> },
    )

    private fun decode(index: Int = sent.lastIndex) = ControlPacketCodec.decode(sent[index])!!

    @Test
    fun `start sends p2a request with desktop controller type`() {
        val c = controller()
        assertTrue(c.start())
        val packet = decode()
        assertEquals(ControlPacketCodec.OP_REQUEST, packet.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals(ControlPacketCodec.ControllerType.DESKTOP, packet.controllerType)
        assertEquals("req-0123456789abcdef", packet.requestId)
        assertEquals(P2AController.State.REQUESTING, c.state)
    }

    @Test
    fun `input is dropped until allow result arrives`() {
        val c = controller()
        c.start()
        assertFalse(c.tap(0.5, 0.5))
        assertEquals(1, sent.size)

        c.onControlPayload(result(allow = true))
        assertEquals(P2AController.State.ACTIVE, c.state)
        assertTrue(c.tap(0.25, 0.75))
        val down = decode(sent.size - 2)
        val up = decode(sent.size - 1)
        assertEquals(ControlPacketCodec.InputKind.TAP, down.kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, down.action)
        assertEquals(ControlPacketCodec.InputAction.UP, up.action)
        assertEquals(0.25, down.x!!, 0.0001)
        assertEquals(0.75, up.y!!, 0.0001)
        assertEquals(1L, down.seq)
        assertEquals(2L, up.seq)
    }

    @Test
    fun `denied request keeps controller closed`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = false, reason = "denied"))
        assertEquals(P2AController.State.DENIED, c.state)
        assertFalse(c.tap(0.5, 0.5))
        assertFalse(c.global(ControlPacketCodec.InputAction.HOME))
    }

    @Test
    fun `remote stop closes an active request`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = true))
        assertTrue(c.isActive)
        val stop = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_STOP,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = c.requestId,
            reason = "accessibility_revoked",
        ).encode()
        assertTrue(c.onControlPayload(stop))
        assertEquals(P2AController.State.STOPPED, c.state)
        assertFalse(c.tap(0.5, 0.5))
    }

    @Test
    fun `peer disconnect closes active request without sending a packet`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = true))
        assertTrue(c.isActive)
        val before = sent.size
        assertTrue(c.onPeerDisconnected())
        assertEquals(P2AController.State.STOPPED, c.state)
        assertEquals(before, sent.size)
        assertFalse(c.tap(0.5, 0.5))
        assertFalse(c.onPeerDisconnected())
    }

    @Test
    fun `peer disconnect closes pending request but ignores idle and denied`() {
        val pending = controller()
        pending.start()
        val before = sent.size
        assertTrue(pending.onPeerDisconnected("socket_lost"))
        assertEquals(P2AController.State.STOPPED, pending.state)
        assertEquals(before, sent.size)

        assertFalse(controller().onPeerDisconnected())

        val denied = controller()
        denied.start()
        denied.onControlPayload(result(allow = false, reason = "denied"))
        assertFalse(denied.onPeerDisconnected())
        assertEquals(P2AController.State.DENIED, denied.state)

        val stopped = controller()
        stopped.start()
        stopped.onControlPayload(result(allow = true))
        stopped.stop("user")
        assertFalse(stopped.onPeerDisconnected())
        assertEquals(P2AController.State.STOPPED, stopped.state)
    }

    @Test
    fun `foreign direction or request id is not consumed`() {
        val c = controller()
        c.start()
        val other = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-ffffffffffffffff",
            nonce = "nonce-ffffffffffff",
            allow = true,
        ).encode()
        assertFalse(c.onControlPayload(other))
        assertEquals(P2AController.State.REQUESTING, c.state)

        val a2p = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = c.requestId,
            nonce = "nonce-ffffffffffff",
            allow = true,
        ).encode()
        assertFalse(c.onControlPayload(a2p))
        assertEquals(P2AController.State.REQUESTING, c.state)
    }

    @Test
    fun `late allow result after timeout does not reactivate request`() {
        val states = ArrayList<P2AController.State>()
        val c = P2AController(
            requestId = "req-0123456789abcdef",
            nonce = "nonce-0123456789ab",
            from = "PC-01",
            sid = "pc-sid",
            send = { sent += it },
            metrics = metrics,
            nowNs = { now },
            nowMs = { nowMs },
            onState = { state, _ -> states += state },
        )
        c.start()
        nowMs = 1_000L + P2AController.REQUEST_TIMEOUT_MS + 1L
        assertTrue(c.checkTimeout())
        val before = sent.size
        assertTrue(c.onControlPayload(result(allow = true)))
        assertEquals(P2AController.State.TIMEOUT, c.state)
        assertEquals(P2AController.State.TIMEOUT, states.last())
        assertFalse(c.tap(0.5, 0.5))
        assertEquals(before, sent.size)
    }

    @Test
    fun `user stop sends stop once and a late allow cannot revive the session`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = true))
        val before = sent.size
        assertTrue(c.stop("user"))
        assertEquals(before + 1, sent.size)
        assertEquals(ControlPacketCodec.OP_STOP, decode().op)
        assertEquals(P2AController.State.STOPPED, c.state)

        val afterStop = sent.size
        assertTrue(c.onControlPayload(result(allow = true)))
        assertEquals(P2AController.State.STOPPED, c.state)
        assertFalse(c.isActive)
        assertFalse(c.tap(0.5, 0.5))
        assertEquals("迟到的 allow 不应再发包", afterStop, sent.size)
        assertFalse("已停止状态重复 stop 不应再发 OP_STOP", c.stop("user"))
        assertEquals(afterStop, sent.size)
    }

    @Test
    fun `timeout only fires for a pending request`() {
        val c = controller()
        nowMs = 1_000L
        c.start()
        assertFalse(c.checkTimeout(1_500L))
        nowMs = 1_000L + P2AController.REQUEST_TIMEOUT_MS + 1L
        assertTrue(c.checkTimeout())
        assertEquals(P2AController.State.TIMEOUT, c.state)
        assertFalse(c.checkTimeout(1_000L + P2AController.REQUEST_TIMEOUT_MS + 100_000L))
    }

    @Test
    fun `drag long press and scroll encode translator-compatible events`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = true))

        assertTrue(c.drag(listOf(0.1 to 0.2, 0.2 to 0.3, 0.3 to 0.4)))
        val dragDown = decode(sent.size - 3)
        val dragMove = decode(sent.size - 2)
        val dragUp = decode(sent.size - 1)
        assertEquals(ControlPacketCodec.InputKind.DRAG, dragDown.kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, dragDown.action)
        assertEquals(ControlPacketCodec.InputAction.MOVE, dragMove.action)
        assertEquals(ControlPacketCodec.InputAction.UP, dragUp.action)
        assertEquals(0.3, dragUp.x!!, 0.0001)

        assertTrue(c.longPress(0.5, 0.6))
        val longDown = decode(sent.size - 2)
        assertEquals(ControlPacketCodec.InputKind.LONG, longDown.kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, longDown.action)

        assertTrue(c.scroll(-3))
        val scroll = decode()
        assertEquals(ControlPacketCodec.InputKind.SCROLL, scroll.kind)
        assertEquals(ControlPacketCodec.InputAction.UP, scroll.action)
        assertEquals(-3, scroll.dy)
    }

    @Test
    fun `input latency is measured from the user event to the socket write`() {
        val c = controller()
        c.start()
        c.onControlPayload(result(allow = true))
        now = 12_000_000L
        c.tap(0.5, 0.5, atNs = 2_000_000L)
        assertEquals(10L, metrics.inputP95Ms())
        // 一次 tap = DOWN + UP 两个包，逐包记录发送延迟
        assertEquals(2, metrics.inputCount())
    }

    private fun result(allow: Boolean, reason: String = "ok"): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-0123456789abcdef",
            nonce = "nonce-0123456789ab",
            allow = allow,
            reason = reason,
        ).encode()
}
