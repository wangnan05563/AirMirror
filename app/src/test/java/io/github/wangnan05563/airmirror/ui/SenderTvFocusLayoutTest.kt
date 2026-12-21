package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import io.github.wangnan05563.airmirror.net.DeviceRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** T09197：盒子端横屏焦点（D-pad / 确认 / 返回）与 1080p/1440p/2160p 布局不溢出回归。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SenderTvFocusLayoutTest {

    @Test
    @Config(qualifiers = "w960dp-h540dp-320dpi")
    fun `1080p 横屏焦点进入页面并可确认展开设备`() = verifyTvLandscape(1920, 1080)

    @Test
    @Config(qualifiers = "w1280dp-h720dp-320dpi")
    fun `1440p 横屏布局不溢出`() = verifyTvLandscape(2560, 1440)

    @Test
    @Config(qualifiers = "w1920dp-h1080dp-320dpi")
    fun `2160p 横屏布局不溢出`() = verifyTvLandscape(3840, 2160)

    private fun verifyTvLandscape(width: Int, height: Int) {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        layout(a, width, height)
        ShadowLooper.idleMainLooper()

        assertTrue("横屏宽屏必须按 TV 模式排版", TvFocus.isTvMode(a))
        assertTrue("滚动容器不能抢走遥控器焦点", !(field(a, "listScroller") as View).isFocusable)

        val title = findText(a.window.decorView, "投到其他设备")!!
        val entry = findText(a.window.decorView, "用码连接")!!
        val direct = field(a, "addressConnectButton") as View
        assertEquals("直接连接图标按钮无可见文字", "", (direct as android.widget.Button).text.toString())
        assertEquals(A11yCopy.addressConnect(), direct.contentDescription.toString())
        assertInside(width, height, title, "标题")
        assertInside(width, height, entry, "用码连接")
        assertInside(width, height, direct, "直接连接")
        assertInside(width, height, field(a, "crossNetRow") as View, "跨网入口")
        assertInside(width, height, field(a, "updateRow") as View, "检查更新")

        // 初始焦点由 TvFocus 落到首个可见可交互控件（跳过输入框），并且有 2dp 焦点描边而不是失焦不可见。
        val focused = a.window.decorView.findFocus()
        assertNotNull("遥控器焦点必须能进入页面", focused)
        assertTrue(
            "初始焦点必须是可见控件: text=${(focused as? android.widget.TextView)?.text} vis=${focused.visibility}",
            isShownUpTo(focused!!, a.window.decorView),
        )
        assertTrue("初始焦点不应落在输入框", focused !is EditText)
        assertEquals("无设备时初始焦点落在「用码连接」", entry.id, focused.id)
        assertTrue("初始焦点必须有焦点高亮", focused.background is GradientDrawable)
        assertNull("焦点态必须摘掉 MaterialButton 默认 tint", focused.backgroundTintList)

        // 横向行内左右互链，纵向按视觉顺序从投屏码行 → 直连地址行 → 跨网 → 检查更新。
        val codeInput = field(a, "codeInput") as EditText
        val addressInput = field(a, "addressInput") as EditText
        val crossNet = field(a, "crossNetRow") as View
        val update = field(a, "updateRow") as View
        assertTrue("输入框应纳入焦点链", codeInput.isFocusable)
        assertEquals("用码连接→左→投屏码输入框", codeInput.id, entry.nextFocusLeftId)
        assertEquals("投屏码输入框→右→用码连接", entry.id, codeInput.nextFocusRightId)
        assertEquals("投屏码行→下→直连地址行", addressInput.id, codeInput.nextFocusDownId)
        assertEquals("直连地址行→上→投屏码行", codeInput.id, addressInput.nextFocusUpId)
        assertEquals("直连地址行→下→跨网入口", crossNet.id, addressInput.nextFocusDownId)
        assertEquals("跨网入口→下→检查更新", update.id, crossNet.nextFocusDownId)
        // 输入框内方向键：空输入时左右能离开输入框，上下切到相邻行，而不是被光标吞掉。
        codeInput.requestFocus()
        assertTrue(TvFocus.moveFocusFromInput(codeInput, android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("空输入按右键应切到「用码连接」", entry.id, a.window.decorView.findFocus()?.id)
        assertTrue(TvFocus.moveFocus(entry, View.FOCUS_LEFT))
        assertEquals("按钮按左键应回到输入框", codeInput.id, a.window.decorView.findFocus()?.id)
        assertTrue(TvFocus.moveFocusFromInput(codeInput, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals("输入框按下应切到直连地址行", addressInput.id, a.window.decorView.findFocus()?.id)

        // 列表加入一台设备：卡片进入左栏焦点链，确认后展开动作并把焦点送到「镜像屏幕」。
        val devices = field(a, "devices") as DeviceRegistry
        devices.report("fp-1", "客厅电视", "AMRC", "192.168.50.20:41523")
        invoke(a, "renderList")
        layout(a, width, height)
        ShadowLooper.idleMainLooper()
        val header = a.window.decorView.findViewWithTag<View>("sender-header:fp-1")
        assertNotNull("设备卡片应渲染", header)
        assertInside(width, height, header!!, "设备卡片")
        assertEquals("左栏首项→右→右栏首项", codeInput.id, header.nextFocusRightId)
        assertEquals("右栏首项→左→左栏首项", header.id, codeInput.nextFocusLeftId)
        header.requestFocus()
        ShadowLooper.idleMainLooper()
        header.performClick()
        layout(a, width, height)
        ShadowLooper.idleMainLooper()
        val mirror = a.window.decorView.findViewWithTag<View>("sender-action:fp-1:MIRROR")
        assertNotNull("确认设备后应展开镜像动作", mirror)
        assertInside(width, height, mirror!!, "镜像屏幕")
        assertEquals("确认展开后焦点应落到镜像屏幕", mirror.id, a.window.decorView.findFocus()?.id)
        assertTrue("镜像屏幕按钮必须有焦点高亮", mirror.background is GradientDrawable)

        // 返回键必须能退出该页（默认 finish），不吞键。
        a.onBackPressed()
        ShadowLooper.idleMainLooper()
        assertTrue("返回键应关闭投到其他设备页", a.isFinishing)
    }

    private fun layout(a: Activity, width: Int, height: Int) {
        val decor = a.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, width, height)
        ShadowLooper.idleMainLooper()
    }

    private fun assertInside(width: Int, height: Int, v: View, label: String) {
        val loc = IntArray(2)
        v.getLocationInWindow(loc)
        val left = loc[0]
        val top = loc[1]
        val right = left + v.width
        val bottom = top + v.height
        println("T09197 $label bounds=[$left,$top][$right,$bottom] in ${width}x$height")
        assertTrue("$label 未显示", v.width > 0 && v.height > 0 && isShownUpTo(v, v.rootView))
        assertTrue("$label 超出屏幕: [$left,$top][$right,$bottom] in ${width}x$height", left >= 0 && top >= 0 && right <= width && bottom <= height)
    }

    private fun isShownUpTo(v: View, root: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur.visibility != View.VISIBLE) return false
            if (cur === root) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun findText(root: View, target: String): TextView? {
        if (root is TextView && root.text?.toString() == target) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) findText(root.getChildAt(i), target)?.let { return it }
        return null
    }

    private fun field(a: Activity, name: String): Any =
        a.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(a)!!

    private fun invoke(a: Activity, name: String) {
        a.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(a)
    }
}