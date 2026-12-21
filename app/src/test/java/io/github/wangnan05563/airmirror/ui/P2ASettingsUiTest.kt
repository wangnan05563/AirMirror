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
import org.junit.Assert.assertEquals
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

/** T06620：P2A 权限向导必须在设置页可见、总开关可点击且状态落盘。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-320dpi")
class P2ASettingsUiTest {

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
        open.invoke(activity, "remote")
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
    fun wizardShowsP2aSectionAndPersistsControlSwitch() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        store.saveControlEnabled(false)
        val panel = openSettings(a)

        assertTrue(texts(panel).any { it.text == "P2A 远程控制" })
        val status = field(a, "p2aStatusLine") as TextView
        val controlRow = field(a, "p2aControlRow") as TextView
        val accessibilityRow = field(a, "p2aAccessibilityRow") as TextView
        assertTrue(status.text.contains("先开启「允许被控制」"))
        assertTrue(controlRow.text.contains("已关闭"))
        assertTrue(accessibilityRow.text.contains("无障碍手势注入"))
        assertTrue(accessibilityRow.text.contains("点击去设置"))

        controlRow.performClick()
        assertTrue(store.controlEnabled())
        assertTrue(controlRow.text.contains("已开启"))
    }

    @Test
    fun buttonFeedbackRowsPersistAndSyncToOverlay() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        store.saveHapticFeedbackEnabled(true)
        store.saveSoundFeedbackEnabled(true)
        val panel = openSettings(a)

        assertTrue(texts(panel).any { it.text == "按钮反馈" })
        val hapticRow = field(a, "hapticFeedbackRow") as TextView
        val soundRow = field(a, "soundFeedbackRow") as TextView
        val overlay = field(a, "controlOverlay") as ControlOverlayView
        assertTrue(hapticRow.text.contains("已开启（默认）"))
        assertTrue(soundRow.text.contains("已开启（默认）"))
        assertTrue(overlay.buttonFeedback.hapticEnabled)
        assertTrue(overlay.buttonFeedback.soundEnabled)

        hapticRow.performClick()

        assertFalse(store.hapticFeedbackEnabled())
        assertFalse(overlay.buttonFeedback.hapticEnabled)
        assertTrue("关闭震动不应影响音效", overlay.buttonFeedback.soundEnabled)
        assertTrue(hapticRow.text.contains("已关闭"))
        assertEquals("震动反馈已关闭", (field(a, "cornerHint") as TextView).text.toString())

        soundRow.performClick()

        assertFalse(store.soundFeedbackEnabled())
        assertFalse(overlay.buttonFeedback.soundEnabled)
        assertTrue(soundRow.text.contains("已关闭"))
        assertEquals("音效反馈已关闭", (field(a, "cornerHint") as TextView).text.toString())

        // 落盘后重建 store 仍保持关闭，默认全开只在首次使用生效。
        val reopened = DeviceStore(ApplicationProvider.getApplicationContext<Context>())
        assertFalse(reopened.hapticFeedbackEnabled())
        assertFalse(reopened.soundFeedbackEnabled())
    }

    @Test
    fun accessibilityRowBeforeOptInOnlyShowsWizardHint() {
        DeviceStore(ApplicationProvider.getApplicationContext<Context>()).setFirstLaunch(false)
        val a = setup()
        val store = field(a, "store") as DeviceStore
        store.saveControlEnabled(false)
        openSettings(a)
        val accessibilityRow = field(a, "p2aAccessibilityRow") as TextView
        accessibilityRow.performClick()
        assertEquals("请先开启「允许被控制」", (field(a, "cornerHint") as TextView).text.toString())
    }
}
