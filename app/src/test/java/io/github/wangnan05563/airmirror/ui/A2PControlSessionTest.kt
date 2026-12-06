package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08574：断线/重连后旧 requestId 与旧输入序号都不得复活。 */
class A2PControlSessionTest {

    @Test
    fun `pending request has no input sequence`() {
        val session = A2PControlSession()
        session.begin("req-1", "nonce-1")
        assertTrue(session.pending)
        assertFalse(session.active)
        assertNull(session.nextSeq("req-1"))
    }

    @Test
    fun `active session allocates monotonic sequence`() {
        val session = A2PControlSession()
        session.begin("req-1", "nonce-1")
        assertTrue(session.activate("req-1"))
        assertEquals(1L, session.nextSeq("req-1"))
        assertEquals(2L, session.nextSeq("req-1"))
    }

    @Test
    fun `reset clears state and rejects stale results`() {
        val session = A2PControlSession()
        session.begin("req-1", "nonce-1")
        session.activate("req-1")
        assertEquals("req-1", session.reset())
        assertFalse(session.pending)
        assertFalse(session.active)
        assertNull(session.nextSeq("req-1"))
        assertFalse(session.accept("req-1"))
        assertEquals("", session.reset())
    }

    @Test
    fun `reconnect starts a fresh request from zero`() {
        val session = A2PControlSession()
        session.begin("req-1", "nonce-1")
        session.activate("req-1")
        session.nextSeq("req-1")
        session.reset()

        session.begin("req-2", "nonce-2")
        assertTrue(session.activate("req-2"))
        assertEquals(1L, session.nextSeq("req-2"))
        // 旧会话迟到结果与旧事件都进不来
        assertFalse(session.accept("req-1"))
        assertNull(session.nextSeq("req-1"))
    }

    @Test
    fun `result for another request cannot activate`() {
        val session = A2PControlSession()
        session.begin("req-1", "nonce-1")
        assertFalse(session.activate("req-2"))
        assertFalse(session.active)
    }
}
