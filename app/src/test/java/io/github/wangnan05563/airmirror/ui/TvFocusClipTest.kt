package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T08600：TV 焦点把整行控件按 1.04 放大后，与行等宽的父容器会按默认 `clipChildren`
 * 从边缘裁掉首字（实测「请求控制电脑」只剩「求控制电脑」）。
 * 聚焦时必须临时关掉等宽容器的裁剪，失焦再还原，避免影响后续滚动与其它面板。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvFocusClipTest {

    private fun buildRow(rowWidth: Int?): Pair<LinearLayout, LinearLayout> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val page = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isClickable = true
            setOnClickListener { }
        }
        row.addView(
            TextView(context).apply { text = "请求控制电脑" },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        val params = if (rowWidth == null) {
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 126)
        } else {
            LinearLayout.LayoutParams(rowWidth, 126)
        }
        page.addView(row, params)
        page.measure(
            View.MeasureSpec.makeMeasureSpec(2146, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        page.layout(0, 0, 2146, 600)
        return page to row
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-320dpi")
    fun fullWidthRowRelaxesParentClippingWhileFocusedAndRestoresAfter() {
        val (page, row) = buildRow(rowWidth = null)
        assertEquals("行与页面等宽，父容器默认会裁掉放大后的首字", page.width, row.width)
        TvFocus.applyTree(page, requestInitialFocus = false)
        assertTrue("可点行必须能被 D-pad 聚焦", row.isFocusable)
        assertTrue("页面默认裁剪子控件", page.clipChildren)

        assertTrue(row.requestFocus())
        assertFalse("聚焦放大后，等宽父容器不能再裁剪首字", page.clipChildren)
        assertEquals("聚焦仍按 PRD 轻微放大", 1.04f, row.scaleX, 0.0001f)

        row.clearFocus()
        assertTrue("失焦后必须还原裁剪，避免影响滚动视口", page.clipChildren)
        assertEquals("失焦后缩放复位", 1f, row.scaleX, 0.0001f)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-320dpi")
    fun narrowRowKeepsScalingWithoutTouchingWiderAncestor() {
        val (page, row) = buildRow(rowWidth = 800)
        TvFocus.applyTree(page, requestInitialFocus = false)
        assertTrue(row.requestFocus())
        assertTrue("比行更宽的页面本来就不会裁到行边缘，不动它的裁剪", page.clipChildren)
        assertEquals(1.04f, row.scaleX, 0.0001f)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-320dpi")
    fun paddedScrollViewStopsClippingFocusedRowAtPaddingEdge() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scroll = ScrollView(context).apply {
            clipToPadding = true
            setPadding(63, 0, 63, 0)
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            isClickable = true
            setOnClickListener { }
        }
        row.addView(
            TextView(context).apply { text = "请求控制电脑" },
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        scroll.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(2146, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        scroll.layout(0, 0, 2146, 600)
        TvFocus.applyTree(scroll, requestInitialFocus = false)

        assertTrue(scroll.clipToPadding)
        assertTrue(row.requestFocus())
        assertFalse("滚动视口不能再按内边距把放大后的首字裁掉", scroll.clipToPadding)
        row.clearFocus()
        assertTrue("失焦后滚动视口恢复裁剪，滚动内容不会画进内边距", scroll.clipToPadding)
    }
}
