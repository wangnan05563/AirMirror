package io.github.wangnan05563.airmirror.p2a

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.ui.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class P2AControlOverlayUiTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `request shows device scope thirty seconds and defaults focus to deny`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val overlay = P2AControlOverlayView(activity)
        activity.setContentView(overlay)
        overlay.showRequest("书房台式机", 30)
        measure(overlay, activity)

        assertTrue(overlay.promptVisible())
        assertFalse(overlay.bannerVisible())
        assertTrue(overlay.deviceTextView().text.toString().contains("书房台式机"))
        assertTrue(overlay.scopeTextView().text.toString().contains("最近任务"))
        assertEquals("30 秒后自动拒绝", overlay.countdownTextView().text.toString())
        assertEquals("拒绝", overlay.denyAction.text.toString())
        assertEquals("允许", overlay.allowAction.text.toString())
        assertTrue("默认焦点应在拒绝", overlay.denyAction.isFocused())
        assertEquals(null, overlay.countdownTextView().ellipsize)
    }

    @Test
    fun `allow and deny clicks each report once`() {
        val overlay = P2AControlOverlayView(context)
        var allows = 0
        var denies = 0
        overlay.onAllow = { allows++ }
        overlay.onDeny = { denies++ }
        overlay.showRequest("客厅电脑", 30)

        overlay.allowAction.performClick()
        overlay.denyAction.performClick()

        assertEquals(1, allows)
        assertEquals(1, denies)
    }

    @Test
    fun `active banner is compact icon only and reports stop`() {
        val overlay = P2AControlOverlayView(context)
        var stops = 0
        overlay.onStop = { stops++ }
        overlay.showActive("客厅电脑")
        measure(overlay, context)

        assertTrue(overlay.bannerVisible())
        // T09022：可见文案只留核心状态；设备名、停止说明进读屏描述。
        assertEquals("电脑正在控制本机", overlay.bannerTextView().text.toString())
        assertFalse(overlay.bannerTextView().text.toString().contains("控制设备"))
        assertFalse(overlay.bannerTextView().text.toString().contains("客厅电脑"))
        assertFalse(overlay.bannerTextView().text.toString().contains("可随时停止"))
        assertTrue(overlay.bannerTextView().contentDescription.toString().contains("客厅电脑"))
        // 停止按钮去文字改无名称开源图标，触控区与长按提示/读屏名仍保留。
        assertEquals("", overlay.stopAction.text.toString())
        assertNotNull("停止按钮缺图标", overlay.stopAction.compoundDrawables[0])
        assertEquals(Theme.dp(context, 36), overlay.stopAction.width)
        assertTrue(overlay.stopAction.height >= Theme.dp(context, 36))
        assertEquals("停止控制", overlay.stopAction.tooltipText.toString())
        assertTrue(overlay.stopAction.contentDescription.toString().contains("立即释放"))
        // 尺寸收窄：不再铺满整行，整条高度压到 48dp 内。
        val banner = overlay.bannerView()
        assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, banner.layoutParams.width)
        assertTrue(
            "提示框高度应 <= 48dp，实际 ${banner.height}px",
            banner.height <= Theme.dp(context, 48),
        )
        assertTrue(
            "提示框宽度应 <= 屏宽 70%，实际 ${banner.width}/${overlay.width}",
            banner.width <= overlay.width * 0.7f,
        )
        overlay.stopAction.performClick()
        assertEquals(1, stops)
    }

    @Test
    fun `banner drag reports deltas and ends cleanly`() {
        val overlay = P2AControlOverlayView(context)
        overlay.showActive("客厅电脑")
        measure(overlay, context)
        var starts = 0
        var ends = 0
        var lastDx = 0
        var lastDy = 0
        overlay.onBannerDragStart = { starts++ }
        overlay.onBannerDrag = { dx, dy ->
            lastDx = dx
            lastDy = dy
        }
        overlay.onBannerDragEnd = { ends++ }
        val banner = overlay.bannerView()
        val downTime = 1_000L
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
        val move = MotionEvent.obtain(downTime, downTime + 20, MotionEvent.ACTION_MOVE, 140f, 180f, 0)
        val up = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, 140f, 180f, 0)

        assertTrue(banner.dispatchTouchEvent(down))
        assertTrue(banner.dispatchTouchEvent(move))
        assertTrue(banner.dispatchTouchEvent(up))

        assertEquals(1, starts)
        assertEquals(1, ends)
        assertTrue("dx 应体现拖拽位移，实际 $lastDx", lastDx >= 100)
        assertTrue("dy 应体现拖拽位移，实际 $lastDy", lastDy >= 140)
        down.recycle()
        move.recycle()
        up.recycle()
    }

    @Test
    fun `terminal banner hides stop and never exposes raw exception`() {
        val overlay = P2AControlOverlayView(context)
        overlay.showTerminal("accessibility_revoked")
        measure(overlay, context)

        assertTrue(overlay.bannerTextView().text.toString().contains("无障碍已关闭"))
        assertEquals(View.GONE, overlay.stopAction.visibility)
        overlay.showTerminal("java.io.IOException")
        assertFalse(overlay.bannerTextView().text.toString().contains("IOException"))
    }

    @Test
    fun `two hundred percent font keeps full prompt copy`() {
        val config = Configuration(context.resources.configuration).apply { fontScale = 2.0f }
        val scaled = context.createConfigurationContext(config)
        val overlay = P2AControlOverlayView(scaled)
        overlay.showRequest("书房里的台式电脑", 30)
        measure(overlay, scaled)

        val card = overlay.promptCardView()
        assertNotNull(card)
        assertTrue("200% 字号下授权卡必须有高度", card.height > 0)
        listOf(
            overlay.deviceTextView(),
            overlay.scopeTextView(),
            overlay.countdownTextView(),
        ).forEach { text ->
            assertEquals("200% 字号不得省略", null, text.ellipsize)
            assertTrue("文本不得被截断", text.layout == null || text.layout.lineCount > 0)
        }
        assertTrue(overlay.denyAction.height >= Theme.dp(scaled, 48))
        assertTrue(overlay.allowAction.height >= Theme.dp(scaled, 48))
    }

    private fun measure(view: View, ctx: Context) {
        val width = ctx.resources.displayMetrics.widthPixels
        val height = ctx.resources.displayMetrics.heightPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
    }
}
