package io.github.wangnan05563.airmirror.pc

import java.awt.Dimension
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import net.miginfocom.swing.MigLayout

private const val LAYOUT_TWO_GROW = "[grow,shrink,fill][grow,shrink,fill]"
private const val LAYOUT_GROW_FILL = "[grow,fill]"
private const val LAYOUT_GROW_SHRINK_X = "growx, shrinkx"


/**
 * 主窗口的全部可视控件。抽出来是为了让布局能在无桌面会话里离屏渲染成证据图；
 * 行为监听仍由 [PcSenderFrame] 挂到这些同一个控件实例上，运行路径不变。
 */
internal class PcMainControls(
    val updateBanner: JComponent,
    val deviceBox: JComponent,
    val refreshButton: JComponent,
    val pairedBox: JComponent,
    val forgetButton: JComponent,
    val hostField: JComponent,
    val portField: JComponent,
    val codeField: JComponent,
    val nameField: JComponent,
    val presetBox: JComponent,
    val audioBox: JCheckBox,
    val volumeSlider: JComponent,
    val volumeLabel: JComponent,
    val rateBox: JComponent,
    val channelBox: JComponent,
    val bitRateBox: JComponent,
    val allowControlBox: JCheckBox,
    val allowTextInputBox: JCheckBox,
    val allowClipboardSyncBox: JCheckBox,
    val scanButton: JComponent,
    val wizardButton: JComponent,
    val fileButton: JComponent,
    val startButton: JButton,
    val stopButton: JComponent,
    val statusLabel: JLabel,
    val statsLabel: JLabel,
    val logArea: JTextArea,
    /** T09212：主窗口「多终端控制」入口（测试预览可不提供）。 */
    val workspaceButton: JComponent? = null,
    /** T09278：主界面「USB 投屏」状态指示（图标 + 状态文案）与开始/重试/停止按钮（预览可不提供）。 */
    val usbStatusLabel: JComponent? = null,
    val usbButton: JComponent? = null,
)

/**
 * T08621 主窗口骨架：两栏卡片 + 授权分组 + 动作行 + 可伸缩日志 + 状态栏。
 *
 * 窄屏（<780dp）把连接/画质与授权四卡折成单列；只改列约束，
 * 组件约束（growx/pushx）保留在 MigLayout 实例里，短字段不会被拉满。
 */
internal class PcMainLayout(private val controls: PcMainControls) {

    val cardsRow = JPanel()
    val authGrid = JPanel()
    val panel: JPanel
    val formScroll: JScrollPane
    /** T08730：动作行单独暴露，供证据图测试单独渲染三态。 */
    val actionsRow: JPanel
    private var narrowLayout: Boolean? = null

    init {
        controls.audioBox.isOpaque = false

        cardsRow.layout = MigLayout(
            "insets 0, gap ${PcTheme.scale(PcTheme.GAP_DP)}, fill, wrap 2",
            LAYOUT_TWO_GROW,
        )
        cardsRow.isOpaque = false
        cardsRow.add(buildConnectCard(), "growx, aligny top, wmin 0")
        cardsRow.add(buildQualityCard(), "growx, aligny top, wmin 0")

        authGrid.layout = MigLayout(
            "insets 0, gap ${PcTheme.scale(10)}, fill, wrap 2",
            LAYOUT_TWO_GROW,
        )
        authGrid.isOpaque = false
        authGrid.add(
            PcUi.checkCard(controls.allowControlBox, "默认关闭；开启后每次请求仍需人工允许，30 秒未操作自动拒绝"),
            "growx, shrinkx, wmin 0",
        )
        authGrid.add(
            PcUi.checkCard(controls.allowTextInputBox, "默认关闭；开启后手机发来的文本才会键入本机，中途关闭立即生效"),
            "growx, shrinkx, wmin 0",
        )
        authGrid.add(
            PcUi.checkCard(controls.allowClipboardSyncBox, "默认关闭；只写不读，不读取本机剪贴板"),
            "growx, shrinkx, wmin 0",
        )
        authGrid.add(PcUi.infoCard("文件访问", "由手机侧授权决定，未连接时入口置灰"), "growx, shrinkx, wmin 0")

        val authCard = PcCard(
            MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL),
        )
        authCard.add(PcUi.cardTitle("授权与安全", "各项互相独立，默认关闭"), "growx")
        authCard.add(authGrid, "growx")

