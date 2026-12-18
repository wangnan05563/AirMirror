package io.github.wangnan05563.airmirror.pc

import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun `indicator defaults to top center and clamps drag to work area`() {
        val bounds = Rectangle(0, 0, 1920, 1040)
        val default = PcIndicatorGeometry.defaultPosition(bounds, 240, 44, 8)
        assertEquals(Point(840, 8), default)

        assertEquals(Point(0, 0), PcIndicatorGeometry.clamp(-300, -300, 240, 44, bounds))
        assertEquals(Point(1680, 996), PcIndicatorGeometry.clamp(5000, 5000, 240, 44, bounds))
    }

    @Test
    fun `compact bar uses one line and icon only stop`() {
        SwingUtilities.invokeAndWait {
            val stop = createIndicatorStopButton()
            val bar = PcIndicatorBar(stop)
            bar.setDeviceName("王工的 Pixel 7 Pro")

            assertEquals("手机正在控制本机", bar.textForTest())
            assertEquals("", stop.text)
            assertEquals("停止控制", stop.accessibleContext.accessibleName)
            assertEquals("停止控制", stop.toolTipText)
            assertNotNull("停止按钮缺图标", stop.icon)
            assertEquals(PcTheme.scale(48), stop.preferredSize.width)
            assertEquals(PcTheme.scale(48), stop.preferredSize.height)
            assertTrue(bar.descriptionForTest().contains("王工的 Pixel 7 Pro"))
            assertTrue(
                bar.accessibleContext.accessibleName?.toString().orEmpty().contains("王工的 Pixel 7 Pro"),
            )
        }
    }

    @Test
    fun `indicator is always on top and shows target device`() {
        Assume.assumeFalse(GraphicsEnvironment.isHeadless())
        var text = ""
        var description = ""
        SwingUtilities.invokeAndWait {
            val indicator = PcControlIndicator()
            indicator.showFor("王工的 Pixel")
            text = indicator.textForTest()
            description = indicator.descriptionForTest()
            assertTrue(indicator.isAlwaysOnTop)
            assertEquals("", indicator.stopButton.text)
            assertEquals("停止控制", indicator.stopButton.accessibleContext.accessibleName)
            assertTrue(indicator.isShowingControl())
            indicator.hideIndicator()
            assertFalse(indicator.isShowingControl())
        }
        assertEquals("手机正在控制本机", text)
        assertTrue(description.contains("王工的 Pixel"))
    }
}
