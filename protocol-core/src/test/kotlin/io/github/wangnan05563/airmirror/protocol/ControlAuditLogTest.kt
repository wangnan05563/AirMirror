package io.github.wangnan05563.airmirror.protocol

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08578：控制审计的 7 天/容量上限、字段白名单与脱敏导出。 */
class ControlAuditLogTest {

    private val dir: File = Files.createTempDirectory("control-audit").toFile()

    @After
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun entry(
        timestampMs: Long = 1_000_000_000L,
        sessionId: String = "sess-0123456789abcdef",
        direction: String = "a2p",
        kind: ControlAuditLog.Kind = ControlAuditLog.Kind.REQUEST,
        reason: String = "user",
        errorCode: String = "",
    ) = ControlAuditLog.Entry(
        timestampMs = timestampMs,
        sessionId = sessionId,
        direction = direction,
        kind = kind,
        reason = reason,
        errorCode = errorCode,
    )

    @Test
    fun `append persists metadata and counters`() {
        val log = ControlAuditLog(dir, now = { 1_000_000_000L })
        log.append(entry(kind = ControlAuditLog.Kind.REQUEST))
        log.append(entry(kind = ControlAuditLog.Kind.GRANT))
        log.append(entry(kind = ControlAuditLog.Kind.DENY, errorCode = "denied"))

        val counters = log.counters()
        assertEquals(1L, counters[ControlAuditLog.Kind.REQUEST])
        assertEquals(1L, counters[ControlAuditLog.Kind.GRANT])
        assertEquals(1L, counters[ControlAuditLog.Kind.DENY])
        assertEquals(3, log.snapshot().size)
        assertTrue(log.fileSize() > 0)
    }

    @Test
    fun `records older than retention are pruned`() {
        val now = 1_000_000_000L
        val log = ControlAuditLog(dir, now = { now }, retentionMs = 1_000L)
        log.append(entry(timestampMs = now - 5_000L))
        log.append(entry(timestampMs = now - 100L))
        log.prune()

        val kept = log.snapshot()
        assertEquals(1, kept.size)
        assertEquals(now - 100L, kept.first().timestampMs)
    }

    @Test
    fun `file stays under max bytes and keeps newest entries`() {
        val now = 1_000_000_000L
        val log = ControlAuditLog(dir, now = { now }, maxBytes = 220L)
        repeat(8) { index ->
            log.append(entry(timestampMs = now + index))
        }
        assertTrue("size=${log.fileSize()}", log.fileSize() <= 220L)
        val kept = log.snapshot()
        assertTrue(kept.isNotEmpty())
        assertEquals(now + 7, kept.last().timestampMs)
    }

    @Test
    fun `ip port and chinese reason are stripped from export`() {
        val log = ControlAuditLog(dir, now = { 1_000_000_000L })
        log.append(
            entry(
                sessionId = "192.168.1.10:5555",
                reason = "user stop/恶意",
                errorCode = "denied",
            ),
        )
        val line = log.exportLines().single()
        assertFalse(line.contains("."))
        assertFalse(line.contains(":"))
        assertFalse(line.contains("/"))
        assertFalse(line.contains("恶意"))
        assertTrue(line.contains("1921681105555"))
    }

    @Test
    fun `invalid direction or error code is dropped`() {
        val log = ControlAuditLog(dir, now = { 1_000_000_000L })
        log.append(entry(direction = "left"))
        log.append(entry(errorCode = "not_a_code"))
        assertEquals(0, log.snapshot().size)
    }

    @Test
    fun `export has fixed columns without coordinates`() {
        val log = ControlAuditLog(dir, now = { 1_000_000_000L })
        log.append(entry(kind = ControlAuditLog.Kind.INPUT_REJECTED, errorCode = "injection_failed"))
        val columns = log.exportLines().single().split('\t')
        assertEquals(7, columns.size)
        assertEquals("input_rejected", columns[3])
        assertEquals("injection_failed", columns[6])
    }

    @Test
    fun `missing audit dir is created on append`() {
        val nested = File(dir, "deep/child")
        assertFalse(nested.exists())
        val log = ControlAuditLog(nested, now = { 1_000_000_000L })
        log.append(entry())
        assertTrue(nested.isDirectory)
        assertEquals(1, log.snapshot().size)
    }

    @Test
    fun `unwritable audit dir never throws to caller`() {
        // 目录位置被一个同名普通文件占住：createDirectory 必然失败，append 必须静默丢弃。
        val blocker = File(dir, "blocked")
        blocker.writeText("not a dir")
        val log = ControlAuditLog(File(blocker, "child"), now = { 1_000_000_000L })
        log.append(entry())
        assertEquals(0, log.snapshot().size)
    }

    @Test
    fun `write failure is reported through the callback instead of staying silent`() {
        val blocker = File(dir, "blocked2")
        blocker.writeText("not a dir")
        val stages = mutableListOf<String>()
        val log = ControlAuditLog(
            File(blocker, "child"),
            now = { 1_000_000_000L },
            onFailure = { stage, _ -> stages += stage },
        )
        log.append(entry())
        assertTrue("写盘失败必须上报，实际 $stages", stages.contains("append"))
        assertEquals(1L, log.failureCount())
    }

    @Test
    fun `leftover backup is recovered when the main file is gone`() {
        // 模拟「改名到一半被进程杀掉」：目标文件缺失，只剩 .bak。
        File(dir, ControlAuditLog.BACKUP_NAME)
            .writeText("1000000000\tsess-0123456789abcdef\ta2p\trequest\t1\tuser\t\n", Charsets.UTF_8)
        assertFalse(File(dir, ControlAuditLog.FILE_NAME).exists())

        val log = ControlAuditLog(dir, now = { 1_000_000_000L })
        assertEquals("备份必须还原成正式审计文件", 1, log.snapshot().size)
        assertFalse(File(dir, ControlAuditLog.BACKUP_NAME).exists())

        log.append(entry(kind = ControlAuditLog.Kind.GRANT))
        assertEquals(2, log.snapshot().size)
    }
}
