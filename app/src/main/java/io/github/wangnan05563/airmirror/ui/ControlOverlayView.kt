package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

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
        virtualMouseButton = compactActionButton(ControlUiCopy.virtualMouseLabel()).apply {
            A11y.describe(this, ControlUiCopy.virtualMouseDescription(false))
            setOnClickListener {
                setVirtualMouseState(!virtualMouseEnabled, fineEnabled)
                onVirtualMouseToggle?.invoke(virtualMouseEnabled)
            }
        }
        fineButton = compactActionButton(ControlUiCopy.fineLabel()).apply {
            visibility = View.GONE
            A11y.describe(this, ControlUiCopy.fineDescription(false))
            setOnClickListener {
                setVirtualMouseState(virtualMouseEnabled, !fineEnabled)
                onFineToggle?.invoke(fineEnabled)
            }
        }
        exitButton = actionButton("退出控制").apply {
            A11y.describe(this, ControlUiCopy.exitControlDescription())
            setOnClickListener {
                this@ControlOverlayView.visibility = View.GONE
                onExit?.invoke()
            }
        }
        hintButton = actionButton("手势提示").apply {
            A11y.describe(this, ControlUiCopy.gestureHintDescription())
            setOnClickListener { showGestureHint() }
        }
        // T08577：默认 GONE——未授权或对端不支持时不得出现可点击入口。
        textButton = compactActionButton(ControlUiCopy.textInputLabel()).apply {
            visibility = View.GONE
            A11y.describe(this, ControlUiCopy.textInputDescription())
            setOnClickListener { onTextInput?.invoke() }
        }
        clipboardButton = compactActionButton(ControlUiCopy.sendClipboardLabel()).apply {
            visibility = View.GONE
            A11y.describe(this, ControlUiCopy.sendClipboardDescription())
            setOnClickListener { onSendClipboard?.invoke() }
        }
        bottomBar.addView(virtualMouseButton, toolLayout())
        bottomBar.addView(fineButton, toolLayout())
        bottomBar.addView(textButton, toolLayout())
        bottomBar.addView(clipboardButton, toolLayout())
        bottomBar.addView(hintButton)
        bottomBar.addView(exitButton)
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

    private fun actionButton(label: String): Button = Button(context).apply {
        text = label
        minHeight = dp(48)
        isAllCaps = false
        textSize = controlTextSize(context)
        setTextColor(Theme.TEXT_PRIMARY)
        background = rounded(Theme.SURFACE_STROKE, Theme.RADIUS_BUTTON_DP)
        setPadding(dp(14), 0, dp(14), 0)
    }

    private fun compactActionButton(label: String): Button = actionButton(label).apply {
        minWidth = 0
        textSize = if (TvFocus.isTvMode(context)) 20f else Theme.PHONE_BUTTON_COMPACT_SP
        setPadding(dp(9), 0, dp(9), 0)
    }

    private fun toolLayout(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.WRAP_CONTENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    ).apply {
        marginStart = dp(4)
    }

    private fun styleTool(button: Button, enabled: Boolean) {
        button.background = rounded(
            if (enabled) Theme.ACCENT else Theme.SURFACE_STROKE,
            Theme.RADIUS_BUTTON_DP,
        )
        button.setTextColor(if (enabled) Theme.TEXT_ON_DARK else Theme.TEXT_PRIMARY)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    private fun controlTextSize(context: Context): Float =
        if (TvFocus.isTvMode(context)) 24f else Theme.PHONE_BODY_SP
}
