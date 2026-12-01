package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * 采集档帧率夹取（T06819）：只验证「夹到哪、报不报」，不起 ffmpeg。
 *
 * 建实例不会拉起子进程——命令行要到 start() 才构造，所以这里用不存在的 ffmpeg 路径也安全。
 * 采集源尺寸一律显式传入，避免测试依赖本机显示器。
 */
class CaptureFpsCeilingTest {

    private fun encoder(width: Int, height: Int, fps: Int, errors: MutableList<String>) = FfmpegCaptureEncoder(
        ffmpeg = File("ffmpeg-not-used"),
        width = width,
        height = height,
        fps = fps,
        initialMode = FfmpegCaptureEncoder.CaptureMode.AUTO,
        wgcHelper = null,
        onFrame = { _, _ -> },
        onError = { errors.add(it) },
    )

    private val gdi = FfmpegCaptureEncoder.CaptureMode.GDIGRAB
    private val winGdi = FfmpegCaptureEncoder.CaptureMode.WINDOW_GDIGRAB
    private val ddagrab = FfmpegCaptureEncoder.CaptureMode.DDAGRAB

    @Test
    fun `full HD desktop gdi capture is capped instead of duplicating frames`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 60, errors)
        assertEquals(60, enc.currentFps())
        enc.applyCaptureCeiling(gdi, 1920, 1080)
        assertEquals(15, enc.currentFps())
        assertEquals(1, errors.size)
        assertEquals(true, errors[0].contains("15fps") && errors[0].contains("请求 60fps"))
    }

    /**
     * 实测发生的那一轮：桌面 1920x1080、编码输出只有 1280x720，gdi 仍被钉在 15fps。
     * 判据若看输出尺寸就会漏掉这个唯一有数据的场景。
     */
    @Test
    fun `scaling the output down does not dodge the desktop capture ceiling`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1280, 720, 30, errors)
        enc.applyCaptureCeiling(gdi, 1920, 1080)
        assertEquals(15, enc.currentFps())
        assertEquals(1, errors.size)
        assertEquals(true, errors[0].contains("1920x1080"))
    }

    @Test
    fun `ddagrab keeps the requested frame rate even on a full HD desktop`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 60, errors)
        enc.applyCaptureCeiling(ddagrab, 1920, 1080)
        assertEquals(60, enc.currentFps())
        assertEquals(0, errors.size)
    }

    @Test
    fun `a request already inside the ceiling is left alone and stays quiet`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 15, errors)
        enc.applyCaptureCeiling(gdi, 1920, 1080)
        assertEquals(15, enc.currentFps())
        assertEquals(0, errors.size)
    }

    /** 低于全 HD 的采集源没有实测依据，不夹也不提示。 */
    @Test
    fun `below full HD capture source there is no measured basis so the request is kept`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1280, 720, 60, errors)
        enc.applyCaptureCeiling(gdi, 1280, 720)
        assertEquals(60, enc.currentFps())
        assertEquals(0, errors.size)
    }

    /** 窗口档抓的是客户区，按目标尺寸估；全 HD 才夹。 */
    @Test
    fun `window gdi caps at full HD source scale only`() {
        val errors = mutableListOf<String>()
        val big = encoder(1920, 1080, 30, errors)
        big.applyCaptureCeiling(winGdi, 1920, 1080)
        assertEquals(15, big.currentFps())

        val small = encoder(1280, 720, 30, errors)
        small.applyCaptureCeiling(winGdi, 1280, 720)
        assertEquals(30, small.currentFps())
        assertEquals(1, errors.size)
    }

    @Test
    fun `repeated fallback does not repeat the notice`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 30, errors)
        enc.applyCaptureCeiling(winGdi, 1920, 1080)
        enc.applyCaptureCeiling(gdi, 1920, 1080)
        assertEquals(15, enc.currentFps())
        assertEquals(1, errors.size)
    }
}
