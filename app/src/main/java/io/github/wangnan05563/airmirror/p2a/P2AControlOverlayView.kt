package io.github.wangnan05563.airmirror.p2a

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import io.github.wangnan05563.airmirror.R
import io.github.wangnan05563.airmirror.ui.A11y
import io.github.wangnan05563.airmirror.ui.Theme
import io.github.wangnan05563.airmirror.ui.TvFocus

/**
 * P2A 被控端 overlay（FR-15 / AC-15 / AC-19 / T09022）：
 * - 请求态：全屏遮罩 + 设备/来源/操作范围 + 30 秒倒计时，默认焦点在「拒绝」；
 * - 控制态：顶部紧凑常驻提示框，仅保留一句状态 + 无文字停止图标，支持拖拽到屏幕任意位置；
 * - 只由 AccessibilityService 以 TYPE_ACCESSIBILITY_OVERLAY 挂载，不申请 SYSTEM_ALERT_WINDOW。
 */
class P2AControlOverlayView(context: Context) : FrameLayout(context) {

    var onAllow: (() -> Unit)? = null
    var onDeny: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null
    var onBannerDragStart: (() -> Unit)? = null
    var onBannerDrag: ((dx: Int, dy: Int) -> Unit)? = null
    var onBannerDragEnd: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var bannerDragDownX = 0f
    private var bannerDragDownY = 0f
    private var bannerDragging = false
    private var bannerActivePointerId = MotionEvent.INVALID_POINTER_ID

    private val promptLayer: FrameLayout
    private val promptCard: LinearLayout
    private val promptTitle: TextView
    private val deviceText: TextView
    private val sourceText: TextView
    private val scopeText: TextView
    private val countdownText: TextView
    internal val denyAction: Button
    internal val allowAction: Button

    private val banner: LinearLayout
    private val bannerText: TextView
    internal val stopAction: Button

