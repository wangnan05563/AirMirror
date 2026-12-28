package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AVideoDecoder
import io.github.wangnan05563.airmirror.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
        val clock = AtomicLong(0)
        val frames = CopyOnWriteArrayList<BufferedImage>()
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
            nowNs = { clock.addAndGet(50_000_000L) },
        )
        try {
            pipeline.acceptFrame(byteArrayOf(1, 2, 3), ByteArray(0), Protocol.Flags.CONFIG)
            pipeline.applyQuality(StreamQuality(width = 640, height = 360, fps = 10))
            repeat(5) { index ->
                // CONFIG 重建解码器后第一帧必须带 KEY_FRAME 位才能进入解码器
                val flags = if (index == 0) Protocol.Flags.KEY_FRAME else 0
                pipeline.acceptFrame(null, byteArrayOf(1), flags)
                // 等这一帧被解码器消费，避免测试瞬时突发打满容量 4 的队列（真实流每帧间隔 33~100ms）
                val deadline = System.currentTimeMillis() + 2_000
                while (decoder.calls.get() < index + 1 && System.currentTimeMillis() < deadline) Thread.sleep(2)
            }
            assertTrue("expected 3 throttled frames rendered", latch.await(3, TimeUnit.SECONDS))
            assertEquals("fps 节流只能丢渲染，解码器必须吃掉全部 5 帧以保持参考链完整", 5, decoder.calls.get())
            assertEquals(2L, pipeline.droppedByPolicy.get())
            val first = frames.first()
            assertTrue("decoded frame should be scaled to <=640x360, got=${first.width}x${first.height}",
                first.width <= 640 && first.height <= 360)
            assertEquals(640, first.width)
            assertEquals(360, first.height)

            pipeline.applyQuality(StreamQuality(0, 0, 0, decodeEnabled = false))
            val beforeDrop = pipeline.droppedByPolicy.get()
            repeat(3) {
                clock.addAndGet(200_000_000L)
                pipeline.acceptFrame(null, byteArrayOf(2), 0)
            }
            assertEquals(beforeDrop + 3, pipeline.droppedByPolicy.get())
        } finally {
            pipeline.close()
        }
    }

    @Test
    fun pipeline_waitsForKeyFrameAfterConfigAndResumeAndRequestsSync() {
        val clock = AtomicLong(0)
        val requests = AtomicInteger()
        val decoded = CountDownLatch(2)
        val decoder = FixedImageDecoder()
        val pipeline = TerminalVideoPipeline(
            onFrame = { image -> if (image != null) decoded.countDown() },
            decoderFactory = { decoder },
            nowNs = { clock.addAndGet(1_000_000_000L) },
            onRequestKeyFrame = { requests.incrementAndGet() },
        )
        try {
            pipeline.acceptFrame(byteArrayOf(1, 2, 3), ByteArray(0), Protocol.Flags.CONFIG)
            assertEquals("CONFIG 重建解码器后应向发送端请求关键帧", 1, requests.get())
            pipeline.acceptFrame(null, byteArrayOf(9), 0)
            Thread.sleep(150)
            assertEquals("关键帧到达前的 P 帧不应进入解码器", 0, decoder.calls.get())
            assertTrue(pipeline.droppedByPolicy.get() >= 1)

            pipeline.acceptFrame(null, byteArrayOf(1), Protocol.Flags.KEY_FRAME)
            val firstDeadline = System.currentTimeMillis() + 2_000
            while (decoder.calls.get() < 1 && System.currentTimeMillis() < firstDeadline) Thread.sleep(5)
            assertEquals(1, decoder.calls.get())

            // 暂停后恢复：重新对齐关键帧，并再次下发 sync_request
            pipeline.applyQuality(StreamQuality(0, 0, 0, decodeEnabled = false))
            pipeline.applyQuality(StreamQuality(640, 360, 30))
            assertEquals("恢复解码应再次请求关键帧", 2, requests.get())
            val droppedBefore = pipeline.droppedByPolicy.get()
            pipeline.acceptFrame(null, byteArrayOf(2), 0)
            Thread.sleep(150)
            assertEquals("恢复后的 P 帧在关键帧之前必须丢弃", droppedBefore + 1, pipeline.droppedByPolicy.get())
            assertEquals(1, decoder.calls.get())

            pipeline.acceptFrame(null, byteArrayOf(3), Protocol.Flags.KEY_FRAME)
            assertTrue("关键帧应恢复解码渲染", decoded.await(2, TimeUnit.SECONDS))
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

        // 计划未变化时重复 refresh 不应再次触发回调（避免每次池事件/点击都重发 ceiling）
        val before = observed.size
        view.refresh()
        view.refresh()
        assertEquals("相同的画质计划不应重复回调", before, observed.size)
    }
}