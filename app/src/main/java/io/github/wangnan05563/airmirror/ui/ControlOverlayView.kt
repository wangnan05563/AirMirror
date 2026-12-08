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
 * 顶部常驻状态条 + 方向徽标 + 停止按钮；底部只保留「退出控制 / 手势提示」，不再放左/右键/滚动按钮。
 * 浮层本身不拦截视频触控：只有顶部与底部条消费触摸，中间空白继续落到 SurfaceView。
 */
class ControlOverlayView(context: Context) : FrameLayout(context) {

    var onStop: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val topBar: LinearLayout
    private val statusText: TextView
    private val directionText: TextView
    private val stopButton: Button
    private val bottomBar: LinearLayout
    private val hintCard: TextView
    private val exitButton: Button
    private val hintButton: Button
    private var state = ControlUiState()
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
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = rounded(Theme.SCRIM, Theme.RADIUS_CARD_DP)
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
        bottomBar.addView(exitButton)
        bottomBar.addView(hintButton)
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

    fun showGestureHint(durationMs: Long = 0L) {
        handler.removeCallbacks(hideHint)
        hintCard.visibility = View.VISIBLE
        if (durationMs > 0L) handler.postDelayed(hideHint, durationMs)
    }

    fun hide() {
        handler.removeCallbacks(hideHint)
        visibility = View.GONE
    }

    internal val statusTextView: TextView get() = statusText
    internal val stopAction: Button get() = stopButton
    internal val exitAction: Button get() = exitButton
    internal val hintAction: Button get() = hintButton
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

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    private fun controlTextSize(context: Context): Float =
        if (TvFocus.isTvMode(context)) 24f else Theme.PHONE_BODY_SP
}
