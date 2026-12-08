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
 * T08576 / AC-10：文件访问必须独立授权、默认关闭。
 * 打开「允许被控制」不能顺带打开文件访问；文件行关闭时应说明入口在重连后才会出现。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-320dpi")
class FileAccessSettingsUiTest {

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
        open.invoke(activity, "files")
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
    fun fileAccessIsOffByDefaultEvenWhenControlIsEnabled() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).apply {
            setFirstLaunch(false)
            // 模拟「控制已授权」的总开关已打开：文件访问不得被顺带打开。
            saveControlEnabled(true)
        }
        val a = setup()
        val store = field(a, "store") as DeviceStore
        assertTrue(store.controlEnabled())
        assertFalse("文件访问必须独立授权且默认关闭", store.fileAccessEnabled())

        val panel = openSettings(a)
        assertTrue("设置页要有独立文件分组", texts(panel).any { it.text.contains("文件传输") })
        val row = field(a, "fileAccessRow") as TextView
        assertTrue(row.text.contains("已关闭（默认）"))
        assertTrue("开启前要说明与控制的区别：" + row.text, row.text.contains("控制"))
    }

    @Test
    fun turningFileAccessOnPersistsAndOffAgainTakesEffect() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        openSettings(a)
        val row = field(a, "fileAccessRow") as TextView

        row.performClick()
        assertTrue("点击必须当场落盘", store.fileAccessEnabled())
        assertTrue(row.text.contains("已开启"))
        assertTrue(
            "开启后要说明入口何时出现",
            (field(a, "cornerHint") as TextView).text.contains("重新连接"),
        )

        row.performClick()
        assertFalse(store.fileAccessEnabled())
        assertTrue(row.text.contains("已关闭（默认）"))
    }

    @Test
    fun taskRowExplainsMissingConnectionWithoutACast() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        openSettings(a)
        val row = field(a, "fileTaskRow") as TextView
        assertTrue("未连接时要说明原因：" + row.text, row.text.contains("未连接"))
    }
}
