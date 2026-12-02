package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View

/**
 * T06922：PIN 只能画在画布上，不能作为 TextView 文本进入无障碍树 /
 * `uiautomator dump`。读屏用户通过独立的「朗读 PIN」入口按需播报。
 */
class PinDigitsView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
        color = Theme.ACCENT
    }
    private var pin = ""
    private var label = ""

    fun setPin(value: String) {
        pin = value
        label = ""
        invalidate()
    }

    fun setLabel(value: String) {
        label = value
        pin = ""
        invalidate()
    }

    fun setDigitColor(color: Int) {
        paint.color = color
        invalidate()
    }

    fun pin(): String = pin

    fun label(): String = label

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            Theme.CODE_SP,
            resources.displayMetrics,
        )
        val height = (textSize * 1.6f).toInt()
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val text = if (pin.isNotEmpty()) pin.toCharArray().joinToString(" ") else label
        if (text.isEmpty()) return
        paint.textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            Theme.CODE_SP,
            resources.displayMetrics,
        )
        val baseline = height / 2f - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(text, width / 2f, baseline, paint)
    }
}
