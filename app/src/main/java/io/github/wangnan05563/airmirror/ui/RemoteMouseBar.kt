package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import io.github.wangnan05563.airmirror.R

/**
 * CrossDesk 风格悬浮鼠标条：左键 / 滚轮 / 右键三枚常驻按键。
 *
 * - 左/右键：轻点完成单击，按住后上下左右拖动可按当前键拖动鼠标；
 * - 滚轮：上下滑动按格数滚动，轻点向下滚一格；
 * - 整个条沿用浮层深色背景上的白色胶囊，位于右下方，不与居中底栏抢位置。
 */
class RemoteMouseBar(context: Context) : LinearLayout(context) {

    var onButtonDown: ((ControlGestureRecognizer.Button) -> Unit)? = null
    var onButtonMove: ((ControlGestureRecognizer.Button, Float, Float) -> Unit)? = null
    var onButtonUp: ((ControlGestureRecognizer.Button, Boolean) -> Unit)? = null
    var onWheel: ((Int) -> Unit)? = null

    private val left: Button
    private val wheel: Button
    private val right: Button
    private val wheelStepPx: Float
    private var wheelAccum = 0f

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(28).toFloat()
            setColor(Theme.TEXT_ON_DARK)
            // 白底太亮会盖住画面，用外部阴影与极细描边勾出边界。
            setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.ACCENT, 0x40))
        }
        elevation = dp(6).toFloat()
        wheelStepPx = dp(24).toFloat()

        left = keyButton(
            R.drawable.ic_control_mouse_left,
            "鼠标左键",
            "鼠标左键：轻点单击，按住可拖动鼠标",
            ControlGestureRecognizer.Button.LEFT,
        )
        wheel = wheelButton()
        right = keyButton(
            R.drawable.ic_control_mouse_right,
            "鼠标右键",
            "鼠标右键：轻点右键单击，按住可右键拖动",
            ControlGestureRecognizer.Button.RIGHT,
        )
        addView(left, keyLayout())
        addView(wheel, keyLayout())
        addView(right, keyLayout())
    }

    private fun keyButton(
        iconRes: Int,
        label: String,
        description: String,
        button: ControlGestureRecognizer.Button,
    ): Button = Button(context).apply {
        text = ""
        isAllCaps = false
        minWidth = dp(48)
        minHeight = dp(48)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        stateListAnimator = null
        background = keyBackground(false)
        A11y.describe(this, description)
        TooltipCompat.setTooltipText(this, label)
        applyIcon(iconRes)
        // TalkBack / D-pad 直接点击等价于一次完整点击；真实触控由 onTouch 分包发送按住/拖动/松开。
        setOnClickListener {
            onButtonDown?.invoke(button)
            onButtonUp?.invoke(button, false)
        }
        setOnTouchListener { view, event -> handleButtonTouch(view, event, button) }
    }

    private fun wheelButton(): Button = Button(context).apply {
        text = ""
        isAllCaps = false
        minWidth = dp(48)
        minHeight = dp(48)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setPadding(0, 0, 0, 0)
        gravity = Gravity.CENTER
        stateListAnimator = null
        background = keyBackground(false)
        A11y.describe(this, "鼠标滚轮：上下滑动滚动画面，轻点向下滚一格")
        TooltipCompat.setTooltipText(this, "滚轮")
        applyIcon(R.drawable.ic_control_mouse_wheel)
        setOnClickListener { onWheel?.invoke(1) }
        setOnTouchListener { view, event -> handleWheelTouch(view, event) }
    }

    private fun handleButtonTouch(view: View, event: MotionEvent, button: ControlGestureRecognizer.Button): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                view.background = keyBackground(true)
                view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80L).start()
                lastX = event.rawX
                lastY = event.rawY
                moved = false
                onButtonDown?.invoke(button)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - lastX
                val dy = event.rawY - lastY
                if (kotlin.math.abs(dx) > 0.5f || kotlin.math.abs(dy) > 0.5f) {
                    moved = true
                    lastX = event.rawX
                    lastY = event.rawY
                    onButtonMove?.invoke(button, dx, dy)
                }
            }
            MotionEvent.ACTION_UP -> {
                finishButton(view)
                onButtonUp?.invoke(button, false)
            }
            MotionEvent.ACTION_CANCEL -> {
                finishButton(view)
                onButtonUp?.invoke(button, true)
            }
        }
        return true
    }

    private fun finishButton(view: View) {
        view.isPressed = false
        view.background = keyBackground(false)
        view.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
    }

    private fun handleWheelTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                view.isPressed = true
                view.background = keyBackground(true)
                lastY = event.rawY
                wheelAccum = 0f
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = lastY - event.rawY
                lastY = event.rawY
                if (kotlin.math.abs(dy) > 0.5f) moved = true
                // 手指上滑 = 内容下滚 = 协议正方向。
                wheelAccum += dy
                val notches = (wheelAccum / wheelStepPx).toInt()
                if (notches != 0) {
                    wheelAccum -= notches * wheelStepPx
                    onWheel?.invoke(notches.coerceIn(-10, 10))
                }
            }
            MotionEvent.ACTION_UP -> {
                finishButton(view)
                // 轻点没有形成滑动时给一格向下的明确反馈。
                if (!moved) onWheel?.invoke(1)
                moved = false
            }
            MotionEvent.ACTION_CANCEL -> {
                finishButton(view)
                moved = false
            }
        }
        return true
    }

    private fun keyLayout(): LayoutParams = LayoutParams(dp(48), dp(48)).apply {
        marginStart = dp(2)
        marginEnd = dp(2)
    }

    private fun keyBackground(pressed: Boolean): InsetDrawable {
        val circle = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(ColorUtils.setAlphaComponent(Theme.ACCENT, 0x33))
                },
            )
            addState(
                intArrayOf(),
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (pressed) ColorUtils.setAlphaComponent(Theme.ACCENT, 0x33) else Color.TRANSPARENT)
                },
            )
        }
        return InsetDrawable(circle, dp(2), dp(2), dp(2), dp(2))
    }

    private fun Button.applyIcon(iconRes: Int) {
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return
        DrawableCompat.setTint(drawable, Theme.ACCENT)
        val inset = ((dp(48) - drawable.intrinsicWidth) / 2).coerceAtLeast(0)
        setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(drawable, inset, 0, inset, 0), null, null, null)
    }

    internal val leftButton: Button get() = left
    internal val wheelButtonView: Button get() = wheel
    internal val rightButton: Button get() = right

    internal val isDraggingEnough: Boolean get() = moved

    private var lastX = 0f
    private var lastY = 0f
    private var moved = false

    private fun dp(value: Int): Int = Theme.dp(context, value)
}