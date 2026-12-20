package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class ControlOverlayUiTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `active state shows persistent banner direction and icon only stop`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
        assertEquals(View.VISIBLE, overlay.visibility)
        // 2026-12-11：横幅只留一句状态，设备名与方向进入读屏描述。
        assertEquals("正在控制电脑", overlay.statusTextView.text.toString())
        assertEquals("", overlay.stopAction.text.toString())
        assertEquals(View.VISIBLE, overlay.stopAction.visibility)
        assertTrue("停止按钮触控区不小于 48dp", overlay.stopAction.height >= Theme.dp(context, 48))
        assertTrue("停止按钮触控区不小于 48dp", overlay.stopAction.width >= Theme.dp(context, 48))
        assertTrue(overlay.stopAction.contentDescription.toString().contains("停止控制"))
        assertTrue(overlay.statusTextView.contentDescription.toString().contains("书房台式机"))
        assertNotNull("停止按钮缺图标", overlay.stopAction.compoundDrawables[0])
    }

    @Test
    fun `top banner hugs top edge and keeps side gaps`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val banner = overlay.statusTextView.parent.parent as View
        assertEquals("顶部提示条应紧贴屏幕顶部", 0, banner.top)
        assertTrue("左侧留白不足", banner.left >= Theme.dp(context, 10))
        assertTrue("右侧留白不足", overlay.width - banner.right >= Theme.dp(context, 10))
        assertTrue("提示框仍铺满整行：w=${banner.width}/${overlay.width}", banner.width <= overlay.width * 0.7f)
    }

    @Test
    fun `top banner drags freely and clamps inside overlay`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
        val banner = overlay.topBanner
        val initialLeft = banner.left
        val initialTop = banner.top

        drag(banner, 8f, 8f, 8f - 5000f, 8f + 5000f)
        assertEquals("拖到左下应夹紧左边界", 0f, banner.left + banner.translationX, 0.5f)
        assertEquals(
            "拖到下方应停在底部工具条上方",
            overlay.bottomToolbar.top - banner.height.toFloat(),
            banner.top + banner.translationY,
            0.5f,
        )

        drag(banner, 8f, 8f, 8f + 5000f, 8f - 5000f)
        assertEquals(
            "拖到右侧应夹紧右边界",
            (overlay.width - banner.width).toFloat(),
            banner.left + banner.translationX,
            0.5f,
        )
        assertEquals("拖到上方应夹紧顶边界", 0f, banner.top + banner.translationY, 0.5f)

        // 新一次控制会话回到默认顶部居中，不复用上次拖拽位置。
        overlay.hide()
        overlay.render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
        measure(overlay, context)
        assertEquals(initialLeft.toFloat(), banner.left + banner.translationX, 0.5f)
        assertEquals(initialTop.toFloat(), banner.top + banner.translationY, 0.5f)
    }

    private fun drag(view: View, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromX, fromY, 0)
        val move = MotionEvent.obtain(downTime, downTime + 16, MotionEvent.ACTION_MOVE, toX, toY, 0)
        val up = MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, toX, toY, 0)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(move)
        view.dispatchTouchEvent(up)
        down.recycle()
        move.recycle()
        up.recycle()
    }

    @Test
    fun `stop click reports once and switches to stopped immediately`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE, "客厅电脑"))
        var stops = 0
        overlay.onStop = { stops++ }

        overlay.stopAction.performClick()

        assertEquals(1, stops)
        assertTrue(overlay.statusTextView.text.toString().startsWith("已停止"))
        assertEquals(View.GONE, overlay.stopAction.visibility)
    }

    @Test
    fun `requested offers cancel while granted and active offer stop`() {
        val requested = layout(ControlUiState(ControlUiPhase.REQUESTED))
        assertEquals("取消请求", requested.stopAction.tooltipText.toString())
        assertTrue(requested.stopAction.contentDescription.toString().contains("取消请求"))
        assertFalse(ControlUiCopy.canStop(ControlUiState(ControlUiPhase.DENIED)))

        val active = layout(ControlUiState(ControlUiPhase.ACTIVE))
        assertEquals("停止控制", active.stopAction.tooltipText.toString())
        assertTrue(active.stopAction.contentDescription.toString().contains("停止控制"))
    }

    @Test
    fun `virtual mouse is optional and fine mode appears after enabling`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        assertEquals(View.VISIBLE, overlay.virtualMouseAction.visibility)
        assertEquals(View.GONE, overlay.fineAction.visibility)
        assertFalse(overlay.isVirtualMouseEnabled)

        var toggle: Boolean? = null
        overlay.onVirtualMouseToggle = { toggle = it }
        overlay.virtualMouseAction.performClick()

        assertEquals(true, toggle)
        assertTrue(overlay.isVirtualMouseEnabled)
        assertEquals(View.VISIBLE, overlay.fineAction.visibility)
        assertTrue(overlay.virtualMouseAction.contentDescription.toString().contains("开"))

        var fine: Boolean? = null
        overlay.onFineToggle = { fine = it }
        overlay.fineAction.performClick()

        assertEquals(true, fine)
        assertTrue(overlay.isFineEnabled)
        assertTrue(overlay.fineAction.contentDescription.toString().contains("开"))
    }

    @Test
    fun `virtual mouse controls disappear outside active control`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.virtualMouseAction.performClick()
        overlay.render(ControlUiState(ControlUiPhase.STOPPED))

        assertEquals(View.GONE, overlay.virtualMouseAction.visibility)
        assertEquals(View.GONE, overlay.fineAction.visibility)
        assertFalse(overlay.isVirtualMouseEnabled)
        assertFalse(overlay.isFineEnabled)
    }

    @Test
    fun `seven toolbar actions fit the 360dp phone width`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.virtualMouseAction.performClick()
        // T08730 + CrossDesk 风格：虚拟鼠标/精细/快捷操作/文本/剪贴板/手势/隐藏七个图标不能顶出屏幕。
        overlay.setContentToolsAvailable(true, true, true)
        measure(overlay, context)

        val tools = listOf(
            overlay.virtualMouseAction,
            overlay.fineAction,
            overlay.shortcutAction,
            overlay.textAction,
            overlay.clipboardAction,
            overlay.hintAction,
            overlay.exitAction,
        )
        tools.forEach {
            assertEquals(View.VISIBLE, it.visibility)
            assertTrue("${it.tooltipText} 超出屏幕右缘", it.right <= overlay.width)
            assertTrue("${it.tooltipText} 超出屏幕左缘", it.left >= 0)
            assertTrue("图标按钮触达不足 44dp", it.width >= Theme.dp(context, 44) && it.height >= Theme.dp(context, 44))
        }
        // 工具条整体水平居中：左右留白差不超过 2dp，避免出现「偏到一边」的观感。
        val bar = tools.first().parent as android.view.View
        val leftGap = bar.left
        val rightGap = overlay.width - bar.right
        assertTrue("工具条未居中：左 $leftGap / 右 $rightGap", kotlin.math.abs(leftGap - rightGap) <= Theme.dp(context, 2))
    }

    @Test
    fun `toolbar only keeps exit and gesture hint`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        // T08730：底部工具条去文本化，名字移到长按提示与无障碍描述上。
        assertEquals("", overlay.exitAction.text.toString())
        assertEquals("", overlay.hintAction.text.toString())
        assertEquals(ControlUiCopy.hideToolbarLabel(), overlay.exitAction.tooltipText.toString())
        assertEquals("手势提示", overlay.hintAction.tooltipText.toString())
        assertNotNull("退出按钮缺图标", overlay.exitAction.compoundDrawables[0])
        assertNotNull("手势提示缺图标", overlay.hintAction.compoundDrawables[0])
        assertTrue(overlay.exitAction.contentDescription.toString().contains("隐藏工具栏"))
        assertTrue(overlay.exitAction.contentDescription.toString().contains("控制保持连接"))
        assertTrue(overlay.hintAction.contentDescription.toString().contains("手势提示"))
        assertTrue(overlay.exitAction.height >= Theme.dp(context, 44))
        assertTrue(overlay.hintAction.height >= Theme.dp(context, 44))
        // 正常态不显示恢复浮标，只有隐藏工具栏后才出现。
        assertEquals(View.GONE, overlay.restoreAction.visibility)
        assertFalse(overlay.hintCardView.text.contains("左键按钮"))
        assertFalse(overlay.hintCardView.text.contains("右键按钮"))
        assertFalse(overlay.hintCardView.text.contains("滚动按钮"))
    }

    @Test
    fun `exit hides toolbar but keeps control and restore chip`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        var exits = 0
        overlay.onExit = { exits++ }

        overlay.exitAction.performClick()

        assertEquals(1, exits)
        // T08745 裁决：X 只隐藏工具栏，控制会话还在，浮层必须留一个可恢复入口。
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals(View.VISIBLE, overlay.restoreAction.visibility)

        overlay.restoreAction.performClick()

        assertEquals(View.GONE, overlay.restoreAction.visibility)
        assertEquals(View.VISIBLE, (overlay.exitAction.parent as View).visibility)
    }

    @Test
    fun `two hundred percent font keeps full status text`() {
        val config = Configuration(context.resources.configuration).apply { fontScale = 2.0f }
        val scaled = context.createConfigurationContext(config)
        val overlay = ControlOverlayView(scaled).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房里的台式电脑"))
        }
        measure(overlay, scaled)

        val status = overlay.statusTextView
        assertNotNull(status.layout)
        assertTrue("字体放大后状态条必须有高度", status.height > 0)
        assertEquals("正在控制电脑", status.text.toString())
        assertTrue("200% 字号不得省略", status.ellipsize == null)
        repeat(status.layout.lineCount) { line ->
            assertEquals("第 $line 行被省略", 0, status.layout.getEllipsisCount(line))
        }
    }

    @Test
    fun `idle state hides overlay`() {
        val overlay = layout(ControlUiState(ControlUiPhase.IDLE))
        assertEquals(View.GONE, overlay.visibility)
    }

    @Test
    fun `repeated active render keeps exactly one stop and exit control`() {
        val overlay = ControlOverlayView(context)
        repeat(3) { overlay.render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机")) }
        measure(overlay, context)

        assertEquals(View.VISIBLE, overlay.visibility)
        // 图标化的停止按钮不再有可见文字，按可访问名去重（状态条描述里也含「停止控制」，这里用完整动作名区分）。
        assertEquals(1, countDescription(overlay, ControlUiCopy.stopControlDescription()))
        // T08730：退出与手势提示已去文字，按可访问名去重计数；T08745 起改名为「隐藏工具栏」。
        assertEquals(1, countDescription(overlay, ControlUiCopy.hideToolbarLabel()))
        assertEquals(1, countDescription(overlay, "手势提示"))
    }

    private fun layout(state: ControlUiState): ControlOverlayView {
        val overlay = ControlOverlayView(context).apply { render(state) }
        measure(overlay, context)
        return overlay
    }

    private fun countDescription(view: View, keyword: String): Int {
        var count = if (view.contentDescription?.toString()?.contains(keyword) == true) 1 else 0
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) count += countDescription(view.getChildAt(index), keyword)
        }
        return count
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
