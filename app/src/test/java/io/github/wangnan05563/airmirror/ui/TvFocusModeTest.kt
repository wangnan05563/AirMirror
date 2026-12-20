package io.github.wangnan05563.airmirror.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** T09204：手机横屏不能被 TV 兜底规则误判，否则投屏控制栏显隐状态机错乱。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvFocusModeTest {

    @Test
    @Config(qualifiers = "w960dp-h411dp-420dpi")
    fun phoneLandscapeStaysPhone() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse("411dp 最小宽度的 1080p 横屏手机不应按 TV 排版", TvFocus.isTvMode(context))
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-320dpi")
    fun largeLandscapeBoxIsStillTv() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("不报 uiMode 的 1080p 盒子仍应走 TV 兜底", TvFocus.isTvMode(context))
    }
}