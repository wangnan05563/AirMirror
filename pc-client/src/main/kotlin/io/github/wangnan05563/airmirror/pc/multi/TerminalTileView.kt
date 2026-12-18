package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.OverlayLayout

/** 等比适配（contain）后的内容矩形：允许黑边，不拉伸（FR-07）。 */
data class FitRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

object TileAspectFit {
    /** 在 [containerWidth]×[containerHeight] 内按比例完整容纳内容并居中；非法尺寸返回空矩形。 */
    fun contain(contentWidth: Int, contentHeight: Int, containerWidth: Int, containerHeight: Int): FitRect {
        if (contentWidth <= 0 || contentHeight <= 0 || containerWidth <= 0 || containerHeight <= 0) {
            return FitRect(0, 0, 0, 0)
        }
        val scale = minOf(containerWidth.toDouble() / contentWidth, containerHeight.toDouble() / contentHeight)
        val w = (contentWidth * scale).toInt().coerceIn(1, containerWidth)
        val h = (contentHeight * scale).toInt().coerceIn(1, containerHeight)
        return FitRect((containerWidth - w) / 2, (containerHeight - h) / 2, w, h)
    }
}

/** 瓦片底部可选指标（FR-07：可选帧率/延迟/同步勾选）。 */
data class TileMetrics(
    val fps: Int? = null,
    val latencyMs: Int? = null,
    val syncChecked: Boolean? = null,
)

/** 瓦片结构纯模型（FR-07 / FR-09），供标题栏、底部指标与覆盖层的无头断言。 */
data class TerminalTileContent(
    val deviceId: String,
    val title: String,
    val statusIcon: String,
    val tone: TerminalVisualTone,
    val roleBadge: String?,
    val syncBadge: String?,
    val menuLabel: String,
    val footerHint: String,
    val overlayText: String?,
    val primaryAction: TerminalPrimaryAction,
    val primaryActionLabel: String?,
    val metricsText: String?,
    val showSyncCheck: Boolean,
    val syncChecked: Boolean,
)

object TerminalTileMapper {
    const val MENU_LABEL = "⋯"
    const val SYNC_BADGE = "同步中"
    const val SYNC_CHECK_LABEL = "同步"

    /**
     * 组合瓦片内容：
     * - 角色徽标仅同步开启时显示（主控 / 已暂停同步）；
     * - 同步中徽标仅同步开启且为可广播成员（ACTIVE、已入组、非暂停、非受限）时显示；
     * - 底部提示：同步开启显示同步角色，同步关闭显示 已授权/只读/已离线。
     */
    fun resolve(
        entry: TerminalEntry,
        syncEnabled: Boolean,
        metrics: TileMetrics = TileMetrics(),
        canPauseOverride: Boolean? = null,
    ): TerminalTileContent {
        val visual = TerminalVisualMapper.resolve(entry, syncEnabled, canPauseOverride)
        val roleBadge = if (syncEnabled) {
            when (entry.syncRole) {
                SyncRole.MASTER -> "主控"
                SyncRole.PAUSED -> "已暂停同步"
                else -> null
            }
        } else {
            null
        }
        val broadcastMember = syncEnabled &&
            entry.sessionState == TerminalSessionState.ACTIVE &&
            entry.syncRole != SyncRole.NOT_IN_GROUP &&
            entry.syncRole != SyncRole.PAUSED &&
            !entry.security.restricted
        return TerminalTileContent(
            deviceId = entry.deviceId,
            title = entry.displayName,
            statusIcon = visual.icon,
            tone = visual.tone,
            roleBadge = roleBadge,
            syncBadge = if (broadcastMember) SYNC_BADGE else null,
            menuLabel = MENU_LABEL,
            footerHint = when {
                entry.security.restricted -> "只读"
                syncEnabled -> entry.syncRole.label
                else -> authHint(entry)
            },
            overlayText = visual.overlayText,
            primaryAction = visual.primaryAction,
            primaryActionLabel = visual.primaryActionLabel,
            metricsText = metricsText(metrics),
            showSyncCheck = metrics.syncChecked != null,
            syncChecked = metrics.syncChecked == true,
        )
    }

