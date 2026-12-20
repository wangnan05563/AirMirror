package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.wangnan05563.airmirror.R

/**
 * Android 控制器浮层（PRD FR-06 / AC-08 / AC-11）：
 * 顶部常驻状态条 + 停止按钮；底部保留「虚拟鼠标 / 精细 / 手势提示 / 隐藏工具栏」。
 * 虚拟鼠标默认关闭，只在控制会话内可选开启；不再放左/右键/滚动按钮。
 * 浮层本身不拦截视频触控：只有顶部与底部条消费触摸，中间空白继续落到 SurfaceView。
 *
 * 2026-12-11 用户口径：顶部条紧贴屏幕顶部、只与左右留边，字号缩小，停止按钮去文字改图标；
 * 底部工具条收成居中的单胶囊，去掉每个按钮各自的大方块，减少对画面的遮挡。
 * T08745：底栏按系统导航/手势 insets 上移，避免按钮下缘落进系统导航热区。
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
    private val topBar: LinearLayout
    private val statusText: TextView
    private val stopButton: Button
    private val bottomBar: LinearLayout
    private val bottomBarParams: LayoutParams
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
    private val shortcutButton: Button
    private val mouseBar: RemoteMouseBar
    private val mouseBarParams: LayoutParams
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
    private var bannerOffsetX = 0f
    private var bannerOffsetY = 0f
    private var bannerDragging = false
    private var bannerDragStartRawX = 0f
    private var bannerDragStartRawY = 0f
    private var bannerDragStartOffsetX = 0f
    private var bannerDragStartOffsetY = 0f
    private var bannerActivePointerId = MotionEvent.INVALID_POINTER_ID
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val hideHint = Runnable { hintCard.visibility = View.GONE }

    init {
        visibility = View.GONE
        isClickable = false
        isFocusable = false

        topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 停止按钮触控区扩到 48dp，视觉圆仍用 InsetDrawable 保持 36dp；纵向 padding 收到 0，横幅总高仍 <=48dp。
            setPadding(dp(12), 0, dp(4), 0)
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_DIALOG_DP)
        }
        val statusBlock = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            // 不再用 weight 撑满：让横幅按文案收窄，只有长状态才向外扩。
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        statusText = TextView(context).apply {
            setTextColor(StatusColors.overlayText())
            textSize = controlTextSize(context)
            typeface = Typeface.DEFAULT_BOLD
            // 只保留一句状态（最多两行）；设备名与方向交给读屏描述，避免横幅越铺越大。
            maxLines = 2
            ellipsize = null
            includeFontPadding = false
            isFocusable = true
        }
        statusBlock.addView(statusText)
        topBar.addView(statusBlock)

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
        topBar.addView(stopButton, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            marginStart = dp(4)
        })
        addView(topBar, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
        })
        // 端到端控制提示统一支持拖拽：顶部胶囊可在画面内自由移动并夹紧在可用区域内。
        topBar.setOnTouchListener { _, event -> handleBannerTouch(event) }
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> clampBannerOffset() }
        topBar.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) clampBannerOffset()
        }

        bottomBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(1), dp(3), dp(3), dp(3))
            background = rounded(Theme.SCRIM, 25)
        }
        bottomBar.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) clampBannerOffset()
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
        shortcutButton = iconToolButton(
            R.drawable.ic_control_keyboard,
            "快捷操作",
            "打开快捷操作面板：复制粘贴、方向键与系统快捷键",
        ).apply {
            visibility = View.GONE
            setOnClickListener { setShortcutPanelOpen(!shortcutOpen) }
        }
        bottomBar.addView(virtualMouseButton, toolLayout())
        bottomBar.addView(fineButton, toolLayout())
        bottomBar.addView(shortcutButton, toolLayout())
        bottomBar.addView(textButton, toolLayout())
        bottomBar.addView(clipboardButton, toolLayout())
        bottomBar.addView(hintButton, toolLayout())
        bottomBar.addView(exitButton, toolLayout())
        bottomBarParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply { bottomMargin = dp(6) }
        addView(bottomBar, bottomBarParams)

        mouseBar = RemoteMouseBar(context).apply {
            visibility = View.GONE
            onButtonDown = { onMouseButtonDown?.invoke(it) }
            onButtonMove = { button, dx, dy -> onMouseButtonMove?.invoke(button, dx, dy) }
            onButtonUp = { button, cancelled -> onMouseButtonUp?.invoke(button, cancelled) }
            onWheel = { onMouseWheel?.invoke(it) }
        }
        mouseBarParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END,
        ).apply {
            rightMargin = dp(10)
            bottomMargin = dp(60)
        }
        addView(mouseBar, mouseBarParams)

        shortcutPanel = ShortcutPanelView(context).apply {
            visibility = View.GONE
            onShortcut = { this@ControlOverlayView.onShortcut?.invoke(it) }
            onClose = { setShortcutPanelOpen(false) }
            onTextInput = { this@ControlOverlayView.onTextInput?.invoke() }
            onSendClipboard = { this@ControlOverlayView.onSendClipboard?.invoke() }
        }
        shortcutPanelParams = LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            leftMargin = dp(8)
            rightMargin = dp(8)
            bottomMargin = dp(58)
        }
        addView(shortcutPanel, shortcutPanelParams)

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
        ).apply { bottomMargin = dp(58) }
        addView(hintCard, hintCardParams)

        // T08745：隐藏工具栏后必须留一个可见入口。控制中轻触画面会被 A2P 手势吃掉，
        // 设置齿轮也会随系统栏一起藏起来；没有这颗浮标就只能断开重连才能找回工具栏。
        restoreChip = TextView(context).apply {
            text = ControlUiCopy.showToolbarLabel()
            textSize = controlTextSize(context)
            setTextColor(StatusColors.overlayText())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_DIALOG_DP)
            A11y.describe(this, ControlUiCopy.showToolbarDescription())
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

        // T08745：三键导航/手势条会把底栏按钮下缘吞进系统热区（实测 y≈3088 触发「最近任务」）。
        // 以 navigationBars 与 systemGestures 的较大值上移底栏，提示卡跟着抬，避免互相压住。
        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val navigation = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemGestures(),
            )
            var layoutChanged = false
            if (navigation.bottom != bottomInset) {
                bottomInset = navigation.bottom
                bottomBarParams.bottomMargin = bottomInset + dp(6)
                hintCardParams.bottomMargin = bottomInset + dp(58)
                mouseBarParams.bottomMargin = bottomInset + dp(60)
                shortcutPanelParams.bottomMargin = bottomInset + dp(58)
                bottomBar.layoutParams = bottomBarParams
                hintCard.layoutParams = hintCardParams
                mouseBar.layoutParams = mouseBarParams
                shortcutPanel.layoutParams = shortcutPanelParams
                layoutChanged = true
            }
            val status = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            if (status.top != topInset) {
                topInset = status.top
                restoreChipParams.topMargin = topInset + dp(8)
                restoreChip.layoutParams = restoreChipParams
                layoutChanged = true
            }
            if (layoutChanged) v.post { clampBannerOffset() }
            insets
        }
    }

    fun render(next: ControlUiState) {
        state = next
        val wasVisible = visibility == View.VISIBLE
        val nextVisible = ControlUiCopy.visible(next)
        visibility = if (nextVisible) View.VISIBLE else View.GONE
        if (nextVisible && !wasVisible) resetBannerOffset()
        if (!nextVisible) {
            toolbarHidden = false
            closeShortcutPanel()
            restoreChip.visibility = View.GONE
            mouseBar.visibility = View.GONE
            return
        }

        statusText.text = ControlUiCopy.status(next)
        // 状态描述允许为空（IDLE 已在上方 return），空串不接线，避免 A11y.describe 的 blank 断言。
        val statusDescription = ControlUiCopy.statusDescription(next)
        if (statusDescription.isNotBlank()) A11y.describe(statusText, statusDescription)
        val canStop = ControlUiCopy.canStop(next)
        stopButton.visibility = if (canStop) View.VISIBLE else View.GONE
        // 可访问名统一走 A11y.describe：界面层直写 contentDescription 会被
        // AccessibilityManifestTest 的源码守卫拦截（空串也会在开发期直接抛出）。
        // 只在按钮真的可见时接线：GONE 的按钮对读屏没有意义，也避免文案表将来允许空串时踩断言。
        if (canStop) A11y.describe(stopButton, ControlUiCopy.stopActionDescription(next))
        TooltipCompat.setTooltipText(stopButton, ControlUiCopy.stopLabel(next))
        val nextStopIcon = if (next.phase == ControlUiPhase.REQUESTED) {
            R.drawable.ic_control_close
        } else {
            R.drawable.ic_control_stop
        }
        if (nextStopIcon != stopIconRes) {
            stopIconRes = nextStopIcon
            // 顶部停止钮是 48dp 触控容器，背景圆缩进 6dp 保持 36dp 视觉；图标按 48dp 居中。
            stopButton.applyToolIcon(nextStopIcon, StatusColors.overlayText(), boxDp = 48)
        }
        bottomBar.visibility = if (next.phase == ControlUiPhase.ACTIVE || next.phase == ControlUiPhase.GRANTED) {
            View.VISIBLE
        } else {
            View.GONE
        }
        virtualMouseButton.visibility = if (next.phase == ControlUiPhase.ACTIVE) View.VISIBLE else View.GONE
        fineButton.visibility = if (next.phase == ControlUiPhase.ACTIVE && virtualMouseEnabled) View.VISIBLE else View.GONE
        shortcutButton.visibility = if (next.phase == ControlUiPhase.ACTIVE) View.VISIBLE else View.GONE
        // T08577：文本/剪贴板入口额外要求「本机已授权 + 对端支持」，缺一即 GONE，不留假入口。
        setContentToolsAvailable(next.phase == ControlUiPhase.ACTIVE, next.textEntryAvailable, next.clipboardSendAvailable)
        if (next.phase != ControlUiPhase.ACTIVE) {
            closeShortcutPanel()
            setVirtualMouseState(false, false)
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

    /** T08745：X 只收起顶栏/底栏，保留一颗「显示工具栏」浮标，控制会话不中断。 */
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
            mouseBar.visibility = View.GONE
            shortcutPanel.visibility = View.GONE
            return
        }
        topBar.visibility = if (toolbarHidden) View.GONE else View.VISIBLE
        val phase = state.phase
        val active = phase == ControlUiPhase.ACTIVE
        val barVisible = !toolbarHidden && (active || phase == ControlUiPhase.GRANTED)
        bottomBar.visibility = if (barVisible) View.VISIBLE else View.GONE
        mouseBar.visibility = if (!toolbarHidden && active && !shortcutOpen) View.VISIBLE else View.GONE
        shortcutPanel.visibility = if (!toolbarHidden && active && shortcutOpen) View.VISIBLE else View.GONE
        restoreChip.visibility = if (toolbarHidden) View.VISIBLE else View.GONE
        clampBannerOffset()
    }

    /** CrossDesk 快捷面板：同一时刻只展开一个面板，遮住画面下方并暂时收起三键鼠标条。 */
    fun setShortcutPanelOpen(open: Boolean) {
        if (open && (state.phase != ControlUiPhase.ACTIVE || toolbarHidden)) return
        shortcutOpen = open
        styleTool(shortcutButton, shortcutOpen)
        A11y.describe(
            shortcutButton,
            if (shortcutOpen) "收起快捷操作面板" else "打开快捷操作面板：复制粘贴、方向键与系统快捷键",
        )
        if (shortcutOpen) {
            handler.removeCallbacks(hideHint)
            hintCard.visibility = View.GONE
        }
        applyToolbarVisibility()
    }

    private fun closeShortcutPanel() {
        if (!shortcutOpen) return
        shortcutOpen = false
        styleTool(shortcutButton, false)
        A11y.describe(shortcutButton, "打开快捷操作面板：复制粘贴、方向键与系统快捷键")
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
        shortcutPanel.setContentActions(active, text, clipboard)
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
        closeShortcutPanel()
        toolbarHidden = false
        mouseBar.visibility = View.GONE
        restoreChip.visibility = View.GONE
        visibility = View.GONE
    }

    internal val statusTextView: TextView get() = statusText
    internal val topBanner: View get() = topBar
    internal val bottomToolbar: View get() = bottomBar
    internal val stopAction: Button get() = stopButton
    internal val exitAction: Button get() = exitButton
    internal val hintAction: Button get() = hintButton
    internal val virtualMouseAction: Button get() = virtualMouseButton
    internal val fineAction: Button get() = fineButton
    internal val textAction: Button get() = textButton
    internal val clipboardAction: Button get() = clipboardButton
    internal val shortcutAction: Button get() = shortcutButton
    internal val mouseBarView: RemoteMouseBar get() = mouseBar
    internal val shortcutPanelView: ShortcutPanelView get() = shortcutPanel
    internal val hintCardView: TextView get() = hintCard
    internal val restoreAction: TextView get() = restoreChip

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(hideHint)
        super.onDetachedFromWindow()
    }

    /**
     * 顶部状态胶囊拖拽：超过系统 touchSlop 后才开始移动，避免按下停止按钮/轻触时抖动。
     * 位置以 translation 表达，不改变顶栏测量与默认居中布局；移动范围夹紧在父容器内容区内。
     */
    private fun handleBannerTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                bannerDragging = false
                bannerActivePointerId = event.getPointerId(0)
                beginBannerDrag(event, 0)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> return true

            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(bannerActivePointerId)
                if (index < 0) return true
                val dx = pointerRawX(event, index) - bannerDragStartRawX
                val dy = pointerRawY(event, index) - bannerDragStartRawY
                if (!bannerDragging && kotlin.math.hypot(dx.toDouble(), dy.toDouble()) >= touchSlop) {
                    bannerDragging = true
                }
                if (bannerDragging) {
                    applyBannerOffset(bannerDragStartOffsetX + dx, bannerDragStartOffsetY + dy)
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val upIndex = event.actionIndex
                if (event.getPointerId(upIndex) == bannerActivePointerId) {
                    // 当前拖拽指抬起即结束本次拖拽，剩余手指不接管，避免横幅跳变。
                    bannerActivePointerId = MotionEvent.INVALID_POINTER_ID
                    bannerDragging = false
                }
                return true
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL,
            -> {
                bannerActivePointerId = MotionEvent.INVALID_POINTER_ID
                bannerDragging = false
                return true
            }
        }
        return false
    }

    private fun beginBannerDrag(event: MotionEvent, pointerIndex: Int) {
        bannerDragStartRawX = pointerRawX(event, pointerIndex)
        bannerDragStartRawY = pointerRawY(event, pointerIndex)
        bannerDragStartOffsetX = bannerOffsetX
        bannerDragStartOffsetY = bannerOffsetY
    }

    private fun pointerRawX(event: MotionEvent, pointerIndex: Int): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawX(pointerIndex)
        else event.getX(pointerIndex) + (event.rawX - event.getX(0))

    private fun pointerRawY(event: MotionEvent, pointerIndex: Int): Float =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) event.getRawY(pointerIndex)
        else event.getY(pointerIndex) + (event.rawY - event.getY(0))

    private fun clampBannerOffset() {
        if (width <= 0 || height <= 0 || topBar.width <= 0 || topBar.height <= 0) return
        applyBannerOffset(bannerOffsetX, bannerOffsetY)
    }

    private fun applyBannerOffset(dx: Float, dy: Float) {
        if (topBar.width <= 0 || topBar.height <= 0) return
        // 布局坐标（left/top）不随 translation 变化，始终是当前顶栏的默认基准位置。
        val baseLeft = topBar.left.toFloat()
        val baseTop = topBar.top.toFloat()
        val contentLeft = paddingLeft.toFloat()
        val contentTop = maxOf(paddingTop, topInset).toFloat()
        val contentRight = (width - paddingRight).toFloat()
        val contentBottom = (height - paddingBottom).toFloat()
        // 底部工具条可见时，提示条不压住工具条按钮；工具条隐藏后可用区域恢复到底边。
        val barrierTop = if (bottomBar.visibility == View.VISIBLE && bottomBar.height > 0) {
            minOf(contentBottom, bottomBar.top.toFloat())
        } else {
            contentBottom
        }
        val maxLeft = (contentRight - topBar.width).coerceAtLeast(contentLeft)
        val maxTop = (barrierTop - topBar.height).coerceAtLeast(contentTop)
        val targetLeft = (baseLeft + dx).coerceIn(contentLeft, maxLeft)
        val targetTop = (baseTop + dy).coerceIn(contentTop, maxTop)
        bannerOffsetX = targetLeft - baseLeft
        bannerOffsetY = targetTop - baseTop
        topBar.translationX = bannerOffsetX
        topBar.translationY = bannerOffsetY
    }

    private fun resetBannerOffset() {
        bannerDragging = false
        bannerOffsetX = 0f
        bannerOffsetY = 0f
        topBar.translationX = 0f
        topBar.translationY = 0f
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
            minWidth = dp(44)
            minHeight = dp(44)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            stateListAnimator = null
            // 默认不画方块：工具条只是一条胶囊，选中态才在图标后面点一颗主色圆点。
            background = toolBackground(false)
            A11y.describe(this, description)
            TooltipCompat.setTooltipText(this, label)
            installPressFeedback(this)
            // 浮层底色在两种主题下都是深色：图标只能取恒白令牌，不能用语义正文色
            // （T08601 踩过：浅色主题下 Theme.TEXT_PRIMARY 是深蓝黑，画在浮层上等于看不见）。
            applyToolIcon(iconRes, StatusColors.overlayText())
        }

    /** 图标着色：矢量图统一填白，实际颜色由状态决定（普通白 / 选中主色底白 / 禁用降对比）。 */
    private fun Button.applyToolIcon(iconRes: Int, tint: Int, boxDp: Int = 44) {
        val drawable = ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return
        DrawableCompat.setTint(drawable, tint)
        // TextView 的 compound drawable 在空文本时不跟 gravity 走，会贴内容区左侧（实测偏左约 14dp）。
        // 用 InsetDrawable 把图标撑到与按钮同宽，图标自然落在正中；compoundDrawables 仍非空，测试与旧行为不受影响。
        val inset = ((dp(boxDp) - drawable.intrinsicWidth) / 2).coerceAtLeast(0)
        setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(drawable, inset, 0, inset, 0), null, null, null)
    }

    private fun Button.tintToolIcon(tint: Int) {
        val compound = compoundDrawables.firstOrNull() ?: return
        // applyToolIcon 包了一层 InsetDrawable，着色要落到里面的矢量图，否则颜色不生效。
        DrawableCompat.setTint((compound as? InsetDrawable)?.drawable ?: compound, tint)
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
        dp(44),
        dp(44),
    ).apply {
        marginStart = dp(2)
    }

    private fun styleTool(button: Button, enabled: Boolean) {
        button.background = toolBackground(enabled)
        // 选中态是主色圆底，未选中完全透明，两种状态都只接恒白图标。
        val tint = StatusColors.overlayText()
        button.setTextColor(tint)
        button.tintToolIcon(tint)
    }

    /** 工具按钮底：44dp 触控区里内缩 2dp 的圆，未选中用全透明，避免整条工具条被方块塞满。 */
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
