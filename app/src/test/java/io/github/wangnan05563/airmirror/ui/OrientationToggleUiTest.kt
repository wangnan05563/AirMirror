package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.receiver.ReceiverHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** T09204：投屏右下角横竖切换图标与设置按钮联动显隐、点击切换方向且保持显示。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class OrientationToggleUiTest {

    private lateinit var store: DeviceStore

    @Before
    fun setUp() {
        resetReceiverHost()
        store = DeviceStore(ApplicationProvider.getApplicationContext<Context>())
        store.setFirstLaunch(false)
        store.saveOrientationSwitchEnabled(true)
        store.saveFollowRotation(true)
    }

    @After
    fun tearDown() {
        store.saveOrientationSwitchEnabled(true)
        store.saveFollowRotation(true)
        resetReceiverHost()
    }

    private fun resetReceiverHost() {
        val f = ReceiverHost::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val host = f.get(null) as? ReceiverHost
        runCatching { host?.session?.stop() }
        runCatching { host?.shutdown() }
        f.set(null, null)
    }

    private fun setup(): ReceiverActivity {
        resetReceiverHost()
        val a = Robolectric.buildActivity(ReceiverActivity::class.java).setup().get()
        val decor = a.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 2400)
        return a
    }

    private fun field(a: Activity, name: String): Any =
        ReceiverActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(a)

    private fun call(a: Activity, name: String, vararg args: Any?) {
        val method = ReceiverActivity::class.java.declaredMethods.first { it.name == name }
        method.isAccessible = true
        method.invoke(a, *args)
    }

    @Test
    fun `toggle icon shares control-bar visibility and flips orientation without hiding`() {
        val a = setup()
        val toggle = field(a, "orientationToggle") as ImageButton
        val settings = field(a, "settingsEntry") as View
        val label = field(a, "labelRow") as TextView

        assertTrue("横竖切换入口文案应收敛为开关行", label.text.toString().startsWith("横竖切换按钮：开"))
        assertEquals("未投屏时切换图标必须隐藏", View.GONE, toggle.visibility)
        assertTrue("切换图标必须无文字", toggle.contentDescription.toString().contains("切换为"))

        // 进入投屏：手机默认隐藏设置入口和横竖切换图标。
        call(a, "onCasting", true, "测试手机")
        assertEquals("投屏初始设置入口应隐藏", View.GONE, settings.visibility)
        assertEquals("投屏初始横竖切换图标应隐藏", View.GONE, toggle.visibility)

        // 轻触屏幕：两者同时显示；切换图标位于右下角且不依赖文字。
        call(a, "toggleSystemBars")
        assertEquals("轻触屏幕后设置入口应显示", View.VISIBLE, settings.visibility)
        assertEquals("轻触屏幕后横竖切换图标应显示", View.VISIBLE, toggle.visibility)

        // 点击切换图标：立即切到横屏，且控制按钮保持显示不被隐藏。
        toggle.performClick()
        assertEquals(
            "竖屏点击后应切到横屏",
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            a.requestedOrientation,
        )
        assertEquals("点击切换图标后图标不能消失", View.VISIBLE, toggle.visibility)
        assertEquals("点击切换图标后设置入口不能消失", View.VISIBLE, settings.visibility)
        assertTrue("切换后描述应提示下一动作", toggle.contentDescription.toString().startsWith("切换为竖屏"))

        // 再点一次：切回竖屏，仍保持控制栏显示。
        toggle.performClick()
        assertEquals(
            "横屏点击后应切回竖屏",
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            a.requestedOrientation,
        )
        assertEquals("再次切换后图标保持显示", View.VISIBLE, toggle.visibility)

        // 再轻触屏幕空白处：两者同时隐藏。
        call(a, "toggleSystemBars")
        assertEquals("再次轻触后设置入口隐藏", View.GONE, settings.visibility)
        assertEquals("再次轻触后横竖切换图标隐藏", View.GONE, toggle.visibility)
    }

    @Test
    fun `disabling orientation switch hides icon without touching settings entry`() {
        store.saveOrientationSwitchEnabled(false)
        val a = setup()
        val toggle = field(a, "orientationToggle") as ImageButton
        val settings = field(a, "settingsEntry") as View

        call(a, "onCasting", true, "测试手机")
        call(a, "toggleSystemBars")
        assertEquals("开关关闭时横竖切换图标应隐藏", View.GONE, toggle.visibility)
        assertEquals("设置入口不受横竖切换开关影响", View.VISIBLE, settings.visibility)

        call(a, "onCasting", false, "")
        assertEquals("退出投屏后设置入口保持可见", View.VISIBLE, settings.visibility)
        assertEquals("退出投屏后横竖切换图标隐藏", View.GONE, toggle.visibility)
    }
}