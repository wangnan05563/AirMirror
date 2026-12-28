package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.hypot

/**
 * CrossDesk 风格悬浮鼠标条：左键 / 滚轮 / 右键三枚常驻按键。
 *
 * 2026-12-21 视觉收紧：
 * - 左右键改成铺满胶囊内衬的浅灰圆角块，不再叠画鼠标图标，简洁且可直接按压；
 * - 滚轮收成中间细胶囊 + 滚动线条，上下滑动/轻点带连续滚动动画（线条跟手位移并回弹到刻度）；
 * - 尺寸收紧到 42dp 高，和底栏 icon 工具条并排放在同一行，尽量少挡画面。
 */
class RemoteMouseBar(
    context: Context,
    internal val feedback: ButtonFeedback = ButtonFeedback(),
) : LinearLayout(context) {

    var onButtonDown: ((ControlGestureRecognizer.Button) -> Unit)? = null
    var onButtonMove: ((ControlGestureRecognizer.Button, Float, Float) -> Unit)? = null
    var onButtonUp: ((ControlGestureRecognizer.Button, Boolean) -> Unit)? = null
    var onWheel: ((Int) -> Unit)? = null
    /** 长按约 320ms 后进入鼠标条拖拽，避免按住左右键拖动 PC 鼠标时误触。 */
    var onBarDragStart: (() -> Unit)? = null
    var onBarDragMove: ((Float, Float) -> Unit)? = null
    var onBarDragEnd: (() -> Unit)? = null

    private val left: Button
    private val wheel: WheelScrollButton
    private val right: Button
    private val wheelStepPx: Float
    private var wheelAccum = 0f
    private val barHandler = Handler(Looper.getMainLooper())
    private val barDragRunnable = Runnable { beginBarDrag() }
    private var barDragging = false
    private var pendingButton: ControlGestureRecognizer.Button? = null
    private var pendingButtonView: View? = null
    private var pendingWheel: WheelScrollButton? = null
    private var buttonDownSent = false
    private var lastTouchRawX = 0f
    private var lastTouchRawY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    /** 点按/拖拽分界：slop 内的微小移动不取消长按拖拽计时器，也不发送按键或滚动事件。 */
    private val touchSlop: Float by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(21).toFloat()
            setColor(Theme.TEXT_ON_DARK)
            setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.ACCENT, 0x40))
        }
        elevation = dp(4).toFloat()
        wheelStepPx = dp(22).toFloat()

        left = keyButton(
            "鼠标左键",
            "鼠标左键：轻点单击，按住可拖动鼠标",
            ControlGestureRecognizer.Button.LEFT,
        )
        wheel = wheelButton()
        right = keyButton(
            "鼠标右键",
            "鼠标右键：轻点右键单击，按住可右键拖动",
            ControlGestureRecognizer.Button.RIGHT,
        )
        addView(left, keyLayout().apply { marginEnd = dp(1) })
        addView(wheel, LayoutParams(dp(26), dp(36)).apply { gravity = Gravity.CENTER_VERTICAL })
        addView(right, keyLayout().apply { marginStart = dp(1) })
    }

    /** 左右键：无图标的浅灰大色块直接铺满，保留 36dp 触控面与读屏/长按提示。 */
    private fun keyButton(
        label: String,
        description: String,
        button: ControlGestureRecognizer.Button,
    ): Button = Button(context).apply {
        text = ""
        isAllCaps = false
        minWidth = dp(36)
        minHeight = dp(36)
        minimumWidth = dp(36)
        minimumHeight = dp(36)
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        stateListAnimator = null
        background = keyBackground(false)
        A11y.describe(this, description)
        TooltipCompat.setTooltipText(this, label)
        // TalkBack / D-pad 直接点击等价于一次完整点击；真实触控由 onTouch 分包发送按住/拖动/松开。
        setOnClickListener {
            feedback.onPress(this)
            onButtonDown?.invoke(button)
            onButtonUp?.invoke(button, false)
        }
        setOnTouchListener { view, event -> handleButtonTouch(view, event, button) }
    }

    private fun wheelButton(): WheelScrollButton = WheelScrollButton(context).apply {
        A11y.describe(this, "鼠标滚轮：上下滑动滚动画面，轻点向下滚一格")
        TooltipCompat.setTooltipText(this, "滚轮")
        // 真实触摸由 handleWheelTouch 驱动；这里承接 TalkBack / 键盘点击。
        setOnClickListener {
            feedback.onPress(this)
            rollByNotches(1)
            onWheel?.invoke(1)
        }
        setOnTouchListener { view, event -> handleWheelTouch(view as WheelScrollButton, event) }
    }

    private fun handleButtonTouch(view: View, event: MotionEvent, button: ControlGestureRecognizer.Button): Boolean {
        if (barDragging) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                handleBarDragMove(event)
            } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                barDragging = false
                finishButton(view)
                onBarDragEnd?.invoke()
            } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                barDragging = false
                finishButton(view)
                onBarDragEnd?.invoke()
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                view.background = keyBackground(true)
                view.animate().cancel()
                view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(60L).start()
                feedback.onPress(view)
                lastX = event.rawX
                lastY = event.rawY
                downRawX = event.rawX
                downRawY = event.rawY
                moved = false
                pendingButton = button
                pendingButtonView = view
                pendingWheel = null
                buttonDownSent = false
                armBarDrag(event)
            }
            MotionEvent.ACTION_MOVE -> {
                // 位移超过 touchSlop 前保持长按判定：抖动不取消拖拽计时器，也不提前发按键。
                if (!moved && hypot(event.rawX - downRawX, event.rawY - downRawY) <= touchSlop) return true
                cancelBarDragTimer()
                val dx = event.rawX - lastX
                val dy = event.rawY - lastY
                if (!buttonDownSent && pendingButton != null) {
                    buttonDownSent = true
                    onButtonDown?.invoke(button)
                }
                moved = true
                lastX = event.rawX
                lastY = event.rawY
                if (dx != 0f || dy != 0f) onButtonMove?.invoke(button, dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                cancelBarDragTimer()
                if (!buttonDownSent && pendingButton != null) {
                    buttonDownSent = true
                    onButtonDown?.invoke(button)
                }
                pendingButton = null
                pendingButtonView = null
                buttonDownSent = false
                finishButton(view)
                onButtonUp?.invoke(button, false)
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelBarDragTimer()
                val sendCancel = buttonDownSent
                pendingButton = null
                pendingButtonView = null
                buttonDownSent = false
                finishButton(view)
                if (sendCancel) onButtonUp?.invoke(button, true)
            }
        }
        return true
    }

    private fun finishButton(view: View) {
        view.isPressed = false
        view.background = keyBackground(false)
        view.animate().cancel()
        view.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
            .setInterpolator(OvershootInterpolator(1.25f)).start()
    }

    private fun handleWheelTouch(view: WheelScrollButton, event: MotionEvent): Boolean {
        if (barDragging) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                handleBarDragMove(event)
            } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                barDragging = false
                finishWheel(view)
                onBarDragEnd?.invoke()
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.setPressedVisual(true)
                view.animate().cancel()
                view.animate().scaleX(0.94f).scaleY(0.94f).setDuration(60L).start()
                feedback.onPress(view)
                lastY = event.rawY
                downRawX = event.rawX
                downRawY = event.rawY
                wheelAccum = 0f
                moved = false
                pendingWheel = view
                pendingButton = null
                pendingButtonView = null
                armBarDrag(event)
            }
            MotionEvent.ACTION_MOVE -> {
                // 位移超过 touchSlop 前保持长按判定：微抖不取消拖拽计时器，也不当成滚动。
                if (!moved && hypot(event.rawX - downRawX, event.rawY - downRawY) <= touchSlop) return true
                cancelBarDragTimer()
                moved = true
                val dy = lastY - event.rawY
                lastY = event.rawY
                // 第一条反馈：滚轮线条跟手连续滚动，上滑内容下滚（线条上移）。
                if (kotlin.math.abs(dy) > 0f) view.dragBy(-dy * 0.55f)
                // 手指上滑 = 内容下滚 = 协议正方向；累计到一格再发协议。
                wheelAccum += dy
                val notches = (wheelAccum / wheelStepPx).toInt()
                if (notches != 0) {
                    wheelAccum -= notches * wheelStepPx
                    onWheel?.invoke(notches.coerceIn(-10, 10))
                }
            }
            MotionEvent.ACTION_UP -> {
                cancelBarDragTimer()
                pendingWheel = null
                finishWheel(view)
                // 轻点没有形成滑动时给一格向下的明确反馈：动画滚一格 + 发协议。
                if (!moved) {
                    view.rollByNotches(1)
                    onWheel?.invoke(1)
                } else {
                    view.settleToLine()
                }
                moved = false
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelBarDragTimer()
                pendingWheel = null
                finishWheel(view)
                view.settleToLine()
                moved = false
            }
        }
        return true
    }

    private fun armBarDrag(event: MotionEvent) {
        cancelBarDragTimer()
        lastTouchRawX = event.rawX
        lastTouchRawY = event.rawY
        barHandler.postDelayed(barDragRunnable, BAR_DRAG_LONG_PRESS_MS)
    }

    private fun cancelBarDragTimer() {
        barHandler.removeCallbacks(barDragRunnable)
    }

    private fun beginBarDrag() {
        if (barDragging) return
        val buttonView = pendingButtonView
        val wheelView = pendingWheel
        if (buttonView == null && wheelView == null) return
        barDragging = true
        pendingButton = null
        pendingButtonView = null
        pendingWheel = null
        buttonDownSent = false
        moved = false
        if (buttonView != null) finishButton(buttonView)
        if (wheelView != null) finishWheel(wheelView)
        animate().cancel()
        animate().scaleX(0.97f).scaleY(0.97f).setDuration(70L).start()
        feedback.onPress(this)
        onBarDragStart?.invoke()
    }

    private fun handleBarDragMove(event: MotionEvent) {
        val dx = event.rawX - lastTouchRawX
        val dy = event.rawY - lastTouchRawY
        lastTouchRawX = event.rawX
        lastTouchRawY = event.rawY
        if (dx != 0f || dy != 0f) onBarDragMove?.invoke(dx, dy)
    }

    override fun onDetachedFromWindow() {
        cancelBarDragTimer()
        barDragging = false
        super.onDetachedFromWindow()
    }

    private companion object {
        const val BAR_DRAG_LONG_PRESS_MS = 320L
    }

    private fun finishWheel(view: WheelScrollButton) {
        view.setPressedVisual(false)
        view.animate().cancel()
        view.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
            .setInterpolator(OvershootInterpolator(1.25f)).start()
    }

    /** 左右键统一为 36dp 视觉块，铺满白色胶囊内部高度。 */
    private fun keyLayout(): LayoutParams = LayoutParams(dp(36), dp(36)).apply {
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun keyBackground(pressed: Boolean): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(11).toFloat()
        setColor(
            if (pressed) {
                ColorUtils.setAlphaComponent(Theme.ACCENT, 0x3D)
            } else {
                ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x12)
            },
        )
    }

    internal val leftButton: Button get() = left
    internal val wheelButtonView: WheelScrollButton get() = wheel
    internal val rightButton: Button get() = right

    internal val isDraggingEnough: Boolean get() = moved

    internal val leftButtonFillIsOpaqueBlock: Boolean
        get() = left.compoundDrawables.all { it == null }

    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    private fun dp(value: Int): Int = Theme.dp(context, value)

    /**
     * 滚轮按钮：中间细胶囊里画 5 条横向滚轮纹。
     * 上下滑时 [dragBy] 即时位移，松手 [settleToLine] 弹性吸附；轻点 [rollByNotches] 走 160ms 减速动画。
     */
    internal class WheelScrollButton(context: Context) : Button(context) {

        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val pillRect = RectF()
        private val pillPath = Path()
        private val frameHandler = Handler(Looper.getMainLooper())
        private var frameRunnable: Runnable? = null
        private var animFrom = 0f
        private var animTo = 0f
        private var animStartMs = 0L
        private var animDurationMs = 1L
        private var pressedVisual = false

        private val spacing = dpFloat(4.6f)
        private val lineHalfWidth = dpFloat(3.8f)
        private val lineSpanHalf = dpFloat(10.2f)
        private val pillWidth = dpFloat(18f)
        private val pillHeight = dpFloat(29f)
        private val lineStroke = dpFloat(1.6f)
        private val pillRadius = dpFloat(6f)

        var rollOffsetPx: Float = 0f
            private set
        var targetOffsetPx: Float = 0f
            private set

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
            background = null
            isClickable = true
            isFocusable = true
            linePaint.strokeWidth = lineStroke
            refreshPalette()
        }

        fun setPressedVisual(pressed: Boolean) {
            pressedVisual = pressed
            isPressed = pressed
            refreshPalette()
            invalidate()
        }

        private fun refreshPalette() {
            pillPaint.color = if (pressedVisual) {
                ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x28)
            } else {
                ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x11)
            }
            linePaint.color = if (pressedVisual) {
                Theme.ACCENT
            } else {
                ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x99)
            }
        }

        /** 轻点/无障碍点击：按格数滚一格纹距，带减速动画。正数向下滚=线条上移。 */
        fun rollByNotches(notches: Int) {
            if (notches == 0) return
            targetOffsetPx -= notches * spacing
            animateTo(targetOffsetPx, 160L + 25L * (kotlin.math.abs(notches).coerceAtMost(4) - 1))
        }

        /** 手指拖动时即时跟手位移，不等跨格阈值也有明显滚动反馈。 */
        fun dragBy(deltaPx: Float) {
            cancelAnimation()
            rollOffsetPx += deltaPx
            targetOffsetPx = rollOffsetPx
            invalidate()
        }

        /** 松手后吸附到最近一条完整刻度，避免停在半格。 */
        fun settleToLine() {
            targetOffsetPx = kotlin.math.round(rollOffsetPx / spacing) * spacing
            animateTo(targetOffsetPx, 180L)
        }

        /**
         * 主线程逐帧驱动（16ms 一帧，三次缓出）：不依赖属性动画框架，源码守卫禁止
         * 界面层再引入第二套动画框架；拖动中可立即 [cancelAnimation] 接管为跟手位移。
         */
        private fun animateTo(target: Float, durationMs: Long) {
            cancelAnimation()
            val start = rollOffsetPx
            if (kotlin.math.abs(target - start) < 0.01f) {
                rollOffsetPx = target
                invalidate()
                return
            }
            animFrom = start
            animTo = target
            animStartMs = SystemClock.uptimeMillis()
            animDurationMs = durationMs.coerceAtLeast(Theme.DURATION_FOCUS_MS)
            val tick = object : Runnable {
                override fun run() {
                    if (frameRunnable !== this) return
                    val elapsed = SystemClock.uptimeMillis() - animStartMs
                    val t = (elapsed.toFloat() / animDurationMs).coerceIn(0f, 1f)
                    val inverse = 1f - t
                    val eased = 1f - inverse * inverse * inverse
                    rollOffsetPx = animFrom + (animTo - animFrom) * eased
                    invalidate()
                    if (t < 1f) {
                        frameHandler.postDelayed(this, 16L)
                    } else {
                        rollOffsetPx = animTo
                        frameRunnable = null
                        invalidate()
                    }
                }
            }
            frameRunnable = tick
            frameHandler.post(tick)
        }

        private fun cancelAnimation() {
            frameRunnable?.let { frameHandler.removeCallbacks(it) }
            frameRunnable = null
        }

        /** 仅测试/预览用：直接设到某条滚动相位，不启动动画。 */
        internal fun previewSetRollOffset(offsetPx: Float) {
            cancelAnimation()
            rollOffsetPx = offsetPx
            targetOffsetPx = offsetPx
            invalidate()
        }

        override fun onDetachedFromWindow() {
            cancelAnimation()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            pillRect.set(cx - pillWidth / 2f, cy - pillHeight / 2f, cx + pillWidth / 2f, cy + pillHeight / 2f)
            pillPath.reset()
            pillPath.addRoundRect(pillRect, pillRadius, pillRadius, Path.Direction.CW)
            canvas.drawPath(pillPath, pillPaint)

            val save = canvas.save()
            canvas.clipPath(pillPath)
            val shift = ((rollOffsetPx % spacing) + spacing) % spacing
            for (i in -4..4) {
                val y = cy + shift + i * spacing
                if (y in (cy - lineSpanHalf)..(cy + lineSpanHalf)) {
                    canvas.drawLine(cx - lineHalfWidth, y, cx + lineHalfWidth, y, linePaint)
                }
            }
            canvas.restoreToCount(save)
        }

        private fun dpFloat(value: Float): Float = value * resources.displayMetrics.density
        private fun dp(value: Int): Int = Theme.dp(context, value)
    }
}