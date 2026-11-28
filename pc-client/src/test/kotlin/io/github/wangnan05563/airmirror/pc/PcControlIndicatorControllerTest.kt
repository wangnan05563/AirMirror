package io.github.wangnan05563.airmirror.pc

import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class PcControlIndicatorControllerTest {

    private class FakeSink : PcControlIndicatorSink {
        var shownName: String? = null
        var hidden = false
        override fun showFor(deviceName: String) { shownName = deviceName }
        override fun hideIndicator() { hidden = true }
    }

    @Test
    fun `show exposes request and stop releases synchronously`() {
        val sink = FakeSink()
        var releases = 0
        var stops = 0
        val controller = PcControlIndicatorController(
            indicator = sink,
            stopSession = { stops++; true },
            releaseAll = { releases++ },
        )

        controller.show("req-1", "王工的 Pixel")
        assertEquals("req-1", controller.activeFor())
        assertTrue(controller.isActive())
        assertEquals("王工的 Pixel", sink.shownName)

        val latency = controller.stop("disconnect")
        assertEquals(1, stops)
        assertEquals(1, releases)
        assertTrue("1 秒内必须释放", latency <= 1000L)
        assertFalse(controller.isActive())
        assertTrue(sink.hidden)
    }

    @Test
    fun `release still happens when session stop throws`() {
        val sink = FakeSink()
        var releases = 0
        val controller = PcControlIndicatorController(
            indicator = sink,
            stopSession = { error("session already gone") },
            releaseAll = { releases++ },
        )
        controller.show("req-2", "客厅电脑")

        controller.stop("error")
        assertEquals(1, releases)
        assertTrue(sink.hidden)
    }

    @Test
    fun `lock or background stop uses same path and stays idempotent`() {
        val sink = FakeSink()
        var releases = 0
        val controller = PcControlIndicatorController(
            indicator = sink,
            releaseAll = { releases++ },
        )
        controller.show("req-3", "书房电脑")
        controller.stop("lock")
        controller.stop("background")
        assertEquals("重复停止每次都必须释放，确保无卡键", 2, releases)
        assertTrue(sink.hidden)
    }

    @Test
    fun `active seconds uses monotonic clock`() {
        var now = 0L
        val controller = PcControlIndicatorController(nowMs = { now })
        controller.show("req-4", "设备")
        now = 5_000L
        assertEquals(5L, controller.activeSeconds())
        controller.stop("user")
        assertEquals(0L, controller.activeSeconds())
        assertEquals(0L, controller.lastStopLatency())
    }

    @Test
    fun `indicator is always on top and shows target device`() {
        Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        var text = ""
        SwingUtilities.invokeAndWait {
            val indicator = PcControlIndicator()
            indicator.showFor("王工的 Pixel")
            text = indicator.textForTest()
            assertTrue(indicator.isAlwaysOnTop)
            assertEquals("停止控制", indicator.stopButton.text)
            assertTrue(indicator.isShowingControl())
            indicator.hideIndicator()
            assertFalse(indicator.isShowingControl())
        }
        assertTrue(text.contains("王工的 Pixel"))
    }
}
