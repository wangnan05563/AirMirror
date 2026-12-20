package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AVideoDecoder
import io.github.wangnan05563.airmirror.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class TerminalProductionChainTest {

    private class FixedImageDecoder(private val width: Int = 1920, private val height: Int = 1080) : P2AVideoDecoder {
        val calls = AtomicInteger()
        override fun decode(config: ByteArray?, payload: ByteArray): BufferedImage {
            calls.incrementAndGet()
            return BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        }

        override fun close() = Unit
    }

    @Test
    fun pipeline_appliesQualityToFpsScaleAndPauseDecode() {
        var now = 0L
        val frames = java.util.concurrent.CopyOnWriteArrayList<BufferedImage>()
        val latch = CountDownLatch(3)
        val decoder = FixedImageDecoder()
        val pipeline = TerminalVideoPipeline(
            onFrame = { image ->
                if (image != null) {
                    frames += image
                    latch.countDown()
                }
            },
            decoderFactory = { decoder },
            nowNs = { now },
        )
        try {
            pipeline.acceptFrame(byteArrayOf(1, 2, 3), ByteArray(0), Protocol.Flags.CONFIG)
            pipeline.applyQuality(StreamQuality(width = 640, height = 360, fps = 10))
            repeat(5) {
                now += 50_000_000L
                pipeline.acceptFrame(null, byteArrayOf(1), 0)
            }
            assertTrue("expected 3 throttled frames decoded", latch.await(3, TimeUnit.SECONDS))
            assertEquals(2L, pipeline.droppedByPolicy.get())
            val first = frames.first()
            assertTrue("decoded frame should be scaled to <=640x360, got=${first.width}x${first.height}",
                first.width <= 640 && first.height <= 360)
            assertEquals(640, first.width)
            assertEquals(360, first.height)

            pipeline.applyQuality(StreamQuality(0, 0, 0, decodeEnabled = false))
            val beforeDrop = pipeline.droppedByPolicy.get()
            repeat(3) {
                now += 200_000_000L
                pipeline.acceptFrame(null, byteArrayOf(2), 0)
            }
            assertEquals(beforeDrop + 3, pipeline.droppedByPolicy.get())
        } finally {
            pipeline.close()
        }
    }

    @Test
    fun qualityPlanDrivesBitrateCeilingPayload() {
        val flowSlave = QualityPolicy.resolve(
            TileQualityRole.SLAVE,
            QualityProfileConfig(priority = QualityPriority.FLOW),
        )
        assertEquals(StreamQuality(640, 360, 10), flowSlave)
        val payload = TerminalVideoPipeline.ceilingPayload(flowSlave)
        assertNotNull(payload)
        val text = String(payload!!, Charsets.UTF_8)
        assertTrue(text, text.contains("w=640"))
        assertTrue(text, text.contains("h=360"))
        assertTrue(text, text.contains("fps=10"))
        assertTrue(text, text.contains("br=1000"))
        assertTrue(text, text.contains("tier=FLOW10"))
        assertNull(TerminalVideoPipeline.ceilingPayload(StreamQuality(0, 0, 0, decodeEnabled = false)))
    }

    @Test
    fun workspaceQualitySwitchUpdatesPlanAndCallback() {
        val pool = TerminalPoolModel(prefsFile = null)
        listOf("dev-1", "dev-2").forEachIndexed { index, id ->
            pool.add(TerminalDescriptor(deviceId = id, name = "Phone $id", host = "127.0.0.1", port = 5000 + index))
        }
        pool.setLayout(LayoutMode.GRID_2X2)
        val observed = ArrayList<Pair<Map<String, StreamQuality>, QualityPriority>>()
        val view = MultiTerminalWorkspaceView(
            pool = pool,
            onQualityPlanChanged = { plan, priority -> observed += plan to priority },
        )
        assertNotNull(view.qualityPriorityButtons[QualityPriority.QUALITY])
        assertNotNull(view.qualityPriorityButtons[QualityPriority.FLOW])
        assertEquals(QualityPriority.QUALITY, pool.qualityPriority)
        assertEquals(1920, view.lastQualityPlan["dev-1"]?.width)
        assertEquals(854, view.lastQualityPlan["dev-2"]?.width)
        assertEquals(480, view.lastQualityPlan["dev-2"]?.height)
        assertEquals(15, view.lastQualityPlan["dev-2"]?.fps)

        view.qualityPriorityButtons.getValue(QualityPriority.FLOW).doClick()
        assertEquals(QualityPriority.FLOW, pool.qualityPriority)
        assertEquals(1280, view.lastQualityPlan["dev-1"]?.width)
        assertEquals(640, view.lastQualityPlan["dev-2"]?.width)
        assertEquals(360, view.lastQualityPlan["dev-2"]?.height)
        assertEquals(10, view.lastQualityPlan["dev-2"]?.fps)
        assertTrue(observed.any { it.second == QualityPriority.FLOW && it.first["dev-2"]?.width == 640 })
    }
}