    init {
        visibility = View.GONE
        isFocusable = true
        isFocusableInTouchMode = true

        promptLayer = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setBackgroundColor(Theme.SCRIM_STRONG)
        }
        promptCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            background = rounded(Theme.PANEL, Theme.RADIUS_DIALOG_DP)
        }
        promptTitle = bodyText(Theme.PHONE_TITLE_SP, Theme.TEXT_PRIMARY, bold = true).apply {
            text = P2AControlOverlayCopy.requestTitle()
        }
        deviceText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_PRIMARY).apply {
            setPadding(0, dp(10), 0, 0)
        }
        sourceText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_SECONDARY).apply {
            setPadding(0, dp(6), 0, 0)
            text = P2AControlOverlayCopy.requestSource()
        }
        scopeText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_SECONDARY).apply {
            setPadding(0, dp(6), 0, 0)
            text = P2AControlOverlayCopy.requestScope()
        }
        countdownText = bodyText(Theme.PHONE_BODY_SP, Theme.DANGER, bold = true).apply {
            setPadding(0, dp(10), 0, 0)
            A11y.liveStatus(this)
        }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        denyAction = actionButton(P2AControlOverlayCopy.denyLabel(), Theme.SURFACE_STROKE).apply {
            A11y.describe(this, P2AControlOverlayCopy.denyDescription())
            setOnClickListener {
                if (promptLayer.visibility == View.VISIBLE) onDeny?.invoke()
            }
        }
        allowAction = actionButton(P2AControlOverlayCopy.allowLabel(), Theme.ACCENT).apply {
            A11y.describe(this, P2AControlOverlayCopy.allowDescription())
            setOnClickListener {
                if (promptLayer.visibility == View.VISIBLE) onAllow?.invoke()
            }
        }
        actions.addView(denyAction)
        actions.addView(allowAction, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(10) })

        promptCard.addView(promptTitle, matchWidth())
        promptCard.addView(deviceText, matchWidth())
        promptCard.addView(sourceText, matchWidth())
        promptCard.addView(scopeText, matchWidth())
        promptCard.addView(countdownText, matchWidth())
        promptCard.addView(actions, matchWidth())
        promptLayer.addView(promptCard, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ).apply {
            leftMargin = dp(24)
            rightMargin = dp(24)
        })
        addView(promptLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        banner = LinearLayout(context).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // T09022：只容纳一句状态和一枚 48dp 触控容器（36dp 视觉圆）；纵向 padding 为 0，整条高 48dp。
            setPadding(dp(12), 0, dp(4), 0)
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_DIALOG_DP)
            setOnTouchListener { _, event -> handleBannerTouch(event) }
        }
        bannerText = bodyText(bannerTextSize(context), Theme.TEXT_ON_DARK, bold = true).apply {
            maxLines = 2
            ellipsize = null
            includeFontPadding = false
        }
        A11y.liveStatus(bannerText)
        stopAction = Button(context).apply {
            text = ""
            isAllCaps = false
            minWidth = dp(48)
            minHeight = dp(48)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            stateListAnimator = null
            background = stopButtonBackground()
            A11y.describe(this, P2AControlOverlayCopy.stopDescription())
            TooltipCompat.setTooltipText(this, P2AControlOverlayCopy.stopLabel())
            applyStopIcon()
            setOnClickListener { onStop?.invoke() }
        }
        banner.addView(bannerText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        banner.addView(stopAction, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginStart = dp(4)
        })
        // 宽度按内容收缩；窗口位置由 Controller 按屏幕宽度居中/拖拽，不再用内边距占位。
        addView(banner, LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START,
        ))
    }

    fun showRequest(from: String, seconds: Int = P2AControlOverlayCopy.COUNTDOWN_SECONDS) {
        visibility = View.VISIBLE
        bannerDragging = false
        promptLayer.visibility = View.VISIBLE
        banner.visibility = View.GONE
        deviceText.text = P2AControlOverlayCopy.requestDevice(from)
        updateCountdown(seconds)
        val spoken = "${P2AControlOverlayCopy.requestTitle()}，${deviceText.text}，" +
            "${P2AControlOverlayCopy.requestScope()}，${countdownText.text}"
        A11y.describe(promptCard, spoken)
        // 授权按钮的实际屏幕坐标：自动化/远程验收只能拿到日志，坐标落盘便于精确点击（仅 DEBUG 采集）。
        post {
            val allow = IntArray(2)
            allowAction.getLocationOnScreen(allow)
            Log.d(
                "AirMirrorP2AOverlay",
                "allowAt=${allow[0]},${allow[1]} size=${allowAction.width}x${allowAction.height} " +
                    "denyAt=${denyAction.left},${denyAction.top}",
            )
        }
        denyAction.requestFocus()
        // 无障碍浮层刚挂载时窗口尚未拿到焦点，首帧 requestFocus 可能落空；窗口就绪后再兜底一次。
        post {
            if (promptLayer.visibility == View.VISIBLE && !denyAction.isFocused) {
                denyAction.requestFocus()
            }
        }
        postDelayed({
            if (promptLayer.visibility == View.VISIBLE && !denyAction.isFocused) {
                denyAction.requestFocus()
            }
        }, 120L)
        A11y.announce(promptTitle, "电脑请求控制本机，默认拒绝，30 秒后自动拒绝", "p2a-request")
    }

    fun updateCountdown(seconds: Int) {
        countdownText.text = P2AControlOverlayCopy.countdown(seconds)
    }

    fun showActive(from: String) {
        visibility = View.VISIBLE
        promptLayer.visibility = View.GONE
        banner.visibility = View.VISIBLE
        stopAction.visibility = View.VISIBLE
        // 可见文案只保留核心状态；控制设备与停止说明交给读屏描述，避免横幅被撑大。
        bannerText.text = P2AControlOverlayCopy.activeTitle()
        A11y.describe(
            bannerText,
            "${P2AControlOverlayCopy.activeTitle()}，${P2AControlOverlayCopy.activeDetail(from)}。" +
                P2AControlOverlayCopy.stopDescription(),
        )
        A11y.announce(bannerText, "电脑正在控制本机，可点停止立即退出", "p2a-active")
    }

    fun showTerminal(reason: String) {
        visibility = View.VISIBLE
        promptLayer.visibility = View.GONE
        banner.visibility = View.VISIBLE
        stopAction.visibility = View.GONE
        bannerText.text = P2AControlOverlayCopy.terminal(reason)
        A11y.describe(bannerText, bannerText.text)
    }

    fun hideAll() {
        bannerDragging = false
        promptLayer.visibility = View.GONE
        banner.visibility = View.GONE
        visibility = View.GONE
    }

    internal fun promptVisible(): Boolean = promptLayer.visibility == View.VISIBLE

    internal fun bannerVisible(): Boolean = banner.visibility == View.VISIBLE

    internal fun promptCardView(): LinearLayout = promptCard

    internal fun deviceTextView(): TextView = deviceText

    internal fun scopeTextView(): TextView = scopeText

    internal fun countdownTextView(): TextView = countdownText

    internal fun bannerTextView(): TextView = bannerText

    internal fun bannerView(): LinearLayout = banner

    override fun onDetachedFromWindow() {
        hideAll()
        super.onDetachedFromWindow()
    }

    /** T09022：提示框任意空白/文案区域可拖拽；停止按钮作为子控件优先消费点击，不会误触发拖拽。 */
    private fun handleBannerTouch(event: MotionEvent): Boolean {
        if (!bannerVisible()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bannerDragDownX = pointerRawX(event, 0)
                bannerDragDownY = pointerRawY(event, 0)
                bannerActivePointerId = event.getPointerId(0)
                bannerDragging = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> Unit

            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(bannerActivePointerId)
                if (index < 0) return true
                val dx = pointerRawX(event, index) - bannerDragDownX
                val dy = pointerRawY(event, index) - bannerDragDownY
                if (!bannerDragging && dx * dx + dy * dy >= (touchSlop * touchSlop).toFloat()) {
                    bannerDragging = true
                    onBannerDragStart?.invoke()
                }
                if (bannerDragging) onBannerDrag?.invoke(dx.toInt(), dy.toInt())
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val upIndex = event.actionIndex
                if (event.getPointerId(upIndex) == bannerActivePointerId) {
                    // 当前拖拽指抬起就结束本次拖拽；剩余手指继续移动不会带着横幅跳动。
                    bannerActivePointerId = MotionEvent.INVALID_POINTER_ID
                    if (bannerDragging) {
                        bannerDragging = false
                        onBannerDragEnd?.invoke()
                    }
                }
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                bannerActivePointerId = MotionEvent.INVALID_POINTER_ID
                if (bannerDragging) {
                    bannerDragging = false
                    onBannerDragEnd?.invoke()
                }
            }

            else -> Unit
        }
        return true
    }

    private fun pointerRawX(event: MotionEvent, pointerIndex: Int): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawX(pointerIndex)
        else event.getX(pointerIndex) + (event.rawX - event.getX(0))

    private fun pointerRawY(event: MotionEvent, pointerIndex: Int): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawY(pointerIndex)
        else event.getY(pointerIndex) + (event.rawY - event.getY(0))

    private fun Button.applyStopIcon() {
        val icon = ContextCompat.getDrawable(context, R.drawable.ic_control_stop)?.mutate() ?: return
        DrawableCompat.setTint(icon, Theme.TEXT_ON_DARK)
        // 与 ControlOverlayView 一致：用 InsetDrawable 把 24dp 图标在 48dp 触控容器内居中，
        // 空文本的 Button 不依赖 gravity 排 compound drawable，避免实测偏左。
        val box = dp(48)
        val inset = ((box - icon.intrinsicWidth) / 2).coerceAtLeast(0)
        setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(icon, inset, 0, inset, 0), null, null, null)
    }

    /** 手机 12sp / TV 24sp，与顶部控制浮层已签字的紧凑规范一致（T08730）。 */
    private fun bannerTextSize(context: Context): Float =
        if (TvFocus.isTvMode(context)) 24f else Theme.PHONE_BUTTON_COMPACT_SP

    private fun bodyText(sizeSp: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        maxLines = Int.MAX_VALUE
        ellipsize = null
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun actionButton(label: String, color: Int): Button = Button(context).apply {
        text = label
        isAllCaps = false
        minHeight = dp(48)
        minWidth = dp(88)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.PHONE_BUTTON_SP)
        setTextColor(Theme.TEXT_PRIMARY)
        background = buttonBackground(color)
    }

    /** 授权卡按钮：按下/聚焦/禁用态都有明确视觉反馈，避免静态 GradientDrawable 像不可点击。 */
    private fun buttonBackground(color: Int): StateListDrawable {
        val radius = dp(Theme.RADIUS_BUTTON_DP).toFloat()
        return StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                GradientDrawable().apply {
                    setColor(ColorUtils.blendARGB(color, Color.WHITE, 0.16f))
                    cornerRadius = radius
                    setStroke(dp(2), Theme.TEXT_PRIMARY)
                },
            )
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    setColor(ColorUtils.blendARGB(color, Color.BLACK, 0.20f))
                    cornerRadius = radius
                },
            )
            addState(
                intArrayOf(android.R.attr.state_enabled),
                GradientDrawable().apply {
                    setColor(color)
                    cornerRadius = radius
                },
            )
            addState(
                intArrayOf(),
                GradientDrawable().apply {
                    setColor(ColorUtils.setAlphaComponent(color, 0x66))
                    cornerRadius = radius
                },
            )
        }
    }

    /** 36dp 视觉圆 + 48dp 触控容器；按下/聚焦/禁用有独立状态。 */
    private fun stopButtonBackground(): InsetDrawable {
        val states = buttonBackground(Theme.DANGER)
        val inset = dp(6)
        return InsetDrawable(states, inset, inset, inset, inset)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
