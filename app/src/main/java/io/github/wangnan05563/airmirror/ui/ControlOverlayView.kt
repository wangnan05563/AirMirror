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
import android.view.ViewConfiguration
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max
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
    private val bottomRow: FrameLayout
    private val bottomBar: DraggableLinearLayout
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
    private var pipSuppressed = false
    /** 刚从画中画恢复时保留原提示已展示状态，避免退出小窗后重复弹手势提示。 */
    private var restoredFromPip = false
    // 浮层自由拖拽位置：相对默认位置的偏移（px）；bottomRow 布局时夹紧到屏幕内。
    private var barOffsetX = 0f
    private var barOffsetY = 0f
    private var mouseOffsetX = 0f
    private var mouseOffsetY = 0f
    private var shortcutOffsetX = 0f
    private var shortcutOffsetY = 0f
    private var shortcutDragging = false
    private var shortcutDownRawX = 0f
    private var shortcutDownRawY = 0f
    private var shortcutLastRawX = 0f
    private var shortcutLastRawY = 0f
    private val dragSlop by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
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

        bottomBar = DraggableLinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(1), dp(1), dp(1), dp(1))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Theme.SCRIM)
                cornerRadius = dp(21).toFloat()
                setStroke(dp(1), ColorUtils.setAlphaComponent(Theme.TEXT_ON_DARK, 0x26))
            }
            onDragStart = {
                animate().cancel()
                animate().scaleX(0.98f).scaleY(0.98f).setDuration(60L).start()
                buttonFeedback.onPress(this)
            }
            onDragMove = { dx, dy ->
                barOffsetX += dx
                barOffsetY += dy
                bottomRow.requestLayout()
            }
            onDragEnd = {
                animate().cancel()
                animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                    .setInterpolator(OvershootInterpolator(1.25f)).start()
                bottomRow.requestLayout()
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
            onBarDragStart = {
                // 反馈与缩放由 RemoteMouseBar 统一触发；这里不再重复震动/音效，避免拖动开始双触发。
                animate().cancel()
                animate().scaleX(0.97f).scaleY(0.97f).setDuration(60L).start()
            }
            onBarDragMove = { dx, dy ->
                mouseOffsetX += dx
                mouseOffsetY += dy
                bottomRow.requestLayout()
            }
            onBarDragEnd = {
                animate().cancel()
                animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                    .setInterpolator(OvershootInterpolator(1.25f)).start()
                bottomRow.requestLayout()
            }
        }

        // 全屏透明布局层：底部工具栏与鼠标条仍并排同一行居中，但可分别拖拽到任意位置不裁切、不断触控。
        bottomRow = object : FrameLayout(context) {
            init {
                clipChildren = false
                clipToPadding = false
                isClickable = false
                isFocusable = false
            }

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                layoutBottomRow(this, right - left, bottom - top)
            }
        }
        bottomRow.addView(bottomBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        bottomRow.addView(mouseBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        ))
        addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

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

        // 右上角唯一常驻入口：品牌 Logo 圆钮，点击开关快捷面板；按住拖动可移动到任意位置。
        shortcutButton = BrandLogoButton(context).apply {
            visibility = View.GONE
            A11y.describe(this, "打开快捷操作面板：复制粘贴、方向键与系统快捷键")
            TooltipCompat.setTooltipText(this, "快捷操作")
            setOnClickListener { setShortcutPanelOpen(!shortcutOpen) }
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        view.animate().cancel()
                        view.animate().scaleX(0.93f).scaleY(0.93f).setDuration(55L).start()
                        buttonFeedback.onPress(view)
                        shortcutDragging = false
                        shortcutDownRawX = event.rawX
                        shortcutDownRawY = event.rawY
                        shortcutLastRawX = event.rawX
                        shortcutLastRawY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - shortcutLastRawX
                        val dy = event.rawY - shortcutLastRawY
                        if (!shortcutDragging &&
                            hypot(event.rawX - shortcutDownRawX, event.rawY - shortcutDownRawY) > dragSlop
                        ) {
                            shortcutDragging = true
                            view.animate().cancel()
                            view.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        if (shortcutDragging) {
                            shortcutOffsetX += dx
                            shortcutOffsetY += dy
                            applyShortcutPosition()
                            positionShortcutPanel()
                        }
                        shortcutLastRawX = event.rawX
                        shortcutLastRawY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (shortcutDragging) {
                            shortcutDragging = false
                            applyShortcutPosition()
                        } else {
                            view.animate().cancel()
                            view.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                                .setInterpolator(OvershootInterpolator(1.25f)).start()
                            view.performClick()
                        }
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        shortcutDragging = false
                        view.animate().cancel()
                        view.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                            .setInterpolator(OvershootInterpolator(1.25f)).start()
                        true
                    }
                    else -> true
                }
            }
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
                hintCardParams.bottomMargin = bottomInset + dp(54)
                hintCard.layoutParams = hintCardParams
                bottomRow.requestLayout()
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

    /** 画中画小窗模式：隐藏所有远程控制浮层，退出小窗后按当前状态恢复。 */
    fun setPipSuppressed(suppressed: Boolean) {
        if (pipSuppressed == suppressed) return
        pipSuppressed = suppressed
        if (suppressed) {
            restoredFromPip = ControlUiCopy.visible(state)
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
            closeShortcutPanel()
            visibility = View.GONE
            shortcutPanel.visibility = View.GONE
        } else {
            render(state)
        }
    }

    fun render(next: ControlUiState) {
        val previousPhase = state.phase
        state = next
        // 画中画期间仍会收到 render（状态/设备名可能变化）：标记必须留到退出小窗后的首次 render，
        // 否则会被小窗内的中间 render 提前消费，退出时又把 3 秒手势提示重放一遍。
        val fromPip = restoredFromPip && !pipSuppressed
        if (fromPip) restoredFromPip = false
        val wasVisible = visibility == View.VISIBLE
        val nextVisible = ControlUiCopy.visible(next) && !pipSuppressed
        visibility = if (nextVisible) View.VISIBLE else View.GONE
        if (!nextVisible) {
            closeShortcutPanel()
            restoreChip.visibility = View.GONE
            bottomRow.visibility = View.GONE
            mouseBar.visibility = View.GONE
            shortcutButton.visibility = View.GONE
            shortcutPanel.visibility = View.GONE
            if (!ControlUiCopy.visible(next)) {
                toolbarHidden = false
                resetDragOffsets()
            }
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

        if (nextVisible && !wasVisible && !fromPip) {
            // 新一轮可见会话不沿用上一轮的 3 秒手势提示已展示标记；PIP 恢复不算新一轮会话。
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
        if (!ControlUiCopy.visible(state) || pipSuppressed) {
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
        resetDragOffsets()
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

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        applyShortcutPosition()
        positionShortcutPanel()
    }

    /** 底部透明层内的工具栏与鼠标条：默认并排居中，各自可拖拽并以屏幕边界夹紧。 */
    private fun layoutBottomRow(row: FrameLayout, width: Int, height: Int) {
        val bar = bottomBar
        val mouse = mouseBar
        val barW = bar.measuredWidth
        val barH = bar.measuredHeight
        if (barW <= 0 || width <= 0 || height <= 0) return
        val mouseVisible = mouse.visibility != View.GONE && mouse.measuredWidth > 0
        val mouseW = if (mouseVisible) mouse.measuredWidth else 0
        val mouseH = if (mouseVisible) mouse.measuredHeight else 0
        val gap = if (mouseVisible) dp(4) else 0
        val rowHeight = maxOf(barH, mouseH)
        val defaultTop = (height - bottomInset - dp(6) - rowHeight).coerceAtLeast(0)
        val totalW = barW + gap + mouseW
        val defaultStart = ((width - totalW) / 2).coerceAtLeast(0)

        val maxBarLeft = (width - barW).coerceAtLeast(0).toFloat()
        val barLeft = (defaultStart + barOffsetX).coerceIn(0f, maxBarLeft)
        barOffsetX = barLeft - defaultStart
        val maxTop = (height - barH).coerceAtLeast(0).toFloat()
        val barTop = (defaultTop + (rowHeight - barH) / 2f + barOffsetY).coerceIn(0f, maxTop)
        barOffsetY = barTop - (defaultTop + (rowHeight - barH) / 2f)
        bar.layout(barLeft.toInt(), barTop.toInt(), barLeft.toInt() + barW, barTop.toInt() + barH)

        if (mouseVisible) {
            val mouseDefaultLeft = defaultStart + barW + gap
            val mouseDefaultTop = defaultTop + (rowHeight - mouseH) / 2f
            val maxMouseLeft = (width - mouseW).coerceAtLeast(0).toFloat()
            val mouseLeft = (mouseDefaultLeft + mouseOffsetX).coerceIn(0f, maxMouseLeft)
            mouseOffsetX = mouseLeft - mouseDefaultLeft
            val maxMouseTop = (height - mouseH).coerceAtLeast(0).toFloat()
            val mouseTop = (mouseDefaultTop + mouseOffsetY).coerceIn(0f, maxMouseTop)
            mouseOffsetY = mouseTop - mouseDefaultTop
            mouse.layout(mouseLeft.toInt(), mouseTop.toInt(), mouseLeft.toInt() + mouseW, mouseTop.toInt() + mouseH)
        }
    }

    /** 右上角快捷图标的位置：相对默认位置的偏移，夹紧在浮层可视范围内。 */
    private fun applyShortcutPosition() {
        if (width <= 0 || shortcutButton.width <= 0) return
        val maxLeft = (width - shortcutButton.width).coerceAtLeast(0).toFloat()
        val leftWithout = shortcutButton.left.toFloat()
        val targetLeft = (leftWithout + shortcutOffsetX).coerceIn(0f, maxLeft)
        shortcutOffsetX = targetLeft - leftWithout
        val maxTop = (height - shortcutButton.height).coerceAtLeast(0).toFloat()
        val topWithout = shortcutButton.top.toFloat()
        val targetTop = (topWithout + shortcutOffsetY).coerceIn(0f, maxTop)
        shortcutOffsetY = targetTop - topWithout
        shortcutButton.translationX = shortcutOffsetX
        shortcutButton.translationY = shortcutOffsetY
        // 拖动 Logo 时面板同步跟随（仅改 translation 不会触发重排，必须手动重定位）。
        positionShortcutPanel()
    }

    /** 快捷面板跟随 Logo 位置展开：默认在其下方 6dp、右缘对齐，拖到屏幕边缘时自动夹紧。 */
    private fun positionShortcutPanel() {
        if (shortcutPanel.visibility != View.VISIBLE || shortcutPanel.width <= 0 ||
            shortcutButton.width <= 0 || width <= 0
        ) {
            shortcutPanel.translationX = 0f
            shortcutPanel.translationY = 0f
            return
        }
        val logoLeft = shortcutButton.left + shortcutButton.translationX
        val logoTop = shortcutButton.top + shortcutButton.translationY
        val logoRight = logoLeft + shortcutButton.width
        val logoBottom = logoTop + shortcutButton.height
        val margin = dp(10).toFloat()
        val maxLeft = (width - margin - shortcutPanel.width).coerceAtLeast(margin)
        val targetLeft = (logoRight - shortcutPanel.width).coerceIn(margin, maxLeft)
        val minTop = topInset.toFloat()
        val maxTop = (height - shortcutPanel.height - bottomInset).toFloat().coerceAtLeast(minTop)
        val targetTop = (logoBottom + dp(6)).coerceIn(minTop, maxTop)
        shortcutPanel.translationX = targetLeft - shortcutPanel.left
        shortcutPanel.translationY = targetTop - shortcutPanel.top
    }

    private fun resetDragOffsets() {
        barOffsetX = 0f
        barOffsetY = 0f
        mouseOffsetX = 0f
        mouseOffsetY = 0f
        shortcutOffsetX = 0f
        shortcutOffsetY = 0f
        shortcutDragging = false
        bottomRow.requestLayout()
        applyShortcutPosition()
    }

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

/** 可拖拽工具栏：轻点仍交给子按钮，移动超过 touchSlop 后转为拖动并取消子按钮点击。 */
internal class DraggableLinearLayout(context: Context) : LinearLayout(context) {

    var onDragStart: (() -> Unit)? = null
    var onDragMove: ((Float, Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downRawX = 0f
    private var downRawY = 0f
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawX = ev.rawX
                lastRawY = ev.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > slop) {
                    startDrag(ev)
                    return true
                }
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> dragging = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                downRawX = ev.rawX
                downRawY = ev.rawY
                lastRawX = ev.rawX
                lastRawY = ev.rawY
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(ev.rawX - downRawX, ev.rawY - downRawY) > slop) {
                    startDrag(ev)
                    return true
                }
                if (dragging) {
                    val dx = ev.rawX - lastRawX
                    val dy = ev.rawY - lastRawY
                    lastRawX = ev.rawX
                    lastRawY = ev.rawY
                    if (dx != 0f || dy != 0f) onDragMove?.invoke(dx, dy)
                }
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                if (dragging) {
                    dragging = false
                    onDragEnd?.invoke()
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun startDrag(ev: MotionEvent) {
        dragging = true
        // 从按下点算起，首个越过 slop 的 MOVE 就带上全部位移，拖拽跟手不丢首段。
        lastRawX = downRawX
        lastRawY = downRawY
        parent?.requestDisallowInterceptTouchEvent(true)
        onDragStart?.invoke()
        val dx = ev.rawX - lastRawX
        val dy = ev.rawY - lastRawY
        lastRawX = ev.rawX
        lastRawY = ev.rawY
        if (dx != 0f || dy != 0f) onDragMove?.invoke(dx, dy)
    }
}