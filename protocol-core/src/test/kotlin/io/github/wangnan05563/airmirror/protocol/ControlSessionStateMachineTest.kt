package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlSessionStateMachineTest {

    private fun id(n: Int): String = "req-${n.toString().padStart(16, '0')}"
    private fun nonce(n: Int): String = "nonce-${n.toString().padStart(16, '0')}"

    private fun activeA2p(): Pair<ControlSessionStateMachine, String> {
        val machine = ControlSessionStateMachine()
        val request = id(1)
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, request, nonce(1)).ok)
        assertTrue(machine.grant(request).ok)
        assertTrue(machine.activate(request).ok)
        return machine to request
    }

    @Test
    fun startsIdle() {
        val machine = ControlSessionStateMachine()
        assertEquals(ControlSessionStateMachine.State.IDLE, machine.snapshot().state)
        assertFalse(machine.canInject(ControlPacketCodec.Direction.A2P, id(1)))
    }

    @Test
    fun secondRequestInSameDirectionIsBusy() {
        val machine = ControlSessionStateMachine()
        val first = id(1)
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, first, nonce(1)).ok)

        val second = machine.request(ControlPacketCodec.Direction.A2P, id(2), nonce(2))
        assertFalse(second.ok)
        assertEquals(ControlSessionStateMachine.Error.CONTROL_BUSY, second.error)
        assertEquals(first, machine.snapshot().requestId)
    }

    @Test
    fun reverseDirectionIsConflictWhileActive() {
        val (machine, _) = activeA2p()
        val reverse = machine.request(ControlPacketCodec.Direction.P2A, id(2), nonce(2))
        assertFalse(reverse.ok)
        assertEquals(ControlSessionStateMachine.Error.CONTROL_DIRECTION_CONFLICT, reverse.error)
        assertEquals(ControlPacketCodec.Direction.A2P, machine.snapshot().direction)
    }

    @Test
    fun injectionNeedsActiveMatchingDirectionAndRequest() {
        val (machine, request) = activeA2p()
        assertTrue(machine.canInject(ControlPacketCodec.Direction.A2P, request))
        assertFalse(machine.canInject(ControlPacketCodec.Direction.P2A, request))
        assertFalse(machine.canInject(ControlPacketCodec.Direction.A2P, id(2)))
    }

    @Test
    fun stopClosesInjectionButKeepsCapabilityState() {
        val (machine, request) = activeA2p()
        assertTrue(machine.stop(request).ok)
        assertEquals(ControlSessionStateMachine.State.STOPPED, machine.snapshot().state)
        assertFalse(machine.canInject(ControlPacketCodec.Direction.A2P, request))

        // 停止后能力位保留；重新控制必须新建 requestId+nonce，不能复用旧授权。
        val restart = machine.request(ControlPacketCodec.Direction.A2P, id(2), nonce(2))
        assertTrue(restart.ok)
        assertEquals(ControlSessionStateMachine.State.REQUESTED, machine.snapshot().state)
    }

    @Test
    fun directionSwitchRequiresStopThenFreshAuthorization() {
        val (machine, a2pRequest) = activeA2p()
        assertTrue(machine.stop(a2pRequest).ok)

        // 不得复用旧 requestId 或旧 nonce。
        assertEquals(
            ControlSessionStateMachine.Error.STALE_REQUEST,
            machine.request(ControlPacketCodec.Direction.P2A, a2pRequest, nonce(2)).error,
        )
        assertEquals(
            ControlSessionStateMachine.Error.STALE_REQUEST,
            machine.request(ControlPacketCodec.Direction.P2A, id(2), nonce(1)).error,
        )

        val request = id(3)
        assertTrue(machine.request(ControlPacketCodec.Direction.P2A, request, nonce(3)).ok)
        assertTrue(machine.grant(request).ok)
        assertTrue(machine.activate(request).ok)
        assertTrue(machine.canInject(ControlPacketCodec.Direction.P2A, request))
        assertFalse(machine.canInject(ControlPacketCodec.Direction.A2P, a2pRequest))
    }

    @Test
    fun deniedRequestCannotBeReused() {
        val machine = ControlSessionStateMachine()
        val request = id(1)
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, request, nonce(1)).ok)
        assertTrue(machine.deny(request).ok)
        assertEquals(ControlSessionStateMachine.State.DENIED, machine.snapshot().state)

        assertEquals(
            ControlSessionStateMachine.Error.STALE_REQUEST,
            machine.request(ControlPacketCodec.Direction.A2P, request, nonce(2)).error,
        )
    }

    @Test
    fun wrongRequestIdCannotGrantOrActivate() {
        val machine = ControlSessionStateMachine()
        val request = id(1)
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, request, nonce(1)).ok)
        assertEquals(
            ControlSessionStateMachine.Error.INVALID_REQUEST,
            machine.grant(id(2)).error,
        )
        assertEquals(ControlSessionStateMachine.State.REQUESTED, machine.snapshot().state)
    }

    @Test
    fun invalidPayloadIsRejectedBeforeStateChange() {
        val machine = ControlSessionStateMachine()
        assertEquals(
            ControlSessionStateMachine.Error.INVALID_REQUEST,
            machine.request(ControlPacketCodec.Direction.A2P, "short", nonce(1)).error,
        )
        assertEquals(
            ControlSessionStateMachine.Error.INVALID_REQUEST,
            machine.request(ControlPacketCodec.Direction.A2P, id(1), "bad nonce").error,
        )
        assertEquals(ControlSessionStateMachine.State.IDLE, machine.snapshot().state)
    }

    @Test
    fun stopWithWrongDirectionIsRejected() {
        val (machine, request) = activeA2p()
        assertEquals(
            ControlSessionStateMachine.Error.INVALID_REQUEST,
            machine.stop(request, ControlPacketCodec.Direction.P2A).error,
        )
        assertEquals(ControlSessionStateMachine.State.ACTIVE, machine.snapshot().state)
    }
}
