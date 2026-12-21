package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.wangnan05563.airmirror.R

/**
 * Android 控制器浮层（PRD FR-06 / AC-08 / AC-11）。
 *
 * 2026-12-21 视觉收敛：
 * - 顶部不再常驻状态胶囊；右上角只保留品牌 Logo 圆钮，默认收起，点击才展开右上角快捷面板；
 * - 「正在控制电脑」状态文案 + 停止按钮移入快捷面板头部，请求/授权阶段自动展开面板；
 * - 底部工具栏（虚拟鼠标 / 精细 / 文本 / 剪贴板 / 手势提示 / 隐藏）与左键·滚轮·右键鼠标条并排一行；
 * - 整个浮层不拦截视频触控：只有实际按钮消费触摸，中间空白继续落到 SurfaceView。
 */
class ControlOverlayView(context: Context) : FrameLayout(context) {

    var onStop: (() -> Unit)? = null
    var onExit: (() -> Unit)? = null
    /** 隐藏后从浮标恢复工具栏时回调，页面只负责提示，不再改可见性。 */
    var onRestore: (() -> Unit)? = null
    /** T08614：虚拟鼠标与精细模式只在本机开启，回调由页面接入输入层。 */
    var onVirtualMouseToggle: ((Boolean) -> Unit)? = null
    var onFineToggle: ((Boolean) -> Unit)? = null
    /**
     * T08577 / FR-17：文本输入与发送剪贴板入口。
     * 两个入口都只在「本机已授权 + 对端声明支持」时出现，未授权或对端不支持时连按钮都不给。
     */
    var onTextInput: (() -> Unit)? = null
    var onSendClipboard: (() -> Unit)? = null
    /** CrossDesk 风格：快捷操作面板与三键鼠标条。 */
    var onShortcut: ((String) -> Unit)? = null
    var onMouseButtonDown: ((ControlGestureRecognizer.Button) -> Unit)? = null
    var onMouseButtonMove: ((ControlGestureRecognizer.Button, Float, Float) -> Unit)? = null
    var onMouseButtonUp: ((ControlGestureRecognizer.Button, Boolean) -> Unit)? = null
    var onMouseWheel: ((Int) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val statusText: TextView
    private val stopButton: Button
    private val bottomRow: LinearLayout
    private val bottomBar: LinearLayout
    private val bottomRowParams: LayoutParams
    private val hintCardParams: LayoutParams
    private val hintCard: TextView
    private val restoreChip: TextView
    private val restoreChipParams: LayoutParams
    private val exitButton: Button
    private val hintButton: Button
    private val virtualMouseButton: Button
    private val fineButton: Button
    private val textButton: Button
    private val clipboardButton: Button
    private val shortcutButton: BrandLogoButton
    private val shortcutButtonParams: LayoutParams
    private val mouseBar: RemoteMouseBar
    private val shortcutPanel: ShortcutPanelView
    private val shortcutPanelParams: LayoutParams
    private var shortcutOpen = false
    private var state = ControlUiState()
    private var virtualMouseEnabled = false
    private var fineEnabled = false
    private var hintShown = false
    private var stopIconRes = 0
    private var bottomInset = 0
    private var topInset = 0
    private var toolbarHidden = false
    /** 按钮反馈开关：由 ReceiverActivity 按设置项同步，快捷面板/工具栏/鼠标条共用同一份。 */
    internal val buttonFeedback = ButtonFeedback()
    private val hideHint = Runnable { hintCard.visibility = View.GONE }

    fun setButtonFeedback(hapticEnabled: Boolean, soundEnabled: Boolean) {
        buttonFeedback.hapticEnabled = hapticEnabled
        buttonFeedback.soundEnabled = soundEnabled
    }

    init {
        visibility = View.GONE
        isClickable = false
        isFocusable = false

        // 状态文案与停止按钮不再单独置顶，而是在构造后注入快捷面板头部。
        statusText = TextView(context).apply {
            setTextColor(Theme.SCRIM_STRONG)
            textSize = controlTextSize(context)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = null
            includeFontPadding = false
            isFocusable = true
        }

        stopButton = Button(context).apply {
            minWidth = dp(48)
            minHeight = dp(48)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            isAllCaps = false
            text = ""
            setPadding(0, 0, 0, 0)
            stateListAnimator = null
            background = stopButtonBackground()
            A11y.describe(this, ControlUiCopy.stopControlDescription())
            TooltipCompat.setTooltipText(this, ControlUiCopy.stopLabel(state))
            installPressFeedback(this)
            setOnClickListener {
                A11y.announce(this, ControlUiCopy.stoppedAnnouncement())
                render(state.copy(phase = ControlUiPhase.STOPPED))
                onStop?.invoke()
            }
        }

        bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(1), dp(1), dp(1), dp(1))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Theme.SCRIM)
                cornerRadius = dp(21).toFloat()
                setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.TEXT_ON_DARK, 0x26))
            }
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
            ControlUiCopy.hideToolbarLabel(),
            ControlUiCopy.hideToolbarDescription(),
        ).apply {
            setOnClickListener {
                setToolbarHidden(true)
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

        mouseBar = RemoteMouseBar(context, buttonFeedback).apply {
            visibility = View.GONE
            onButtonDown = { onMouseButtonDown?.invoke(it) }
            onButtonMove = { button, dx, dy -> onMouseButtonMove?.invoke(button, dx, dy) }
            onButtonUp = { button, cancelled -> onMouseButtonUp?.invoke(button, cancelled) }
            onWheel = { onMouseWheel?.invoke(it) }
        }

        // 工具栏与鼠标条并排同一行：底部只占 42dp 高，左右间距收紧，尽量把画面留出来。
        bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bottomRow.addView(bottomBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { gravity = Gravity.CENTER_VERTICAL })
        bottomRow.addView(mouseBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(4)
        })
        bottomRowParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = dp(6) }
        addView(bottomRow, bottomRowParams)

        hintCard = TextView(context).apply {
            visibility = View.GONE
            setTextColor(Theme.TEXT_PRIMARY)
            textSize = controlTextSize(context)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rounded(Theme.PANEL, Theme.RADIUS_CARD_DP)
            text = ControlUiCopy.gestureHint()
            maxLines = 2
            ellipsize = null
        }
        hintCardParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = dp(54) }
        addView(hintCard, hintCardParams)

        // T08745：隐藏工具栏后必须留一个可见入口，控制连接保持不变。
        restoreChip = TextView(context).apply {
            text = ControlUiCopy.showToolbarLabel()
            textSize = controlTextSize(context)
            setTextColor(StatusColors.overlayText())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_DIALOG_DP)
            A11y.describe(this, ControlUiCopy.showToolbarDescription())
            setOnTouchListener { view, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) buttonFeedback.onPress(view)
                false
            }
            setOnClickListener {
                setToolbarHidden(false)
                onRestore?.invoke()
            }
            visibility = View.GONE
        }
        restoreChipParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            topMargin = dp(8)
            rightMargin = dp(8)
        }
        addView(restoreChip, restoreChipParams)

        // 快捷面板独立悬浮在右上角，头部内嵌「正在控制电脑」提示与停止按钮。
        shortcutPanel = ShortcutPanelView(context, buttonFeedback).apply {
            visibility = View.GONE
            onShortcut = { this@ControlOverlayView.onShortcut?.invoke(it) }
            onClose = { setShortcutPanelOpen(false) }
            onTextInput = { this@ControlOverlayView.onTextInput?.invoke() }
            onSendClipboard = { this@ControlOverlayView.onSendClipboard?.invoke() }
            attachStatus(statusText, stopButton)
        }
        shortcutPanelParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            leftMargin = dp(48)
            rightMargin = dp(10)
            topMargin = dp(60)
        }
        addView(shortcutPanel, shortcutPanelParams)

        // 右上角唯一常驻入口：品牌 Logo 圆钮，点击开关快捷面板。
        shortcutButton = BrandLogoButton(context).apply {
            visibility = View.GONE
            A11y.describe(this, "打开快捷操作面板：复制粘贴、方向键与系统快捷键")
            TooltipCompat.setTooltipText(this, "快捷操作")
            installPressFeedback(this)
            setOnClickListener { setShortcutPanelOpen(!shortcutOpen) }
        }
        shortcutButtonParams = LayoutParams(dp(46), dp(46), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(8)
            rightMargin = dp(10)
        }
        addView(shortcutButton, shortcutButtonParams)

        // T08745：以 navigationBars 与 systemGestures 的较大值上移底栏/提示卡/鼠标条，避免落进系统导航热区。
        // 设置 layoutParams 本身会触发一次 requestLayout；这里不再额外 post，避免 insets 重入时自激。
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val navigation = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemGestures(),
            )
            if (navigation.bottom != bottomInset) {
                bottomInset = navigation.bottom
                bottomRowParams.bottomMargin = bottomInset + dp(6)
                hintCardParams.bottomMargin = bottomInset + dp(54)
                bottomRow.layoutParams = bottomRowParams
                hintCard.layoutParams = hintCardParams
            }
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            if (status.top != topInset) {
                topInset = status.top
                restoreChipParams.topMargin = topInset + dp(8)
                shortcutButtonParams.topMargin = topInset + dp(8)
                shortcutPanelParams.topMargin = topInset + dp(60)
                restoreChip.layoutParams = restoreChipParams
                shortcutButton.layoutParams = shortcutButtonParams
                shortcutPanel.layoutParams = shortcutPanelParams
            }
            insets
        }
    }

    fun render(next: ControlUiState) {
        val previousPhase = state.phase
        state = next
        val wasVisible = visibility == View.VISIBLE
        val nextVisible = ControlUiCopy.visible(next)
        visibility = if (nextVisible) View.VISIBLE else View.GONE
        if (!nextVisible) {
            toolbarHidden = false
            closeShortcutPanel()
            restoreChip.visibility = View.GONE
            bottomRow.visibility = View.GONE
            mouseBar.visibility = View.GONE
            shortcutButton.visibility = View.GONE
            return
        }

        statusText.text = ControlUiCopy.status(next)
        val statusDescription = ControlUiCopy.statusDescription(next)
        if (statusDescription.isNotBlank()) A11y.describe(statusText, statusDescription)
        val canStop = ControlUiCopy.canStop(next)
        stopButton.visibility = if (canStop) View.VISIBLE else View.GONE
        if (canStop) A11y.describe(stopButton, ControlUiCopy.stopActionDescription(next))
        TooltipCompat.setTooltipText(stopButton, ControlUiCopy.stopLabel(next))
        val nextStopIcon = if (next.phase == ControlUiPhase.REQUESTED) {
            R.drawable.ic_control_close
        } else {
            R.drawable.ic_control_stop
        }
        if (nextStopIcon != stopIconRes) {
            stopIconRes = nextStopIcon
            stopButton.applyToolIcon(nextStopIcon, StatusColors.overlayText(), boxDp = 48)
        }
        virtualMouseButton.visibility = if (next.phase == ControlUiPhase.ACTIVE) View.VISIBLE else View.GONE
        fineButton.visibility = if (next.phase == ControlUiPhase.ACTIVE && virtualMouseEnabled) View.VISIBLE else View.GONE
        shortcutPanel.setActionsEnabled(next.phase == ControlUiPhase.ACTIVE)
        setContentToolsAvailable(next.phase == ControlUiPhase.ACTIVE, next.textEntryAvailable, next.clipboardSendAvailable)
        if (next.phase != ControlUiPhase.ACTIVE) {
            setVirtualMouseState(false, false)
        }

        // 请求/授权阶段自动展开面板，保证状态语与取消/拒绝/停止按钮可见；进入 ACTIVE 默认收起，点击右上角 Logo 才展开；
        // 终止态保留状态结果（已停止/已拒绝/失败），不让提示语随面板收起直接消失。
        when (next.phase) {
            ControlUiPhase.REQUESTED,
            ControlUiPhase.GRANTED,
            ControlUiPhase.STOPPED,
            ControlUiPhase.DENIED,
            ControlUiPhase.ERROR,
            -> if (!shortcutOpen) setShortcutPanelOpen(true)

            ControlUiPhase.ACTIVE -> if (previousPhase != ControlUiPhase.ACTIVE && shortcutOpen) setShortcutPanelOpen(false)
            ControlUiPhase.IDLE -> Unit
        }

        if (nextVisible && !wasVisible) {
            // 新一轮可见会话不沿用上一轮的 3 秒手势提示已展示标记。
            hintShown = false
        }
        if (next.phase == ControlUiPhase.ACTIVE && !hintShown) {
            hintShown = true
            showGestureHint(3000)
        }
        if (next.phase != ControlUiPhase.ACTIVE) {
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
        }
        applyToolbarVisibility()
        A11y.liveStatus(statusText)
    }

    /** T08745：隐藏右下角按钮只收起工具栏/鼠标条/Logo 入口，保留一颗「显示工具栏」浮标，控制会话不中断。 */
    fun setToolbarHidden(hidden: Boolean) {
        toolbarHidden = hidden
        if (hidden) {
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
            closeShortcutPanel()
        }
        applyToolbarVisibility()
    }

    /** 设置页恢复工具栏时调用；与浮标点击同一收口。 */
    fun showToolbar() = setToolbarHidden(false)

    private fun applyToolbarVisibility() {
        if (!ControlUiCopy.visible(state)) {
            restoreChip.visibility = View.GONE
            bottomRow.visibility = View.GONE
            mouseBar.visibility = View.GONE
            shortcutButton.visibility = View.GONE
            shortcutPanel.visibility = View.GONE
            return
        }
        val phase = state.phase
        val active = phase == ControlUiPhase.ACTIVE
        // 非 IDLE 阶段都要露出右上角 Logo：请求/授权/终止态面板自动展开，用来承接状态语与停止/取消/关闭入口。
        val chromeVisible = phase != ControlUiPhase.IDLE
        val barVisible = !toolbarHidden && (active || phase == ControlUiPhase.GRANTED)
        bottomRow.visibility = if (barVisible) View.VISIBLE else View.GONE
        mouseBar.visibility = if (!toolbarHidden && active) View.VISIBLE else View.GONE
        shortcutButton.visibility = if (!toolbarHidden && chromeVisible) View.VISIBLE else View.GONE
        shortcutPanel.visibility = if (!toolbarHidden && chromeVisible && shortcutOpen) View.VISIBLE else View.GONE
        restoreChip.visibility = if (toolbarHidden) View.VISIBLE else View.GONE
    }

    /** CrossDesk 快捷面板：独立悬浮右上角，默认收起；展开时底部工具栏和鼠标条保持原位。 */
    fun setShortcutPanelOpen(open: Boolean) {
        if (open) {
            if (state.phase == ControlUiPhase.IDLE || toolbarHidden) return
        }
        shortcutOpen = open
        shortcutButton.setPanelOpen(open)
        val desc = if (open) "收起快捷操作面板" else "打开快捷操作面板：复制粘贴、方向键与系统快捷键"
        A11y.describe(shortcutButton, desc)
        TooltipCompat.setTooltipText(shortcutButton, if (open) "收起快捷操作" else "快捷操作")
        if (shortcutOpen) {
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
        }
        applyToolbarVisibility()
    }

    private fun closeShortcutPanel() {
        if (!shortcutOpen) return
        shortcutOpen = false
        shortcutButton.setPanelOpen(false)
        A11y.describe(shortcutButton, "打开快捷操作面板：复制粘贴、方向键与系统快捷键")
        TooltipCompat.setTooltipText(shortcutButton, "快捷操作")
        shortcutPanel.visibility = View.GONE
    }

    val isShortcutPanelOpen: Boolean get() = shortcutOpen

    internal fun selectShortcutTab(tab: ShortcutTab) {
        shortcutPanel.selectTab(tab)
    }

    /** 页面在停止/断线/退出时同步工具状态；不触发回调，避免与页面收口互相递归。 */
    fun setVirtualMouseState(enabled: Boolean, fine: Boolean) {
        virtualMouseEnabled = enabled
        fineEnabled = enabled && fine
        styleTool(virtualMouseButton, virtualMouseEnabled)
        A11y.describe(virtualMouseButton, ControlUiCopy.virtualMouseDescription(virtualMouseEnabled))
        syncHintCardText()
        fineButton.visibility = if (virtualMouseEnabled && state.phase == ControlUiPhase.ACTIVE) View.VISIBLE else View.GONE
        styleTool(fineButton, fineEnabled)
        A11y.describe(fineButton, ControlUiCopy.fineDescription(fineEnabled))
    }

    val isVirtualMouseEnabled: Boolean get() = virtualMouseEnabled
    val isFineEnabled: Boolean get() = fineEnabled

    /** T08577：内容入口可见性唯一出口；不可用时按钮直接 GONE，不做「点了再拒绝」的假入口。 */
    fun setContentToolsAvailable(active: Boolean, text: Boolean, clipboard: Boolean) {
        textButton.visibility = if (active && text) View.VISIBLE else View.GONE
        clipboardButton.visibility = if (active && clipboard) View.VISIBLE else View.GONE
        shortcutPanel.setContentActions(active, text, clipboard)
    }

    fun showGestureHint(durationMs: Long = 0L) {
        handler.removeCallbacks(hideHint)
        syncHintCardText()
        hintCard.visibility = View.VISIBLE
        if (durationMs > 0L) handler.postDelayed(hideHint, durationMs)
    }

    private fun syncHintCardText() {
        hintCard.text = if (virtualMouseEnabled) {
            ControlUiCopy.virtualMouseHint()
        } else {
            ControlUiCopy.gestureHint()
        }
    }

    fun hide() {
        handler.removeCallbacks(hideHint)
        if (virtualMouseEnabled) setVirtualMouseState(false, false)
        setContentToolsAvailable(false, false, false)
        closeShortcutPanel()
        toolbarHidden = false
        mouseBar.visibility = View.GONE
        bottomRow.visibility = View.GONE
        shortcutButton.visibility = View.GONE
        restoreChip.visibility = View.GONE
        visibility = View.GONE
    }

    internal val statusTextView: TextView get() = statusText
    internal val bottomToolbar: View get() = bottomBar
    internal val bottomRowView: View get() = bottomRow
    internal val stopAction: Button get() = stopButton
    internal val exitAction: Button get() = exitButton
    internal val hintAction: Button get() = hintButton
    internal val virtualMouseAction: Button get() = virtualMouseButton
    internal val fineAction: Button get() = fineButton
    internal val textAction: Button get() = textButton
    internal val clipboardAction: Button get() = clipboardButton
    internal val shortcutAction: BrandLogoButton get() = shortcutButton
    internal val mouseBarView: RemoteMouseBar get() = mouseBar
    internal val shortcutPanelView: ShortcutPanelView get() = shortcutPanel
    internal val hintCardView: TextView get() = hintCard
    internal val restoreAction: TextView get() = restoreChip

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(hideHint)
        super.onDetachedFromWindow()
    }

    /**
     * T08730：底部工具条改为「图标 + 长按提示」。
     *
     * 触屏没有鼠标悬浮，悬浮提示在这里的等价物是长按 0.5 秒（API 26+ 走系统 tooltip，
     * 更低版本由 AndroidX TooltipCompat 兜底）；读屏名仍走 [A11y.describe]。
     */
    private fun iconToolButton(iconRes: Int, label: String, description: String): Button =
        Button(context).apply {
            text = ""
            isAllCaps = false
            minWidth = dp(40)
            minHeight = dp(40)
            minimumWidth = dp(40)
            minimumHeight = dp(40)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            stateListAnimator = null
            // 默认不画方块：工具条只是一条胶囊，选中态才在图标后面点一颗主色圆点。
            background = toolBackground(false)
            A11y.describe(this, description)
            TooltipCompat.setTooltipText(this, label)
            installPressFeedback(this)
            // 浮层底色在两种主题下都是深色：图标只能取恒白令牌，不能用语义正文色。
            applyToolIcon(iconRes, StatusColors.overlayText(), boxDp = 40)
        }

    /** 图标着色：矢量图统一填白，实际颜色由状态决定（普通白 / 选中主色底白 / 禁用降对比）。 */
    private fun Button.applyToolIcon(iconRes: Int, tint: Int, boxDp: Int = 40) {
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return
        DrawableCompat.setTint(drawable, tint)
        // TextView 的 compound drawable 在空文本时不跟 gravity 走，用 InsetDrawable 把图标撑到按钮同宽居中。
        val inset = ((dp(boxDp) - drawable.intrinsicWidth) / 2).coerceAtLeast(0)
        setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(drawable, inset, 0, inset, 0), null, null, null)
    }

    private fun Button.tintToolIcon(tint: Int) {
        val compound = compoundDrawables.firstOrNull() ?: return
        DrawableCompat.setTint((compound as? InsetDrawable)?.drawable ?: compound, tint)
    }

    /** 按压缩放：55ms 缩到 93%，松手 150ms Overshoot 回弹；只动缩放，不改布局尺寸。 */
    private fun installPressFeedback(button: Button) {
        button.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.animate().cancel()
                    view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(55L).start()
                    buttonFeedback.onPress(view)
                }

                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                MotionEvent.ACTION_POINTER_UP,
                -> {
                    view.animate().cancel()
                    view.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                        .setInterpolator(OvershootInterpolator(1.25f)).start()
                }
            }
            false
        }
    }

    private fun toolLayout(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        dp(40),
        dp(40),
    )

    private fun styleTool(button: Button, enabled: Boolean) {
        button.background = toolBackground(enabled)
        val tint = StatusColors.overlayText()
        button.setTextColor(tint)
        button.tintToolIcon(tint)
    }

    /** 工具按钮底：40dp 触控区里内缩 2dp 的圆，未选中用全透明，避免整条工具条被方块塞满。 */
    private fun toolBackground(selected: Boolean): InsetDrawable {
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (selected) Theme.ACCENT else Color.TRANSPARENT)
        }
        return InsetDrawable(circle, dp(2), dp(2), dp(2), dp(2))
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    /** 36dp 视觉圆 + 48dp 触控容器；按下/聚焦/禁用均有独立状态，避免静态 drawable 无反馈。 */
    private fun stopButtonBackground(): InsetDrawable {
        val radius = dp(18).toFloat()
        val states = StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                GradientDrawable().apply {
                    setColor(ColorUtils.blendARGB(Theme.DANGER, Color.WHITE, 0.16f))
                    cornerRadius = radius
                    setStroke(dp(2), Theme.TEXT_PRIMARY)
                },
            )
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    setColor(ColorUtils.blendARGB(Theme.DANGER, Color.BLACK, 0.18f))
                    cornerRadius = radius
                },
            )
            addState(
                intArrayOf(android.R.attr.state_enabled),
                GradientDrawable().apply {
                    setColor(Theme.DANGER)
                    cornerRadius = radius
                },
            )
            addState(
                intArrayOf(),
                GradientDrawable().apply {
                    setColor(ColorUtils.setAlphaComponent(Theme.DANGER, 0x66))
                    cornerRadius = radius
                },
            )
        }
        val inset = dp(6)
        return InsetDrawable(states, inset, inset, inset, inset)
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    /** 浮层只做辅助提示，手机端降到 12sp，避免一条状态把画面顶掉；TV 保持大字号可读。 */
    private fun controlTextSize(context: Context): Float =
        if (TvFocus.isTvMode(context)) 24f else Theme.PHONE_BUTTON_COMPACT_SP
}