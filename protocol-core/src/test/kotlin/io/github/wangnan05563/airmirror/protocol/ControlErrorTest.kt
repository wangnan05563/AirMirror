package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlErrorTest {

    @Test
    fun `all error codes have unique wire values and complete copy`() {
        val codes = ControlErrorCode.entries
        // T08577 新增文本/剪贴板 5 个错误码后共 26 个；T08698 补 send_failed 后共 27 个。
        assertEquals(27, codes.size)
        assertEquals(codes.size, codes.map { it.wire }.toSet().size)
        codes.forEach {
            assertTrue(it.wire.isNotBlank())
            val copy = ControlErrorCatalog.copyOf(it)
            assertTrue("原因不能为空: ${it.wire}", copy.reason.isNotBlank())
            assertTrue("主操作不能为空: ${it.wire}", copy.action.isNotBlank())
            assertTrue("兜底不能为空: ${it.wire}", copy.fallback.isNotBlank())
        }
    }

    @Test
    fun `unknown wire falls back to unknown copy`() {
        assertEquals(ControlErrorCode.UNKNOWN, ControlErrorCode.fromWire("made_up"))
        assertEquals(ControlErrorCode.UNKNOWN, ControlErrorCode.fromWire(null))
        val copy = ControlErrorCatalog.copyOf("made_up")
        assertTrue(copy.action.isNotBlank())
        assertEquals("被控端未允许控制", ControlErrorCatalog.copyOf("control_disabled").reason)
    }

    @Test
    fun `counters and p95 are computed locally`() {
        val diagnostics = ControlDiagnostics()
        repeat(100) {
            diagnostics.injection(it.toLong())
            diagnostics.request()
            diagnostics.grant()
        }
        repeat(3) { diagnostics.denial() }
        repeat(2) { diagnostics.failure(ControlErrorCode.INJECTION_FAILED, "inject", 1_000L) }
        diagnostics.stuckKeyRelease()

        val counters = diagnostics.counters()
        assertEquals(100L, counters.requests)
        assertEquals(100L, counters.grants)
        assertEquals(3L, counters.denials)
        assertEquals(100L, counters.injections)
        assertEquals(2L, counters.failures)
        assertEquals("100 个样本的 P95 为升序第 95 个（下标 94）", 94L, counters.p95InjectionLatencyMs)
        assertEquals(1L, counters.stuckKeyReleases)
    }

    @Test
    fun `recent events keep only last twenty and export is redacted`() {
        val diagnostics = ControlDiagnostics()
        repeat(25) {
            diagnostics.failure(
                code = if (it % 2 == 0) ControlErrorCode.DESKTOP_LOCKED else ControlErrorCode.BAD_PAYLOAD,
                phase = "phase-$it",
                timestampMs = it.toLong(),
            )
        }
        val recent = diagnostics.recentEvents()
        assertEquals(20, recent.size)
        assertEquals("phase-5", recent.first().phase)
        assertEquals("phase-24", recent.last().phase)

        val lines = diagnostics.exportLines()
        assertEquals(20, lines.size)
        lines.forEach { line ->
            assertEquals(4, line.split('\t').size)
            assertFalse(line.contains("requestId"))
            assertFalse(line.contains("device"))
            assertFalse(line.contains("x="))
        }
    }
}
