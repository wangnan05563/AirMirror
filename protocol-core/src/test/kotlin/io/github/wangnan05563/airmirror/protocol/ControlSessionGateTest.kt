package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlSessionGateTest {

    private fun id(n: Int): String = "req-${n.toString().padStart(16, '0')}"
    private fun nonce(n: Int): String = "nonce-${n.toString().padStart(16, '0')}"

    private fun context(
        authAccepted: Boolean = true,
        guest: Boolean = false,
        secure: Boolean = true,
        localControlEnabled: Boolean = true,
        local: Int = Handshake.Capability.CONTROL_A2P or Handshake.Capability.CONTROL_P2A,
        peer: Int = Handshake.Capability.CONTROL_A2P or Handshake.Capability.CONTROL_P2A,
        direction: ControlPacketCodec.Direction = ControlPacketCodec.Direction.A2P,
    ) = ControlSessionGate.Context(
        authAccepted = authAccepted,
        guest = guest,
        secure = secure,
        localControlEnabled = localControlEnabled,
        localCapabilities = local,
        peerCapabilities = peer,
        direction = direction,
    )

    @Test
    fun acceptedSecureNonGuestSessionIsAllowed() {
        val gate = ControlSessionGate()
        assertNull(gate.denyReason(context()))
        val decision = gate.request(context(), id(1), nonce(1))
        assertTrue(decision.ok)
        assertEquals(ControlSessionStateMachine.State.REQUESTED, decision.state)
    }

    @Test
    fun guestSessionIsDeniedBeforeAuthorizationRecord() {
        val gate = ControlSessionGate()
        val decision = gate.request(context(guest = true), id(1), nonce(1))
        assertFalse(decision.ok)
        assertEquals("guest_forbidden", decision.reason)
        assertEquals(ControlSessionStateMachine.State.IDLE, decision.state)
        assertFalse(gate.canInject(context(guest = true), id(1)))
    }

    @Test
    fun plaintextSessionIsDenied() {
        val gate = ControlSessionGate()
        val decision = gate.request(context(secure = false), id(1), nonce(1))
        assertFalse(decision.ok)
        assertEquals("insecure_session", decision.reason)
        assertEquals(ControlSessionStateMachine.State.IDLE, decision.state)
    }

    @Test
    fun unauthenticatedSessionIsDeniedEvenWhenSecure() {
        val gate = ControlSessionGate()
        val decision = gate.request(context(authAccepted = false), id(1), nonce(1))
        assertFalse(decision.ok)
        assertEquals("insecure_session", decision.reason)
        assertEquals(ControlSessionStateMachine.State.IDLE, decision.state)
    }

    @Test
    fun localSwitchOffIsDenied() {
        val gate = ControlSessionGate()
        val decision = gate.request(context(localControlEnabled = false), id(1), nonce(1))
        assertFalse(decision.ok)
        assertEquals("control_disabled", decision.reason)
        assertEquals(ControlSessionStateMachine.State.IDLE, decision.state)
    }

    @Test
    fun capabilityIntersectionIsRequired() {
        val gate = ControlSessionGate()
        val legacyOnly = Handshake.Capability.TOUCH_INPUT
        val decision = gate.request(context(local = legacyOnly, peer = legacyOnly), id(1), nonce(1))
        assertFalse(decision.ok)
        assertEquals("unsupported", decision.reason)
        assertEquals(ControlSessionStateMachine.State.IDLE, decision.state)
    }

    @Test
    fun directionMustMatchItsOwnCapabilityBit() {
        val gate = ControlSessionGate()
        val onlyA2p = Handshake.Capability.CONTROL_A2P
        assertNull(gate.denyReason(context(local = onlyA2p, peer = onlyA2p)))
        val p2a = gate.request(context(local = onlyA2p, peer = onlyA2p, direction = ControlPacketCodec.Direction.P2A), id(1), nonce(1))
        assertFalse(p2a.ok)
        assertEquals("unsupported", p2a.reason)
    }

    @Test
    fun guestSwitchAfterActivationBlocksInjection() {
        val gate = ControlSessionGate()
        val ctx = context()
        assertTrue(gate.request(ctx, id(1), nonce(1)).ok)
        assertTrue(gate.grant(id(1)).ok)
        assertTrue(gate.activate(id(1)).ok)
        assertTrue(gate.canInject(ctx, id(1)))

        val guest = ctx.copy(guest = true)
        assertFalse(gate.canInject(guest, id(1)))
        assertEquals("guest_forbidden", gate.request(guest, id(2), nonce(2)).reason)
    }

    @Test
    fun gatePropagatesBusyAndConflictFromStateMachine() {
        val gate = ControlSessionGate()
        val ctx = context()
        assertTrue(gate.request(ctx, id(1), nonce(1)).ok)
        assertEquals("control_busy", gate.request(ctx, id(2), nonce(2)).reason)
        assertEquals(
            "control_direction_conflict",
            gate.request(ctx.copy(direction = ControlPacketCodec.Direction.P2A), id(3), nonce(3)).reason,
        )
    }
}
