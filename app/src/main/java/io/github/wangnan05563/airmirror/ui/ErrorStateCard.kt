package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.wangnan05563.airmirror.R
import io.github.wangnan05563.airmirror.error.ErrorNotice

/**
 * 空态/错误卡的视觉组件（T06101 设计稿的代码落点，供 T06104 接入）。
 *
 * 结构固定为：装饰插画 → 稳定错误码 → 原因一句 → 下一步一句 → 主/次动作。
 * 「重试发现」按 2026-12-21 用户反馈改为 Lucide 刷新图标按钮，其余动作保留文字。
 * 插画只画不读；原因与按钮走真实文案；卡内不出现异常类名或堆栈。
 * 这里不直接监听网络，也不替调用方决定显隐，保持组件可单测。
 */
class ErrorStateCard @JvmOverloads constructor(
    context: Context,
    private val compact: Boolean = context.resources.configuration.screenHeightDp < 700,
) : LinearLayout(context) {

    private val isTv = TvFocus.isTvMode(context)
    private val gap = Theme.dp(context, Theme.SPACE_SM_DP)

    val illustration: ErrorIllustrationView = ErrorIllustrationView(context)
    private val art: FrameLayout = FrameLayout(context)
    val errorCode: TextView
    val headline: TextView
    val nextStep: TextView
    val actionsBar: LinearLayout

    /** 动作都由宿主页面就地处理；组件本身不跳页、不弹窗。 */
    var onAction: ((ErrorNotice.Action) -> Unit)? = null

    init {
        orientation = VERTICAL
        UiKit.surface(this, color = Theme.component.emptyDiagnosisCard, elevationDp = 2)
        setPadding(gap, gap, gap, gap)

        val artWidth = Theme.dp(context, if (isTv) 240 else if (compact) 120 else 200)
        val artHeight = Theme.dp(context, when {
            !isTv && compact -> 72
            !isTv -> 120
            resources.configuration.screenHeightDp <= 400 -> 120
            else -> 144
        })
        art.addView(illustration, FrameLayout.LayoutParams(artWidth, artHeight, Gravity.CENTER_HORIZONTAL))
        addView(art, LayoutParams(LayoutParams.MATCH_PARENT, artHeight))

        errorCode = TextView(context).apply {
            textSize = if (isTv) 18f else if (compact) 11f else 12f
            setTextColor(Theme.TEXT_SECONDARY)
            letterSpacing = 0.06f
            setPadding(0, Theme.dp(context, if (compact) Theme.SPACE_XS_DP else Theme.SPACE_SM_DP), 0, 0)
        }
        addView(errorCode, matchWidth())

        headline = TextView(context).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, Theme.dp(context, Theme.SPACE_XS_DP), 0, 0)
        }
        addView(headline, matchWidth())

        nextStep = TextView(context).apply {
            textSize = if (!isTv && compact) Theme.PHONE_BODY_SP else FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, Theme.dp(context, Theme.SPACE_XS_DP), 0, 0)
        }
        addView(nextStep, matchWidth())

        actionsBar = LinearLayout(context).apply {
            // 动作横排：图标按钮固定 48/56dp 方形，文字按钮按剩余宽度等分；
            // 相比常规屏幕竖排整行按钮，卡片高度更矮，360×800 手机首屏也能完整露出所有动作。
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Theme.dp(context, if (compact) Theme.SPACE_XS_DP else Theme.SPACE_SM_DP), 0, 0)
        }
        addView(actionsBar, matchWidth())
    }

    /**
     * 绑定一个错误原因。只有 [ErrorVisualSpec.sceneFor] 支持的三类原因才显示插画；
     * 其他原因退化为文字卡，避免硬套一张不相关的图。
     */
    fun bind(cause: ErrorNotice.Cause, actions: List<ErrorNotice.Action> = EmptyDiagnosis.ACTIONS) {
        val notice = ErrorNotice.noticeFor(cause)
        val scene = ErrorVisualSpec.sceneFor(cause)
        art.visibility = if (scene == null) View.GONE else View.VISIBLE
        illustration.visibility = if (scene == null) View.GONE else View.VISIBLE
        illustration.kind = when (scene) {
            ErrorVisualSpec.Scene.NO_DEVICE -> ErrorIllustrationView.Kind.NO_DEVICE
            ErrorVisualSpec.Scene.NETWORK -> ErrorIllustrationView.Kind.NETWORK
            ErrorVisualSpec.Scene.OFFLINE -> ErrorIllustrationView.Kind.OFFLINE
            null -> ErrorIllustrationView.Kind.NO_DEVICE
        }
        errorCode.text = "错误码 ${ErrorVisualSpec.codeFor(cause)}"
        headline.text = notice.headline
        nextStep.text = notice.nextStep
        renderActions(actions)
    }

    private fun renderActions(actions: List<ErrorNotice.Action>) {
        actionsBar.removeAllViews()
        val buttonHeight = Theme.dp(context, if (isTv) 56 else 48)
        actions.forEachIndexed { index, action ->
            actionsBar.addView(actionButton(action, index, buttonHeight), actionLayout(action, index, buttonHeight))
        }
    }

    private fun actionButton(action: ErrorNotice.Action, index: Int, buttonHeight: Int): View {
        val kind = when (ErrorVisualSpec.roleFor(index)) {
            ErrorVisualSpec.ActionRole.PRIMARY -> UiKit.Kind.Primary
            ErrorVisualSpec.ActionRole.SECONDARY -> UiKit.Kind.Secondary
            ErrorVisualSpec.ActionRole.GHOST -> UiKit.Kind.Ghost
        }
        val button: com.google.android.material.button.MaterialButton =
            if (action == ErrorNotice.Action.RETRY_DISCOVERY) {
                // 2026-12-21 用户反馈：重试发现改为开源 Lucide 刷新图标按钮，无可见文字；
                // 长按提示与读屏名仍由 UiKit.iconButton 统一提供。
                UiKit.iconButton(
                    context,
                    iconRes = R.drawable.ic_refresh_cw,
                    label = ErrorNotice.actionLabel(action),
                    description = actionDescription(action).toString(),
                    kind = kind,
                ).apply {
                    minHeight = buttonHeight
                }
            } else {
                UiKit.button(
                    context,
                    text = ErrorNotice.actionLabel(action),
                    kind = kind,
                ).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    if (!isTv && compact) applyCompactPadding()
                    A11y.describe(this, actionDescription(action))
                }
            }
        button.minimumHeight = buttonHeight
        button.setOnClickListener { onAction?.invoke(action) }
        return button
    }

    private fun TextView.applyCompactPadding() {
        textSize = Theme.PHONE_BUTTON_COMPACT_SP
        setPadding(Theme.dp(context, Theme.SPACE_XS_DP), 0, Theme.dp(context, Theme.SPACE_XS_DP), 0)
    }

    private fun actionDescription(action: ErrorNotice.Action): CharSequence = when (action) {
        ErrorNotice.Action.RETRY_DISCOVERY -> A11yCopy.diagnosisRetry()
        ErrorNotice.Action.ENTER_CODE -> A11yCopy.diagnosisCode()
        ErrorNotice.Action.ENTER_IP -> A11yCopy.diagnosisIp()
        else -> ErrorNotice.actionLabel(action)
    }

    /** 图标动作固定方形触控区，文字动作占满剩余宽度；间隔只加在第二个及以后的按钮上。 */
    private fun actionLayout(action: ErrorNotice.Action, index: Int, buttonHeight: Int): LayoutParams {
        val iconOnly = action == ErrorNotice.Action.RETRY_DISCOVERY
        val lp = if (iconOnly) {
            LayoutParams(buttonHeight, buttonHeight)
        } else {
            LayoutParams(0, buttonHeight, 1f)
        }
        if (index > 0) lp.leftMargin = gap
        return lp
    }

    private fun matchWidth() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
}
