package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T08601：压在投屏画面上的提示文字必须自带足够不透明的底，不能只靠半透明字色。
 *
 * 黑屏（纯黑画面）与白屏（纯白画面）是两端最差情形：浮层文字都要在两端过 WCAG AAA 的 7:1，
 * 这样「背景黑色与字体颜色冲突」这类问题在令牌层就被拦住，不依赖某台设备的观感。
 */
class OverlayHintContrastTest {

    private val pureBlack = 0xFF000000.toInt()
    private val pureWhite = 0xFFFFFFFF.toInt()

    @Test
    fun overlayLayerIsOpaqueEnoughToCarryText() {
        // 90% 页底：留给底层画面 10%，再低就会把半透明字色叠回画面本身
        assertTrue((StatusColors.BAR_LAYER ushr 24 and 0xFF) >= 0xE0)
    }

    @Test
    fun overlayTextPassesAaaOnPureBlackScreen() {
        val layer = StatusColors.composite(StatusColors.BAR_LAYER, pureBlack)
        assertTrue(
            "黑屏上浮层文字对比度不足: ${StatusColors.contrast(StatusColors.overlayText(), layer)}",
            StatusColors.contrast(StatusColors.overlayText(), layer) >= 7.0,
        )
    }

    @Test
    fun overlayTextPassesAaaOnPureWhiteScreen() {
        val layer = StatusColors.composite(StatusColors.BAR_LAYER, pureWhite)
        assertTrue(
            "白屏上浮层文字对比度不足: ${StatusColors.contrast(StatusColors.overlayText(), layer)}",
            StatusColors.contrast(StatusColors.overlayText(), layer) >= 7.0,
        )
    }

    @Test
    fun qualityBadgeUsesTheOverlayPairNotSecondaryText() {
        // T08601 的改动点：角标文字与底色都走 StatusColors 的浮层规则
        assertEquals(0xFFFFFFFF.toInt(), StatusColors.overlayText())
        assertTrue((StatusColors.BAR_LAYER ushr 24 and 0xFF) >= 0xE0)
    }

    @Test
    fun overlayTextIsThemeIndependent() {
        // 浅色主题的正文色是深蓝黑，压在深色浮层上不可读；浮层白字必须固定。
        listOf(ThemeId.LIGHT, ThemeId.MIDNIGHT).forEach { id ->
            ThemeRuntime.set(id)
            assertEquals("主题 $id 下浮层字色必须为纯白", 0xFFFFFFFF.toInt(), StatusColors.overlayText())
        }
        ThemeRuntime.set(ThemeId.MIDNIGHT)
    }
}
