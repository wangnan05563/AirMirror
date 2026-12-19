package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T06839：系统栏内边距合并规则的单测。
 * 规则本身不碰 Android 框架，这里直接走 JVM，不依赖 Robolectric。
 */
class SystemBarInsetsPolicyTest {

    private val none = SystemBarInsetsPolicy.Padding()

    @Test
    fun `no system bars keeps page padding untouched`() {
        val base = SystemBarInsetsPolicy.Padding(left = 20, top = 48, right = 20, bottom = 20)
        assertEquals(base, SystemBarInsetsPolicy.resolve(base, none))
    }

    @Test
    fun `system bars add on top of page padding`() {
        val base = SystemBarInsetsPolicy.Padding(left = 20, top = 48, right = 20, bottom = 20)
        val bars = SystemBarInsetsPolicy.Padding(top = 66, bottom = 48)
        assertEquals(
            SystemBarInsetsPolicy.Padding(left = 20, top = 114, right = 20, bottom = 68),
            SystemBarInsetsPolicy.resolve(base, bars),
        )
    }

    @Test
    fun `landscape cutout on the side is respected`() {
        val base = SystemBarInsetsPolicy.Padding(left = 24, top = 24, right = 24, bottom = 24)
        val bars = SystemBarInsetsPolicy.Padding(left = 120, right = 120, bottom = 24)
        assertEquals(
            SystemBarInsetsPolicy.Padding(left = 144, top = 24, right = 144, bottom = 48),
            SystemBarInsetsPolicy.resolve(base, bars),
        )
    }

    @Test
    fun `negative system bar reports are clamped to zero`() {
        val base = SystemBarInsetsPolicy.Padding(top = 30, bottom = 30)
        val bars = SystemBarInsetsPolicy.Padding(left = -1, top = -1, right = -1, bottom = -1)
        assertEquals(base, SystemBarInsetsPolicy.resolve(base, bars))
    }

    @Test
    fun `casting ignores transient system bars to keep SurfaceView size stable`() {
        val base = SystemBarInsetsPolicy.Padding(left = 0, top = 0, right = 0, bottom = 0)
        val bars = SystemBarInsetsPolicy.Padding(top = 66, bottom = 48)
        assertEquals(base, SystemBarInsetsPolicy.resolve(base, bars, avoidBars = false))
    }

    @Test
    fun `repeated dispatch resolves from base instead of accumulating`() {
        val base = SystemBarInsetsPolicy.Padding(top = 40, bottom = 40)
        val bars = SystemBarInsetsPolicy.Padding(top = 66, bottom = 48)
        val once = SystemBarInsetsPolicy.resolve(base, bars)
        val twice = SystemBarInsetsPolicy.resolve(base, bars)
        assertEquals(once, twice)
        assertEquals(106, twice.top)
    }
}
