package io.github.wangnan05563.airmirror.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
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
 */
class BottomSheetPanel(context: Context) : FrameLayout(context) {

    private val scrim: View
    private val sheet: LinearLayout
    private val header: LinearLayout
    private val handle: View
    private val titleView: TextView
    private val closeButton: TextView
    private val scroll: ScrollView
    private val contentHost: FrameLayout
    private var anchor: View? = null
    private var dragStartY = 0f
    private var dragging = false

    var onClosed: (() -> Unit)? = null

    val isShowing: Boolean get() = visibility == View.VISIBLE

    val contentView: View? get() = contentHost.getChildAt(0)

    init {
        visibility = View.GONE
        isClickable = true

        scrim = View(context).apply {
            setBackgroundColor(Theme.SCRIM)
            isClickable = true
            A11y.decorative(this)
            setOnClickListener { hide() }
        }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            setPadding(dp(20), dp(8), dp(20), dp(8))
            background = GradientDrawable().apply {
                setColor(Theme.SURFACE)
                cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f)
            }
            isClickable = true
        }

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
        header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(titleView, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(closeButton, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        sheet.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        contentHost = FrameLayout(context)
        scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(contentHost, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setPadding(0, dp(4), 0, dp(8))
            clipToPadding = false
        }
        sheet.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(sheet, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    fun show(title: String, content: View, anchor: View?) {
        this.anchor = anchor
        titleView.text = title
        (content.parent as? ViewGroup)?.removeView(content)
        contentHost.removeAllViews()
        contentHost.addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            sheet.accessibilityPaneTitle = title
        }

        val parentHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val maxHeight = (parentHeight * 0.88f).toInt()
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
        post {
            // 内容短时按内容高度收口，避免小分组也撑满 88% 留下大片空白；超长才封顶滚动。
            val chrome = handle.height + header.height + sheet.paddingTop + sheet.paddingBottom
            val desired = chrome + contentHost.height
            val sheetLp = sheet.layoutParams as LayoutParams
            val innerLp = scroll.layoutParams as LinearLayout.LayoutParams
            if (desired > maxHeight) {
                sheetLp.height = maxHeight
                innerLp.height = (maxHeight - chrome).coerceAtLeast(0)
                innerLp.weight = 0f
            } else {
                sheetLp.height = LayoutParams.WRAP_CONTENT
                innerLp.height = LayoutParams.WRAP_CONTENT
                innerLp.weight = 0f
            }
            sheet.layoutParams = sheetLp
            scroll.layoutParams = innerLp
            firstFocusable(content)?.let {
                it.requestFocus()
                it.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
            A11y.announce(sheet, "已打开${title}设置", "sheet-open-$title")
        }
    }

    fun hide() {
        if (!isShowing) return
        val from = anchor
        visibility = View.GONE
        contentHost.removeAllViews()
        onClosed?.invoke()
        from?.requestFocus()
    }

    fun hideWithoutNotify() {
        visibility = View.GONE
        contentHost.removeAllViews()
        anchor = null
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
