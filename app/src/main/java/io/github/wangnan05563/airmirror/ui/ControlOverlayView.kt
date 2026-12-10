package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import io.github.wangnan05563.airmirror.R

/**
 * Android 控制器浮层（PRD FR-06 / AC-08 / AC-11）：
 * 顶部常驻状态条 + 方向徽标 + 停止按钮；底部保留「虚拟鼠标 / 精细 / 手势提示 / 退出控制」。
 * 虚拟鼠标默认关闭，只在控制会话内可选开启；不再放左/右键/滚动按钮。
 * 浮层本身不拦截视频触控：只有顶部与底部条消费触摸，中间空白继续落到 SurfaceView。
 */
class ControlOverlayView(context: Context) : FrameLayout(context) {

    var onStop: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null
    /** T08614：虚拟鼠标与精细模式只在本机开启，回调由页面接入输入层。 */
    var onVirtualMouseToggle: ((Boolean) -> Unit)? = null
    var onFineToggle: ((Boolean) -> Unit)? = null
    /**
     * T08577 / FR-17：文本输入与发送剪贴板入口。
     * 两个入口都只在「本机已授权 + 对端声明支持」时出现，未授权或对端不支持时连按钮都不给。
     */
    var onTextInput: (() -> Unit)? = null
    var onSendClipboard: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val topBar: LinearLayout
    private val statusText: TextView
    private val directionText: TextView
    private val stopButton: Button
    private val bottomBar: LinearLayout
    private val hintCard: TextView
    private val exitButton: Button
    private val hintButton: Button
    private val virtualMouseButton: Button
    private val fineButton: Button
    private val textButton: Button
    private val clipboardButton: Button
    private var state = ControlUiState()
    private var virtualMouseEnabled = false
    private var fineEnabled = false
    private var hintShown = false
    private val hideHint = Runnable { hintCard.visibility = View.GONE }

