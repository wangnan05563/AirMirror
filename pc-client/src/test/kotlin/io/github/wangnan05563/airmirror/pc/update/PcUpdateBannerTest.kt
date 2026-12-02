package io.github.wangnan05563.airmirror.pc.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新条的状态机冒烟。
 *
 * 真正点按钮要人工，但「发现新版本时按钮是不是『立即更新』、暂停后是不是变『继续下载』、
 * 下载中会不会重复点出第二条线程」这些是能被改坏的，锁一下成本很低。
 * JPanel 不依赖窗口，headless 也能跑。
 */
class PcUpdateBannerTest {

    @Test
    fun `available shows update action with size`() {
        val banner = PcUpdateBanner()
        assertFalse("初始不该占位", banner.isVisible)
        banner.showAvailable("v0.1.0-m0.20261202-003", "0.1.0-m0.20261126-001", 35_630_221L)
        assertTrue(banner.isVisible)
        assertTrue(banner.titleText().contains("v0.1.0-m0.20261202-003"))
        assertTrue(banner.titleText().contains("34.0 MB"))
        assertEquals("立即更新", banner.actionText())
        assertTrue(banner.updateEnabled())
        assertFalse("发现新版本时还没进度", banner.progressVisible())
    }

    @Test
    fun `downloading disables the button so no second download starts`() {
        val banner = PcUpdateBanner()
        banner.showAvailable("v1", "0.0.1", 1_000_000L)
        banner.showDownloading(250_000, 1_000_000)
        assertTrue(banner.progressVisible())
        assertEquals(25, banner.progressValue())
        assertFalse(banner.updateEnabled())
        assertEquals("下载中…", banner.actionText())
    }

    @Test
    fun `paused switches to resume and keeps progress`() {
        val banner = PcUpdateBanner()
        banner.showDownloading(500_000, 1_000_000)
        banner.showPaused(500_000, 1_000_000)
        assertEquals("继续下载", banner.actionText())
        assertTrue(banner.updateEnabled())
        assertEquals(50, banner.progressValue())
        assertTrue(banner.titleText().contains("已暂停"))
    }

    @Test
    fun `failed keeps a retry entry`() {
        val banner = PcUpdateBanner()
        banner.showFailed("连不上更新服务")
        assertEquals("重试", banner.actionText())
        assertTrue(banner.updateEnabled())
        assertFalse(banner.progressVisible())
        assertTrue(banner.titleText().contains("连不上更新服务"))
    }

    @Test
    fun `dismiss hides the banner`() {
        var dismissed = false
        val banner = PcUpdateBanner().apply { onDismiss = { dismissed = true } }
        banner.showAvailable("v1", "0.0.1", 1L)
        buttonsIn(banner).first { it.text == "忽略此版本" }.doClick()
        assertFalse(banner.isVisible)
        assertTrue(dismissed)
    }

    private fun buttonsIn(container: java.awt.Container): List<javax.swing.JButton> =
        container.components.flatMap { child ->
            when (child) {
                is javax.swing.JButton -> listOf(child)
                is java.awt.Container -> buttonsIn(child)
                else -> emptyList()
            }
        }

    @Test
    fun `html in tag and reason is escaped`() {
        val banner = PcUpdateBanner()
        banner.showAvailable("<b>v9</b>", "0.0.1", 1L)
        assertTrue("标签必须被转义，否则整行会渲染成空白", banner.titleText().contains("&lt;b&gt;"))
        banner.showFailed("a & b")
        assertTrue(banner.titleText().contains("a &amp; b"))
    }

    @Test
    fun `progress is clamped to a sane percentage`() {
        val banner = PcUpdateBanner()
        banner.showDownloading(2_000_000, 1_000_000)
        assertEquals(100, banner.progressValue())
        banner.updateProgress(0, 0)
        assertEquals("总量未知时不能显示假的 100%", 0, banner.progressValue())
    }
}
