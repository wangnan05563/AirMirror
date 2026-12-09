package io.github.wangnan05563.airmirror.p2a

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.wangnan05563.airmirror.ui.A11y
import io.github.wangnan05563.airmirror.ui.Theme

/**
 * P2A 被控端 overlay（FR-15 / AC-15 / AC-19）：
 * - 请求态：全屏遮罩 + 设备/来源/操作范围 + 30 秒倒计时，默认焦点在「拒绝」；
 * - 控制态：顶部常驻 banner + 一块 48dp 的「停止」，任何时刻都能 1 秒内退出；
 * - 只由 AccessibilityService 以 TYPE_ACCESSIBILITY_OVERLAY 挂载，不申请 SYSTEM_ALERT_WINDOW。
 */
class P2AControlOverlayView(context: Context) : FrameLayout(context) {

    var onAllow: (() -> Unit)? = null
    var onDeny: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null

    private val promptLayer: FrameLayout
    private val promptCard: LinearLayout
    private val promptTitle: TextView
    private val deviceText: TextView
    private val sourceText: TextView
    private val scopeText: TextView
    private val countdownText: TextView
    internal val denyAction: Button
    internal val allowAction: Button

    private val banner: LinearLayout
    private val bannerText: TextView
    internal val stopAction: Button

    init {
        visibility = View.GONE
        isFocusable = true
        isFocusableInTouchMode = true

        promptLayer = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            setBackgroundColor(Theme.SCRIM_STRONG)
        }
        promptCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            background = rounded(Theme.PANEL, Theme.RADIUS_DIALOG_DP)
        }
        promptTitle = bodyText(Theme.PHONE_TITLE_SP, Theme.TEXT_PRIMARY, bold = true).apply {
            text = P2AControlOverlayCopy.requestTitle()
        }
        deviceText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_PRIMARY).apply {
            setPadding(0, dp(10), 0, 0)
        }
        sourceText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_SECONDARY).apply {
            setPadding(0, dp(6), 0, 0)
            text = P2AControlOverlayCopy.requestSource()
        }
        scopeText = bodyText(Theme.PHONE_BODY_SP, Theme.TEXT_SECONDARY).apply {
            setPadding(0, dp(6), 0, 0)
            text = P2AControlOverlayCopy.requestScope()
        }
        countdownText = bodyText(Theme.PHONE_BODY_SP, Theme.DANGER, bold = true).apply {
            setPadding(0, dp(10), 0, 0)
            A11y.liveStatus(this)
        }
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        denyAction = actionButton(P2AControlOverlayCopy.denyLabel(), Theme.SURFACE_STROKE).apply {
            A11y.describe(this, P2AControlOverlayCopy.denyDescription())
            setOnClickListener {
                if (promptLayer.visibility == View.VISIBLE) onDeny?.invoke()
            }
        }
        allowAction = actionButton(P2AControlOverlayCopy.allowLabel(), Theme.ACCENT).apply {
            A11y.describe(this, P2AControlOverlayCopy.allowDescription())
            setOnClickListener {
                if (promptLayer.visibility == View.VISIBLE) onAllow?.invoke()
            }
        }
        actions.addView(denyAction)
        actions.addView(allowAction, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(10) })

        promptCard.addView(promptTitle, matchWidth())
        promptCard.addView(deviceText, matchWidth())
        promptCard.addView(sourceText, matchWidth())
        promptCard.addView(scopeText, matchWidth())
        promptCard.addView(countdownText, matchWidth())
        promptCard.addView(actions, matchWidth())
        promptLayer.addView(promptCard, LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ).apply {
            leftMargin = dp(24)
            rightMargin = dp(24)
        })
        addView(promptLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        banner = LinearLayout(context).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(8), dp(8))
            background = rounded(Theme.SCRIM_STRONG, Theme.RADIUS_CARD_DP)
        }
        bannerText = bodyText(Theme.PHONE_TITLE_SP, Theme.TEXT_PRIMARY, bold = true).apply {
            maxLines = Int.MAX_VALUE
        }
        A11y.liveStatus(bannerText)
        stopAction = actionButton(P2AControlOverlayCopy.stopLabel(), Theme.DANGER).apply {
            A11y.describe(this, P2AControlOverlayCopy.stopDescription())
            setOnClickListener { onStop?.invoke() }
        }
        banner.addView(bannerText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        banner.addView(stopAction, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(10) })
        addView(banner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            topMargin = dp(10)
        })
    }

    fun showRequest(from: String, seconds: Int = P2AControlOverlayCopy.COUNTDOWN_SECONDS) {
        visibility = View.VISIBLE
        promptLayer.visibility = View.VISIBLE
        banner.visibility = View.GONE
        deviceText.text = P2AControlOverlayCopy.requestDevice(from)
        updateCountdown(seconds)
        val spoken = "${P2AControlOverlayCopy.requestTitle()}，${deviceText.text}，" +
            "${P2AControlOverlayCopy.requestScope()}，${countdownText.text}"
        A11y.describe(promptCard, spoken)
        // 授权按钮的实际屏幕坐标：自动化/远程验收只能拿到日志，坐标落盘便于精确点击（仅 DEBUG 采集）。
        post {
            val allow = IntArray(2)
            allowAction.getLocationOnScreen(allow)
            Log.d(
                "AirMirrorP2AOverlay",
                "allowAt=${allow[0]},${allow[1]} size=${allowAction.width}x${allowAction.height} " +
                    "denyAt=${denyAction.left},${denyAction.top}",
            )
        }
        denyAction.requestFocus()
        // 无障碍浮层刚挂载时窗口尚未拿到焦点，首帧 requestFocus 可能落空；窗口就绪后再兜底一次。
        post {
            if (promptLayer.visibility == View.VISIBLE && !denyAction.isFocused) {
                denyAction.requestFocus()
            }
        }
        postDelayed({
            if (promptLayer.visibility == View.VISIBLE && !denyAction.isFocused) {
                denyAction.requestFocus()
            }
        }, 120L)
        A11y.announce(promptTitle, "电脑请求控制本机，默认拒绝，30 秒后自动拒绝", "p2a-request")
    }

    fun updateCountdown(seconds: Int) {
        countdownText.text = P2AControlOverlayCopy.countdown(seconds)
    }

    fun showActive(from: String) {
        visibility = View.VISIBLE
        promptLayer.visibility = View.GONE
        banner.visibility = View.VISIBLE
        stopAction.visibility = View.VISIBLE
        bannerText.text = "${P2AControlOverlayCopy.activeTitle()} · ${P2AControlOverlayCopy.activeDetail(from)}"
        A11y.describe(bannerText, "${P2AControlOverlayCopy.activeTitle()}，$from。${P2AControlOverlayCopy.stopDescription()}")
        A11y.announce(bannerText, "电脑正在控制本机，可点停止立即退出", "p2a-active")
    }

    fun showTerminal(reason: String) {
        visibility = View.VISIBLE
        promptLayer.visibility = View.GONE
        banner.visibility = View.VISIBLE
        stopAction.visibility = View.GONE
        bannerText.text = P2AControlOverlayCopy.terminal(reason)
        A11y.describe(bannerText, bannerText.text)
    }

    fun hideAll() {
        promptLayer.visibility = View.GONE
        banner.visibility = View.GONE
        visibility = View.GONE
    }

    internal fun promptVisible(): Boolean = promptLayer.visibility == View.VISIBLE

    internal fun bannerVisible(): Boolean = banner.visibility == View.VISIBLE

    internal fun promptCardView(): LinearLayout = promptCard

    internal fun deviceTextView(): TextView = deviceText

    internal fun scopeTextView(): TextView = scopeText

    internal fun countdownTextView(): TextView = countdownText

    internal fun bannerTextView(): TextView = bannerText

    override fun onDetachedFromWindow() {
        hideAll()
        super.onDetachedFromWindow()
    }

    private fun bodyText(sizeSp: Float, color: Int, bold: Boolean = false): TextView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextColor(color)
        maxLines = Int.MAX_VALUE
        ellipsize = null
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun actionButton(label: String, color: Int): Button = Button(context).apply {
        text = label
        isAllCaps = false
        minHeight = dp(48)
        minWidth = dp(88)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, Theme.PHONE_BUTTON_SP)
        setTextColor(Theme.TEXT_PRIMARY)
        background = rounded(color, Theme.RADIUS_BUTTON_DP)
    }

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(value: Int): Int = Theme.dp(context, value)

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
}