    fun authHint(entry: TerminalEntry): String {
        if (entry.security.restricted) return "只读"
        return when (entry.sessionState) {
            TerminalSessionState.ACTIVE -> "已授权"
            TerminalSessionState.READ_ONLY,
            TerminalSessionState.REQUESTING,
            TerminalSessionState.AUTH_INVALID,
            -> "只读"
            TerminalSessionState.DISCONNECTED,
            TerminalSessionState.CONNECTING,
            TerminalSessionState.OFFLINE,
            -> "已离线"
        }
    }

    fun metricsText(metrics: TileMetrics): String? {
        val parts = ArrayList<String>()
        metrics.fps?.let { parts += "帧率 ${it}fps" }
        metrics.latencyMs?.let { parts += "延迟 ${it}ms" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}

/** FR-24：拖动中多屏实时指针镜像层（按归一化坐标在瓦片内容区上绘制指针点）。 */
class TilePointerMirrorLayer : JPanel() {
    var pointerX: Double = 0.0
        private set
    var pointerY: Double = 0.0
        private set
    var pointerVisible: Boolean = false
        private set

    init {
        isOpaque = false
        isVisible = true
    }

    fun showPointer(x: Double, y: Double) {
        pointerX = x.coerceIn(0.0, 1.0)
        pointerY = y.coerceIn(0.0, 1.0)
        pointerVisible = true
        repaint()
    }

    fun hidePointer() {
        if (pointerVisible) {
            pointerVisible = false
            repaint()
        }
    }

    override fun contains(x: Int, y: Int): Boolean = false

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        if (!pointerVisible) return
        val cx = (pointerX * width).toInt()
        val cy = (pointerY * height).toInt()
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = Color(0x2563EB)
        g2.fillOval(cx - 7, cy - 7, 14, 14)
        g2.color = Color.WHITE
        g2.fillOval(cx - 3, cy - 3, 6, 6)
        g2.dispose()
    }
}

/** 瓦片画面区：黑底 + 按 [TileAspectFit] 等比绘制内容，允许黑边，不拉伸（FR-07）。 */
class TileVideoSurface : JPanel() {
    private var frame: BufferedImage? = null
    private var graySource: BufferedImage? = null
    private var grayFrame: BufferedImage? = null

    /** FR-25 / §4.5.1：暂停同步时画面降饱和显示。 */
    var isDesaturated: Boolean = false
        private set

    init {
        background = Color.BLACK
        isOpaque = true
        preferredSize = Dimension(320, 180)
    }

    fun showFrame(image: BufferedImage?) {
        if (frame !== image) {
            frame = image
            graySource = null
            grayFrame = null
        }
        repaint()
    }

    fun setDesaturated(desaturated: Boolean) {
        if (isDesaturated != desaturated) {
            isDesaturated = desaturated
            repaint()
        }
    }

    fun currentFrame(): BufferedImage? = frame

    fun fitRect(): FitRect {
        val f = frame
        return if (f != null) {
            TileAspectFit.contain(f.width, f.height, width.coerceAtLeast(1), height.coerceAtLeast(1))
        } else {
            FitRect(0, 0, 0, 0)
        }
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        g.color = Color.BLACK
        g.fillRect(0, 0, width, height)
        val f = frame ?: return
        val rect = TileAspectFit.contain(f.width, f.height, width, height)
        if (rect.isEmpty) return
        val source = if (isDesaturated) desaturatedCopy(f) else f
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g2.drawImage(source, rect.x, rect.y, rect.width, rect.height, null)
        g2.dispose()
    }

    private fun desaturatedCopy(source: BufferedImage): BufferedImage {
        if (graySource === source && grayFrame != null) return grayFrame!!
        val gray = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until source.height) {
            for (x in 0 until source.width) {
                val rgb = source.getRGB(x, y)
                val a = (rgb ushr 24) and 0xFF
                val r = (rgb ushr 16) and 0xFF
                val gr = (rgb ushr 8) and 0xFF
                val b = rgb and 0xFF
                val luma = (r * 299 + gr * 587 + b * 114 + 500) / 1000
                // 透明像素按黑底合成后再输出灰度
                val factor = a / 255.0
                val rr = (luma * factor).toInt().coerceIn(0, 255)
                val out = (rr shl 16) or (rr shl 8) or rr
                gray.setRGB(x, y, out)
            }
        }
        graySource = source
        grayFrame = gray
        return gray
    }
}

