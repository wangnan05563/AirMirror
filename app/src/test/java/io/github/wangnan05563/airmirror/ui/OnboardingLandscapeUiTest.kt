package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Context
import android.view.View
import android.widget.ScrollView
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
import org.robolectric.annotation.GraphicsMode

/**
 * T08593：横屏向导底部文字/按钮被裁。
 *
 * 回归点：卡片必须整体落在可滚动内容里，内容高于视口时可滚到底，
 * 滚到底后「下一步」完整进入视口；竖屏仍不需要滚动、卡片垂直居中。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h360dp-320dpi")
class OnboardingLandscapeUiTest {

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
        val store = DeviceStore(ApplicationProvider.getApplicationContext<Context>())
        store.setFirstLaunch(true)
        val a = Robolectric.buildActivity(ReceiverActivity::class.java).setup().get()
        layout(a)
        return a
    }

    private fun layout(a: Activity) {
        val decor = a.window.decorView
        val w = a.resources.displayMetrics.widthPixels
        val h = a.resources.displayMetrics.heightPixels
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, w, h)
    }

    private fun field(activity: Activity, name: String): Any {
        val f = ReceiverActivity::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(activity)!!
    }

    @Test
    fun landscapeOnboardingScrollsToBottomButtons() {
        val a = setup()
        val onboarding = field(a, "onboarding") as View
        val scroll = field(a, "onboardScroll") as ScrollView
        val next = field(a, "onboardNext") as View
        val holder = scroll.getChildAt(0)

        assertEquals(View.VISIBLE, onboarding.visibility)
        assertEquals("滚动区必须铺满向导页", onboarding.height, scroll.height)
        // 顶部要给右上「跳过全部」留位置，否则会压住第一步提示
        assertTrue(scroll.paddingTop >= OnboardingLayoutPolicy.TOUCH_TARGET_DP)
        // 卡片整体在内容区内，没有被父容器裁掉
        assertTrue("卡片底部超出滚动内容", next.bottom <= holder.height)

        val viewport = scroll.height - scroll.paddingTop - scroll.paddingBottom
        if (holder.height > viewport) {
            assertTrue("内容高于视口时必须可向下滚", scroll.canScrollVertically(1))
            scroll.scrollTo(0, holder.height)
            assertTrue(scroll.scrollY > 0)
        }
        // 滚到底：主按钮完整落在视口内（含顶部「跳过全部」留位与底部安全边）
        val screenTop = next.top - scroll.scrollY + scroll.paddingTop
        val screenBottom = next.bottom - scroll.scrollY + scroll.paddingTop
        assertTrue("滚到底后「下一步」顶部不可见 screenTop=$screenTop", screenTop >= 0)
        assertTrue(
            "滚到底后「下一步」被底部裁掉 screenBottom=$screenBottom",
            screenBottom <= scroll.height - scroll.paddingBottom + 1,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-320dpi")
    fun portraitOnboardingKeepsCardVisibleWithoutScroll() {
        val a = setup()
        val scroll = field(a, "onboardScroll") as ScrollView
        val next = field(a, "onboardNext") as View
        val holder = scroll.getChildAt(0)

        assertTrue("竖屏内容不该撑出滚动范围", !scroll.canScrollVertically(1))
        val screenBottom = next.bottom - scroll.scrollY + scroll.paddingTop
        assertTrue(
            "竖屏「下一步」应在首屏可见 screenBottom=$screenBottom",
            screenBottom <= scroll.height - scroll.paddingBottom + 1,
        )
        assertTrue("竖屏「下一步」不该被顶部留位压住", next.top - scroll.scrollY + scroll.paddingTop >= 0)
    }
}
