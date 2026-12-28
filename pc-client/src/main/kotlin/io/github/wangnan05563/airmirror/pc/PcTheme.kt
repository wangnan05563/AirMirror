package io.github.wangnan05563.airmirror.pc

import com.formdev.flatlaf.FlatLightLaf
import com.formdev.flatlaf.util.UIScale
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.LayoutManager
import java.awt.RenderingHints
import javax.swing.BorderFactory
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.UIManager
import javax.swing.border.AbstractBorder
import javax.swing.border.Border
import javax.swing.border.EmptyBorder
import net.miginfocom.swing.MigLayout

private const val LAYOUT_GROW_FILL = "[grow,fill]"


/**
 * T08621：PC 发送端唯一 UI 令牌与主题入口。
 *
 * 色值、圆角、间距对齐 `docs/demo/pc-client-ui-demo.html` 的 `:root` 变量；
 * 其余窗口不再散写颜色与尺寸字面量，主题调整只改本文件。
 * 只影响外观/布局，不触碰任何业务状态与事件。
 */
object PcTheme {
    /** 窗口底色（DEMO `--bg`）。 */
    val surface: Color = Color(0xEEF1F5)

    /** 卡片与表单白底（DEMO `--card`）。 */
    val card: Color = Color(0xFFFFFF)

    /** 次级面：标题栏、浅色按钮底（DEMO `#f8fafc` / `#fcfdff`）。 */
    val surfaceAlt: Color = Color(0xF8FAFC)

    /** 主文字（DEMO `--text`）。 */
    val textPrimary: Color = Color(0x1F2933)

    /** 次要文字（DEMO `--muted`）。 */
    val textSecondary: Color = Color(0x6B7785)

    /** 分隔线（DEMO `--line`）。 */
    val line: Color = Color(0xDFE4EA)

    /** 主色（DEMO `--accent`）。 */
    val accent: Color = Color(0x2563EB)

    /** 主色浅底（DEMO `--accent-soft`）。 */
    val accentSoft: Color = Color(0xEAF1FF)

    /** 主色浅底线（DEMO `#c7d9fb`）。 */
    val accentLine: Color = Color(0xC7D9FB)

    /** 成功/安全提示（DEMO `--ok`）。 */
    val ok: Color = Color(0x0F766E)

    /** 警告与「默认关闭」提示（DEMO `--warn` / 浅底 / 浅线）。 */
    val warn: Color = Color(0xB45309)
    val warnSoft: Color = Color(0xFFFAF2)
    val warnLine: Color = Color(0xF1D7B5)

    /** 日志区深底与文字（DEMO `.log`）。 */
    val logBackground: Color = Color(0x0F172A)
    val logText: Color = Color(0xCBD5E1)
    val onDarkMuted: Color = Color(0x9CA3AF)

    /** 圆角与间距令牌（DEMO `--radius` / `--gap`）。 */
    const val RADIUS_DP: Int = 10
    const val GAP_DP: Int = 12
    /** 表单区最大内容宽度：窗口拉宽后只增加两侧留白，不再把卡片和录入框重新拉成长条。 */
    const val MAX_FORM_WIDTH_DP: Int = 840

    /**
     * 安装 FlatLaf 亮色主题并注入统一令牌。必须在创建任何 Swing 组件之前调用；
     * 仅 GUI 入口（[Main]）使用，`--self-check` 等无界面通道不初始化 L&F。
     */
    fun install() {
        FlatLightLaf.setup()
        UIManager.put("Component.arc", scale(8))
        UIManager.put("Button.arc", scale(8))
        UIManager.put("TextComponent.arc", scale(8))
        UIManager.put("ProgressBar.arc", scale(8))
        UIManager.put("Component.focusWidth", 1)
        UIManager.put("Component.innerFocusWidth", 0)
        UIManager.put("Component.borderColor", line)
        UIManager.put("Component.disabledBorderColor", line)
        UIManager.put("Button.background", card)
        UIManager.put("Button.foreground", textPrimary)
        UIManager.put("Button.hoverBackground", accentSoft)
        UIManager.put("Button.pressedBackground", Color(0xDCE8FF))
        UIManager.put("Button.borderColor", line)
        UIManager.put("Panel.background", surface)
        UIManager.put("Label.foreground", textPrimary)
        UIManager.put("CheckBox.background", card)
        UIManager.put("CheckBox.foreground", textPrimary)
        UIManager.put("ScrollBar.width", scale(10))
        UIManager.put("ScrollBar.thumbArc", scale(10))
        UIManager.put("ScrollBar.track", surface)
        UIManager.put("Table.showHorizontalLines", true)
        UIManager.put("FileChooser.readOnly", true)
    }

