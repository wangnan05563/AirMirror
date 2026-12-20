package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlin.math.min

/**
 * A2P 控制画面上的半透明虚拟鼠标指针（T08614）。
 *
 * 只负责画指针与按键反馈，不消费任何触摸；触摸仍由全屏 [ReceiverActivity] 的
 * 手势层处理。颜色使用语义令牌，左右键按下时用不同色环区分，保证深浅底色都可辨。
 */
class VirtualMouseCursorView(context: Context) : View(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Color.argb(180, 0, 0, 0)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(205, 255, 255, 255)
    }
    private val leftRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Theme.ACCENT
    }
    private val rightRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        color = Theme.DANGER
    }
    private val ringBounds = RectF()
    private val pointerPath = Path()

    private var surfaceLeft = 0f
    private var surfaceTop = 0f
    private var surfaceWidth = 0f
    private var surfaceHeight = 0f
    private var sourceRotated = false
    private var nx = 0.5f
    private var ny = 0.5f
    private var pressed: ControlGestureRecognizer.Button? = null
    private val clearLeftFlash = Runnable {
        if (pressed == ControlGestureRecognizer.Button.LEFT) {
            pressed = null
            invalidate()
        }
    }

    init {
        visibility = View.GONE
        isClickable = false
        isFocusable = false
        A11y.decorative(this)
    }

    fun setSurface(left: Int, top: Int, width: Int, height: Int) =
        setSurface(left, top, width, height, rotated = false)

    /** [rotated] 为 true 时传入的是画面顺时针旋转 90° 后的可视矩形。 */
    fun setSurface(left: Int, top: Int, width: Int, height: Int, rotated: Boolean) {
        surfaceLeft = left.toFloat()
        surfaceTop = top.toFloat()
        surfaceWidth = width.toFloat()
        surfaceHeight = height.toFloat()
        sourceRotated = rotated
        invalidate()
    }

    fun showAt(x: Float, y: Float) {
        nx = x.coerceIn(0f, 1f)
        ny = y.coerceIn(0f, 1f)
        visibility = View.VISIBLE
        invalidate()
    }

    fun hide() {
        handler.removeCallbacks(clearLeftFlash)
        pressed = null
        visibility = View.GONE
        invalidate()
    }

    /** 右键按住期间持续显示色环；左键单击只闪 120ms。 */
    fun setPressed(button: ControlGestureRecognizer.Button?) {
        handler.removeCallbacks(clearLeftFlash)
        pressed = button
        invalidate()
        if (button == ControlGestureRecognizer.Button.LEFT) {
            // 复用最短的 120ms 动效令牌，快速闪一下但不拖慢下一次点击。
            handler.postDelayed(clearLeftFlash, Theme.DURATION_FOCUS_MS)
        }
    }

    fun flashLeft() = setPressed(ControlGestureRecognizer.Button.LEFT)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (visibility != View.VISIBLE || surfaceWidth <= 0f || surfaceHeight <= 0f) return
        val (px, py) = if (sourceRotated) {
            // 原始画面顺时针转 90°：原始左上角落到可视区域右上角。
            (surfaceLeft + (1f - ny) * surfaceWidth) to (surfaceTop + nx * surfaceHeight)
        } else {
            (surfaceLeft + nx * surfaceWidth) to (surfaceTop + ny * surfaceHeight)
        }

        val scale = min(width, height) / 640f
        val unit = dp(1f) * scale.coerceIn(0.7f, 1.6f)
        pointerPath.reset()
        pointerPath.moveTo(px, py)
        pointerPath.lineTo(px, py + 26f * unit)
        pointerPath.lineTo(px + 7f * unit, py + 19f * unit)
        pointerPath.lineTo(px + 14f * unit, py + 28f * unit)
        pointerPath.lineTo(px + 19f * unit, py + 25f * unit)
        pointerPath.lineTo(px + 12f * unit, py + 16f * unit)
        pointerPath.lineTo(px + 22f * unit, py + 16f * unit)
        pointerPath.close()
        canvas.drawPath(pointerPath, outline)
        canvas.drawPath(pointerPath, fill)

        val button = pressed ?: return
        val ringColor = if (button == ControlGestureRecognizer.Button.RIGHT) rightRing else leftRing
        val radius = 17f * unit
        ringBounds.set(px - radius, py - radius, px + radius, py + radius)
        canvas.drawCircle(px, py, radius, ringColor)
        canvas.drawCircle(px, py, 3f * unit, ringColor)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(clearLeftFlash)
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
