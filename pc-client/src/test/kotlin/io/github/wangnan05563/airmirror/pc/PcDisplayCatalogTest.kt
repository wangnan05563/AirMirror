package io.github.wangnan05563.airmirror.pc

import java.awt.Rectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T08575：显示器选择与 GDI 裁剪参数。 */
class PcDisplayCatalogTest {

    private val displays = listOf(
        PcDisplayCatalog.Display(0, Rectangle(0, 0, 1920, 1080), true),
        PcDisplayCatalog.Display(1, Rectangle(1920, 0, 2560, 1440), false),
    )

    @Test
    fun `pick returns the matching display`() {
        assertEquals(1, PcDisplayCatalog.pick(displays, 1)?.index)
        assertEquals(2560, PcDisplayCatalog.pick(displays, 1)?.bounds?.width)
    }

    @Test
    fun `pick rejects negative and out of range indexes`() {
        assertNull(PcDisplayCatalog.pick(displays, -1))
        assertNull(PcDisplayCatalog.pick(displays, 2))
    }

    @Test
    fun `gdi crop args only exist for a concrete display`() {
        assertEquals(emptyList<String>(), FfmpegCaptureEncoder.gdiCropArgs(-1, null))
        assertEquals(emptyList<String>(), FfmpegCaptureEncoder.gdiCropArgs(1, null))
        assertEquals(
            listOf("-offset_x", "1920", "-offset_y", "0", "-video_size", "2560x1440"),
            FfmpegCaptureEncoder.gdiCropArgs(1, Rectangle(1920, 0, 2560, 1440)),
        )
    }
}