    /** 逻辑像素按当前系统 DPI 缩放；布局里不再出现裸像素。 */
    fun scale(dp: Int): Int = UIScale.scale(dp)

    /** 字号统一从 L&F 字体派生，跟随系统缩放与主题。 */
    fun font(size: Float = 14f, bold: Boolean = false): Font =
        UIManager.getFont("Label.font").deriveFont(if (bold) Font.BOLD else Font.PLAIN, size)

    /** 卡片外框：1px 圆角线 + 内边距。 */
    fun cardBorder(borderColor: Color = line, paddingDp: Int = 14): Border = BorderFactory.createCompoundBorder(
        RoundedBorder(borderColor, scale(1), scale(RADIUS_DP)),
        EmptyBorder(scale(paddingDp), scale(paddingDp), scale(paddingDp), scale(paddingDp)),
    )
}

/** 抗锯齿圆角描边；Swing 自带 LineBorder 的圆角半径固定且偏小，无法表达 10px 卡片。 */
class RoundedBorder(
    private val color: Color,
    private val thickness: Int,
    private val arc: Int,
) : AbstractBorder() {
    override fun getBorderInsets(c: Component?): Insets = Insets(thickness, thickness, thickness, thickness)

    override fun paintBorder(c: Component?, g: Graphics, x: Int, y: Int, width: Int, height: Int) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = color
        g2.stroke = BasicStroke(thickness.toFloat())
        g2.drawRoundRect(x, y, width - 1, height - 1, arc, arc)
        g2.dispose()
    }
}

/** 白底圆角卡片（DEMO `.card`）：标题与内容由调用方用 MigLayout 排列。 */
open class PcCard(layout: LayoutManager = MigLayout("insets 0")) : JPanel(layout) {
    init {
        isOpaque = false
        background = PcTheme.card
        border = PcTheme.cardBorder()
    }

    /** 允许切换浅色警示底与描边（授权默认关闭态）。 */
    fun style(
        background: Color = PcTheme.card,
        borderColor: Color = PcTheme.line,
        paddingDp: Int = 14,
    ) {
        this.background = background
        border = PcTheme.cardBorder(borderColor, paddingDp)
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = background
        val arc = PcTheme.scale(PcTheme.RADIUS_DP)
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        g2.dispose()
    }
}

/** 步骤/状态胶囊标签（DEMO `.steps span` 与 `.check` 的视觉基线）。 */
class PcPill(text: String) : JLabel(text) {
    private var activeBackground: Color = Color(0xF1F5F9)
    private var activeForeground: Color = PcTheme.textSecondary

    var active: Boolean = false
        set(value) {
            field = value
            activeBackground = if (value) PcTheme.accent else Color(0xF1F5F9)
            activeForeground = if (value) Color.WHITE else PcTheme.textSecondary
            foreground = activeForeground
            repaint()
        }

    init {
        isOpaque = false
        font = PcTheme.font(12f)
        foreground = activeForeground
        border = EmptyBorder(PcTheme.scale(4), PcTheme.scale(10), PcTheme.scale(4), PcTheme.scale(10))
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = activeBackground
        val arc = height
        g2.fillRoundRect(0, 0, width - 1, height - 1, arc, arc)
        g2.dispose()
        super.paintComponent(g)
    }
}

/**
 * T08730：主按钮自绘底色。
 *
 * FlatLaf 的 `Button.pressedBackground` 是浅蓝，作用在实心主色按钮上会把白图标吞掉；
 * 这里自己画胶囊，悬停/按下走主色深浅，保证图标与底色始终有对比。
 */
