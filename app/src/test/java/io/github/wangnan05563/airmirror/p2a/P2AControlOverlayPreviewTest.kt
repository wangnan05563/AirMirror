package io.github.wangnan05563.airmirror.p2a

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * T09022：P2A 被控顶部提示框的取证图。用 Robolectric NATIVE 图形模式真实绘制，
 * 输出到 build 目录，发布流程复制到 docs/assets/t09022-p2a-overlay-20261217/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class P2AControlOverlayPreviewTest {

    private val outDir = File("build/t09022-p2a")

    @Test
    fun `capture compact banner default and dragged positions`() {
        outDir.mkdirs()
        val context: Context = ApplicationProvider.getApplicationContext()
        val metrics = context.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val density = metrics.density
        val sideMargin = (P2AControlOverlayGeometry.DEFAULT_SIDE_MARGIN_DP * density).roundToInt()
        val topMargin = (P2AControlOverlayGeometry.DEFAULT_TOP_MARGIN_DP * density).roundToInt()
        val overlay = P2AControlOverlayView(context).apply { showActive("DESKTOP-N204S3J") }
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(screenWidth - sideMargin * 2, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.AT_MOST),
        )
        val bannerWidth = overlay.measuredWidth
        val bannerHeight = overlay.measuredHeight
        assertTrue("提示框尺寸应紧凑：${bannerWidth}x${bannerHeight}", bannerWidth < screenWidth * 0.7f && bannerHeight <= (48 * density).toInt())
        overlay.layout(0, 0, bannerWidth, bannerHeight)

        val defaultPosition = P2AControlOverlayGeometry.defaultPosition(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            bannerWidth = bannerWidth,
            bannerHeight = bannerHeight,
            sideMarginPx = sideMargin,
            topMarginPx = topMargin,
        )
        val draggedPosition = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(screenWidth - bannerWidth - (16 * density).roundToInt(), (screenHeight * 0.42f).roundToInt()),
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            bannerWidth = bannerWidth,
            bannerHeight = bannerHeight,
        )
        capture("t09022-p2a-banner-active-default.png", screenWidth, screenHeight, overlay, defaultPosition)
        capture("t09022-p2a-banner-active-dragged.png", screenWidth, screenHeight, overlay, draggedPosition)
        println("CAPTURED T09022 banner ${bannerWidth}x${bannerHeight} default=$defaultPosition dragged=$draggedPosition")
    }

    private fun capture(
        name: String,
        width: Int,
        height: Int,
        overlay: View,
        position: P2AControlOverlayPosition,
    ) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // 模拟浅色应用画面：深色半透明提示框与圆角在浅底上对比清晰。
        canvas.drawColor(Color.rgb(241, 245, 249))
        canvas.drawRect(
            0f,
            0f,
            width.toFloat(),
            (height * 0.08f),
            Paint().apply { color = Color.rgb(226, 232, 240) },
        )
        canvas.save()
        canvas.translate(position.x.toFloat(), position.y.toFloat())
        overlay.draw(canvas)
        canvas.restore()
        val file = File(outDir, name)
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("missing overlay capture: $name", file.isFile && file.length() > 0)
    }
}