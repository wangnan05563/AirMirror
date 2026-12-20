package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import io.github.wangnan05563.airmirror.R

/**
 * CrossDesk 风格快捷操作面板：占据画面下方，把复杂键盘组合收敛成图标与卡片。
 *
 * 顶部分组「常用 / 按键 / 方向 / 系统」，中间 3×2 快捷卡片，底部保留文本输入与剪贴板
 * 两个快捷功能入口（仅本机授权且对端支持时出现）。面板只回报 combo，协议和注入由页面接入。
 */
class ShortcutPanelView(context: Context) : LinearLayout(context) {

    var onShortcut: ((String) -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onTextInput: (() -> Unit)? = null
    var onSendClipboard: (() -> Unit)? = null

    private val tabsRow: LinearLayout
    private val grid: LinearLayout
    private val footer: LinearLayout
    private val tabButtons = LinkedHashMap<ShortcutTab, TextView>()
    private val closeButton: Button
    private val textAction: TextView
    private val clipboardAction: TextView
    private var selected = ShortcutTab.COMMON
    private var contentActive = false
    private var textAvailable = false
    private var clipboardAvailable = false

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(12))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Theme.TEXT_ON_DARK)
        }
        elevation = dp(10).toFloat()

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = "快捷操作"
            textSize = Theme.PHONE_BUTTON_SP
            setTextColor(Theme.SCRIM_STRONG)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        closeButton = Button(context).apply {
            text = ""
            isAllCaps = false
            minWidth = dp(48)
            minHeight = dp(48)
            setPadding(0, 0, 0, 0)
            gravity = Gravity.CENTER
            stateListAnimator = null
            background = InsetDrawable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x14))
            }, dp(4), dp(4), dp(4), dp(4))
            A11y.describe(this, "收起快捷操作面板")
            val icon = ContextCompat.getDrawable(context, R.drawable.ic_control_close)?.mutate()
            if (icon != null) {
                DrawableCompat.setTint(icon, Theme.SCRIM_STRONG)
                val inset = ((dp(48) - icon.intrinsicWidth) / 2).coerceAtLeast(0)
                setCompoundDrawablesWithIntrinsicBounds(InsetDrawable(icon, inset, 0, inset, 0), null, null, null)
            }
            setOnClickListener { onClose?.invoke() }
        }
        header.addView(closeButton, LayoutParams(dp(48), dp(48)))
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
                minimumHeight = dp(48)
                setPadding(0, 0, 0, 0)
                isClickable = true
                isFocusable = true
                setOnClickListener { selectTab(tab) }
                A11y.describe(this, "快捷操作分组：${tab.label}")
            }
            tabButtons[tab] = tabView
            tabsRow.addView(tabView, LayoutParams(0, dp(48), 1f).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        addView(tabsRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })

        grid = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })

        footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textAction = footerAction("文本输入") { onTextInput?.invoke() }
        clipboardAction = footerAction("发送剪贴板") { onSendClipboard?.invoke() }
        footer.addView(textAction, LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        footer.addView(clipboardAction, LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) })
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })

        selectTab(selected)
    }

    /** 文本/剪贴板入口只在 ACTIVE 且授权、对端支持时出现，和底栏同源。 */
    fun setContentActions(active: Boolean, text: Boolean, clipboard: Boolean) {
        contentActive = active
        textAvailable = active && text
        clipboardAvailable = active && clipboard
        textAction.visibility = if (textAvailable) View.VISIBLE else View.GONE
        clipboardAction.visibility = if (clipboardAvailable) View.VISIBLE else View.GONE
        footer.visibility = if (textAvailable || clipboardAvailable) View.VISIBLE else View.GONE
    }

    fun selectTab(tab: ShortcutTab) {
        selected = tab
        for ((id, view) in tabButtons) {
            val active = id == tab
            view.setTextColor(if (active) Theme.TEXT_ON_DARK else Theme.SCRIM_STRONG)
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(
                    if (active) Theme.ACCENT else ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x14),
                )
            }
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
                row.addView(tile(item), LayoutParams(0, dp(62), 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                    if (i == 0) marginStart = 0
                    if (i == rowItems.lastIndex) marginEnd = 0
                })
            }
            grid.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = if (rowIndex == 0) 0 else dp(8)
            })
        }
    }

    private fun tile(item: ShortcutItem): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = dp(62)
        isClickable = true
        isFocusable = true
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(12).toFloat()
            setColor(ColorUtils.setAlphaComponent(Theme.SCRIM_STRONG, 0x14))
        }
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
        setOnClickListener { onShortcut?.invoke(item.combo) }
    }

    private fun footerAction(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        textSize = Theme.PHONE_BUTTON_COMPACT_SP
        setTextColor(Theme.ACCENT)
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        isClickable = true
        isFocusable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(14).toFloat()
            setColor(ColorUtils.setAlphaComponent(Theme.ACCENT, 0x1F))
        }
        A11y.describe(this, label)
        setOnClickListener { onClick() }
    }

    internal val selectedTab: ShortcutTab get() = selected
    internal val closeAction: Button get() = closeButton
    internal val textActionView: TextView get() = textAction
    internal val clipboardActionView: TextView get() = clipboardAction
    internal fun tileViews(): List<View> = (0 until grid.childCount).flatMap { row ->
        val rowView = grid.getChildAt(row) as LinearLayout
        (0 until rowView.childCount).map { rowView.getChildAt(it) }
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)
}