class PcPrimaryButton(text: String = "") : javax.swing.JButton(text) {
    init {
        isContentAreaFilled = false
        isOpaque = false
        isFocusPainted = false
        isRolloverEnabled = true
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = when {
                !isEnabled -> Color(0xB9C6DA)
                model.isPressed -> Color(0x1E40AF)
                model.isRollover -> Color(0x1D4ED8)
                else -> PcTheme.accent
            }
            g2.fillRoundRect(0, 0, width, height, height, height)
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}

/** 表单/卡片组装小工具：所有窗口共用同一套字号、间距与短字段定宽口径。 */
object PcUi {
    fun cardTitle(text: String, hint: String? = null): JPanel = JPanel(
        MigLayout("insets 0, gapy ${PcTheme.scale(2)}, fillx, wrap 1", LAYOUT_GROW_FILL),
    ).apply {
        isOpaque = false
        add(JLabel(text).apply {
            font = PcTheme.font(14f, bold = true)
            foreground = PcTheme.textPrimary
        }, "growx")
        if (!hint.isNullOrBlank()) {
            add(JLabel(hint).apply {
                font = PcTheme.font(12f)
                foreground = PcTheme.textSecondary
            }, "growx")
        }
    }

    /** 上标签下输入（DEMO `.field`）；widthDp 非空时该字段按内容定宽，不再拉满整行。 */
    fun field(label: String, component: JComponent, widthDp: Int? = null): JPanel {
        // 标签列只吃掉自己的首选宽度，输入控件列才负责伸缩；
        // 之前把 [grow,fill] 放在第一列，窄屏/高 DPI 下标签列会吃掉半张卡片并把输入推到右边。
        val columns = if (widthDp == null) "[] [grow,shrink,fill]" else "[] [${PcTheme.scale(widthDp)}px!]"
        return JPanel(
            MigLayout(
                "insets 0, gapx ${PcTheme.scale(8)}, gapy ${PcTheme.scale(4)}, fillx",
                columns,
            ),
        ).apply {
            isOpaque = false
            add(JLabel(label).apply {
                font = PcTheme.font(12f)
                foreground = PcTheme.textSecondary
            }, "aligny center")
            if (widthDp == null) {
                add(component, "growx, shrinkx, wmin 0")
            } else {
                add(component, "growx, aligny center")
            }
        }
    }

    /** 控件同行：首个控件吃掉水平余量，其余保持内容宽度（下拉 + 按钮 / 滑块 + 数值）。 */
    fun inline(vararg components: JComponent): JPanel =
        inlineWith(growFirstOnly = true, components = components)

    /** 控件同行且等分宽度（三个音频档位下拉）。 */
    fun inlineEqual(vararg components: JComponent): JPanel =
        inlineWith(growFirstOnly = false, components = components)