    init {
        visibility = View.GONE
        isClickable = false
        isFocusable = false

        topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_CARD_DP)
        }
        val statusBlock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusText = TextView(context).apply {
            setTextColor(StatusColors.overlayText())
            textSize = controlTextSize(context)
            typeface = Typeface.DEFAULT_BOLD
            ellipsize = null
            isFocusable = true
        }
        directionText = TextView(context).apply {
            setTextColor(StatusColors.overlayText())
            textSize = controlTextSize(context) - 2f
            ellipsize = null
        }
        statusBlock.addView(statusText)
        statusBlock.addView(directionText)
        topBar.addView(statusBlock)

        stopButton = Button(context).apply {
            minHeight = dp(48)
            minWidth = dp(96)
            isAllCaps = false
            textSize = controlTextSize(context)
            setTextColor(StatusColors.overlayText())
            background = rounded(Theme.DANGER, Theme.RADIUS_BUTTON_DP)
            A11y.describe(this, ControlUiCopy.stopControlDescription())
            setOnClickListener {
                A11y.announce(this, ControlUiCopy.stoppedAnnouncement())
                render(state.copy(phase = ControlUiPhase.STOPPED))
                onStop?.invoke()
            }
        }
        topBar.addView(stopButton)
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(Theme.SCRIM, Theme.RADIUS_CARD_DP)
        }
        virtualMouseButton = iconToolButton(
            R.drawable.ic_control_mouse,
            ControlUiCopy.virtualMouseLabel(),
            ControlUiCopy.virtualMouseDescription(false),
        ).apply {
            setOnClickListener {
                setVirtualMouseState(!virtualMouseEnabled, fineEnabled)
                onVirtualMouseToggle?.invoke(virtualMouseEnabled)
            }
        }
        fineButton = iconToolButton(
            R.drawable.ic_control_fine,
            ControlUiCopy.fineLabel(),
            ControlUiCopy.fineDescription(false),
        ).apply {
            visibility = View.GONE
            setOnClickListener {
                setVirtualMouseState(virtualMouseEnabled, !fineEnabled)
                onFineToggle?.invoke(fineEnabled)
            }
        }
        exitButton = iconToolButton(
            R.drawable.ic_control_close,
            "退出控制",
            ControlUiCopy.exitControlDescription(),
        ).apply {
            setOnClickListener {
                this@ControlOverlayView.visibility = View.GONE
                onExit?.invoke()
            }
        }
        hintButton = iconToolButton(
            R.drawable.ic_control_gesture,
            "手势提示",
            ControlUiCopy.gestureHintDescription(),
        ).apply {
            setOnClickListener { showGestureHint() }
        }
        // T08577：默认 GONE——未授权或对端不支持时不得出现可点击入口。
        textButton = iconToolButton(
            R.drawable.ic_control_text,
            ControlUiCopy.textInputLabel(),
            ControlUiCopy.textInputDescription(),
        ).apply {
            visibility = View.GONE
            setOnClickListener { onTextInput?.invoke() }
        }
        clipboardButton = iconToolButton(
            R.drawable.ic_control_clipboard,
            ControlUiCopy.sendClipboardLabel(),
            ControlUiCopy.sendClipboardDescription(),
        ).apply {
            visibility = View.GONE
            setOnClickListener { onSendClipboard?.invoke() }
        }
        bottomBar.addView(virtualMouseButton, toolLayout())
        bottomBar.addView(fineButton, toolLayout())
        bottomBar.addView(textButton, toolLayout())
        bottomBar.addView(clipboardButton, toolLayout())
        bottomBar.addView(hintButton, toolLayout())
        bottomBar.addView(exitButton, toolLayout())
        addView(bottomBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))

        hintCard = TextView(context).apply {
            visibility = View.GONE
            setTextColor(Theme.TEXT_PRIMARY)
            textSize = controlTextSize(context)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Theme.PANEL, Theme.RADIUS_CARD_DP)
            text = ControlUiCopy.gestureHint()
            maxLines = 3
            ellipsize = null
        }
        addView(hintCard, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(64)
        })
    }

    fun render(next: ControlUiState) {
        state = next
        visibility = if (ControlUiCopy.visible(next)) View.VISIBLE else View.GONE
        if (!ControlUiCopy.visible(next)) return

        statusText.text = ControlUiCopy.status(next)
        // 状态描述允许为空（IDLE 已在上方 return），空串不接线，避免 A11y.describe 的 blank 断言。
        val statusDescription = ControlUiCopy.statusDescription(next)
        if (statusDescription.isNotBlank()) A11y.describe(statusText, statusDescription)
        directionText.text = ControlUiCopy.direction(next)
        directionText.visibility = if (directionText.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        stopButton.text = ControlUiCopy.stopLabel(next)
        stopButton.visibility = if (ControlUiCopy.canStop(next)) View.VISIBLE else View.GONE
        bottomBar.visibility = if (next.phase == ControlUiPhase.ACTIVE || next.phase == ControlUiPhase.GRANTED) {
            View.VISIBLE
        } else {
            View.GONE
        }
        virtualMouseButton.visibility = if (next.phase == ControlUiPhase.ACTIVE) View.VISIBLE else View.GONE
        fineButton.visibility = if (next.phase == ControlUiPhase.ACTIVE && virtualMouseEnabled) View.VISIBLE else View.GONE
        // T08577：文本/剪贴板入口额外要求「本机已授权 + 对端支持」，缺一即 GONE，不留假入口。
        setContentToolsAvailable(next.phase == ControlUiPhase.ACTIVE, next.textEntryAvailable, next.clipboardSendAvailable)
        if (next.phase != ControlUiPhase.ACTIVE) setVirtualMouseState(false, false)
        if (next.phase == ControlUiPhase.ACTIVE && !hintShown) {
            hintShown = true
            showGestureHint(3000)
        }
        if (next.phase != ControlUiPhase.ACTIVE) {
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
        }
        A11y.liveStatus(statusText)
    }

    /** 页面在停止/断线/退出时同步工具状态；不触发回调，避免与页面收口互相递归。 */
    fun setVirtualMouseState(enabled: Boolean, fine: Boolean) {
        virtualMouseEnabled = enabled
        fineEnabled = enabled && fine
        styleTool(virtualMouseButton, virtualMouseEnabled)
        A11y.describe(virtualMouseButton, ControlUiCopy.virtualMouseDescription(virtualMouseEnabled))
        fineButton.visibility = if (virtualMouseEnabled) View.VISIBLE else View.GONE
        styleTool(fineButton, fineEnabled)
        A11y.describe(fineButton, ControlUiCopy.fineDescription(fineEnabled))
    }

    val isVirtualMouseEnabled: Boolean get() = virtualMouseEnabled
    val isFineEnabled: Boolean get() = fineEnabled

    /** T08577：内容入口可见性唯一出口；不可用时按钮直接 GONE，不做「点了再拒绝」的假入口。 */
    fun setContentToolsAvailable(active: Boolean, text: Boolean, clipboard: Boolean) {
        textButton.visibility = if (active && text) View.VISIBLE else View.GONE
        clipboardButton.visibility = if (active && clipboard) View.VISIBLE else View.GONE
    }

    fun showGestureHint(durationMs: Long = 0L) {
        handler.removeCallbacks(hideHint)
        hintCard.visibility = View.VISIBLE
        if (durationMs > 0L) handler.postDelayed(hideHint, durationMs)
    }

    fun hide() {
        handler.removeCallbacks(hideHint)
        if (virtualMouseEnabled) setVirtualMouseState(false, false)
        setContentToolsAvailable(false, false, false)
        visibility = View.GONE
    }

    internal val statusTextView: TextView get() = statusText
    internal val stopAction: Button get() = stopButton
    internal val exitAction: Button get() = exitButton
    internal val hintAction: Button get() = hintButton
    internal val virtualMouseAction: Button get() = virtualMouseButton
    internal val fineAction: Button get() = fineButton
    internal val textAction: Button get() = textButton
    internal val clipboardAction: Button get() = clipboardButton
    internal val hintCardView: TextView get() = hintCard

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(hideHint)
        super.onDetachedFromWindow()
    }

    /**
     * T08730：底部工具条改为「图标 + 长按提示」。
     *
     * 触屏没有鼠标悬浮，悬浮提示在这里的等价物是长按 0.5 秒（API 26+ 走系统 tooltip，
     * 更低版本由 AndroidX TooltipCompat 兜底）；读屏名仍走 [A11y.describe]，
     * 描述里已包含动作与状态，去掉可见文字不会让 TalkBack 失去信息。
     */
    private fun iconToolButton(iconRes: Int, label: String, description: String): Button =
        Button(context).apply {
            text = ""
            isAllCaps = false
            minWidth = dp(48)
            minHeight = dp(48)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            background = rounded(Theme.SURFACE_STROKE, Theme.RADIUS_BUTTON_DP)
            A11y.describe(this, description)
            TooltipCompat.setTooltipText(this, label)
            installPressFeedback(this)
            // 浮层底色在两种主题下都是深色：图标只能取恒白令牌，不能用语义正文色
            // （T08601 踩过：浅色主题下 Theme.TEXT_PRIMARY 是深蓝黑，画在浮层上等于看不见）。
            applyToolIcon(iconRes, StatusColors.overlayText())
        }

    /** 图标着色：矢量图统一填白，实际颜色由状态决定（普通白 / 选中主色底白 / 禁用降对比）。 */
    private fun Button.applyToolIcon(iconRes: Int, tint: Int) {
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return
        DrawableCompat.setTint(drawable, tint)
        setCompoundDrawablesWithIntrinsicBounds(drawable, null, null, null)
    }

    private fun Button.tintToolIcon(tint: Int) {
        compoundDrawables.firstOrNull()?.let { DrawableCompat.setTint(it, tint) }
    }

    /** 按压缩放：90ms 缩到 90%，松手 160ms 回弹；只动缩放，不改布局尺寸。 */
    private fun installPressFeedback(button: Button) {
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90L).start()

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                MotionEvent.ACTION_POINTER_UP,
                -> view.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
            }
            false
        }
    }

    private fun toolLayout(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        dp(48),
        dp(48),
    ).apply {
        marginStart = dp(4)
    }

    private fun styleTool(button: Button, enabled: Boolean) {
        button.background = rounded(
            if (enabled) Theme.ACCENT else Theme.SURFACE_STROKE,
            Theme.RADIUS_BUTTON_DP,
        )
        // 选中态是主色底，未选中是深色半透明底，两种底色都只接恒白图标。
        val tint = StatusColors.overlayText()
        button.setTextColor(tint)
        button.tintToolIcon(tint)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    private fun controlTextSize(context: Context): Float =
        if (TvFocus.isTvMode(context)) 24f else Theme.PHONE_BODY_SP
}
