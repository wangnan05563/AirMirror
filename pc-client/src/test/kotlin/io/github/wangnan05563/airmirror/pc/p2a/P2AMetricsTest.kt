package io.github.wangnan05563.airmirror.pc.p2a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class P2AMetricsTest {

    @Test
    fun `p95 picks the ninety fifth sample of a sorted window`() {
        assertEquals(0L, P2AMetrics.percentile(emptyList(), 0.95))
        assertEquals(7L, P2AMetrics.percentile(listOf(7L), 0.95))
        val values = (1L..100L).toList()
        assertEquals(95L, P2AMetrics.percentile(values, 0.95))
        assertEquals(99L, P2AMetrics.percentile(values, 0.99))
    }

    @Test
    fun `latency window keeps only the newest samples`() {
        val m = P2AMetrics(capacity = 3)
        m.recordInputLatency(10)
        m.recordInputLatency(20)
        m.recordInputLatency(30)
        m.recordInputLatency(40)
        assertEquals(3, m.inputCount())
        assertEquals(40L, m.inputMaxMs())
        assertEquals(40L, m.inputP95Ms())
    }

    @Test
    fun `cpu percent is process cpu delta over wall time`() {
        var now = 0L
        var cpu = 0L
        val m = P2AMetrics(nowNs = { now }, cpuNs = { cpu })
        m.start()
        now = 1_000_000_000L
        cpu = 10_000_000L // 10ms CPU / 1s 墙钟 = 1%
        assertEquals(1.0, m.sampleCpuPercent(), 0.001)
    }

    @Test
    fun `snapshot derives video drop and writes readable json`() {
        val m = P2AMetrics(nowNs = { 5_000_000L }, cpuNs = { 0L })
        m.start()
        val snap = m.snapshot(
            received = 100,
            decoded = 96,
            decodeFail = 1,
            gapMaxMs = 40,
            warmupFail = 2,
            state = "active",
            peer = "Pixel \"7\"",
        )
        assertEquals(2L, snap.videoDrop)

        val dir = Files.createTempDirectory("p2a-metrics").toFile()
        try {
            val file = File(dir, "metrics.json")
            m.writeJson(file, snap)
            val text = file.readText()
            assertTrue(text.contains("\"videoDrop\":2"))
            assertTrue(text.contains("\"p2aState\":\"active\""))
            assertTrue(text.contains("Pixel \\\"7\\\""))
        } finally {
            dir.deleteRecursively()
        }
    }
}