    /** 固定宽度控件同行（音频档位等短下拉），不再随卡片变宽被拉成长条。 */
    fun inlineFixed(vararg items: Pair<JComponent, Int>): JPanel {
        val columns = items.joinToString(" ") { "[${PcTheme.scale(it.second)}px!]" }
        return JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}", columns)).apply {
            isOpaque = false
            items.forEach { (component, _) -> add(component, "aligny center") }
        }
    }

    private fun inlineWith(growFirstOnly: Boolean, components: Array<out JComponent>): JPanel {
        val columns = buildString {
            repeat(components.size) { append(if (growFirstOnly && it > 0) "[]" else LAYOUT_GROW_FILL) }
        }
        return JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}, fillx", columns)).apply {
            isOpaque = false
            components.forEachIndexed { index, component ->
                add(component, if (growFirstOnly && index > 0) "" else "growx")
            }
        }
    }

    /** 授权开关卡：默认关闭时用浅橙底提示，勾选后回到白底。 */
    fun checkCard(box: JCheckBox, detail: String): PcCard {
        val card = PcCard(
            MigLayout("insets 0, gapy ${PcTheme.scale(2)}, fillx, wrap 1", LAYOUT_GROW_FILL),
        )
        card.style(PcTheme.warnSoft, PcTheme.warnLine, paddingDp = 10)
        box.isOpaque = false
        box.background = PcTheme.warnSoft
        box.font = PcTheme.font(14f, bold = true)
        box.foreground = PcTheme.textPrimary

        val desc = noteLabel(detail)
        card.add(box, "growx")
        card.add(desc, "growx")

        fun restyle() {
            val off = !box.isSelected
            card.style(if (off) PcTheme.warnSoft else PcTheme.card, if (off) PcTheme.warnLine else PcTheme.line, paddingDp = 10)
            box.background = card.background
        }
        box.addActionListener { restyle() }
        restyle()
        return card
    }

    /** 只读信息卡（文件访问：由手机侧授权决定，不放开关）。 */
    fun infoCard(title: String, detail: String): PcCard {
        val card = PcCard(
            MigLayout("insets 0, gapy ${PcTheme.scale(2)}, fillx, wrap 1", LAYOUT_GROW_FILL),
        )
        card.style(PcTheme.surfaceAlt, PcTheme.line, paddingDp = 10)
        card.add(JLabel(title).apply {
            font = PcTheme.font(14f, bold = true)
            foreground = PcTheme.textPrimary
        }, "growx")
        card.add(noteLabel(detail), "growx")
        return card
    }

    /**
     * 说明文案用带固定换行宽度的 HTML 标签，而不是 JTextArea：
     * JTextArea 开启 lineWrap 后会把自己的当前宽度回写成首选/最小宽度，
     * 窗口从宽拖窄后会把授权卡越撑越大，导致边框内表单被裁切。
     */
    private fun noteLabel(text: String, widthDp: Int = 300): JLabel = JLabel(
        // 走 HTML 渲染：调用方文本里的 <、>、& 必须转义，换行转 <br>，避免被当作标签吞掉或注入。
        "<html><table cellpadding=0 cellspacing=0><tr><td width='${PcTheme.scale(widthDp)}'>${escapeNoteHtml(text)}</td></tr></table></html>",
    ).apply {
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
        verticalAlignment = javax.swing.SwingConstants.TOP
    }

    /** 说明文案进 Swing HTML 前的纯文本转义：只保留换行语义，不解释任何标签。 */
    private fun escapeNoteHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\n' -> append("<br>")
                else -> append(ch)
            }
        }
    }

    /** 动作按钮行（左对齐，主按钮走主色）。 */
    fun actions(vararg buttons: JComponent): JPanel = JPanel(
        MigLayout("insets 0, gap ${PcTheme.scale(8)}"),
    ).apply {
        isOpaque = false
        buttons.forEach { add(it, "") }
    }

    /** 主按钮：主色底白字，FlatLaf 圆角。 */
    fun primary(button: javax.swing.JButton): javax.swing.JButton = button.apply {
        putClientProperty("JButton.buttonType", "roundRect")
        background = PcTheme.accent
        foreground = Color.WHITE
        font = PcTheme.font(14f, bold = true)
        // T08730：主按钮是实心主色，悬停/按下必须继续走主色深浅，不能落回 FlatLaf 的浅蓝默认值
        // （浅底 + 白图标 = 图标看不见）。
        putClientProperty("JButton.hoverBackground", Color(0x1D4ED8))
        putClientProperty("JButton.pressedBackground", Color(0x1E40AF))
    }

    /**
     * T08730：图标动作按钮——去文本、矢量图标跟随前景色、悬浮出提示、按下有 140ms 缩放反馈。
     *
     * 图标按钮失去可见文字后，「这个按钮是什么」只能靠两处兜住：
     * 1. `toolTipText`（鼠标悬停 300ms 即出，含动态状态文案由调用方随时重写）；
     * 2. `accessibleName`（读屏与自动化测试的唯一名字，禁止留空）。
     */
    fun iconAction(
        button: javax.swing.JButton,
        icon: PcIcon,
        label: String,
        tooltip: String = label,
        sizeDp: Int = 17,
    ): javax.swing.JButton = button.apply {
        text = ""
        iconTextGap = 0
        attachPressAnimation(this, PressAnimatedIcon(PcIcons.of(icon, sizeDp)))
        margin = Insets(PcTheme.scale(7), PcTheme.scale(9), PcTheme.scale(7), PcTheme.scale(9))
        preferredSize = Dimension(PcTheme.scale(36), PcTheme.scale(34))
        minimumSize = Dimension(PcTheme.scale(32), PcTheme.scale(30))
        toolTipText = tooltip
        accessibleContext.accessibleName = label
        val tips = javax.swing.ToolTipManager.sharedInstance()
        tips.initialDelay = 300
        tips.dismissDelay = 8_000
    }

    /** 分隔线（状态栏上方）。 */
    fun hairline(): JComponent = JPanel().apply {
        isOpaque = true
        background = PcTheme.line
        preferredSize = java.awt.Dimension(0, PcTheme.scale(1))
    }
}
