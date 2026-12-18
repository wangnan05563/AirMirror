package io.github.wangnan05563.airmirror.pc.multi

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLogAuditTest {

    @Test
    fun `retains only seven day window and caps total bytes`() {
        var now = 1_000_000L
        val log = EventLogModel(nowMs = { now })
        log.record("sync_enabled", "ok", terminalCount = 2)
        val second = log.record("sync_pause", "ok", terminalCount = 2)
        now += EventLogModel.DEFAULT_RETENTION_MS + 1
        val retained = log.record("sync_resume", "ok", terminalCount = 2)

        val snapshot = log.snapshot()
        assertEquals(listOf("sync_resume"), snapshot.map { it.eventType })
        assertEquals(retained.atMs, snapshot.single().atMs)
        assertTrue(second.atMs < snapshot.single().atMs)

        val sampleBytes = TerminalEventRecord(now, "event_a", "ok", 1, 1L).storageBytes()
        val capped = EventLogModel(maxBytes = sampleBytes * 2L + 1L, nowMs = { now })
        repeat(5) { capped.record("event_a", "ok", 1, 1L) }
        val cappedSnapshot = capped.snapshot()
        assertEquals(2, cappedSnapshot.size)
        assertTrue(capped.totalBytes() <= sampleBytes * 2L + 1L)
        assertEquals(2, capped.serializedText().trimEnd().lines().size)
        assertTrue(cappedSnapshot.all { it.atMs == now })
    }

    @Test
    fun `sanitizes sensitive tokens before storing audit records`() {
        val raw = "gesture_sync 192.168.1.20 tap(0.52,0.48) @alice:54321 alice@example.com"
        val sanitized = EventLogModel.sanitizeToken(raw)
        assertFalse(sanitized.contains("192.168"))
        assertFalse(sanitized.contains("0.52"))
        assertFalse(sanitized.contains("0.48"))
        assertFalse(sanitized.contains("alice"))
        assertFalse(sanitized.contains("54321"))
        assertTrue(sanitized.isNotBlank())

        var now = 50_000L
        val log = EventLogModel(nowMs = { now })
        val stored = log.record(raw, "x=0.25 y=0.75 10.0.0.9 user@example.com", terminalCount = 2, durationMs = 30)
        assertTrue(
            stored.eventType.startsWith(
                "gesture_sync_ip_redacted_tap_coord_redacted_account_redacted",
            ),
        )
        val line = log.serializedText()
        assertFalse(line.contains("192.168"))
        assertFalse(line.contains("0.52"))
        assertFalse(line.contains("example.com"))
        assertFalse(line.contains("10.0.0.9"))
        assertTrue(line.contains("coord_redacted"))
        assertTrue(line.contains("ip_redacted"))
        assertEquals("event", EventLogModel.sanitizeToken("   ", "event"))
        assertEquals("guest_forbidden", EventLogModel.sanitizeToken("guest_forbidden：访客会话不允许控制", "unknown"))
    }

    @Test
    fun `persists local audit log with retention and clear`() {
        val dir = Files.createTempDirectory("airmirror-event-log-test").toFile()
        try {
            val file = File(dir, "event-audit.log").toPath()
            var now = 2_000_000L
            val first = EventLogModel(nowMs = { now }, file = file)
            first.record("batch_checkin", "PARTIAL", terminalCount = 6, durationMs = 1200)
            assertTrue(file.toFile().exists())

            val reopened = EventLogModel(nowMs = { now }, file = file)
            val loaded = reopened.snapshot()
            assertEquals(1, loaded.size)
            assertEquals("batch_checkin", loaded.single().eventType)
            assertEquals("PARTIAL", loaded.single().resultCode)
            assertEquals(6, loaded.single().terminalCount)
            assertEquals(1200L, loaded.single().durationMs)

            now += EventLogModel.DEFAULT_RETENTION_MS + 1
            reopened.record("sync_mode", "all_broadcast", terminalCount = 2, durationMs = 5)
            assertEquals(listOf("sync_mode"), reopened.snapshot().map { it.eventType })
            val third = EventLogModel(nowMs = { now }, file = file)
            assertEquals(listOf("sync_mode"), third.snapshot().map { it.eventType })

            third.clear()
            assertTrue(third.snapshot().isEmpty())
            assertEquals("", Files.readString(file))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `records sanitized audit trail for sync lifecycle events`() {
        var now = 5_000_000L
        val pool = TerminalPoolModel(prefsFile = null, nowMs = { now })
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { error("unused") },
            nowMs = { now },
            nowNs = { 1_000_000_000L },
        )
        listOf("dev-1", "dev-2").forEachIndexed { index, id ->
            pool.add(TerminalDescriptor(deviceId = id, name = id, host = "192.168.1.${10 + index}", port = 5555))
            assertTrue(pool.transition(id, TerminalSessionState.CONNECTING))
            assertTrue(pool.transition(id, TerminalSessionState.READ_ONLY))
            assertTrue(pool.transition(id, TerminalSessionState.REQUESTING))
            assertTrue(pool.transition(id, TerminalSessionState.ACTIVE))
        }
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        assertTrue(pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST) is SyncModeSwitchResult.Ok)
        assertTrue(pool.setSyncMode(SyncBroadcastMode.MASTER_SLAVE) is SyncModeSwitchResult.Ok)
        assertTrue(pool.pauseSyncDetailed("dev-2") is SyncPauseResult.Ok)
        assertTrue(pool.resumeSyncDetailed("dev-2") is SyncPauseResult.Ok)
        assertTrue(pool.setMasterDetailed("dev-2") is SyncMasterSwitchResult.Ok)
        assertTrue(pool.transition("dev-2", TerminalSessionState.OFFLINE, "socket_lost"))
        assertTrue(pool.setSyncEnabled(false) is SyncToggleResult.Ok)

        val records = manager.eventLog.snapshot()
        val types = records.map { it.eventType }
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_JOIN))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_ENABLED))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_MODE))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_MASTER))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_PAUSE))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_RESUME))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_REMOVED))
        assertTrue(types.contains(TerminalSessionManager.EVENT_SYNC_DISABLED))

        val removed = records.last { it.eventType == TerminalSessionManager.EVENT_SYNC_REMOVED }
        assertEquals("offline", removed.resultCode)
        assertTrue(records.any { it.eventType == TerminalSessionManager.EVENT_SYNC_MASTER && it.resultCode == "set" })
        assertTrue(records.any { it.eventType == TerminalSessionManager.EVENT_SYNC_MODE && it.resultCode == "all_broadcast" })
        assertTrue(records.all { it.terminalCount >= 0 && it.durationMs >= 0L })
        assertTrue(records.all { !it.eventType.contains("192.168") && !it.resultCode.contains("192.168") })
        assertTrue(records.all { !it.resultCode.contains("510") && !it.resultCode.contains("dev-2") })
    }
}