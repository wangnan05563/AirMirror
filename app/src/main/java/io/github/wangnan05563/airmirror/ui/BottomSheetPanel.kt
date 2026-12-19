package io.github.wangnan05563.airmirror.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Layout
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * T08597：设置页复用的底部 Sheet 容器。
 *
 * 只负责「遮罩 + 底部圆角面板 + 拖动手柄 + 标题/关闭 + 可滚内容」，
 * 不感知任何业务设置项。内容由调用方注入，切换分组时复用同一实例并替换内容，
 * 避免每次开关都新建一棵 View 树。
 *
 * T09203：面板必须始终是不透明的实体层，且左右/底部让出与设置首页一致的 TV 安全区；
 * 内容容器与滚动区都单独铺同色底，避免大屏/低密度设备上只有圆角 Drawable 一层底色时透出底层首页。
 */
class BottomSheetPanel(
    context: Context,
    private val horizontalInsetPx: Int = Theme.dp(context, Theme.SPACE_XL_DP),
    private val bottomInsetPx: Int = Theme.dp(context, Theme.SPACE_SM_DP),
) : FrameLayout(context) {

    private val scrim: View
    private val sheet: LinearLayout
    private val header: LinearLayout
    private val handle: View
    private val titleView: TextView
    private val closeButton: TextView
    private val scroll: ScrollView
    private val contentHost: FrameLayout
    private val fillColor: Int = opaqueOverBackground(Theme.component.cardBackground)
    private var anchor: View? = null
    private var heightCapListener: ViewTreeObserver.OnPreDrawListener? = null
    private var dragStartY = 0f
    private var dragging = false

    var onClosed: (() -> Unit)? = null

    val isShowing: Boolean get() = visibility == View.VISIBLE

    val contentView: View? get() = contentHost.getChildAt(0)

    init {
        visibility = View.GONE
        isClickable = true
        isFocusable = false
        TvFocus.excludeFromFocusChrome(this)

        scrim = View(context).apply {
            setBackgroundColor(Theme.SCRIM)
            isClickable = true
            isFocusable = false
            A11y.decorative(this)
            setOnClickListener { hide() }
        }
        TvFocus.excludeFromFocusChrome(scrim)
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(horizontalInsetPx, dp(8), horizontalInsetPx, bottomInsetPx)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(fillColor)
                cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f)
            }
            alpha = 1f
            isClickable = true
            isFocusable = false
        }
        TvFocus.excludeFromFocusChrome(sheet)

        handle = View(context).apply {
            setBackgroundColor(Theme.TEXT_SECONDARY)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(2)
                bottomMargin = dp(8)
            }
            setOnTouchListener(DragListener())
        }
        sheet.addView(handle)

        titleView = TextView(context).apply {
            textSize = FocusPolicy.titleSp(TvFocus.isTvMode(context))
            setTextColor(Theme.TEXT_PRIMARY)
            gravity = Gravity.CENTER_VERTICAL
            applyTextSafety(this)
        }
        closeButton = TextView(context).apply {
            text = "关闭"
            textSize = FocusPolicy.bodySp(TvFocus.isTvMode(context))
            setTextColor(Theme.ACCENT)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isFocusable = true
            UiKit.touchTarget(this)
            setOnClickListener { hide() }
        }
        applyTextSafety(closeButton)
        header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(closeButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        sheet.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        contentHost = FrameLayout(context).apply { setBackgroundColor(fillColor) }
        scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(fillColor)
            addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setPadding(0, dp(4), 0, dp(8))
            clipToPadding = false
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    fun show(title: String, content: View, anchor: View?) {
        this.anchor = anchor
        resetSurfaceState()
        titleView.text = title
        (content.parent as? ViewGroup)?.removeView(content)
        contentHost.removeAllViews()
        applyTextSafety(content)
        contentHost.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            sheet.accessibilityPaneTitle = title
        }

        val lp = sheet.layoutParams as LayoutParams
        lp.height = LayoutParams.WRAP_CONTENT
        sheet.layoutParams = lp
        val scrollLp = scroll.layoutParams as LinearLayout.LayoutParams
        scrollLp.height = LayoutParams.WRAP_CONTENT
        scrollLp.weight = 0f
        scroll.layoutParams = scrollLp

        visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
        TvFocus.applyTree(content, requestInitialFocus = false, focusScale = false)
        TvFocus.chainVisible(content)
        scheduleHeightCap()
        post {
            firstFocusable(content)?.let {
                it.requestFocus()
                it.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
            A11y.announce(sheet, "已打开${title}设置", "sheet-open-$title")
        }
    }

    /**
     * T09203：内容折行后必须仍在 88% 最大高度内滚动。
     * show() 当下 contentHost 还没测量（height=0），直接在 post 里算会把长内容误判成短内容，
     * 手机竖屏上「连接与授权」会一路长到贴住状态栏并盖掉外部遮罩；改为等首帧布局完成后再收口。
     */
    private fun scheduleHeightCap() {
        val vto = sheet.viewTreeObserver
        heightCapListener?.let { if (vto.isAlive) vto.removeOnPreDrawListener(it) }
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val observer = sheet.viewTreeObserver
                if (observer.isAlive) observer.removeOnPreDrawListener(this)
                if (heightCapListener === this) heightCapListener = null
                if (isShowing) applyHeightCap()
                return true
            }
        }
        heightCapListener = listener
        vto.addOnPreDrawListener(listener)
    }

    internal fun applyHeightCap() {
        val parentHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val maxHeight = (parentHeight * 0.88f).toInt()
        val chrome = handle.height + header.height + sheet.paddingTop + sheet.paddingBottom
        val desired = chrome + contentHost.height
        val sheetLp = sheet.layoutParams as LayoutParams
        val innerLp = scroll.layoutParams as LinearLayout.LayoutParams
        if (desired > maxHeight) {
            sheetLp.height = maxHeight
            innerLp.height = (maxHeight - chrome).coerceAtLeast(0)
        } else {
            sheetLp.height = LayoutParams.WRAP_CONTENT
            innerLp.height = LayoutParams.WRAP_CONTENT
        }
        innerLp.weight = 0f
        sheet.layoutParams = sheetLp
        scroll.layoutParams = innerLp
    }

    fun hide() {
        if (!isShowing) return
        val from = anchor
        resetSurfaceState()
        visibility = View.GONE
        contentHost.removeAllViews()
        onClosed?.invoke()
        from?.requestFocus()
    }

    fun hideWithoutNotify() {
        resetSurfaceState()
        visibility = View.GONE
        contentHost.removeAllViews()
        anchor = null
    }

    /** 关闭/重开都回到不透明基准态；遮罩点击、返回键、下滑关闭走同一条清理路径，避免残留位移/透明度。 */
    private fun resetSurfaceState() {
        heightCapListener?.let { observer ->
            val vto = sheet.viewTreeObserver
            if (vto.isAlive) vto.removeOnPreDrawListener(observer)
        }
        heightCapListener = null
        sheet.animate().cancel()
        sheet.translationY = 0f
        sheet.alpha = 1f
        scrim.alpha = 1f
    }

    /**
     * T09203：Sheet 内局部行原本水平 padding=0，聚焦描边会贴着首字，长文案/低密度大屏上看起来像被屏幕边缘裁掉。
     * 可点击/可聚焦行至少留 12dp 内边距；所有文本禁用横向滚动并采用简单断行，长单词/连续字符在容器内折行。
     */
    private fun applyTextSafety(view: View) {
        if (view is TextView) {
            if (view.isClickable || view.isFocusable) {
                val inset = dp(12)
                val left = maxOf(view.paddingLeft, inset)
                val right = maxOf(view.paddingRight, inset)
                if (left != view.paddingLeft || right != view.paddingRight) {
                    view.setPadding(left, view.paddingTop, right, view.paddingBottom)
                }
            }
            view.setHorizontallyScrolling(false)
            view.ellipsize = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                view.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
                view.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            }
        } else if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextSafety(view.getChildAt(i))
        }
    }

    companion object {
        /** 面板底色永远按不透明颜色绘制：即使主题令牌误带 alpha，也与页面底色合成到 255。 */
        internal fun opaqueOverBackground(color: Int): Int {
            val alpha = Color.alpha(color)
            if (alpha == 0xFF) return color
            val background = Theme.BACKGROUND
            val inverse = 0xFF - alpha
            return Color.argb(
                0xFF,
                (Color.red(color) * alpha + Color.red(background) * inverse) / 0xFF,
                (Color.green(color) * alpha + Color.green(background) * inverse) / 0xFF,
                (Color.blue(color) * alpha + Color.blue(background) * inverse) / 0xFF,
            )
        }
    }

    fun scrollTo(y: Int) {
        scroll.scrollTo(0, y.coerceAtLeast(0))
    }

    private fun firstFocusable(root: View): View? {
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val hit = firstFocusable(root.getChildAt(i))
                if (hit != null) return hit
            }
            return null
        }
        return root.takeIf { it.isFocusable && it.visibility == View.VISIBLE }
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    @SuppressLint("ClickableViewAccessibility")
    private inner class DragListener : OnTouchListener {
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartY = event.rawY
                    dragging = true
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    val dy = (event.rawY - dragStartY).coerceAtLeast(0f)
                    sheet.translationY = dy
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    val dy = sheet.translationY
                    if (dy > sheet.height * 0.3f) {
                        sheet.translationY = 0f
                        hide()
                    } else {
                        sheet.animate().translationY(0f).setDuration(160).start()
                    }
                    return true
                }
            }
            return false
        }
    }
}
