package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * 采集档帧率夹取（T06819）：只验证「夹到哪、报不报」，不起 ffmpeg。
 *
 * 建实例不会拉起子进程——命令行要到 start() 才构造，所以这里用不存在的 ffmpeg 路径也安全。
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

    @Test
    fun `full HD gdi capture is capped to the measured ceiling instead of duplicating frames`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 60, errors)
        assertEquals(60, enc.currentFps())
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.GDIGRAB)
        assertEquals(15, enc.currentFps())
        assertEquals(1, errors.size)
        assertEquals(true, errors[0].contains("15fps") && errors[0].contains("请求 60fps"))
    }

    @Test
    fun `ddagrab keeps the requested frame rate`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 60, errors)
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.DDAGRAB)
        assertEquals(60, enc.currentFps())
        assertEquals(0, errors.size)
    }

    @Test
    fun `a request already inside the ceiling is left alone and stays quiet`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1280, 720, 30, errors)
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.GDIGRAB)
        assertEquals(30, enc.currentFps())
        assertEquals(0, errors.size)
    }

    @Test
    fun `below full HD there is no measured basis so the request is kept`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1280, 720, 60, errors)
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.GDIGRAB)
        assertEquals(60, enc.currentFps())
        assertEquals(0, errors.size)
    }

    @Test
    fun `repeated fallback does not repeat the notice`() {
        val errors = mutableListOf<String>()
        val enc = encoder(1920, 1080, 30, errors)
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.WINDOW_GDIGRAB)
        enc.applyCaptureCeiling(FfmpegCaptureEncoder.CaptureMode.GDIGRAB)
        assertEquals(15, enc.currentFps())
        assertEquals(1, errors.size)
    }
}
