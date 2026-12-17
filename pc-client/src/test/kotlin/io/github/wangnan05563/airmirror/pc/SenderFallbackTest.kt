package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06889：回退文案必须携带调用方给的真实原因。
 *
 * 这里锁的是「不再自相矛盾」这件事本身 —— 旧实现无论哪条路径进来都写「未找到 FFmpeg」，
 * 于是同一份日志既说「FFmpeg 原生采集：...ffmpeg.exe」又说没找到它。
 */
class SenderFallbackTest {

    @Test
    fun `每条回退路径都有独立原因码`() {
        val reasons = listOf(
            SenderFallback.NO_FFMPEG,
            SenderFallback.NO_FIRST_FRAME,
            SenderFallback.CAPTURE_STALLED,
            SenderFallback.CAPTURE_EXITED,
            SenderFallback.INVALID_CONFIG,
        )
        assertEquals("五个原因码互不相同", reasons.size, reasons.distinct().size)
        assertTrue(reasons.none { it.isBlank() })
    }

    @Test
    fun `回退文案带原因且不再断言未找到FFmpeg`() {
        val text = SenderFallback.legacyText(SenderFallback.NO_FIRST_FRAME, 1920, 1080, 60)
        assertTrue(text, text.contains("原因=no-first-frame"))
        assertTrue(text, text.contains("1920x1080@60"))
        assertTrue(text, text.contains("JCodec"))
        assertFalse("FFmpeg 在跑时不得说没找到它", text.contains("未找到 FFmpeg"))
    }

    @Test
    fun `真正没找到FFmpeg的路径仍然写明原因`() {
        val text = SenderFallback.legacyText(SenderFallback.NO_FFMPEG, 1280, 720, 30)
        assertTrue(text, text.contains("原因=no-ffmpeg"))
        assertNotEquals("原因不同文案必须不同", SenderFallback.NO_FIRST_FRAME, SenderFallback.NO_FFMPEG)
    }

    @Test
    fun `档位对照行同时给出请求与生效并标注是否夹住`() {
        val reqGear = SenderFallback.Gear(1920, 1080, 60, 12000)
        val effGear = SenderFallback.Gear(1280, 720, 30, 6000)
        val capped = SenderFallback.gearText(reqGear, effGear, 2L, source = "接收端上限")
        assertTrue(capped, capped.contains("请求 1920x1080@60 12000kbps"))
        assertTrue(capped, capped.contains("生效 1280x720@30 6000kbps"))
        assertTrue(capped, capped.contains("已夹住"))
        assertTrue(capped, capped.contains("上限代次 2"))
        assertTrue("T06908：必须说清被谁压下来", capped.contains("压制方=接收端上限"))

        val sameGear = SenderFallback.Gear(1280, 720, 30, 6000)
        val uncapped = SenderFallback.gearText(sameGear, sameGear, 0L)
        assertTrue(uncapped, uncapped.contains("未夹住"))
        assertTrue(uncapped, uncapped.contains("压制方=无"))
    }

    @Test
    fun `机器可读档位信号带压制方且无压制时为none`() {
        val reqGear = SenderFallback.Gear(1920, 1080, 60, 12000)
        val effGear = SenderFallback.Gear(1280, 720, 30, 6000)
        val capped = SenderFallback.gearSignal(reqGear, effGear, "receiver")
        assertTrue(capped, capped.contains("req=1920x1080@60"))
        assertTrue(capped, capped.contains("eff=1280x720@30"))
        assertTrue(capped, capped.contains("by=receiver"))

        val sameGear = SenderFallback.Gear(1280, 720, 30, 6000)
        val uncapped = SenderFallback.gearSignal(sameGear, sameGear, "none")
        assertTrue(uncapped, uncapped.contains("by=none"))
    }

    @Test
    fun `接收端抬高码率时不得说成夹住`() {
        // 实测现场：请求 6000kbps，接收端下发 12000kbps，宽高帧率未变。
        val raised = SenderFallback.gearText(
            SenderFallback.Gear(1280, 720, 30, 6000),
            SenderFallback.Gear(1280, 720, 30, 12000),
            1L,
        )
        assertTrue(raised, raised.contains("被上调"))
        assertFalse("码率被抬高不是夹住", raised.contains("已夹住"))
    }
}
