package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import io.github.wangnan05563.airmirror.R

/**
 * 右上角快捷面板入口：圆形品牌 Logo 按钮（默认收起快捷面板）。
 * 品牌 PNG 由 [R.drawable.brand_mark_furry] 裁进白底圆形内；面板展开时外圈描主色环作为选中反馈。
 */
class BrandLogoButton(context: Context) : Button(context) {

    private val logo = ContextCompat.getDrawable(context, R.drawable.brand_mark_furry)?.mutate()
    private val clipPath = Path()
    private val logoRect = RectF()
    private var panelOpen = false

    init {
        text = ""
        isAllCaps = false
        minWidth = 0
        minHeight = 0
        minimumWidth = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        stateListAnimator = null
        background = circleBackground(false)
        elevation = dp(5).toFloat()
        isClickable = true
        isFocusable = true
    }

    fun setPanelOpen(open: Boolean) {
        if (panelOpen == open) return
        panelOpen = open
        background = circleBackground(open)
        invalidate()
    }

    val isPanelOpen: Boolean get() = panelOpen

    private fun circleBackground(open: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Theme.TEXT_ON_DARK)
        if (open) {
            setStroke(dp(2), Theme.ACCENT)
        } else {
            setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.ACCENT, 0x55))
        }
    }

    override fun onDraw(canvas: Canvas) {
        // 背景圆由 View.draw 的 drawBackground 完成；这里只画被裁进圆内的品牌 Logo。
        val drawable = logo ?: return
        val inset = dp(4).toFloat()
        logoRect.set(inset, inset, width - inset, height - inset)
        clipPath.reset()
        clipPath.addOval(logoRect, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(clipPath)
        drawable.setBounds(
            logoRect.left.toInt(),
            logoRect.top.toInt(),
            logoRect.right.toInt(),
            logoRect.bottom.toInt(),
        )
        drawable.draw(canvas)
        canvas.restoreToCount(save)
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)
}