/**
 * 终端瓦片视图（FR-07 / FR-09）：
 * 标题栏（状态点 + 设备名 + 角色徽标 + 同步中徽标 + 「⋯」菜单）
 * ＋ 画面区（等比适配内容矩形，允许黑边、不拉伸；状态覆盖层叠加其上）
 * ＋ 底部轻量指标（角色/授权提示 + 可选帧率/延迟/同步勾选）。
 * 只负责展示与回调，不直接操作会话。
 */
class TerminalTileView(
    private val onMenu: (deviceId: String) -> Unit = {},
    private val onPrimaryAction: (deviceId: String, action: TerminalPrimaryAction) -> Unit = { _, _ -> },
    private val onSyncCheckChanged: (deviceId: String, checked: Boolean) -> Unit = { _, _ -> },
) : JPanel(BorderLayout(0, 4)) {

    val statusDot = JLabel("●")
    val nameLabel = JLabel()
    val roleBadgeLabel = JLabel()
    val syncBadgeLabel = JLabel(TerminalTileMapper.SYNC_BADGE)
    val menuButton = JButton(TerminalTileMapper.MENU_LABEL)
    val titleBar = JPanel(BorderLayout())
    val videoSurface = TileVideoSurface()
    /** FR-24：拖动中的多屏实时指针镜像点（源与目标瓦片同步显示）。 */
    val pointerMirrorLayer = TilePointerMirrorLayer()
    val overlay = TerminalStatusOverlay { action -> deviceId?.let { onPrimaryAction(it, action) } }
    val footerHintLabel = JLabel()
    val metricsLabel = JLabel()
    val syncCheckBox = JCheckBox(TerminalTileMapper.SYNC_CHECK_LABEL)
    val footerBar = JPanel(BorderLayout())

    private var deviceId: String? = null
    private var updatingCheck = false

    var lastContent: TerminalTileContent? = null
        private set

    /** FR-22：同步开启且该瓦片为可广播成员时显示主色同步描边。 */
    var syncHighlighted: Boolean = false
        private set

    /** FR-22/FR-25：同步开启且该台已暂停时显示灰色暂停描边。 */
    var syncPaused: Boolean = false
        private set

    /** FR-24：主从模式下从控尝试操作时的轻抖/提示计数，供界面反馈与测试断言。 */
    var blockedFlashCount: Int = 0
        private set
    var lastBlockedMessage: String? = null
        private set

    init {
        border = BorderFactory.createLineBorder(Color(0xD1, 0xD5, 0xDB))

        statusDot.font = Font(Font.DIALOG, Font.BOLD, 12)
        nameLabel.font = nameLabel.font.deriveFont(Font.BOLD, 13f)
        roleBadgeLabel.apply {
            font = font.deriveFont(Font.BOLD, 11f)
            foreground = Color(0x1D4ED8)
            border = BorderFactory.createEmptyBorder(0, 4, 0, 4)
            isVisible = false
        }
        syncBadgeLabel.apply {
            font = font.deriveFont(Font.BOLD, 11f)
            foreground = Color(0x059669)
            border = BorderFactory.createEmptyBorder(0, 4, 0, 4)
            isVisible = false
        }
        menuButton.apply {
            isFocusPainted = false
            margin = java.awt.Insets(0, 6, 0, 6)
            addActionListener { deviceId?.let(onMenu) }
        }
        val titleLeft = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
            add(statusDot)
            add(nameLabel)
            add(roleBadgeLabel)
            add(syncBadgeLabel)
        }
        titleBar.border = BorderFactory.createEmptyBorder(4, 6, 0, 4)
        titleBar.add(titleLeft, BorderLayout.CENTER)
        titleBar.add(menuButton, BorderLayout.EAST)

        val videoArea = JPanel().apply {
            layout = OverlayLayout(this)
            add(videoSurface)
            add(pointerMirrorLayer)
            add(overlay)
            setComponentZOrder(overlay, 0)
            setComponentZOrder(pointerMirrorLayer, 1)
        }
        overlay.isVisible = false

        footerHintLabel.font = footerHintLabel.font.deriveFont(11f)
        footerHintLabel.foreground = Color(0x4B5563)
        metricsLabel.font = metricsLabel.font.deriveFont(11f)
        metricsLabel.foreground = Color(0x4B5563)
        syncCheckBox.font = syncCheckBox.font.deriveFont(11f)
        syncCheckBox.isFocusPainted = false
        syncCheckBox.isVisible = false
        syncCheckBox.addItemListener {
            if (!updatingCheck) {
                val id = deviceId
                if (id != null) onSyncCheckChanged(id, syncCheckBox.isSelected)
            }
        }
        val footerRight = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
            isOpaque = false
            add(metricsLabel)
            add(syncCheckBox)
        }
        footerBar.border = BorderFactory.createEmptyBorder(0, 6, 4, 4)
        footerBar.add(footerHintLabel, BorderLayout.WEST)
        footerBar.add(footerRight, BorderLayout.EAST)

        add(titleBar, BorderLayout.NORTH)
        add(videoArea, BorderLayout.CENTER)
        add(footerBar, BorderLayout.SOUTH)
    }

    fun showPointerMirror(x: Double, y: Double) {
        pointerMirrorLayer.showPointer(x, y)
    }

    fun clearPointerMirror() {
        pointerMirrorLayer.hidePointer()
    }

    /** 从控在同步开启的主从模式下操作被拦截：瓦片轻抖（计数）+ 记录提示文案。 */
    fun flashBlocked(message: String) {
        blockedFlashCount += 1
        lastBlockedMessage = message
        revalidate()
        repaint()
    }

    /** 按终端当前状态与同步开关刷新瓦片结构与覆盖层。 */
    fun render(
        entry: TerminalEntry,
        syncEnabled: Boolean,
        metrics: TileMetrics = TileMetrics(),
        canPauseOverride: Boolean? = null,
    ) {
        deviceId = entry.deviceId
        val visual = TerminalVisualMapper.resolve(entry, syncEnabled, canPauseOverride)
        val content = TerminalTileMapper.resolve(entry, syncEnabled, metrics, canPauseOverride)
        lastContent = content

        statusDot.text = content.statusIcon
        statusDot.foreground = TerminalStatusOverlay.toneColor(content.tone)
        nameLabel.text = content.title
        roleBadgeLabel.text = content.roleBadge.orEmpty()
        roleBadgeLabel.isVisible = content.roleBadge != null
        syncBadgeLabel.text = content.syncBadge.orEmpty()
        syncBadgeLabel.isVisible = content.syncBadge != null
        menuButton.text = content.menuLabel

        footerHintLabel.text = content.footerHint
        metricsLabel.text = content.metricsText.orEmpty()
        metricsLabel.isVisible = content.metricsText != null
        updatingCheck = true
        syncCheckBox.isVisible = content.showSyncCheck
        syncCheckBox.isSelected = content.syncChecked
        updatingCheck = false

        overlay.render(visual)
        overlay.isVisible = content.overlayText != null
        syncHighlighted = syncEnabled && content.syncBadge != null
        syncPaused = syncEnabled && entry.syncRole == SyncRole.PAUSED
        videoSurface.setDesaturated(syncPaused)
        border = when {
            syncHighlighted -> BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(0x2563EB), 2),
                BorderFactory.createEmptyBorder(1, 1, 1, 1),
            )
            syncPaused -> BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Color(0x9CA3AF), 2),
                BorderFactory.createEmptyBorder(1, 1, 1, 1),
            )
            else -> BorderFactory.createLineBorder(Color(0xD1D5DB))
        }
        revalidate()
        repaint()
    }
}