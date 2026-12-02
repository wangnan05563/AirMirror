package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Test

class SenderStatsTest {

    @Test
    fun ffmpegStatsDoNotPretendZeroEncodeTime() {
        val stats = SenderEngine.Stats(
            frames = 120,
            bytes = 1024,
            encodeMs = -1,
            fps = 59.9,
            backend = SenderEngine.Backend.FFMPEG,
            limitGeneration = 2,
        )
        assertEquals("backend=ffmpeg gen=2 encode=n/a", stats.label())
    }

    @Test
    fun jcodecStatsKeepMeasuredEncodeTimeAndBackend() {
        val stats = SenderEngine.Stats(
            frames = 30,
            bytes = 512,
            encodeMs = 850,
            fps = 5.0,
            backend = SenderEngine.Backend.JCODEC,
            limitGeneration = 0,
        )
        assertEquals("backend=jcodec gen=0 encode=850ms", stats.label())
    }
}
