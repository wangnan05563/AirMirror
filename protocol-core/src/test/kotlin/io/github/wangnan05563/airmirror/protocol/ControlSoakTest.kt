package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06624 事件量 soak：以 60Hz × 30 分钟 = 108,000 帧 P2A input 作为载荷，
 * 在 JVM 侧连续编码/解码，验证编解码无异常、字段不漂移，并记录耗时与堆增量。
 *
 * 这是加速事件量测试，不等价于真实 30 分钟 Android/PC 挂机；当前验证边界见
 * docs/validation/AirMirror-验证状态-20261129.md。
 */
class ControlSoakTest {

    private val requestId = "req06624soak0001"

    @Test
    fun p2aInputSixtyHzThirtyMinutesRoundTrips() {
        val frames = 60 * 60 * 30
        val warmup = 10_000

        repeat(warmup) { seq -> roundTrip(seq.toLong()) }

        val before = usedHeapBytes()
        val started = System.nanoTime()
        repeat(frames) { index -> roundTrip(index.toLong()) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        val heapDelta = usedHeapBytes() - before

        println("T06624 soak frames=$frames elapsedMs=$elapsedMs heapDeltaBytes=$heapDelta")
        assertTrue("soak 耗时异常：${elapsedMs}ms", elapsedMs in 0..30_000)
        assertTrue("soak 堆增量异常：${heapDelta}B", heapDelta <= 10L * 1024 * 1024)
    }

    @Test
    fun soakFramePreservesSequenceAndCoordinates() {
        val seq = 107_999L
        val packet = decode(seq)
        assertEquals(seq, packet.seq)
        assertEquals(ControlPacketCodec.InputKind.DRAG, packet.kind)
        assertEquals(ControlPacketCodec.InputAction.MOVE, packet.action)
        assertEquals(0.35, packet.x ?: -1.0, 0.0001)
        assertEquals(0.55, packet.y ?: -1.0, 0.0001)
    }

    private fun roundTrip(seq: Long) {
        val packet = decode(seq)
        val encoded = packet.encode()
        val decoded = ControlPacketCodec.decode(encoded) ?: error("frame $seq dropped")
        assertEquals(seq, decoded.seq)
        assertEquals(ControlPacketCodec.Direction.P2A, decoded.direction)
    }

    private fun decode(seq: Long): ControlPacketCodec.Packet {
        val payload = "op=input&direction=p2a&requestId=$requestId&seq=$seq" +
            "&kind=drag&action=move&x=0.35&y=0.55&pid=1"
        return ControlPacketCodec.decode(payload.toByteArray()) ?: error("frame $seq missing")
    }

    private fun usedHeapBytes(): Long {
        repeat(3) {
            System.gc()
            Thread.sleep(50)
        }
        val runtime = Runtime.getRuntime()
        return runtime.totalMemory() - runtime.freeMemory()
    }
}
