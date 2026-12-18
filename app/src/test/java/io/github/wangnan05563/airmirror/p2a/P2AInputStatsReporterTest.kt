package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AInputStatsReporterTest {

    private val sent = ArrayList<ByteArray>()
    private var nowNs = 0L

    private fun reporter() = P2AInputStatsReporter(
        send = { payload -> sent += payload; true },
        nowNs = { nowNs },
    )

    private fun decode(index: Int = sent.lastIndex) = ControlPacketCodec.decode(sent[index])!!

    @Test
    fun `accepted intermediate events report injected one with zero latency`() {
        val reporter = reporter()
        assertTrue(reporter.reportAccepted("req-0123456789abcdef", 7L))
        val packet = decode()
        assertEquals(ControlPacketCodec.OP_STATS, packet.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals("req-0123456789abcdef", packet.requestId)
        assertEquals(7L, packet.seq)
        assertEquals(1L, packet.injected)
        assertEquals(0L, packet.latencyMs)
        assertEquals(0L, packet.dropped)
    }

    @Test
    fun `path completion reports measured latency and success or failure increments dropped`() {
        val reporter = reporter()
        val started = 1_000_000_000L
        nowNs = started + 84_000_000L
        assertTrue(reporter.reportPath("req-0123456789abcdef", 8L, started, success = true))
        val ok = decode()
        assertEquals(1L, ok.injected)
        assertEquals(84L, ok.latencyMs)
        assertEquals(0L, ok.dropped)

        nowNs = started + 400_000_000L
        assertTrue(reporter.reportGlobal("req-0123456789abcdef", 9L, started, success = false))
        val failed = decode()
        assertEquals(0L, failed.injected)
        assertEquals(400L, failed.latencyMs)
        assertEquals(1L, failed.dropped)
        assertEquals(1L, reporter.counters().dropped)
    }

    @Test
    fun `bad payload and bad event counters are carried in subsequent stats`() {
        val reporter = reporter()
        reporter.recordBadPayload()
        reporter.recordBadEvent()
        reporter.recordBadEvent()
        assertTrue(reporter.reportAccepted("req-0123456789abcdef", 10L))
        val packet = decode()
        assertEquals(1L, packet.badPayload)
        assertEquals(2L, packet.badEvent)
        assertEquals(1L, reporter.counters().badPayload)
        assertEquals(2L, reporter.counters().badEvent)
    }

    @Test
    fun `send failure returns false without throwing and rejected input counts dropped`() {
        val failing = P2AInputStatsReporter(send = { false })
        assertFalse(failing.reportAccepted("req-0123456789abcdef", 11L))
        assertFalse(failing.reportRejected("req-0123456789abcdef", 12L))
        assertEquals(1L, failing.counters().dropped)
    }
}