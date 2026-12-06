package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T07246/T07247 走查：编码器候选矩阵不能再把 h264_mf 当成兜底。 */
class FfmpegEncoderSelectionTest {

    @Test
    fun `ddagrab prefers qsv then libx264 and never h264_mf`() {
        val candidates = listOf("h264_mf", "h264_qsv", "libx264", "libopenh264")

        assertEquals(
            "h264_qsv",
            FfmpegCaptureEncoder.chooseEncoder(FfmpegCaptureEncoder.CaptureMode.DDAGRAB, candidates),
        )
        assertEquals(
            "libx264",
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.DDAGRAB,
                candidates,
                failed = setOf("h264_qsv"),
            ),
        )
        assertNull(
            "h264_mf 不能作为 ddagrab 的最后兜底",
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.DDAGRAB,
                listOf("h264_mf"),
            ),
        )
    }

    @Test
    fun `software capture prefers libx264 over qsv and mf`() {
        val candidates = listOf("h264_mf", "h264_qsv", "libx264", "libopenh264")

        assertEquals(
            "libx264",
            FfmpegCaptureEncoder.chooseEncoder(FfmpegCaptureEncoder.CaptureMode.GDIGRAB, candidates),
        )
        assertEquals(
            "libopenh264",
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.GDIGRAB,
                candidates,
                failed = setOf("libx264"),
            ),
        )
        assertEquals(
            "h264_qsv",
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.GDIGRAB,
                candidates,
                failed = setOf("libx264", "libopenh264"),
            ),
        )
    }

    @Test
    fun `no safe encoder returns null instead of h264_mf`() {
        assertNull(
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.GDIGRAB,
                listOf("h264_mf"),
            ),
        )
        assertNull(
            FfmpegCaptureEncoder.chooseEncoder(
                FfmpegCaptureEncoder.CaptureMode.DDAGRAB,
                emptyList(),
            ),
        )
    }
}
