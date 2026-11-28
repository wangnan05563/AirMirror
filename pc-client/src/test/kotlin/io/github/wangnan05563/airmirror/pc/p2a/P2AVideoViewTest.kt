package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.Color
import java.awt.image.BufferedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class P2AVideoViewTest {

    @Test
    fun `16 by 9 letterboxes top and bottom`() {
        val rect = P2ALetterbox.fit(1920, 1080, 1024, 720)
        assertEquals(P2AContentRect(0, 72, 1024, 576), rect)
    }

    @Test
    fun `portrait video letterboxes left and right`() {
        val rect = P2ALetterbox.fit(1080, 1920, 1024, 720)
        assertEquals(P2AContentRect(309, 0, 405, 720), rect)
    }

    @Test
    fun `invalid dimensions produce empty rect`() {
        assertEquals(P2AContentRect(0, 0, 0, 0), P2ALetterbox.fit(0, 1080, 1024, 720))
        assertEquals(P2AContentRect(0, 0, 0, 0), P2ALetterbox.fit(1920, 1080, 0, 720))
    }

    @Test
    fun `coordinates outside content rect are rejected`() {
        val view = P2AVideoView()
        view.setSize(400, 300)
        view.setFrame(BufferedImage(400, 225, BufferedImage.TYPE_INT_ARGB))
        val rect = view.contentRect()
        assertEquals(P2AContentRect(0, 37, 400, 225), rect)
        assertNull(view.normalizedPoint(0, 0))
        assertNull(view.normalizedPoint(0, 299))
        assertNotNull(view.normalizedPoint(0, 37))
        assertEquals(0.0 to 0.0, view.normalizedPoint(0, 37))
        assertEquals(1.0 to 1.0, view.normalizedPoint(399, 261))
    }

    @Test
    fun `paint draws image inside content and black bars outside`() {
        val view = P2AVideoView()
        view.setSize(400, 300)
        val red = BufferedImage(400, 225, BufferedImage.TYPE_INT_ARGB).apply {
            val g = createGraphics()
            g.color = Color.RED
            g.fillRect(0, 0, width, height)
            g.dispose()
        }
        view.setFrame(red)
        val out = BufferedImage(400, 300, BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics()
        view.paint(g)
        g.dispose()
        assertEquals(Color.BLACK.rgb, out.getRGB(0, 0))
        assertEquals(Color.RED.rgb, out.getRGB(200, 150))
        assertEquals(Color.BLACK.rgb, out.getRGB(0, 299))
    }
}
