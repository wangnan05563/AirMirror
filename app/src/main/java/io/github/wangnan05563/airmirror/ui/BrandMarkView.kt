package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import io.github.wangnan05563.airmirror.R

/**
 * UI-07 品牌标记：显示 3D 毛发版 AirMirror 标志，与启动图标、安装包、PC 窗口同一张母版。
 *
 * - 位图来自 `res/drawable-nodpi/brand_mark_furry.png`，由 `scripts/gen-branding.py` 从
 *   `branding/logo-3d-furry-master.png` 生成，不手改资源；
 * - 布局按正方形排布（24dp），绘制时按短边等比居中，圆角底与两屏不会被裁切；
 * - 纯装饰，调用方用 [A11y.decorative] 从无障碍树移除；位图解码失败时退回线性「A」。
 */
class BrandMarkView(context: Context) : View(context) {

    private val mark: Bitmap? =
        BitmapFactory.decodeResource(context.resources, R.drawable.brand_mark_furry)

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val fallbackStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.ACCENT
        style = Paint.Style.STROKE
        strokeWidth = Theme.dp(context, FocusPolicy.OUTLINE_DP).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val dest = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val bitmap = mark
        if (bitmap == null) {
            drawFallback(canvas, w, h)
            return
        }
        val side = minOf(w, h)
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        dest.set(left, top, left + side, top + side)
        canvas.drawBitmap(bitmap, null, dest, bitmapPaint)
    }

    /** 资源缺失时的兜底：原线性「A」，保证界面不出现空白位。 */
    private fun drawFallback(canvas: Canvas, w: Float, h: Float) {
        val padX = w * 0.16f
        val padY = h * 0.14f
        canvas.drawLine(padX, h - padY, w / 2f, padY, fallbackStroke)
        canvas.drawLine(w / 2f, padY, w - padX, h - padY, fallbackStroke)
        canvas.drawLine(w * 0.31f, h * 0.63f, w * 0.69f, h * 0.63f, fallbackStroke)
    }
}