        // T08730：动作行去掉文字，改「统一图标 + 悬浮提示 + 按压反馈」；
        // 提示文案里的状态后缀由 Main 在连接/断开时用 setTooltip 覆写。
        PcUi.iconAction(controls.startButton, PcIcon.PLAY, "开始投屏", "开始投屏（Enter）", sizeDp = 18)
        PcUi.primary(controls.startButton)
        (controls.scanButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.QR, "扫码配对", "扫码配对：用手机扫码建立配对")
        }
        (controls.wizardButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.WIZARD, "设置向导", "设置向导：三步检查网络与权限")
        }
        (controls.fileButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.FOLDER, "文件", "文件：打开双栏文件传输")
        }
        (controls.stopButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.STOP, "停止投屏", "停止当前投屏")
        }
        controls.workspaceButton?.let { button ->
            (button as? JButton)?.toolTipText = "多终端控制：打开多终端工作区，管理多台 Android 终端与同步控制"
        }
        val actionButtons = ArrayList<JComponent>().apply {
            add(controls.scanButton)
            add(controls.wizardButton)
            add(controls.fileButton)
            controls.workspaceButton?.let { add(it) }
            add(controls.startButton)
            add(controls.stopButton)
        }
        val actions = PcUi.actions(*actionButtons.toTypedArray())
        actionsRow = actions

        controls.statusLabel.font = PcTheme.font(12f)
        controls.statusLabel.foreground = PcTheme.textSecondary
        controls.statsLabel.font = PcTheme.font(12f)
        controls.statsLabel.foreground = PcTheme.textSecondary
        val statusBar = JPanel(
            MigLayout("insets ${PcTheme.scale(8)} 0 0 0, gap ${PcTheme.scale(12)}, fillx", "[grow,fill][]"),
        ).apply {
            isOpaque = false
            border = BorderFactory.createMatteBorder(PcTheme.scale(1), 0, 0, 0, PcTheme.line)
            add(controls.statusLabel, "growx")
            add(controls.statsLabel, "")
        }

        val logScroll = JScrollPane(controls.logArea).apply {
            border = BorderFactory.createLineBorder(PcTheme.line, PcTheme.scale(1), true)
            viewport.background = PcTheme.logBackground
            // 收紧日志最小高度，给紧凑首屏留出更多表单可视区。
            minimumSize = Dimension(0, PcTheme.scale(72))
        }

        // 表单区可纵向滚动：窄屏两张卡与授权四卡折成单列后总高度会超过窗口，
        // 不能让日志和状态栏被挤出可视区；宽屏无溢出时滚动条不出现。
        val formBody = object : JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(PcTheme.GAP_DP)}, fill, wrap 1", LAYOUT_GROW_FILL),
        ), javax.swing.Scrollable {
            init {
                isOpaque = false
                val maxFormWidth = PcTheme.scale(PcTheme.MAX_FORM_WIDTH_DP)
                cardsRow.maximumSize = Dimension(maxFormWidth, Int.MAX_VALUE)
                authCard.maximumSize = Dimension(maxFormWidth, Int.MAX_VALUE)
                // 更新条不可见时零高度，不占常态首屏
                add(controls.updateBanner, "growx, shrinkx, hidemode 3")
                add(cardsRow, "growx, shrinkx, alignx center")
                add(authCard, "growx, shrinkx, alignx center")
            }

            override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

            override fun getScrollableUnitIncrement(
                visibleRect: java.awt.Rectangle,
                orientation: Int,
                direction: Int,
            ): Int = PcTheme.scale(16)

            override fun getScrollableBlockIncrement(
                visibleRect: java.awt.Rectangle,
                orientation: Int,
                direction: Int,
            ): Int = visibleRect.height

            override fun getScrollableTracksViewportWidth(): Boolean = true

            override fun getScrollableTracksViewportHeight(): Boolean = false
        }
        formScroll = JScrollPane(formBody).apply {
            border = BorderFactory.createEmptyBorder()
            viewport.background = PcTheme.surface
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            minimumSize = Dimension(0, PcTheme.scale(160))
        }

        panel = JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(PcTheme.GAP_DP)}, fill, wrap 1", LAYOUT_GROW_FILL),
        ).apply {
            background = PcTheme.surface
            add(formScroll, "growx, shrinkx, growy, pushy 0.25")
            add(actions, LAYOUT_GROW_SHRINK_X)
            add(logScroll, "growx, shrinkx, growy, pushy 1")
            add(statusBar, LAYOUT_GROW_SHRINK_X)
        }
    }

    /** 连接卡：短字段（端口/投屏码）按内容定宽，IP/设备名也只保留够用的宽度。 */
    private fun buildConnectCard(): JPanel {
        val card = PcCard(MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL))
        // 设备名可能很长；允许下拉框收缩，避免把整张卡的最小宽度顶到 900px。
        listOf(controls.deviceBox, controls.pairedBox).forEach {
            it.minimumSize = Dimension(PcTheme.scale(120), it.preferredSize.height)
        }
        capWidth(controls.deviceBox, 210)
        capWidth(controls.pairedBox, 210)
        card.add(PcUi.cardTitle("连接", "目标接收端"), "growx")
        // T08730：字段右侧的两个短动作同样去文字，图标 + 悬浮提示说明「这一列是什么」。
        (controls.refreshButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.REFRESH, "刷新发现", "刷新：重新搜索局域网接收端")
        }
        (controls.forgetButton as? JButton)?.let {
            PcUi.iconAction(it, PcIcon.TRASH, "忘记设备", "忘记：从最近设备里移除当前选择")
        }
        card.add(compactField("局域网设备", PcUi.inline(controls.deviceBox, controls.refreshButton)), "growx")
        card.add(compactField("最近设备", PcUi.inline(controls.pairedBox, controls.forgetButton)), "growx")

        val ipRow = JPanel(MigLayout("insets 0, gap ${PcTheme.scale(10)}", "[] []")).apply { isOpaque = false }
        ipRow.add(compactField("接收端 IP", controls.hostField, 150), "")
        ipRow.add(compactField("端口", controls.portField, 76), "")
        card.add(ipRow, "growx")

        // 两个短字段按内容宽度靠左并排，不再随卡片变宽被均分成两块中间留大片空白。
        val identityRow = JPanel(MigLayout("insets 0, gap ${PcTheme.scale(12)}")).apply { isOpaque = false }
        identityRow.add(compactField("投屏码", controls.codeField, 82), "")
        identityRow.add(compactField("设备名", controls.nameField, 140), "")
        card.add(identityRow, "growx")
        // T09278：USB 直连投屏状态指示 + 开始/重试/停止按钮（仅主窗口提供，预览样本自动省略）。
        if (controls.usbStatusLabel != null) {
            val usbRow = JPanel(
                MigLayout(
                    "insets 0, gap ${PcTheme.scale(8)}, fillx, hidemode 3",
                    "[grow,shrink,fill][]",
                ),
            ).apply { isOpaque = false }
            usbRow.add(controls.usbStatusLabel, "growx")
            controls.usbButton?.let { usbRow.add(it, "") }
            card.add(usbRow, "growx")
        }
        // 卡片内边距从 14 收到 10，给紧凑双栏留出余量。
        card.style(paddingDp = 10)
        return card
    }

    /** 画质与声音卡：画质、投送开关 + 增益、三个音频档位。 */
    private fun buildQualityCard(): JPanel {
        val card = PcCard(MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL))
        card.add(PcUi.cardTitle("画质与声音"), "growx")
        card.add(compactField("画质", controls.presetBox, 210), "growx")

        capWidth(controls.volumeSlider, 100)
        val soundRow = JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}", "[] []")).apply { isOpaque = false }
        soundRow.add(controls.audioBox, "")
        soundRow.add(
            compactField(
                "发送增益",
                PcUi.inline(controls.volumeSlider, controls.volumeLabel),
            ),
            "",
        )
        card.add(soundRow, "growx")
        card.add(
            compactField(
                "音频档位",
                PcUi.inlineFixed(
                    controls.rateBox to 92,
                    controls.channelBox to 78,
                    controls.bitRateBox to 94,
                ),
            ),
            "growx",
        )
        card.style(paddingDp = 10)
        return card
    }

    /** 定宽控件：不让下拉框/输入框随卡片或窗口变宽被拉成长条。 */
    private fun capWidth(component: JComponent, widthDp: Int) {
        val width = PcTheme.scale(widthDp)
        val height = component.preferredSize.height
        component.preferredSize = Dimension(width, height)
        component.maximumSize = Dimension(width, height)
        component.minimumSize = Dimension(minOf(width, component.minimumSize.width), height)
    }

    /** 字段行本身也锁在首选宽度，避免外层 grow 把行内空隙重新拉开。 */
    private fun compactField(label: String, component: JComponent, widthDp: Int? = null): JPanel =
        PcUi.field(label, component, widthDp).apply {
            val pref = preferredSize
            maximumSize = Dimension(pref.width, pref.height)
        }

    fun applyResponsive(width: Int) {
        if (width <= 0) return
        // 收紧字段后双栏最小内容宽约 750dp（两张紧凑卡 + 间距），加窗口边距后 780dp 可排双栏；
        // 初始窗口 800dp 保持双栏，继续拖窄到 780dp 以下才折成单列。
        val narrow = width < PcTheme.scale(780)
        if (narrow == narrowLayout) return
        narrowLayout = narrow
        (cardsRow.layout as? MigLayout)?.apply {
            setLayoutConstraints("insets 0, gap ${PcTheme.scale(PcTheme.GAP_DP)}, fill, wrap ${if (narrow) 1 else 2}")
            setColumnConstraints(if (narrow) "[grow,shrink,fill]" else LAYOUT_TWO_GROW)
        }
        cardsRow.revalidate()
        (authGrid.layout as? MigLayout)?.apply {
            setLayoutConstraints("insets 0, gap ${PcTheme.scale(10)}, fill, wrap ${if (narrow) 1 else 2}")
            setColumnConstraints(if (narrow) "[grow,shrink,fill]" else LAYOUT_TWO_GROW)
        }
        authGrid.revalidate()
    }
}
