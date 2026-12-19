package io.github.wangnan05563.airmirror.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import io.github.wangnan05563.airmirror.pairing.PairingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** T09180 实时扫码解码回归：把真实二维码渲染为相机 Y 平面，覆盖四个旋转方向与空帧。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class QrDecoderTest {

    private val payload = PairingLink.build(
        PairingLink.Link("am-test", "客厅电视", "token-123", "192.168.1.8", 41523),
    )

    @Test
    fun `从相机 Y 平面解码出投屏链接`() {
        val width = 960
        val height = 720
        val frame = yFrame(renderQr(0), width, height)
        val text = QrDecoder.decodeYuv(frame, width, height)
        assertEquals("am-test", PairingLink.parse(text ?: "")?.deviceId)
    }

    @Test
    fun `二维码旋转九十度仍能连续识别`() {
        val width = 960
        val height = 720
        listOf(90, 180, 270).forEach { degrees ->
            val frame = yFrame(renderQr(degrees), width, height)
            val text = QrDecoder.decodeYuv(frame, width, height)
            assertEquals("旋转 $degrees 度后仍要能识别", "am-test", PairingLink.parse(text ?: "")?.deviceId)
        }
    }

    @Test
    fun `空帧和无效尺寸返回 null 不抛异常`() {
        assertNull(QrDecoder.decodeYuv(ByteArray(0), 640, 480))
        assertNull(QrDecoder.decodeYuv(ByteArray(640 * 480), 0, 480))
        assertNull("纯白帧不该识别出任何码", QrDecoder.decodeYuv(ByteArray(640 * 480) { 0xFF.toByte() }, 640, 480))
    }

    /** 模拟相机预览帧：Y 平面 + 默认 UV 填充，与 Camera.setPreviewCallback 的 NV21 布局一致。 */
    private fun yFrame(source: Bitmap, width: Int, height: Int): ByteArray {
        val scene = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        Canvas(scene).drawBitmap(source, (width - source.width) / 2f, (height - source.height) / 2f, null)
        val pixels = IntArray(width * height)
        scene.getPixels(pixels, 0, width, 0, 0, width, height)
        val out = ByteArray(width * height * 3 / 2) { 0x80.toByte() }
        for (i in pixels.indices) {
            val c = pixels[i]
            val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            out[i] = luma.coerceIn(0, 255).toByte()
        }
        scene.recycle()
        return out
    }

    private fun renderQr(degrees: Int): Bitmap {
        val width = 720
        val height = 720
        val base = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val qr = Qr.bitmap(payload, 520)
        Canvas(base).drawBitmap(qr, (width - qr.width) / 2f, (height - qr.height) / 2f, null)
        qr.recycle()
        if (degrees == 0) return base
        val rotated = Bitmap.createBitmap(base, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        base.recycle()
        return rotated
    }
}