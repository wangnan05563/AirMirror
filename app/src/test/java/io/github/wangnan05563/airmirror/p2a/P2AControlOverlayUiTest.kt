package io.github.wangnan05563.airmirror.p2a

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.view.View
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
    fun `active banner keeps forty eight dp stop and reports stop`() {
        val overlay = P2AControlOverlayView(context)
        var stops = 0
        overlay.onStop = { stops++ }
        overlay.showActive("客厅电脑")
        measure(overlay, context)

        assertTrue(overlay.bannerVisible())
        assertTrue(overlay.bannerTextView().text.toString().contains("电脑正在控制本机"))
        assertTrue(overlay.bannerTextView().text.toString().contains("客厅电脑"))
        assertTrue(overlay.stopAction.height >= Theme.dp(context, 48))
        assertTrue(overlay.stopAction.contentDescription.toString().contains("立即释放"))
        overlay.stopAction.performClick()
        assertEquals(1, stops)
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
