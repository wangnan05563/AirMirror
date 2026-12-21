package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import io.github.wangnan05563.airmirror.R

/**
 * CrossDesk 风格快捷操作面板：独立悬浮在画面右上角，由右上角品牌 Logo 按钮开关，默认收起。
 *
 * 2026-12-21 调整：
 * - 顶部状态区由宿主注入：显示「正在控制电脑」提示语与停止按钮，并保留收起按钮；
 * - 四个分组「常用 / 按键 / 方向 / 系统」+ 3×2 卡片 + 底部文本输入/发送剪贴板；
 * - 所有 tab、卡片、底部按钮和关闭按钮都带手机键盘式按压反馈：按下缩到 93% + 轻触震动 + 高亮底色，
 *   松手用 Overshoot 回弹到 100%，同时通过 StateListDrawable 呈现按压态。
 */
class ShortcutPanelView(context: Context) : LinearLayout(context) {

    var onShortcut: ((String) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onTextInput: (() -> Unit)? = null
    var onSendClipboard: (() -> Unit)? = null

    private val statusSlot: LinearLayout
    private val actionsSlot: LinearLayout
    private val tabsRow: LinearLayout
    private val grid: LinearLayout
    private val footer: LinearLayout
    private val tabButtons = LinkedHashMap<ShortcutTab, TextView>()
    private val closeButton: Button
    private val textAction: TextView
    private val clipboardAction: TextView
    private var selected = ShortcutTab.COMMON
    private var actionsEnabled = true
    private var textAvailable = false
    private var clipboardAvailable = false

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(8), dp(8), dp(10))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setColor(Theme.TEXT_ON_DARK)
        }
        clipToOutline = true
        elevation = dp(10).toFloat()

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleColumn = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        titleColumn.addView(TextView(context).apply {
            text = "快捷操作"
            textSize = Theme.PHONE_BUTTON_COMPACT_SP - 1f
            setTextColor(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0xB3))
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        })
        // 状态文本（正在控制电脑 / 已授权…）由 ControlOverlayView 注入到这里。
        statusSlot = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        titleColumn.addView(statusSlot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(2)
        })
        header.addView(titleColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        actionsSlot = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        closeButton = Button(context).apply {
            text = ""
            isAllCaps = false
            minWidth = dp(40)
            minHeight = dp(40)
            minimumWidth = dp(40)
            minimumHeight = dp(40)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            stateListAnimator = null
            background = closeBackground()
            A11y.describe(this, "收起快捷操作面板")
            val icon = ContextCompat.getDrawable(context, R.drawable.ic_control_close)?.mutate()
            if (icon != null) {
                DrawableCompat.setTint(icon, Theme.SCRIM_STRONG)
                val inset = ((dp(40) - icon.intrinsicWidth) / 2).coerceAtLeast(0)
                setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(icon, inset, 0, inset, 0), null, null, null)
            }
            installKeyPressFeedback(this)
            setOnClickListener { onClose?.invoke() }
        }
        actionsSlot.addView(closeButton, LayoutParams(dp(40), dp(40)))
        header.addView(actionsSlot, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        tabsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (tab in ShortcutTab.entries) {
            val tabView = TextView(context).apply {
                text = tab.label
                textSize = Theme.PHONE_BUTTON_COMPACT_SP
                gravity = Gravity.CENTER
                minimumHeight = dp(40)
                setPadding(0, 0, 0, 0)
                isClickable = true
                isFocusable = true
                installKeyPressFeedback(this)
                setOnClickListener { selectTab(tab) }
                A11y.describe(this, "快捷操作分组：${tab.label}")
            }
            tabButtons[tab] = tabView
            tabsRow.addView(tabView, LayoutParams(0, dp(40), 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        addView(tabsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5)
        })

        grid = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })

        footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textAction = footerAction("文本输入") { onTextInput?.invoke() }
        clipboardAction = footerAction("发送剪贴板") { onSendClipboard?.invoke() }
        footer.addView(textAction, LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(3) })
        footer.addView(clipboardAction, LayoutParams(0, dp(40), 1f).apply { marginStart = dp(3) })
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        footer.visibility = View.GONE

        selectTab(selected)
    }

    /** 宿主把状态文案与停止按钮塞进面板头部；停止按钮排在关闭按钮左侧。 */
    fun attachStatus(statusView: TextView, stopView: Button) {
        statusSlot.removeAllViews()
        statusView.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        statusSlot.addView(statusView)
        if (stopView.parent === actionsSlot) actionsSlot.removeView(stopView)
        actionsSlot.addView(stopView, 0, LayoutParams(dp(48), dp(48)).apply {
            marginEnd = dp(2)
        })
    }

    /** 仅在 ACTIVE 控制阶段展示快捷分组与卡片；请求/终止阶段面板只留状态、停止/关闭。 */
    fun setActionsEnabled(enabled: Boolean) {
        actionsEnabled = enabled
        tabsRow.visibility = if (enabled) View.VISIBLE else View.GONE
        grid.visibility = if (enabled) View.VISIBLE else View.GONE
        updateFooterVisibility()
    }

    /** 文本/剪贴板入口只在 ACTIVE 且授权、对端支持时出现，和底栏同源。 */
    fun setContentActions(active: Boolean, text: Boolean, clipboard: Boolean) {
        textAvailable = active && text
        clipboardAvailable = active && clipboard
        textAction.visibility = if (textAvailable) View.VISIBLE else View.GONE
        clipboardAction.visibility = if (clipboardAvailable) View.VISIBLE else View.GONE
        updateFooterVisibility()
    }

    private fun updateFooterVisibility() {
        footer.visibility = if (actionsEnabled && (textAvailable || clipboardAvailable)) View.VISIBLE else View.GONE
    }

    fun selectTab(tab: ShortcutTab) {
        selected = tab
        for ((id, view) in tabButtons) {
            val active = id == tab
            view.setTextColor(if (active) Theme.TEXT_ON_DARK else Theme.SCRIM_STRONG)
            view.background = tabBackground(active)
        }
        rebuildGrid(ShortcutCatalog.items(tab))
    }

    private fun rebuildGrid(items: List<ShortcutItem>) {
        grid.removeAllViews()
        val columns = 3
        for ((rowIndex, rowItems) in items.chunked(columns).withIndex()) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for ((i, item) in rowItems.withIndex()) {
                row.addView(tile(item), LayoutParams(0, dp(54), 1f).apply {
                    marginStart = dp(3)
                    marginEnd = dp(3)
                    if (i == 0) marginStart = 0
                    if (i == rowItems.lastIndex) marginEnd = 0
                })
            }
            grid.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (rowIndex == 0) 0 else dp(6)
            })
        }
    }

    private fun tile(item: ShortcutItem): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = dp(54)
        isClickable = true
        isFocusable = true
        setPadding(dp(4), dp(3), dp(4), dp(3))
        background = keyBackground(Theme.SCRIM_STRONG, 0x14, 0x2E, dp(12))
        A11y.describe(this, "${item.title}，${item.keycap}")
        addView(TextView(context).apply {
            text = item.title
            textSize = Theme.PHONE_BUTTON_DENSE_SP
            setTextColor(Theme.SCRIM_STRONG)
            gravity = Gravity.CENTER
            maxLines = 1
        })
        addView(TextView(context).apply {
            text = item.keycap
            textSize = Theme.PHONE_BUTTON_COMPACT_SP
            setTextColor(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0xB3))
            gravity = Gravity.CENTER
            maxLines = 1
        })
        installKeyPressFeedback(this)
        setOnClickListener { onShortcut?.invoke(item.combo) }
    }

    private fun footerAction(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = Theme.PHONE_BUTTON_COMPACT_SP
        setTextColor(Theme.ACCENT)
        gravity = Gravity.CENTER
        minimumHeight = dp(40)
        isClickable = true
        isFocusable = true
        background = keyBackground(Theme.ACCENT, 0x1F, 0x3D, dp(13))
        A11y.describe(this, label)
        installKeyPressFeedback(this)
        setOnClickListener { onClick() }
    }

    /** 手机键盘按键式反馈：按压缩小 + 高亮底色 + 键盘轻震，松手 Overshoot 回弹。 */
    private fun installKeyPressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(55L).start()
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                -> {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(Theme.DURATION_CODE_FADE_MS)
                        .setInterpolator(OvershootInterpolator(1.35f)).start()
                }
            }
            false
        }
    }

    private fun tabBackground(active: Boolean): Drawable {
        val normal = if (active) Theme.ACCENT else ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x14)
        val pressed = if (active) {
            ColorUtils.blendARGB(Theme.ACCENT, Theme.SCRIM_STRONG, 0.18f)
        } else {
            ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x2E)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), roundedDrawable(pressed, dp(13)))
            addState(intArrayOf(), roundedDrawable(normal, dp(13)))
        }
    }

    private fun keyBackground(base: Int, normalAlpha: Int, pressedAlpha: Int, radiusPx: Int): Drawable =
        StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_pressed),
                roundedDrawable(ColorUtils.setAlphaComponent(base, pressedAlpha), radiusPx),
            )
            addState(
                intArrayOf(),
                roundedDrawable(ColorUtils.setAlphaComponent(base, normalAlpha), radiusPx),
            )
        }

    private fun closeBackground(): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), ovalDrawable(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x2A)))
        addState(intArrayOf(), ovalDrawable(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x14)))
    }

    private fun roundedDrawable(color: Int, radiusPx: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx.toFloat()
        setColor(color)
    }

    private fun ovalDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    internal val selectedTab: ShortcutTab get() = selected
    internal val closeAction: Button get() = closeButton
    internal val textActionView: TextView get() = textAction
    internal val clipboardActionView: TextView get() = clipboardAction
    internal fun tabViews(): List<TextView> = tabButtons.values.toList()
    internal fun tileViews(): List<View> = (0 until grid.childCount).flatMap { row ->
        val rowView = grid.getChildAt(row) as LinearLayout
        (0 until rowView.childCount).map { rowView.getChildAt(it) }
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)
}