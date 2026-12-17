package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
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

/**
 * T08730：Android 控制浮层工具条的取证图。
 *
 * 用 Robolectric 的原生图形模式真实绘制（不是 mock），产物写到模块 build 目录，
 * 由发布流程复制到 `docs/assets/t08730-icon-buttons-20261210/`。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class ControlOverlayPreviewTest {

    private val outDir = File("build/t08730-overlay")
    private val width = 1080
    private val height = 320

    @Test
    fun `capture toolbar states`() {
        outDir.mkdirs()
        capture("t08730-overlay-normal.png") { overlay ->
            overlay.setContentToolsAvailable(true, true, true)
        }
        capture("t08730-overlay-selected.png") { overlay ->
            overlay.setContentToolsAvailable(true, true, true)
            overlay.setVirtualMouseState(true, true)
        }
        capture("t08730-overlay-pressed.png") { overlay ->
            overlay.setContentToolsAvailable(true, true, true)
            overlay.virtualMouseAction.scaleX = 0.9f
            overlay.virtualMouseAction.scaleY = 0.9f
        }
        listOf(
            "t08730-overlay-normal.png",
            "t08730-overlay-selected.png",
            "t08730-overlay-pressed.png",
        ).forEach {
            val file = File(outDir, it)
            assertTrue("missing overlay capture: $it", file.isFile && file.length() > 0)
        }
    }

    @Test
    fun `capture draggable banner states`() {
        outDir.mkdirs()
        captureBanner("t09022-e2e-a2p-controller-default.png", dragged = false)
        captureBanner("t09022-e2e-a2p-controller-dragged.png", dragged = true)
        listOf(
            "t09022-e2e-a2p-controller-default.png",
            "t09022-e2e-a2p-controller-dragged.png",
        ).forEach {
            val file = File(outDir, it)
            assertTrue("missing banner capture: $it", file.isFile && file.length() > 0)
        }
    }

    private fun captureBanner(name: String, dragged: Boolean) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val width = 1080
        val height = 1920
        val overlay = ControlOverlayView(context).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
            hintCardView.visibility = View.GONE
        }
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, width, height)
        if (dragged) {
            val downTime = SystemClock.uptimeMillis()
            val banner = overlay.topBanner
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 8f, 8f, 0)
            val move = MotionEvent.obtain(downTime, downTime + 16, MotionEvent.ACTION_MOVE, 5008f, 5008f, 0)
            val up = MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, 5008f, 5008f, 0)
            banner.dispatchTouchEvent(down)
            banner.dispatchTouchEvent(move)
            banner.dispatchTouchEvent(up)
            down.recycle()
            move.recycle()
            up.recycle()
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        overlay.draw(Canvas(bitmap))
        FileOutputStream(File(outDir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("CAPTURED $name ${bitmap.width}x${bitmap.height}")
    }

    private fun capture(name: String, tweak: (ControlOverlayView) -> Unit) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val overlay = ControlOverlayView(context).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
            // 手势提示是 3 秒自动消失的临时层，取证时关掉，避免挡住工具条。
            hintCardView.visibility = View.GONE
        }
        tweak(overlay)
        overlay.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        overlay.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        overlay.draw(Canvas(bitmap))
        FileOutputStream(File(outDir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("CAPTURED $name ${bitmap.width}x${bitmap.height}")
    }
}
