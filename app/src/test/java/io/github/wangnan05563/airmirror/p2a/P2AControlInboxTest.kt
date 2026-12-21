package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T06603 / AC-26：生产 CONTROL 入口在进入路由器前拒绝明文会话。 */
class P2AControlInboxTest {

    @Test
    fun insecureSessionIsRejectedBeforeControllerRuns() {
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
            P2AControlInbox.controller = null
        }
    }

    @Test
    fun secureSessionStillDelegatesToController() {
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
            P2AControlInbox.controller = null
        }
    }
}