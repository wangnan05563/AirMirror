package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.receiver.ReceiverHost
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 虚拟鼠标全屏触摸板：竖屏画面上下留白、左右留边都应能起手拖动，
 * 不能再要求“必须点在画面内容区”，否则手指只能盖住远处画面才能操作。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class VirtualMouseTouchAreaTest {

    @Before
    fun resetHostBefore() = resetReceiverHost()

    @After
    fun resetHostAfter() = resetReceiverHost()

    private fun resetReceiverHost() {
        val f = ReceiverHost::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val host = f.get(null) as? ReceiverHost
        runCatching { host?.session?.stop() }
        runCatching { host?.shutdown() }
        f.set(null, null)
    }

    private fun field(activity: Activity, name: String): Any {
        val f = ReceiverActivity::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(activity)!!
    }

    @Test
    fun `virtual mouse drag starts in screen blank area outside video surface`() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val controller = Robolectric.buildActivity(ReceiverActivity::class.java).setup()
        val a = controller.get()
        try {
            val root = a.window.decorView
            val w = a.resources.displayMetrics.widthPixels
            val h = a.resources.displayMetrics.heightPixels
            root.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, w, h)

            val surface = field(a, "surfaceView") as View
            // 模拟竖屏里居中的横向被控画面：720x400，只占屏幕中间一段，下方是大片留白。
            surface.layout(0, 200, 720, 600)
            val catcher = field(a, "longPressCatcher") as View
            catcher.layout(0, 0, w, h)

            val a2p = field(a, "a2p") as A2PControlSession
            val requestId = "request-0123456789abcdef"
            a2p.begin(requestId, "nonce")
            assertTrue(a2p.activate(requestId))

            val mouse = field(a, "virtualMouse") as VirtualMouseController
            mouse.setEnabled(true, 1_000L)

            val handle = ReceiverActivity::class.java
                .getDeclaredMethod("handleA2PVirtualTouch", MotionEvent::class.java)
                .apply { isAccessible = true }
            val downTime = SystemClock.uptimeMillis()

            fun touch(action: Int, x: Float, y: Float, at: Long) {
                val event = MotionEvent.obtain(downTime, at, action, x, y, 0)
                try {
                    handle.invoke(a, event)
                } finally {
                    event.recycle()
                }
            }

            // 落点在画面矩形下方（y=900 > surface.bottom=600），旧逻辑会直接拒绝并提示。
            touch(MotionEvent.ACTION_DOWN, 360f, 900f, downTime)
            val hint = field(a, "cornerHint") as TextView
            assertFalse(
                "画面外起手不应再被拒绝：${hint.text}",
                hint.text?.contains("点在画面内容区才能移动指针") == true,
            )

            val beforeX = mouse.x
            val beforeY = mouse.y
            touch(MotionEvent.ACTION_MOVE, 460f, 950f, downTime + 20)
            assertTrue("下方留白拖动应能向右移动指针", mouse.x > beforeX)
            assertTrue("下方留白拖动应能向下移动指针", mouse.y > beforeY)

            touch(MotionEvent.ACTION_UP, 460f, 950f, downTime + 40)

            // 画面上方留白同样可以起手拖动，并且方向正确。
            val afterFirstX = mouse.x
            val afterFirstY = mouse.y
            touch(MotionEvent.ACTION_DOWN, 360f, 80f, downTime + 100)
            touch(MotionEvent.ACTION_MOVE, 310f, 40f, downTime + 120)
            assertTrue("上方留白拖动应能向左移动指针", mouse.x < afterFirstX)
            assertTrue("上方留白拖动应能向上移动指针", mouse.y < afterFirstY)
            touch(MotionEvent.ACTION_UP, 310f, 40f, downTime + 140)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}