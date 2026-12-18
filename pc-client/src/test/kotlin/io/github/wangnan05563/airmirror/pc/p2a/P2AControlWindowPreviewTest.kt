package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.Color
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/** 非 headless 环境生成 1024×720 会话页预览，作为 T06622 的 UI 证据；CI headless 自动跳过。 */
class P2AControlWindowPreviewTest {

    @Test
    fun `render remote android window preview`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var window: P2AVideoWindow? = null
        SwingUtilities.invokeAndWait {
            val w = P2AVideoWindow("Pixel 7")
            w.setSize(1024, 720)
            // 预览窗移出真实桌面，避免共享桌面鼠标移动触发 toolbar.reveal() 干扰自动隐藏计时。
            w.setLocation(-4000, -4000)
            w.showFrame(fakeFrame(), "已连接 · Android 已授权")
            w.setLatency(42)
            w.isVisible = true
            window = w
        }
        try {
            Thread.sleep(250)
            val outDir = File(System.getProperty("p2a.preview.dir", "release/build/p2a-preview"))
            outDir.mkdirs()
            val initial = File(outDir, "t06622-p2a-window.png")
            val hidden = File(outDir, "t06622-p2a-toolbar-autohide.png")
            val restored = File(outDir, "t06622-p2a-toolbar-restored.png")
            SwingUtilities.invokeAndWait { write(requireNotNull(window), initial) }

            Thread.sleep(3_200)
            SwingUtilities.invokeAndWait {
                val w = requireNotNull(window)
                assertFalse(w.toolbar.isVisible)
                w.validate()
                write(w, hidden)
                w.videoView.dispatchEvent(
                    java.awt.event.MouseEvent(
                        w.videoView,
                        java.awt.event.MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(),
                        0,
                        20,
                        20,
                        1,
                        false,
                    ),
                )
                w.validate()
                assertTrue(w.toolbar.isVisible)
                write(w, restored)
            }
            assertTrue(initial.isFile && initial.length() > 0)
            assertTrue(hidden.isFile && hidden.length() > 0)
            assertTrue(restored.isFile && restored.length() > 0)
        } finally {
            SwingUtilities.invokeAndWait { window?.dispose() }
        }
    }

    @Test
    fun `initial window fits screen and stopped status survives later frames`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var window: P2AVideoWindow? = null
        try {
            SwingUtilities.invokeAndWait {
                val w = P2AVideoWindow("Pixel 7")
                window = w
                val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
                val initial = w.bounds
                assertTrue("初始窗口超出屏幕可用区: $initial vs $bounds", initial.x >= bounds.x && initial.y >= bounds.y)
                assertTrue(initial.x + initial.width <= bounds.x + bounds.width)
                assertTrue(initial.y + initial.height <= bounds.y + bounds.height)

                w.showFrame(fakeFrame(), "已连接 · Pixel 7")
                w.markStopped("已停止 · 12ms")
                assertFalse("停止后工具条应立即隐藏", w.toolbar.isVisible)
                // 后续视频帧不得重新唤出工具条（自动隐藏与停止终态都须稳定）。
                w.showFrame(fakeFrame(), "已连接 · Pixel 7")
                assertEquals("P2A · 已停止 · 12ms", w.statusText())
                assertFalse("后续帧不得覆盖停止后的工具条隐藏态", w.toolbar.isVisible)
            }
        } finally {
            SwingUtilities.invokeAndWait { window?.dispose() }
        }
    }

    private fun write(window: P2AVideoWindow, out: File) {
        val image = BufferedImage(window.width, window.height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        window.paint(g)
        g.dispose()
        ImageIO.write(image, "png", out)
    }

    private fun fakeFrame(): BufferedImage =
        BufferedImage(960, 540, BufferedImage.TYPE_INT_ARGB).apply {
            val g = createGraphics()
            g.color = Color(0x10, 0x2A, 0x43)
            g.fillRect(0, 0, width, height)
            g.color = Color(0xE8, 0xF1, 0xF8)
            g.drawString("Android 屏幕画面（示例）", 32, 60)
            g.dispose()
        }
}
