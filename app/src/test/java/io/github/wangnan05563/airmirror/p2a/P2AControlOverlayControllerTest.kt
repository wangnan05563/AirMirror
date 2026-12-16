package io.github.wangnan05563.airmirror.p2a

import android.accessibilityservice.AccessibilityService
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class P2AControlOverlayControllerTest {

    class TestAccessibilityService : AccessibilityService() {
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
        override fun onInterrupt() = Unit
    }

    @Test
    fun `request is full screen then active becomes compact top centered non focusable`() {
        val service = Robolectric.buildService(TestAccessibilityService::class.java).create().get()
        val controller = P2AControlOverlayController(service)
        try {
            assertTrue(controller.showRequest("客厅电脑", 30))
            val view = overlayView(service)
            val request = layoutParams(view)
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, request.width)
            assertEquals(WindowManager.LayoutParams.MATCH_PARENT, request.height)
            assertEquals(0, request.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)

            controller.showActive("客厅电脑")
            val active = layoutParams(view)
            assertTrue(active.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertTrue(active.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL != 0)
            val metrics = service.resources.displayMetrics
            // 只包住提示框内容，不再铺满屏；顶部居中且左右保留安全边距。
            assertTrue("提示框仍占满屏幕宽：${active.width}/${metrics.widthPixels}", active.width < metrics.widthPixels * 0.7f)
            assertTrue("提示框过高：${active.height}px", active.height <= (48 * metrics.density).toInt())
            assertEquals((metrics.widthPixels - active.width) / 2, active.x)
            assertTrue("提示框未避让顶部系统栏：y=${active.y}", active.y > 0)
            assertTrue("提示框默认位置过低：y=${active.y}", active.y < metrics.heightPixels * 0.2f)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `dragging banner moves window and clamps inside screen`() {
        val service = Robolectric.buildService(TestAccessibilityService::class.java).create().get()
        val controller = P2AControlOverlayController(service)
        try {
            assertTrue(controller.showRequest("客厅电脑", 30))
            controller.showActive("客厅电脑")
            val view = overlayView(service)
            val banner = view.bannerView()
            val before = layoutParams(view)
            val startX = before.x
            val startY = before.y
            val downTime = 2_000L
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
            val move = MotionEvent.obtain(downTime, downTime + 16, MotionEvent.ACTION_MOVE, 220f, 320f, 0)
            val up = MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, 220f, 320f, 0)
            assertTrue(banner.dispatchTouchEvent(down))
            assertTrue(banner.dispatchTouchEvent(move))
            assertTrue(banner.dispatchTouchEvent(up))
            down.recycle()
            move.recycle()
            up.recycle()

            val after = layoutParams(view)
            assertTrue("拖拽后 x 未变化", after.x > startX)
            assertTrue("拖拽后 y 未变化", after.y > startY)
            assertTrue(after.x >= 0 && after.x + after.width <= service.resources.displayMetrics.widthPixels)
            assertTrue(after.y >= 0 && after.y + after.height <= service.resources.displayMetrics.heightPixels)
        } finally {
            controller.destroy()
        }
    }

    private fun overlayView(service: TestAccessibilityService): P2AControlOverlayView {
        val wm = service.getSystemService(WindowManager::class.java)
        val shadow = Shadows.shadowOf(wm) as ShadowWindowManagerImpl
        return shadow.views.last() as P2AControlOverlayView
    }

    private fun layoutParams(view: P2AControlOverlayView): WindowManager.LayoutParams =
        view.layoutParams as WindowManager.LayoutParams
}