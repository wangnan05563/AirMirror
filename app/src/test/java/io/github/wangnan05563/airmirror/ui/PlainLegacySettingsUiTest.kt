package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.shadows.ShadowLooper

/**
 * T06828 项③：「没交换公钥就整段明文」不能是默认状态，也不能悄悄发生。
 * 设置页要有一行明文兼容开关：默认关闭、点开当场落盘，并且文案把「画面与投屏码都不加密」说在前面。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-320dpi")
class PlainLegacySettingsUiTest {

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

    private fun setup(): Activity {
        val a = Robolectric.buildActivity(ReceiverActivity::class.java).setup().get()
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, w, h)
        return a
    }

    private fun field(activity: Activity, name: String): Any {
        val f = ReceiverActivity::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(activity)!!
    }

    private fun openSettings(activity: Activity): View {
        val m = ReceiverActivity::class.java.getDeclaredMethod("showSettings").apply { isAccessible = true }
        m.invoke(activity)
        val open = ReceiverActivity::class.java.getDeclaredMethod("openSettingsSheet", String::class.java).apply { isAccessible = true }
        open.invoke(activity, "access")
        ShadowLooper.idleMainLooper()
        return (field(activity, "settingsSheet") as BottomSheetPanel).contentView!!
    }

    private fun texts(root: View): List<TextView> {
        val out = ArrayList<TextView>()
        fun walk(v: View) {
            if (v is TextView && v.visibility == View.VISIBLE) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    @Test
    fun plainLegacyIsOffByDefaultAndTheRowStatesTheCost() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        assertFalse("明文兼容必须默认关闭", store.plainLegacyEnabled())

        val panel = openSettings(a)
        assertTrue("设置页要有「兼容性」这一段", texts(panel).any { it.text == "兼容性" })
        val row = field(a, "plainLegacyRow") as TextView
        assertTrue(row.text.contains("已关闭（默认）"))
        assertTrue("要说明会被拒的是没交换公钥的老发送端：" + row.text, row.text.contains("不加密"))
    }

    @Test
    fun turningTheRowOnPersistsAndWarnsInPlace() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        openSettings(a)
        val row = field(a, "plainLegacyRow") as TextView

        row.performClick()
        assertTrue("点击必须当场落盘", store.plainLegacyEnabled())
        assertTrue(row.text.contains("已开启"))
        assertTrue("开启态要把代价写在脸上：" + row.text, row.text.contains("画面与投屏码都是明文"))
        assertTrue(
            "角标提示同步给出风险提示",
            (field(a, "cornerHint") as TextView).text.contains("不加密"),
        )

        row.performClick()
        assertFalse(store.plainLegacyEnabled())
        assertTrue(row.text.contains("已关闭（默认）"))
    }
}
