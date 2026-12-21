package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.graphics.Insets
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T06839：页面根视图接线校验——系统栏尺寸下发后，顶部/底部内边距必须真的增长。
 *
 * 只测「不变量」：基准内边距 + 系统栏；系统栏为 0 时一点都不能变（老系统不能出现双重留白）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class SystemBarsApplyTest {

    private fun contentRoot(activity: Activity): View =
        activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)

    private fun systemBars(top: Int, bottom: Int): WindowInsets =
        WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, top, 0, bottom))
            .build()

    private fun withIme(top: Int, bottom: Int, imeBottom: Int): WindowInsets =
        WindowInsets.Builder()
            .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, top, 0, bottom))
            .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, imeBottom))
            .build()

    private fun assertInsetsApplied(activity: Activity) {
        val root = contentRoot(activity)
        val baseLeft = root.paddingLeft
        val baseTop = root.paddingTop
        val baseRight = root.paddingRight
        val baseBottom = root.paddingBottom

        // 老系统/非 edge-to-edge：系统栏为 0，内边距保持页面原值
        root.dispatchApplyWindowInsets(systemBars(0, 0))
        assertEquals(baseTop, root.paddingTop)
        assertEquals(baseBottom, root.paddingBottom)

        // edge-to-edge：状态栏 72px + 导航栏 48px 全部让位
        root.dispatchApplyWindowInsets(systemBars(72, 48))
        assertEquals(baseLeft, root.paddingLeft)
        assertEquals(baseRight, root.paddingRight)
        assertEquals(baseTop + 72, root.paddingTop)
        assertEquals(baseBottom + 48, root.paddingBottom)
        assertNotEquals(baseTop, root.paddingTop)
    }

    @Test
    fun `main page root avoids system bars`() {
        assertInsetsApplied(Robolectric.buildActivity(MainActivity::class.java).setup().get())
    }

    @Test
    fun `about page root avoids system bars`() {
        assertInsetsApplied(Robolectric.buildActivity(AboutActivity::class.java).setup().get())
    }

    @Test
    fun `sender page root avoids keyboard and restores after keyboard hides`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        val root = contentRoot(a)
        val baseBottom = root.paddingBottom

        root.dispatchApplyWindowInsets(systemBars(72, 48))
        assertEquals(baseBottom + 48, root.paddingBottom)

        // 键盘弹起：底部内边距按 IME 高度增长（与导航栏取较大值，不重复叠加）
        root.dispatchApplyWindowInsets(withIme(72, 48, 900))
        assertEquals(baseBottom + 900, root.paddingBottom)

        // 键盘收起：回到仅导航栏避让
        root.dispatchApplyWindowInsets(systemBars(72, 48))
        assertEquals(baseBottom + 48, root.paddingBottom)
    }
}
