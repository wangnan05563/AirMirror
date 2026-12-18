package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogModelTest {

    @Test
    fun `records minimal audit fields and updates every pool mutation`() {
        var now = 100L
        val log = EventLogModel(capacity = 3, nowMs = { now })
        log.record("sync_enabled", "OK", terminalCount = 2, durationMs = 15)
        now = 200L
        log.record("batch_checkin", "PARTIAL", terminalCount = 6, durationMs = 1200)
        now = 300L
        log.record("control_request", "DENIED", terminalCount = 1)
        now = 400L
        log.record("control_request", "OK", terminalCount = 1)

        val snapshot = log.snapshot()
        assertEquals(3, snapshot.size)
        assertEquals(200L, snapshot.first().atMs)
        assertEquals("batch_checkin", snapshot.first().eventType)
        assertEquals(6, snapshot.first().terminalCount)
        assertEquals(1200L, snapshot.first().durationMs)
        assertEquals("OK", snapshot.last().resultCode)
        assertTrue(snapshot.all { it.durationMs >= 0L && it.terminalCount >= 0 })

        log.clear()
        assertTrue(log.snapshot().isEmpty())
    }

    @Test
    fun `captures pool changes as audit-friendly events`() {
        var now = 1_000L
        val log = EventLogModel(nowMs = { now })
        val pool = TerminalPoolModel(prefsFile = null, nowMs = { now })
        pool.addListener { event ->
            when (event) {
                is TerminalPoolEvent.SyncDisabled -> log.record("sync_disabled", "NEED_TWO", pool.size())
                is TerminalPoolEvent.Added -> log.record("terminal_added", "OK", pool.size())
                else -> Unit
            }
        }
        pool.add(TerminalDescriptor(deviceId = "a", name = "A", host = "10.0.0.1", port = 5555))
        pool.add(TerminalDescriptor(deviceId = "b", name = "B", host = "10.0.0.2", port = 5555))
        assertEquals(2, log.snapshot().count { it.eventType == "terminal_added" })
        assertTrue(log.snapshot().all { it.resultCode == "OK" })
    }
}