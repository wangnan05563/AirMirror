package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** T09203：连接与授权等设置 Sheet 必须始终不透明，并在任意宽度下把文本留在安全区内。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-420dpi")
class BottomSheetPanelTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun lightTheme() = ThemeRuntime.set(ThemeId.LIGHT)

    @After
    fun restoreTheme() = ThemeRuntime.set(ThemeId.MIDNIGHT)

    private fun layout(panel: BottomSheetPanel, width: Int = 720, height: Int = 1280) {
        ShadowLooper.idleMainLooper()
        repeat(2) {
            panel.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
            )
            panel.layout(0, 0, width, height)
            ShadowLooper.idleMainLooper()
        }
    }

    private fun textRow(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 24f
        isClickable = true
        isFocusable = true
        UiKit.touchTarget(this)
    }

    @Test
    fun sheetAndContentHostStayOpaqueOverUnderlyingSettingsPage() {
        val panel = BottomSheetPanel(
            context,
            horizontalInsetPx = Theme.dp(context, Theme.SPACE_XL_DP),
            bottomInsetPx = Theme.dp(context, Theme.SPACE_SM_DP),
        )
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(textRow("每次确认"), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.show("连接与授权", content, null)
        layout(panel)

        val sheet = panel.getChildAt(1) as LinearLayout
        val sheetBackground = sheet.background as GradientDrawable
        val sheetColor = sheetBackground.color?.defaultColor
        assertNotNull("Sheet 必须有实体背景色", sheetColor)
        assertEquals("Sheet 背景必须完全不透明", 255, Color.alpha(sheetColor!!))
        assertEquals(1f, sheet.alpha, 0.001f)

        val contentHost = content.parent as FrameLayout
        val hostColor = (contentHost.background as ColorDrawable).color
        assertEquals("内容宿主必须与 Sheet 同色且不透明，不能透出底层首页", 255, Color.alpha(hostColor))
        assertEquals(Theme.SURFACE, hostColor)
    }

    @Test
    fun longTextWrapsInsideInteractiveRowWithHorizontalInset() {
        val panel = BottomSheetPanel(context)
        val longText = "连接与授权新设备首次连接由电视确认；已信任设备 30 天内免确认 " + "A".repeat(160)
        val row = textRow(longText)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.show("连接与授权", content, null)
        layout(panel, width = 560)

        val minInset = Theme.dp(context, 12)
        assertTrue("可点击行必须有左右内边距，聚焦描边不能贴住首字", row.paddingLeft >= minInset && row.paddingRight >= minInset)
        assertEquals(Layout.BREAK_STRATEGY_SIMPLE, row.breakStrategy)
        val layout = row.layout
        assertNotNull(layout)
        val textLayout = layout!!
        assertTrue("超长连续字符必须折行而不是溢出", textLayout.lineCount > 1)
        val available = row.width - row.paddingLeft - row.paddingRight
        assertTrue(available > 0)
        for (line in 0 until textLayout.lineCount) {
            assertEquals("不能以省略号吞掉内容", 0, textLayout.getEllipsisCount(line))
            assertTrue(
                "第 $line 行宽度 ${textLayout.getLineWidth(line)} 超出可用宽度 $available",
                textLayout.getLineWidth(line) <= available + 1f,
            )
        }
    }

    @Test
    fun scrimClickClosesSheetAndClearsAnyVisualOffset() {
        val panel = BottomSheetPanel(context)
        panel.show("连接与授权", textRow("每次确认"), null)
        layout(panel)
        val scrim = panel.getChildAt(0)
        val sheet = panel.getChildAt(1)
        sheet.translationY = 96f
        sheet.alpha = 0.5f

        scrim.performClick()

        assertFalse(panel.isShowing)
        assertEquals(0f, sheet.translationY, 0.001f)
        assertEquals(1f, sheet.alpha, 0.001f)
        assertNull(panel.contentView)
    }

    @Test
    fun scrimAndSheetContainersNeverBecomeFocusChromeTargets() {
        val container = FrameLayout(context)
        val panel = BottomSheetPanel(context)
        container.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        TvFocus.applyTree(container, requestInitialFocus = false, focusScale = false)
        panel.show("连接与授权", textRow("每次确认"), null)
        layout(panel)

        val scrim = panel.getChildAt(0)
        val sheet = panel.getChildAt(1)
        assertFalse("拦截触摸的根容器不能被 TvFocus 变成可聚焦控件", panel.isFocusable || panel.isFocusableInTouchMode)
        assertFalse("遮罩不能抢占焦点，否则触摸时会被半透明焦点态替换", scrim.isFocusable || scrim.isFocusableInTouchMode)
        assertFalse("白底面板不能成为焦点控件，否则触摸会盖上半透明 FOCUS_FILL", sheet.isFocusable || sheet.isFocusableInTouchMode)
        assertEquals("遮罩保持原始深色", Theme.SCRIM, (scrim.background as ColorDrawable).color)

        scrim.performClick()

        assertFalse("点外部遮罩第一次点击就应关闭 Sheet", panel.isShowing)
    }

    @Test
    fun longContentIsCappedTo88PercentSoOutsideScrimStaysReachable() {
        val panel = BottomSheetPanel(context)
        val content = FrameLayout(context).apply { minimumHeight = 3000 }
        panel.show("连接与授权", content, null)
        layout(panel, width = 720, height = 1200)
        panel.applyHeightCap()
        layout(panel, width = 720, height = 1200)

        val sheet = panel.getChildAt(1)
        val maxHeight = (1200 * 0.88f).toInt()
        assertTrue("长内容必须封顶滚动，不能盖住整个屏幕", sheet.height <= maxHeight)
        assertTrue("封顶后顶部必须保留外部遮罩供点击关闭", sheet.top > 0)
    }

    @Test
    fun opaqueHelperFlattensTranslucentColorToFullAlpha() {
        val flattened = BottomSheetPanel.opaqueOverBackground(0x80123456.toInt())
        assertEquals(255, Color.alpha(flattened))
    }
}