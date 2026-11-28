package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.pc.H264VideoEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.awt.image.BufferedImage

class JCodecH264DecoderTest {

    @Test
    fun `decodes config plus idr and following p frame`() {
        val width = 320
        val height = 180
        val encoder = H264VideoEncoder(width, height, keyInterval = 10)
        val image = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
        for (y in 0 until height) {
            for (x in 0 until width) {
                image.setRGB(x, y, (x * 255 / width shl 16) or (y * 255 / height shl 8) or 0x80)
            }
        }
        val first = encoder.encode(image)
        assertNotNull(first.config)
        val decoder = JCodecH264Decoder()
        val firstImage = decoder.decode(first.config, first.payload)
        assertNotNull("IDR 必须解出画面", firstImage)
        assertEquals(width, firstImage!!.width)
        assertEquals(height, firstImage.height)

        val second = encoder.encode(image)
        val secondImage = decoder.decode(second.config, second.payload)
        assertNotNull("后续 P 帧必须复用已存 SPS/PPS", secondImage)
        assertEquals(width, secondImage!!.width)
        assertEquals(height, secondImage.height)
    }

    @Test
    fun `factory falls back to JCodec when FFmpeg is disabled`() {
        val decoder = P2ADecoderFactory.create(preferFfmpeg = false)
        assert(decoder is JCodecH264Decoder)
        decoder.close()
    }

    @Test
    fun `rejects malformed config and payload`() {
        val decoder = JCodecH264Decoder()
        assertEquals(null, decoder.decode(byteArrayOf(0, 1), byteArrayOf(0, 0, 1)))
        assertEquals(null, decoder.decode(null, ByteArray(0)))
        assertEquals(null, decoder.decode(byteArrayOf(0, 0, 0, 2), byteArrayOf(0, 0, 1)))
    }
}
