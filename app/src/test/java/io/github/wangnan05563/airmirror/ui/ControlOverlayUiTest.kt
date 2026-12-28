package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class ControlOverlayUiTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `active state keeps status and stop inside collapsed quick panel`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals("正在控制电脑", overlay.statusTextView.text.toString())
        assertTrue("状态文案应位于快捷面板内", isDescendant(overlay.statusTextView, overlay.shortcutPanelView))
        assertTrue("停止按钮应位于快捷面板内", isDescendant(overlay.stopAction, overlay.shortcutPanelView))
        assertEquals("ACTIVE 默认收起快捷面板", View.GONE, overlay.shortcutPanelView.visibility)
        assertFalse(overlay.isShortcutPanelOpen)
        assertEquals("右上角入口默认可见", View.VISIBLE, overlay.shortcutAction.visibility)

        // 点击右上角 Logo 才展开面板，展开后状态与停止按钮完整可见。
        overlay.shortcutAction.performClick()
        measure(overlay, context)
        assertEquals(View.VISIBLE, overlay.shortcutPanelView.visibility)
        assertTrue(overlay.isShortcutPanelOpen)
        assertEquals("", overlay.stopAction.text.toString())
        assertEquals(View.VISIBLE, overlay.stopAction.visibility)
        assertTrue("停止按钮触控区不小于 48dp", overlay.stopAction.height >= Theme.dp(context, 48))
        assertTrue("停止按钮触控区不小于 48dp", overlay.stopAction.width >= Theme.dp(context, 48))
        assertTrue(overlay.stopAction.contentDescription.toString().contains("停止控制"))
        assertTrue(overlay.statusTextView.contentDescription.toString().contains("书房台式机"))
        assertNotNull("停止按钮缺图标", overlay.stopAction.compoundDrawables[0])
    }

    @Test
    fun `quick panel is anchored top end with logo entry and keeps side gaps`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val logo = overlay.shortcutAction
        assertEquals("Logo 入口应在右上角", View.VISIBLE, logo.visibility)
        assertTrue("Logo 靠右留白不足", overlay.width - logo.right >= Theme.dp(context, 10))
        assertTrue("Logo 靠右过远", overlay.width - logo.right <= Theme.dp(context, 12))
        assertTrue("Logo 顶部留白不足", logo.top <= Theme.dp(context, 10))
        assertEquals(Theme.dp(context, 46), logo.width)
        assertEquals(Theme.dp(context, 46), logo.height)
        assertEquals("快捷操作", logo.tooltipText.toString())

        logo.performClick()
        measure(overlay, context)
        val panel = overlay.shortcutPanelView
        assertEquals(View.VISIBLE, panel.visibility)
        assertTrue("面板靠右留白不足", overlay.width - panel.right >= Theme.dp(context, 10))
        assertTrue("面板不应铺满整行：w=${panel.width}/${overlay.width}", panel.width <= overlay.width - Theme.dp(context, 40))
        assertTrue("面板应在 Logo 下方展开", panel.top >= logo.bottom)
        assertTrue("面板顶部不应超过半屏", panel.top <= Theme.dp(context, 80))
    }

    @Test
    fun `bottom toolbar and mouse bar share one compact row`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.virtualMouseAction.performClick()
        overlay.setContentToolsAvailable(true, true, true)
        measure(overlay, context)

        val tools = listOf(
            overlay.virtualMouseAction,
            overlay.fineAction,
            overlay.textAction,
            overlay.clipboardAction,
            overlay.hintAction,
            overlay.exitAction,
        )
        tools.forEach {
            assertEquals(View.VISIBLE, it.visibility)
            assertTrue("${it.tooltipText} 超出屏幕右缘", it.right <= overlay.width)
            assertTrue("${it.tooltipText} 超出屏幕左缘", it.left >= 0)
            assertTrue("工具按钮尺寸应收紧到 40dp", it.width >= Theme.dp(context, 40) && it.height >= Theme.dp(context, 40))
        }
        assertTrue("快捷操作入口不应再占底栏位置", overlay.shortcutAction.parent === overlay)

        val bar = overlay.bottomToolbar
        val mouse = overlay.mouseBarView
        assertEquals("底栏与鼠标条应在同一排", bar.parent, mouse.parent)
        assertEquals(View.VISIBLE, mouse.visibility)
        val gap = mouse.left - bar.right
        assertTrue("底栏与鼠标条间距应收紧：gap=$gap", gap in 0..Theme.dp(context, 6))
        assertTrue("底栏与鼠标条应垂直居中对齐", kotlin.math.abs(bar.top - mouse.top) <= Theme.dp(context, 2))
        assertEquals("底栏高度应收紧到 42dp", Theme.dp(context, 42), bar.height)
        assertEquals("鼠标条高度应收紧到 42dp", Theme.dp(context, 42), mouse.height)

        val row = overlay.bottomRowView
        val rowLeft = minOf(bar.left, mouse.left)
        val rowRight = maxOf(bar.right, mouse.right)
        val rowWidth = rowRight - rowLeft
        val leftGap = rowLeft
        val rightGap = overlay.width - rowRight
        assertTrue("底栏整行不应超出 360dp 屏幕", rowWidth <= overlay.width)
        assertTrue("底栏整行应水平居中：左 $leftGap / 右 $rightGap", kotlin.math.abs(leftGap - rightGap) <= Theme.dp(context, 2))
        assertTrue("底栏应留出视野，宽度不超过屏幕 98%", rowWidth <= overlay.width * 0.98f)

        // 鼠标按键铺满白色胶囊内部、无图标；滚轮自绘不在 compoundDrawable 上。
        assertTrue("左键应直接铺满背景且无图标", mouse.leftButton.compoundDrawables.all { it == null })
        assertTrue("右键应直接铺满背景且无图标", mouse.rightButton.compoundDrawables.all { it == null })
        assertNull("滚轮不应再有矢量图标", mouse.wheelButtonView.compoundDrawables[0])
        assertEquals(Theme.dp(context, 36), mouse.leftButton.width)
        assertEquals(Theme.dp(context, 36), mouse.rightButton.width)
    }

    @Test
    fun `stop click reports once and switches to stopped immediately`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE, "客厅电脑"))
        overlay.shortcutAction.performClick()
        var stops = 0
        overlay.onStop = { stops++ }

        overlay.stopAction.performClick()

        assertEquals(1, stops)
        assertTrue(overlay.statusTextView.text.toString().startsWith("已停止"))
        assertEquals(View.GONE, overlay.stopAction.visibility)
    }

    @Test
    fun `terminal state keeps status visible in auto expanded panel`() {
        val stopped = layout(ControlUiState(ControlUiPhase.STOPPED))
        assertTrue("终止态自动展开面板以显示结果", stopped.isShortcutPanelOpen)
        assertEquals(View.VISIBLE, stopped.shortcutPanelView.visibility)
        assertTrue(stopped.statusTextView.text.toString().startsWith("已停止"))
        val tabsRow = stopped.shortcutPanelView.tabViews().first().parent as View
        assertEquals("非 ACTIVE 面板只留状态与关闭入口，不显示快捷分组", View.GONE, tabsRow.visibility)
        val grid = stopped.shortcutPanelView.tileViews().first().parent.parent as View
        assertEquals("非 ACTIVE 面板不显示快捷卡片", View.GONE, grid.visibility)
    }

    @Test
    fun `requested offers cancel while granted and active offer stop`() {
        val requested = layout(ControlUiState(ControlUiPhase.REQUESTED))
        assertEquals("请求阶段自动展开面板", View.VISIBLE, requested.shortcutPanelView.visibility)
        assertEquals("取消请求", requested.stopAction.tooltipText.toString())
        assertTrue(requested.stopAction.contentDescription.toString().contains("取消请求"))
        assertFalse(ControlUiCopy.canStop(ControlUiState(ControlUiPhase.DENIED)))

        val active = layout(ControlUiState(ControlUiPhase.ACTIVE))
        assertEquals("进入 ACTIVE 默认收起", View.GONE, active.shortcutPanelView.visibility)
        active.shortcutAction.performClick()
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
    fun `quick panel stays independent and mouse bar remains visible while open`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.shortcutAction.performClick()
        measure(overlay, context)

        assertEquals(View.VISIBLE, overlay.shortcutPanelView.visibility)
        assertEquals(View.VISIBLE, overlay.bottomRowView.visibility)
        assertEquals(View.VISIBLE, overlay.mouseBarView.visibility)
        assertEquals(View.VISIBLE, overlay.shortcutAction.visibility)

        overlay.shortcutPanelView.closeAction.performClick()
        assertEquals(View.GONE, overlay.shortcutPanelView.visibility)
        assertEquals(View.VISIBLE, overlay.mouseBarView.visibility)
    }

    @Test
    fun `quick panel tiles have keyboard style press animation and click feedback`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.shortcutAction.performClick()
        measure(overlay, context)

        val tile = overlay.shortcutPanelView.tileViews().first()
        var clicks = 0
        overlay.onShortcut = { clicks++ }
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        tile.dispatchTouchEvent(down)
        down.recycle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(90))
        assertTrue("按下应缩到约 93%，实际 ${tile.scaleX}", tile.scaleX in 0.90f..0.96f)

        val up = MotionEvent.obtain(downTime, downTime + 100, MotionEvent.ACTION_UP, 10f, 10f, 0)
        tile.dispatchTouchEvent(up)
        up.recycle()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260))
        assertEquals(1f, tile.scaleX, 0.02f)
        assertEquals(1f, tile.scaleY, 0.02f)
        // OnTouchListener 只负责动效并返回 false，不能吞掉原本的点击回调。
        tile.performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun `button feedback switches propagate to shortcut panel and mouse bar`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        assertTrue(overlay.buttonFeedback.hapticEnabled)
        assertTrue(overlay.buttonFeedback.soundEnabled)
        assertSame(overlay.buttonFeedback, overlay.shortcutPanelView.feedback)
        assertSame(overlay.buttonFeedback, overlay.mouseBarView.feedback)

        overlay.setButtonFeedback(hapticEnabled = false, soundEnabled = false)

        assertFalse(overlay.buttonFeedback.hapticEnabled)
        assertFalse(overlay.buttonFeedback.soundEnabled)
        assertFalse(overlay.shortcutPanelView.feedback.hapticEnabled)
        assertFalse(overlay.shortcutPanelView.feedback.soundEnabled)
        assertFalse(overlay.mouseBarView.feedback.hapticEnabled)
        assertFalse(overlay.mouseBarView.feedback.soundEnabled)

        overlay.setButtonFeedback(hapticEnabled = true, soundEnabled = true)

        assertTrue(overlay.shortcutPanelView.feedback.hapticEnabled)
        assertTrue(overlay.mouseBarView.feedback.soundEnabled)
    }

    @Test
    fun `toolbar mouse bar and shortcut logo can be dragged within bounds`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val barStartLeft = overlay.bottomToolbar.left
        val barStartTop = overlay.bottomToolbar.top
        val barX = (overlay.bottomToolbar.left + overlay.bottomToolbar.right) / 2f
        val barY = (overlay.bottomToolbar.top + overlay.bottomToolbar.bottom) / 2f
        drag(overlay, barX, barY, barX - Theme.dp(context, 80), barY - Theme.dp(context, 60))
        measure(overlay, context)
        assertTrue("工具栏应被拖离默认位置", overlay.bottomToolbar.left < barStartLeft)
        assertTrue("工具栏应可上移", overlay.bottomToolbar.top < barStartTop)
        assertTrue(overlay.bottomToolbar.left >= 0 && overlay.bottomToolbar.right <= overlay.width)
        assertTrue(overlay.bottomToolbar.top >= 0 && overlay.bottomToolbar.bottom <= overlay.height)

        val mouseStartLeft = overlay.mouseBarView.left
        val mouseX = (overlay.mouseBarView.left + overlay.mouseBarView.right) / 2f
        val mouseY = (overlay.mouseBarView.top + overlay.mouseBarView.bottom) / 2f
        val downTime = SystemClock.uptimeMillis()
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, mouseX, mouseY, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(380))
        // 长按后在鼠标条内部小幅拖动，确保事件仍命中鼠标条并移动它。
        val mouseStep = Theme.dp(context, 24)
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 400, MotionEvent.ACTION_MOVE, mouseX - mouseStep, mouseY, 0),
        )
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 420, MotionEvent.ACTION_UP, mouseX - mouseStep, mouseY, 0),
        )
        measure(overlay, context)
        assertTrue("长按后拖动应移动鼠标条", overlay.mouseBarView.left < mouseStartLeft)
        assertTrue(overlay.mouseBarView.left >= 0 && overlay.mouseBarView.right <= overlay.width)

        val logoStartLeft = overlay.shortcutAction.left
        val logoStartTop = overlay.shortcutAction.top
        val logoX = (overlay.shortcutAction.left + overlay.shortcutAction.right) / 2f
        val logoY = (overlay.shortcutAction.top + overlay.shortcutAction.bottom) / 2f
        drag(overlay, logoX, logoY, logoX - Theme.dp(context, 120), logoY + Theme.dp(context, 80))
        measure(overlay, context)
        assertTrue("快捷图标应可拖动", overlay.shortcutAction.left + overlay.shortcutAction.translationX < logoStartLeft)
        assertTrue(overlay.shortcutAction.top + overlay.shortcutAction.translationY > logoStartTop)
        assertFalse("拖动后不应误触展开快捷面板", overlay.isShortcutPanelOpen)
    }

    @Test
    fun `tiny jitter inside touch slop keeps mouse bar long press drag alive`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val downs = mutableListOf<ControlGestureRecognizer.Button>()
        val ups = mutableListOf<ControlGestureRecognizer.Button>()
        val wheels = mutableListOf<Int>()
        overlay.onMouseButtonDown = { downs += it }
        overlay.onMouseButtonUp = { button, _ -> ups += button }
        overlay.onMouseWheel = { wheels += it }

        val mouseBar = overlay.mouseBarView
        val startLeft = mouseBar.left
        val button = mouseBar.leftButton
        val touchX = mouseBar.left + (button.left + button.right) / 2f
        val touchY = mouseBar.top + (button.top + button.bottom) / 2f
        val downTime = SystemClock.uptimeMillis()

        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, touchX, touchY, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        // 长按计时期间手指轻微抖动 1px（真实触屏常见），不能取消拖拽计时器，也不能提前发按键。
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_MOVE, touchX + 1f, touchY, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(320))

        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 400, MotionEvent.ACTION_MOVE, touchX - Theme.dp(context, 24), touchY, 0),
        )
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 420, MotionEvent.ACTION_UP, touchX - Theme.dp(context, 24), touchY, 0),
        )
        measure(overlay, context)

        assertTrue("slop 内抖动后长按仍应进入拖拽并移动鼠标条", mouseBar.left < startLeft)
        assertTrue("长按拖拽期间不得误发鼠标按键事件", downs.isEmpty())
        assertTrue("长按拖拽期间不得误发鼠标抬起事件", ups.isEmpty())
        assertTrue("长按拖拽期间不得误发滚轮事件", wheels.isEmpty())
    }

    @Test
    fun `tiny jitter inside touch slop keeps wheel long press drag alive`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val wheels = mutableListOf<Int>()
        overlay.onMouseWheel = { wheels += it }

        val mouseBar = overlay.mouseBarView
        val startLeft = mouseBar.left
        val wheel = mouseBar.wheelButtonView
        val touchX = mouseBar.left + (wheel.left + wheel.right) / 2f
        val touchY = mouseBar.top + (wheel.top + wheel.bottom) / 2f
        val downTime = SystemClock.uptimeMillis()

        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, touchX, touchY, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_MOVE, touchX, touchY + 1f, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(320))
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 400, MotionEvent.ACTION_MOVE, touchX - Theme.dp(context, 24), touchY, 0),
        )
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime + 420, MotionEvent.ACTION_UP, touchX - Theme.dp(context, 24), touchY, 0),
        )
        measure(overlay, context)

        assertTrue("滚轮长按后抖动仍应可拖动鼠标条", mouseBar.left < startLeft)
        assertTrue("长按拖拽期间不得误发滚轮事件", wheels.isEmpty())
    }

    @Test
    fun `pip suppression hides overlay and restores on exit`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.setPipSuppressed(true)
        assertEquals(View.GONE, overlay.visibility)
        overlay.setPipSuppressed(false)
        measure(overlay, context)
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals(View.VISIBLE, overlay.shortcutAction.visibility)
    }

    @Test
    fun `pip suppression preserves dragged logo offsets and does not replay gesture hint`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val logo = overlay.shortcutAction
        val logoX = (logo.left + logo.right) / 2f
        val logoY = (logo.top + logo.bottom) / 2f
        drag(overlay, logoX, logoY, logoX - Theme.dp(context, 80), logoY + Theme.dp(context, 40))
        measure(overlay, context)
        val draggedX = logo.translationX
        val draggedY = logo.translationY
        assertTrue("应先产生非零拖拽偏移", draggedX != 0f || draggedY != 0f)

        overlay.setPipSuppressed(true)
        overlay.render(ControlUiState(ControlUiPhase.ACTIVE, "小窗中"))
        overlay.setPipSuppressed(false)
        measure(overlay, context)

        assertEquals("画中画期间不得重置 Logo 拖拽偏移", draggedX, logo.translationX, 0.5f)
        assertEquals("画中画期间不得重置 Logo 拖拽偏移", draggedY, logo.translationY, 0.5f)
        assertEquals("退出画中画不应重复弹手势提示", View.GONE, overlay.hintCardView.visibility)
    }

    @Test
    fun `wheel click and drag animate rolling feedback`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        val wheel = overlay.mouseBarView.wheelButtonView
        var notches = mutableListOf<Int>()
        overlay.onMouseWheel = { notches += it }

        wheel.performClick()
        assertEquals(listOf(1), notches)
        assertNotEquals("轻点滚轮后应设置滚动动画目标", 0f, wheel.targetOffsetPx)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(320))
        assertEquals("动画结束后应停在目标刻度", wheel.targetOffsetPx, wheel.rollOffsetPx, 0.01f)

        wheel.previewSetRollOffset(0f)
        wheel.dragBy(-9f)
        assertEquals("拖动时线条应即时跟手位移", -9f, wheel.rollOffsetPx, 0.01f)
        wheel.settleToLine()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(260))
        assertEquals("松手后应吸附到最近刻度", -9.2f, wheel.rollOffsetPx, 0.6f)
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
        assertTrue(overlay.exitAction.height >= Theme.dp(context, 40))
        assertTrue(overlay.hintAction.height >= Theme.dp(context, 40))
        // 正常态不显示恢复浮标，只有隐藏工具栏后才出现。
        assertEquals(View.GONE, overlay.restoreAction.visibility)
        assertFalse(overlay.hintCardView.text.contains("左键按钮"))
        assertFalse(overlay.hintCardView.text.contains("右键按钮"))
        assertFalse(overlay.hintCardView.text.contains("滚动按钮"))
    }

    @Test
    fun `gesture hint follows virtual mouse touchpad mode`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))

        overlay.showGestureHint()
        assertEquals(ControlUiCopy.gestureHint(), overlay.hintCardView.text.toString())

        overlay.setVirtualMouseState(true, false)
        overlay.showGestureHint()
        assertEquals(ControlUiCopy.virtualMouseHint(), overlay.hintCardView.text.toString())

        overlay.setVirtualMouseState(false, false)
        overlay.showGestureHint()
        assertEquals(ControlUiCopy.gestureHint(), overlay.hintCardView.text.toString())
    }

    @Test
    fun `exit hides toolbar but keeps control and restore chip`() {
        val overlay = layout(ControlUiState(ControlUiPhase.ACTIVE))
        overlay.shortcutAction.performClick()
        var exits = 0
        overlay.onExit = { exits++ }

        overlay.exitAction.performClick()
        measure(overlay, context)

        assertEquals(1, exits)
        // T08745 裁决：X 只隐藏工具栏，控制会话还在，浮层必须留一个可恢复入口。
        assertEquals(View.VISIBLE, overlay.visibility)
        assertEquals(View.VISIBLE, overlay.restoreAction.visibility)
        assertEquals(View.GONE, overlay.bottomRowView.visibility)
        assertEquals(View.GONE, overlay.mouseBarView.visibility)
        assertEquals(View.GONE, overlay.shortcutAction.visibility)
        assertEquals(View.GONE, overlay.shortcutPanelView.visibility)

        overlay.restoreAction.performClick()
        measure(overlay, context)

        assertEquals(View.GONE, overlay.restoreAction.visibility)
        assertEquals(View.VISIBLE, overlay.bottomRowView.visibility)
        assertEquals(View.VISIBLE, overlay.shortcutAction.visibility)
        assertEquals(View.VISIBLE, overlay.mouseBarView.visibility)
        assertEquals("重新显示后快捷面板保持收起", View.GONE, overlay.shortcutPanelView.visibility)
    }

    @Test
    fun `two hundred percent font keeps full status text`() {
        val config = Configuration(context.resources.configuration).apply { fontScale = 2.0f }
        val scaled = context.createConfigurationContext(config)
        val overlay = ControlOverlayView(scaled).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房里的台式电脑"))
            setShortcutPanelOpen(true)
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
        assertEquals(View.GONE, overlay.shortcutPanelView.visibility)
        // 图标化的停止按钮不再有可见文字，按可访问名去重（状态条描述里也含「停止控制」，这里用完整动作名区分）。
        assertEquals(1, countDescription(overlay, ControlUiCopy.stopControlDescription()))
        // T08730：退出与手势提示已去文字，按可访问名去重计数；T08745 起改名为「隐藏工具栏」。
        assertEquals(1, countDescription(overlay, ControlUiCopy.hideToolbarLabel()))
        assertEquals(1, countDescription(overlay, "手势提示"))
        assertEquals(1, countDescription(overlay, "打开快捷操作面板"))
    }

    private fun layout(state: ControlUiState): ControlOverlayView {
        val overlay = ControlOverlayView(context).apply { render(state) }
        measure(overlay, context)
        return overlay
    }

    private fun isDescendant(view: View, ancestor: View): Boolean {
        var parent = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    private fun countDescription(view: View, keyword: String): Int {
        var count = if (view.contentDescription?.toString()?.contains(keyword) == true) 1 else 0
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) count += countDescription(view.getChildAt(index), keyword)
        }
        return count
    }

    private fun drag(overlay: ControlOverlayView, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val downTime = SystemClock.uptimeMillis()
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromX, fromY, 0))
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 30, MotionEvent.ACTION_MOVE, toX, toY, 0))
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_UP, toX, toY, 0))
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